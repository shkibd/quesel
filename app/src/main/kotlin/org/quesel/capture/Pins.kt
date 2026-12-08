package org.quesel.capture

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pinned selections: cropped images kept above other apps in accessibility overlay windows,
 * owned by the running [EdgeService] (no SYSTEM_ALERT_WINDOW). They are dragged, resized with a
 * pinch or the bottom-right grip, dimmed by a long press and closed with the focusable × button.
 * At most [MAX] exist, and they live only in this process's memory: [clear] runs when the
 * accessibility service stops or is turned off.
 */
object Pins {
    const val MAX = 5
    private val pins = ArrayList<Pin>()
    private var visible = true

    val full: Boolean get() = pins.size >= MAX

    /** Adds [bitmap] (owned by the pin from now on) at screen position [left], [top]. */
    fun add(bitmap: Bitmap, left: Int, top: Int): Boolean {
        val service = EdgeService.instance ?: return false
        if (pins.size >= MAX) return false
        val pin = runCatching { Pin(service, bitmap, left, top) }.getOrNull() ?: return false
        pins += pin
        val shown = runCatching { pin.show() }.isSuccess
        if (!shown) { pins.remove(pin); pin.close() } else if (!visible) pin.setVisible(false)
        return shown
    }

    internal fun remove(pin: Pin) {
        if (pins.remove(pin)) pin.close()
    }

    /** Removes every pin; called when the accessibility service goes away. */
    fun clear() {
        for (p in pins.toList()) p.close()
        pins.clear()
        visible = true
    }

    fun any() = pins.isNotEmpty() && visible

    /** Hides or shows every pin without destroying it, for the Quesel overlay. */
    fun setVisible(on: Boolean) {
        visible = on
        for (p in pins) p.setVisible(on)
    }

    /** Re-clamps pins after a rotation or fold. */
    fun onConfigurationChanged() {
        for (p in pins) p.refreshBounds()
    }
}

/** One overlay window around a cropped image. */
internal class Pin(private val service: EdgeService, private val bitmap: Bitmap, atX: Int, atY: Int) {
    private val wm = service.wm
    private var screen: Rect = wm.currentWindowMetrics.bounds
    private val density = service.resources.displayMetrics.density
    private var closed = false
    private var dimmed = false
    private val view: PinView
    private val lp: WindowManager.LayoutParams

    init {
        val natural = min(1f, min(screen.width() * 0.55f / bitmap.width, screen.height() * 0.5f / bitmap.height))
        val minSide = 72 * density
        val scale = if (max(bitmap.width, bitmap.height) * natural < minSide) minSide / max(bitmap.width, bitmap.height) else natural
        val w = (bitmap.width * scale).toInt().coerceIn(1, screen.width())
        val h = (bitmap.height * scale).toInt().coerceIn(1, screen.height())
        lp = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = atX.coerceIn(0, max(0, screen.width() - w))
            y = atY.coerceIn(0, max(0, screen.height() - h))
            title = "Quesel pin"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        view = PinView()
    }

    fun show() {
        view.alpha = if (dimmed) 0.55f else 1f
        wm.addView(view, lp)
    }

    fun setVisible(on: Boolean) {
        if (closed) return
        view.visibility = if (on) View.VISIBLE else View.INVISIBLE
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        update()
    }

    fun refreshBounds() {
        screen = runCatching { wm.currentWindowMetrics.bounds }.getOrDefault(screen)
        if (closed) return
        lp.x = lp.x.coerceIn(0, max(0, screen.width() - lp.width))
        lp.y = lp.y.coerceIn(0, max(0, screen.height() - lp.height))
        update()
    }

    fun close() {
        if (closed) return
        closed = true
        view.stopTouches()
        runCatching { wm.removeViewImmediate(view) }
        bitmap.recycle()
    }

    private fun update() {
        if (closed) return
        runCatching { wm.updateViewLayout(view, lp) }
    }

    private fun resizeTo(width: Int, cx: Int, cy: Int) {
        val minW = (56 * density).toInt()
        val maxW = (screen.width() * 0.96f).toInt()
        val maxH = (screen.height() * 0.96f).toInt()
        val ratio = bitmap.height.toFloat() / bitmap.width
        var w = width.coerceIn(minW, maxW)
        var h = (w * ratio).toInt().coerceIn(minW, maxH)
        if (h == maxH) { w = (h / ratio).toInt().coerceIn(minW, maxW); h = (w * ratio).toInt() }
        lp.width = w; lp.height = h
        lp.x = (cx - w / 2).coerceIn(0, max(0, screen.width() - w))
        lp.y = (cy - h / 2).coerceIn(0, max(0, screen.height() - h))
        update()
    }

    /** The pin's own view: draws the image, border and grip; a real focusable button closes it. */
    private inner class PinView : FrameLayout(service) {
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = 0xCCFFFFFF.toInt() }
        private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * density; color = Color.WHITE }
        private val clip = Path()
        private val rect = RectF()
        private var mode = 0 // 0 none, 1 drag, 2 corner resize, 3 pinch, 4 ignore until lift
        private var downX = 0f; private var downY = 0f
        private var startX = 0; private var startY = 0; private var startW = 0; private var startH = 0
        private var pinchDistance = 0f
        private var moved = false

        private val close = ImageButton(service).apply {
            contentDescription = "Close pinned image"
            isFocusable = true
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setImageResource(org.quesel.R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setOnClickListener { Pins.remove(this@Pin) }
        }

        private val longPress = Runnable {
            if (mode == 1 && !moved) {
                dimmed = !dimmed
                alpha = if (dimmed) 0.55f else 1f
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
        }

        init {
            contentDescription = "Pinned image"
            addView(close, FrameLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (4 * density).toInt()
                rightMargin = (4 * density).toInt()
            })
        }

        override fun dispatchDraw(c: Canvas) {
            drawPin(c)
            super.dispatchDraw(c)
        }

        private fun drawPin(c: Canvas) {
            val inset = 1.5f * density
            rect.set(inset, inset, width - inset, height - inset)
            val radius = min(12 * density, min(width, height) / 5f)
            clip.reset(); clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
            c.save(); c.clipPath(clip)
            c.drawBitmap(bitmap, null, rect, bmpPaint)
            c.restore()
            c.drawRoundRect(rect, radius, radius, border)
            // Resize grip: three strokes in the bottom-right corner.
            for (i in 0..2) {
                val o = 4 * density + i * 5 * density
                c.drawLine(width - o, height - 4 * density, width - 4 * density, height - o, mark)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    removeCallbacks(longPress)
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y; startW = lp.width; startH = lp.height
                    moved = false
                    mode = if (nearGrip(e.x, e.y)) 2 else 1
                    if (mode == 1) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.pointerCount >= 2) {
                        removeCallbacks(longPress); moved = true; mode = 3
                        startW = lp.width; startH = lp.height; startX = lp.x; startY = lp.y
                        pinchDistance = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > ViewConfiguration.get(context).scaledTouchSlop || abs(dy) > ViewConfiguration.get(context).scaledTouchSlop) moved = true
                    when {
                        mode == 3 && e.pointerCount >= 2 -> {
                            val d = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))
                            if (pinchDistance > 1f) {
                                val cx = startX + startW / 2; val cy = startY + startH / 2
                                resizeTo((startW * d / pinchDistance).toInt(), cx, cy)
                            }
                        }
                        mode == 2 -> {
                            val scale = 1f + (dx / startW + dy / startH) / 2f
                            val width = (startW * scale).toInt()
                            val height = (width * bitmap.height.toFloat() / bitmap.width).toInt()
                            resizeTo(width, startX + width / 2, startY + height / 2)
                        }
                        mode == 1 -> {
                            lp.x = (startX + dx.toInt()).coerceIn(0, max(0, screen.width() - lp.width))
                            lp.y = (startY + dy.toInt()).coerceIn(0, max(0, screen.height() - lp.height))
                            update()
                        }
                        else -> Unit
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // A finger left: stop moving until the rest are lifted, so no jump.
                    if (e.pointerCount <= 2) mode = 4
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress); mode = 0
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress); mode = 0
                    return true
                }
            }
            return super.onTouchEvent(e)
        }

        private fun nearGrip(x: Float, y: Float) = x >= width - 36 * density && y >= height - 36 * density

        fun stopTouches() = removeCallbacks(longPress)
    }
}
