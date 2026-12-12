package org.quesel.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import org.quesel.R
import org.quesel.runSafely
import org.quesel.ui.serviceTheme
import org.quesel.ui.dp
import org.quesel.ui.dpF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One overlay window around a cropped image. Owned by [Pins]. */
internal class Pin(private val service: EdgeService, private val bitmap: Bitmap, atX: Int, atY: Int) {
    private val wm = service.wm
    private var screen: Rect = wm.currentWindowMetrics.bounds
    private val context: Context = serviceTheme(service)
    private val d = context.resources.displayMetrics.density
    private val minSide = context.dp(56)
    private var closed = false
    private var added = false
    private var shown = true
    private var dimmed = false
    private val view: PinView
    private val lp: WindowManager.LayoutParams

    init {
        val maxW = (screen.width() * 0.96f).toInt()
        val maxH = (screen.height() * 0.96f).toInt()
        val natural = min(1f, min(screen.width() * 0.55f / bitmap.width, screen.height() * 0.5f / bitmap.height))
        val short = min(bitmap.width, bitmap.height)
        // Keep at least [minSide] on the short side; more extreme crops are letterboxed by drawPinCrop.
        val scale = if (short * natural < minSide) {
            min(min(maxW.toFloat() / bitmap.width, maxH.toFloat() / bitmap.height), minSide.toFloat() / short)
        } else natural
        val w = max(minSide, (bitmap.width * scale).toInt().coerceIn(1, maxW))
        val h = max(minSide, (bitmap.height * scale).toInt().coerceIn(1, maxH))
        lp = OverlayWindow.params(w, h, title = "Quesel pin").apply {
            x = atX.coerceIn(0, max(0, screen.width() - w))
            y = atY.coerceIn(0, max(0, screen.height() - h))
        }
        view = PinView(context)
    }

    /** The pin's place on screen, after clamping, in pixels. */
    fun bounds(): RectF =
        RectF(lp.x.toFloat(), lp.y.toFloat(), (lp.x + lp.width).toFloat(), (lp.y + lp.height).toFloat())

    /** Adds the pin's window; false when the window manager rejected it. */
    fun show(): Boolean {
        view.alpha = if (dimmed) 0.55f else 1f
        added = logged("pin window") { wm.addView(view, lp) }.isSuccess
        applyState()
        return added
    }

    fun setVisible(on: Boolean) {
        if (closed) return
        shown = on
        applyState()
    }

    private fun applyState() {
        if (closed || !added) return
        view.visibility = if (shown) View.VISIBLE else View.INVISIBLE
        lp.flags = if (shown) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        update()
    }

    fun refreshBounds() {
        screen = runSafely { wm.currentWindowMetrics.bounds }.getOrDefault(screen) // keep the old bounds
        if (closed) return
        val maxW = (screen.width() * 0.96f).toInt()
        val maxH = (screen.height() * 0.96f).toInt()
        val fit = min(1f, min(maxW.toFloat() / lp.width, maxH.toFloat() / lp.height))
        if (fit < 1f) {
            lp.width = max(1, (lp.width * fit).toInt())
            lp.height = max(1, (lp.height * fit).toInt())
        }
        lp.x = lp.x.coerceIn(0, max(0, screen.width() - lp.width))
        lp.y = lp.y.coerceIn(0, max(0, screen.height() - lp.height))
        update()
    }

    fun close() {
        if (closed) return
        closed = true
        view.stopTouches()
        runSafely { wm.removeViewImmediate(view) } // already detached: harmless
        // Do not recycle the bitmap here: an accelerated frame can still read it on the render
        // thread after removeViewImmediate. Bitmap memory is GC-managed on API 30+, so the pin's
        // last reference going away frees it once the renderer is done.
    }

    private fun update() {
        if (closed || !added) return
        runSafely { wm.updateViewLayout(view, lp) } // closed while moving: harmless
    }

    private fun resizeTo(width: Int, cx: Int, cy: Int, center: Boolean = true) {
        val maxW = (screen.width() * 0.96f).toInt()
        val maxH = (screen.height() * 0.96f).toInt()
        val ratio = bitmap.height.toFloat() / bitmap.width
        var w = width.coerceIn(1, maxW)
        var h = (w * ratio).toInt().coerceAtLeast(1)
        if (h > maxH) { h = maxH; w = (h / ratio).toInt().coerceIn(1, maxW); h = (w * ratio).toInt().coerceAtLeast(1) }
        val winW = max(w, minSide)
        val winH = max(h, minSide)
        lp.width = winW; lp.height = winH
        lp.x = (if (center) cx - winW / 2 else cx).coerceIn(0, max(0, screen.width() - winW))
        lp.y = (if (center) cy - winH / 2 else cy).coerceIn(0, max(0, screen.height() - winH))
        update()
    }

    /** The pin's own view: draws the image, border and grip; a real focusable button closes it. */
    private inner class PinView(base: Context) : FrameLayout(base) {
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        // White over an arbitrary screenshot, where the theme's on-surface role cannot contrast.
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = context.dpF(1.5f); color = 0xCCFFFFFF.toInt()
        }
        private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = context.dpF(2f); color = Color.WHITE
        }
        private val clip = Path()
        private val rect = RectF()
        private val dest = RectF()
        private var mode = 0 // 0 none, 1 drag, 2 corner resize, 3 pinch, 4 ignore until lift
        private var downX = 0f; private var downY = 0f
        private var startX = 0; private var startY = 0; private var startW = 0; private var startH = 0
        private var startImgW = 0
        private var pinchDistance = 0f
        private var moved = false
        /** Read once: ACTION_MOVE looked it up twice for every move event. */
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

        private val close = (LayoutInflater.from(context).inflate(R.layout.pin_close, this, false) as MaterialButton).apply {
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
            contentDescription = context.getString(R.string.ov_pinned_image)
            addView(close, FrameLayout.LayoutParams(context.dp(48), context.dp(48), Gravity.TOP or Gravity.END).apply {
                topMargin = context.dp(4)
                rightMargin = context.dp(4)
            })
        }

        override fun dispatchDraw(c: Canvas) {
            drawPin(c)
            super.dispatchDraw(c)
        }

        private fun drawPin(c: Canvas) {
            val inset = 1.5f * d
            rect.set(inset, inset, width - inset, height - inset)
            drawPinCrop(c, bitmap, rect, clip, pinRadius(rect, d), bmpPaint, border, dest)
            // Resize grip: three strokes in the bottom-right corner.
            for (i in 0..2) {
                val o = 4 * d + i * 5 * d
                c.drawLine(width - o, height - 4 * d, width - 4 * d, height - o, mark)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    removeCallbacks(longPress)
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y; startW = lp.width; startH = lp.height
                    startImgW = fittedImageWidth()
                    moved = false
                    mode = if (nearGrip(e.x, e.y)) 2 else 1
                    if (mode == 1) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.pointerCount >= 2) {
                        removeCallbacks(longPress); moved = true; mode = 3
                        startW = lp.width; startH = lp.height; startX = lp.x; startY = lp.y
                        startImgW = fittedImageWidth()
                        pinchDistance = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) moved = true
                    when {
                        mode == 3 && e.pointerCount >= 2 -> {
                            val dist = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))
                            if (pinchDistance > 1f) {
                                val cx = startX + startW / 2; val cy = startY + startH / 2
                                resizeTo((startImgW * dist / pinchDistance).toInt(), cx, cy)
                            }
                        }
                        mode == 2 -> {
                            val scale = 1f + (dx / startW + dy / startH) / 2f
                            resizeTo((startImgW * scale).toInt(), startX, startY, center = false)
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

        private fun nearGrip(x: Float, y: Float): Boolean {
            val grip = min(36 * d, min(width, height) / 3f)
            return x >= width - grip && y >= height - grip
        }

        private fun fittedImageWidth(): Int {
            val scale = min(lp.width.toFloat() / bitmap.width, lp.height.toFloat() / bitmap.height)
            return max(1, (bitmap.width * scale).toInt())
        }

        fun stopTouches() = removeCallbacks(longPress)
    }
}
