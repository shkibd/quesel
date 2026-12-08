package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.google.android.material.color.MaterialColors

/**
 * The small floating "Stop" pill of scrolling capture and live translation: an accessibility
 * overlay window over whatever app is running, removed with the mode. It is hidden for the
 * fraction of a second a screenshot is taken so it never appears in a captured frame.
 */
class StopControl(svc: AccessibilityService, private val label: String, private val onStop: () -> Unit) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val context = svc
    private var view: TextView? = null

    fun show() {
        if (view != null) return
        val d = context.resources.displayMetrics.density
        val accent = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4.toInt())
        val v = TextView(context).apply {
            text = label
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply {
                setColor(0xE61F1F1F.toInt())
                cornerRadius = 24 * d
                setStroke((2 * d).toInt(), accent)
            }
            isClickable = true
            contentDescription = label
            elevation = 8 * d
            setOnClickListener { onStop() }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (64 * d).toInt()
            setFitInsetsTypes(0)
        }
        runCatching { wm.addView(v, lp) }.onSuccess { view = v }
    }

    /** Makes the pill invisible until [showAgain], for a screenshot that must not contain it. */
    fun hide() { view?.visibility = View.INVISIBLE }

    fun showAgain() { view?.visibility = View.VISIBLE }

    fun destroy() {
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
    }
}
