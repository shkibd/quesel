package org.quesel.capture

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import org.quesel.Prefs
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The floating bubble window: a chat-head-like app icon with a shadow. Dragging follows the
 * finger; on release it flings to a side and settles with a spring. While dragging, a dismiss
 * target appears at the bottom; dropping the bubble on it turns the bubble off.
 *
 * [Bubble] owns the lifetime and visibility rules; this class only draws and moves the windows.
 */
internal class BubbleWindow(
    private val svc: EdgeService,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val d = svc.resources.displayMetrics.density
    private val size = (Prefs.bubbleSizeDp.coerceIn(40, 80) * d).roundToInt()
    private val pad = (10 * d).roundToInt()
    private val win = size + pad * 2
    private var root: FrameLayout? = null
    private var target: View? = null
    private var hidden = false
    private var dragging = false
    private var targetOn = false
    private var springX: SpringAnimation? = null
    private var springY: SpringAnimation? = null
    private var tracker: VelocityTracker? = null
    private var longPress: Runnable? = null
    /** The display area cached for the duration of a drag and its settle springs. */
    private var dragArea = area(wm)

    /** Builds and adds the bubble, at the saved side and height. */
    fun show(): Boolean {
        if (root != null) return true
        val a = area(wm)
        addTarget()
        val face = ImageView(svc).apply {
            setImageDrawable(runCatching { svc.applicationInfo.loadIcon(svc.packageManager) }.getOrNull())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(size / 7, size / 7, size / 7, size / 7)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setOval(0, 0, v.width, v.height)
            }
            elevation = 6 * d
            alpha = Prefs.bubbleOpacity.coerceIn(20, 100) / 100f
        }
        val v = FrameLayout(svc).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            addView(face, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            contentDescription = "Quesel bubble"
            isClickable = true
            isLongClickable = true
        }
        val p = WindowManager.LayoutParams(
            win, win,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = if (Prefs.bubbleSide == "left") a.left else (a.right - win).coerceAtLeast(a.left)
            y = (a.top + (Prefs.bubblePos.coerceIn(0, 100) / 100f * (a.height() - win)).roundToInt())
                .coerceIn(a.top, (a.bottom - win).coerceAtLeast(a.top))
            title = "Quesel bubble"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        // Keep the system back gesture from stealing drags that start on the bubble.
        v.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
        }
        installTouch(v, p)
        if (runCatching { wm.addView(v, p) }.isFailure) { detach(); return false }
        root = v
        setHidden(hidden)
        return true
    }

    /** Shows or hides the bubble without destroying it (overlay open, excluded app, screenshot). */
    fun setHidden(on: Boolean) {
        hidden = on
        val v = root ?: return
        val p = v.layoutParams as? WindowManager.LayoutParams ?: return
        // Called on every window change: no relayout when nothing changes.
        if ((v.visibility == View.INVISIBLE) == on && (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) == on) return
        p.flags = if (on) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        v.visibility = if (on) View.INVISIBLE else View.VISIBLE
        if (on) {
            longPress?.let { v.removeCallbacks(it) }
            dragging = false
            releaseTracker()
            hideTarget(immediate = true)
        }
        runCatching { wm.updateViewLayout(v, p) }
    }

    /** The circle's place on screen, for the long-press menu. */
    fun anchor(): Rect? {
        val p = root?.layoutParams as? WindowManager.LayoutParams ?: return null
        return Rect(p.x + pad, p.y + pad, p.x + pad + size, p.y + pad + size)
    }

    fun detach() {
        cancelSprings()
        releaseTracker()
        root?.let { v -> longPress?.let { v.removeCallbacks(it) } }
        dragging = false
        target?.animate()?.cancel()
        target?.let { runCatching { wm.removeViewImmediate(it) } }
        target = null
        root?.animate()?.cancel()
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installTouch(v: View, p: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        val longTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val press = Runnable {
            if (!moved && !dragging) {
                longFired = true
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress()
            }
        }
        longPress = press
        v.setOnClickListener { onTap() }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    moved = false; longFired = false
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                    v.postDelayed(press, longTimeout)
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        v.removeCallbacks(press)
                        cancelSprings()
                        startX = p.x; startY = p.y
                        downX = e.rawX; downY = e.rawY
                        dragging = true
                        dragArea = area(wm)
                        target?.let { t -> t.visibility = View.VISIBLE; t.animate().alpha(1f).setDuration(120).start() }
                    }
                    if (dragging) {
                        val a = dragArea
                        val dragX = e.rawX - downX; val dragY = e.rawY - downY
                        p.x = (startX + dragX).roundToInt().coerceIn(a.left, (a.right - p.width).coerceAtLeast(a.left))
                        p.y = (startY + dragY).roundToInt().coerceIn(a.top, (a.bottom - p.height).coerceAtLeast(a.top))
                        runCatching { wm.updateViewLayout(v, p) }
                        highlight(overTarget(p))
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(press)
                    if (dragging) {
                        tracker?.computeCurrentVelocity(1000, MAX_FLING)
                        val vx = tracker?.xVelocity ?: 0f
                        val vy = tracker?.yVelocity ?: 0f
                        endDrag(v, p, vx, vy, overTarget(p))
                    } else if (!hidden && !longFired && e.eventTime - e.downTime < longTimeout) {
                        v.performClick()
                    }
                    releaseTracker()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(press)
                    if (dragging) endDrag(v, p, 0f, 0f, false)
                    releaseTracker()
                }
            }
            true
        }
    }

    /** Snaps or flings to an edge and lets two springs settle the window there. */
    private fun endDrag(v: View, p: WindowManager.LayoutParams, vx: Float, vy: Float, dismiss: Boolean) {
        dragging = false
        hideTarget()
        if (dismiss) {
            v.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f).setDuration(150)
                .withEndAction { onDismiss() }.start()
            return
        }
        val a = dragArea
        val targetX = when {
            vx <= -FLING -> a.left
            vx >= FLING -> (a.right - p.width).coerceAtLeast(a.left)
            p.x + p.width / 2f < a.centerX() -> a.left
            else -> (a.right - p.width).coerceAtLeast(a.left)
        }
        val targetY = p.y.coerceIn(a.top, (a.bottom - p.height).coerceAtLeast(a.top))
        p.y = targetY
        springX = spring(v, xProp(p), targetX.toFloat(), vx, 0.72f).also {
            it.addEndListener { _, canceled, _, _ -> if (!canceled) savePosition(targetX, targetY) }
        }
        springY = spring(v, yProp(p), targetY.toFloat(), vy, 0.9f)
    }

    /** The place is saved only after the spring settles; these keys do not rebuild the bubble. */
    private fun savePosition(x: Int, y: Int) {
        val a = dragArea
        Prefs.put("bubble_side", if (x == a.left) "left" else "right")
        Prefs.put("bubble_pos", ((y - a.top) * 100f / (a.height() - win).coerceAtLeast(1)).roundToInt().coerceIn(0, 100))
    }

    private fun spring(v: View, prop: FloatPropertyCompat<View>, target: Float, velocity: Float, damping: Float): SpringAnimation =
        SpringAnimation(v, prop).apply {
            spring = SpringForce(target).setDampingRatio(damping).setStiffness(SpringForce.STIFFNESS_LOW)
            setStartVelocity(velocity)
            start()
        }

    private fun xProp(p: WindowManager.LayoutParams) = object : FloatPropertyCompat<View>("bubbleX") {
        override fun getValue(v: View) = p.x.toFloat()
        override fun setValue(v: View, value: Float) {
            val a = dragArea
            p.x = value.roundToInt().coerceIn(a.left, (a.right - p.width).coerceAtLeast(a.left))
            runCatching { wm.updateViewLayout(v, p) }
        }
    }

    private fun yProp(p: WindowManager.LayoutParams) = object : FloatPropertyCompat<View>("bubbleY") {
        override fun getValue(v: View) = p.y.toFloat()
        override fun setValue(v: View, value: Float) {
            val a = dragArea
            p.y = value.roundToInt().coerceIn(a.top, (a.bottom - p.height).coerceAtLeast(a.top))
            runCatching { wm.updateViewLayout(v, p) }
        }
    }

    private fun cancelSprings() {
        springX?.cancel(); springX = null
        springY?.cancel(); springY = null
    }

    private fun releaseTracker() {
        tracker?.recycle(); tracker = null
    }

    /** The bottom-centre dismiss circle; built before the bubble so the bubble stays on top. */
    private fun addTarget() {
        val a = area(wm)
        val ts = (64 * d).roundToInt()
        val idle = 0xE6212121.toInt()
        val v = ImageView(svc).apply {
            setImageResource(org.quesel.R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            setPadding((18 * d).roundToInt(), (18 * d).roundToInt(), (18 * d).roundToInt(), (18 * d).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(idle)
                setStroke((1.5f * d).roundToInt().coerceAtLeast(1), 0x66FFFFFF)
            }
            contentDescription = "Turn the Quesel bubble off"
            alpha = 0f
            visibility = View.INVISIBLE
            elevation = 8 * d
        }
        val p = WindowManager.LayoutParams(
            ts, ts,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = a.centerX() - ts / 2
            y = (a.bottom - ts - (72 * d).roundToInt()).coerceAtLeast(a.top)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        runCatching { wm.addView(v, p) }.onSuccess { target = v }
    }

    private fun overTarget(p: WindowManager.LayoutParams): Boolean {
        val t = target ?: return false
        if (t.visibility != View.VISIBLE) return false
        val tp = t.layoutParams as? WindowManager.LayoutParams ?: return false
        val dx = (p.x + p.width / 2f) - (tp.x + tp.width / 2f)
        val dy = (p.y + p.height / 2f) - (tp.y + tp.height / 2f)
        return hypot(dx, dy) < tp.width / 2f + p.width / 4f
    }

    private fun highlight(on: Boolean) {
        if (on == targetOn) return
        targetOn = on
        val t = target ?: return
        t.animate().scaleX(if (on) 1.18f else 1f).scaleY(if (on) 1.18f else 1f).setDuration(120).start()
        val color = if (on) (0xFFB3261E.toInt() and 0x00FFFFFF) or 0xE6000000.toInt()
        else 0xE6212121.toInt()
        (t.background as? GradientDrawable)?.setColor(color)
    }

    private fun hideTarget(immediate: Boolean = false) {
        targetOn = false
        val t = target ?: return
        t.animate().cancel()
        if (immediate) {
            t.visibility = View.INVISIBLE
            t.alpha = 0f
            t.scaleX = 1f; t.scaleY = 1f
        } else {
            t.animate().alpha(0f).setDuration(120)
                .withEndAction { if (!dragging) t.visibility = View.INVISIBLE }.start()
        }
    }

    companion object {
        /** The display area not covered by the status/navigation bars or a display cutout. */
        fun area(wm: WindowManager): Rect {
            val m = wm.currentWindowMetrics
            val i = m.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return Rect(i.left, i.top, m.bounds.width() - i.right, m.bounds.height() - i.bottom)
        }

        private const val MAX_FLING = 8000f
        private const val FLING = 900f
    }
}
