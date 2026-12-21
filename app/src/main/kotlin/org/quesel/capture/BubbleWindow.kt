package org.quesel.capture

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.card.MaterialCardView
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.ui.Motion
import org.quesel.ui.serviceTheme
import org.quesel.ui.dp
import org.quesel.ui.themeColor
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
    private val context = serviceTheme(svc)
    private val size = context.dp(Prefs.bubbleSizeDp.coerceIn(40, 80))
    private val pad = context.dp(10)
    private val win = size + pad * 2
    private var root: FrameLayout? = null
    private var target: MaterialCardView? = null
    private var hidden = false
    private var dragging = false
    private var targetOn = false
    private var springX: SpringAnimation? = null
    private var springY: SpringAnimation? = null
    private var tracker: VelocityTracker? = null
    private var longPress: Runnable? = null
    /** The display area cached for the duration of a drag and its settle springs. */
    private var dragArea = OverlayWindow.area(wm)

    /** Builds and adds the bubble, at the saved side and height. */
    fun show(): Boolean {
        if (root != null) return true
        val a = OverlayWindow.area(wm)
        addTarget()
        val v = FrameLayout(svc).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            contentDescription = svc.getString(R.string.ov_bubble)
            isClickable = true
            isLongClickable = true
        }
        // The face goes into [v]; inflating against it gives the card real parent layout parameters.
        val face = LayoutInflater.from(context).inflate(R.layout.bubble_face, v, false) as MaterialCardView
        face.findViewById<ImageView>(R.id.bubble_face_icon).apply {
            // A package manager that cannot load our own icon leaves the face plain: harmless.
            setImageDrawable(runSafely { svc.applicationInfo.loadIcon(svc.packageManager) }.getOrNull())
            setPadding(size / 7, size / 7, size / 7, size / 7)
        }
        face.radius = size / 2f
        face.alpha = Prefs.bubbleOpacity.coerceIn(20, 100) / 100f
        v.addView(face, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        val p = OverlayWindow.params(win, win, title = "Quesel bubble").apply {
            x = if (Prefs.bubbleOnLeft) a.left else (a.right - win).coerceAtLeast(a.left)
            y = (a.top + (Prefs.bubblePos.coerceIn(0, 100) / 100f * (a.height() - win)).roundToInt())
                .coerceIn(a.top, (a.bottom - win).coerceAtLeast(a.top))
        }
        // Keep the system back gesture from stealing drags that start on the bubble.
        v.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
        }
        installTouch(v, p)
        if (logged("bubble window") { wm.addView(v, p) }.isFailure) { detach(); return false }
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
        runSafely { wm.updateViewLayout(v, p) } // hidden and updating at once: harmless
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
        target?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
        target = null
        root?.animate()?.cancel()
        root?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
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
        // Touch never reaches this one (the touch listener consumes it): it answers the long press
        // that accessibility services perform.
        v.setOnLongClickListener { onLongPress(); true }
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
                        dragArea = OverlayWindow.area(wm)
                        target?.let { t -> t.visibility = View.VISIBLE; t.animate().alpha(1f).setDuration(Motion.short2(context).toLong()).start() }
                    }
                    if (dragging) {
                        val a = dragArea
                        val dragX = e.rawX - downX; val dragY = e.rawY - downY
                        p.x = (startX + dragX).roundToInt().coerceIn(a.left, (a.right - p.width).coerceAtLeast(a.left))
                        p.y = (startY + dragY).roundToInt().coerceIn(a.top, (a.bottom - p.height).coerceAtLeast(a.top))
                        runSafely { wm.updateViewLayout(v, p) } // removed mid-drag: harmless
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
            v.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f).setDuration(Motion.short2(context).toLong())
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
        // The slightly damped spring is the bubble's deliberate settle, not a theme motion.
        springX = spring(v, xProp(p), targetX.toFloat(), vx, EDGE_DAMPING).also {
            it.addEndListener { _, canceled, _, _ -> if (!canceled) savePosition(targetX, targetY) }
        }
        springY = spring(v, yProp(p), targetY.toFloat(), vy, VERTICAL_DAMPING)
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
            runSafely { wm.updateViewLayout(v, p) } // hidden mid-spring: harmless
        }
    }

    private fun yProp(p: WindowManager.LayoutParams) = object : FloatPropertyCompat<View>("bubbleY") {
        override fun getValue(v: View) = p.y.toFloat()
        override fun setValue(v: View, value: Float) {
            val a = dragArea
            p.y = value.roundToInt().coerceIn(a.top, (a.bottom - p.height).coerceAtLeast(a.top))
            runSafely { wm.updateViewLayout(v, p) } // hidden mid-spring: harmless
        }
    }

    private fun cancelSprings() {
        springX?.cancel(); springX = null
        springY?.cancel(); springY = null
    }

    private fun releaseTracker() {
        tracker?.recycle(); tracker = null
    }

    /** The bottom-centre dismiss target; built before the bubble so the bubble stays on top. */
    private fun addTarget() {
        val a = OverlayWindow.area(wm)
        val ts = context.dp(64)
        // A host parent only supplies layout parameters; the window manager uses its own below.
        val v = LayoutInflater.from(context).inflate(R.layout.bubble_target, android.widget.FrameLayout(context), false) as MaterialCardView
        v.radius = ts / 2f
        v.contentDescription = context.getString(R.string.bubble_off_target)
        v.alpha = 0f
        v.visibility = View.INVISIBLE
        val p = OverlayWindow.params(ts, ts, touchable = false).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = a.centerX() - ts / 2
            y = (a.bottom - ts - context.dp(72)).coerceAtLeast(a.top)
        }
        if (logged("bubble dismiss target") { wm.addView(v, p) }.isFailure) return
        target = v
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
        t.animate().scaleX(if (on) 1.18f else 1f).scaleY(if (on) 1.18f else 1f)
            .setDuration(Motion.short2(context).toLong()).start()
        t.setCardBackgroundColor(context.themeColor(if (on)
            com.google.android.material.R.attr.colorErrorContainer
        else com.google.android.material.R.attr.colorSurfaceContainerHigh))
        t.findViewById<ImageView>(R.id.bubble_target_icon)?.imageTintList = ColorStateList.valueOf(
            context.themeColor(if (on) com.google.android.material.R.attr.colorOnErrorContainer
            else com.google.android.material.R.attr.colorOnSurfaceVariant))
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
            t.animate().alpha(0f).setDuration(Motion.short2(context).toLong())
                .withEndAction { if (!dragging) t.visibility = View.INVISIBLE }.start()
        }
    }

    companion object {
        private const val MAX_FLING = 8000f
        private const val FLING = 900f
        /** The bubble's own settle: horizontal a little looser than vertical, by design. */
        private const val EDGE_DAMPING = 0.72f
        private const val VERTICAL_DAMPING = 0.9f
    }
}
