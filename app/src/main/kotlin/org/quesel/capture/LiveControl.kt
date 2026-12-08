package org.quesel.capture

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.quesel.R

/**
 * The control of live translation, in the floating bar's style: the language button ("Auto → EN",
 * opens the language picker) and a close button, in one pill near the bottom of the screen. An
 * accessibility overlay window over the running app, removed with the mode.
 */
class LiveControl(svc: Context, private val onLanguage: () -> Unit, private val onClose: () -> Unit) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    /** The app's Material theme; services get no activity theme of their own. */
    val context: Context = org.quesel.ui.Theming.themed(svc)
    private var view: View? = null
    private var language: MaterialButton? = null

    fun show(label: String) {
        if (view != null) { setLabel(label); return }
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val lang = MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            setIconResource(R.drawable.ic_translate)
            iconPadding = dp(8)
            setOnClickListener { onLanguage() }
        }
        val close = MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_close)
            contentDescription = "Stop live translation"
            tooltipText = "Stop live translation"
            setOnClickListener { onClose() }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
            addView(lang, LinearLayout.LayoutParams(-2, -2))
            addView(close, LinearLayout.LayoutParams(-2, -2))
        }
        val card = MaterialCardView(context).apply {
            radius = 28 * d
            cardElevation = 6 * d
            setCardBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF2B2930.toInt()))
            strokeWidth = 0
            addView(row, android.widget.FrameLayout.LayoutParams(-2, dp(56)))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            setFitInsetsTypes(0)
        }
        language = lang
        setLabel(label)
        // The card's shadow needs room inside the window.
        val frame = android.widget.FrameLayout(context).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8)); clipToPadding = false
            addView(card)
        }
        runCatching { wm.addView(frame, lp) }.onSuccess { view = frame }
    }

    fun setLabel(label: String) {
        language?.apply { text = label; contentDescription = "Translation language, $label" }
    }

    /** For a screenshot that must not contain the control (Android 13 and older). */
    fun hide() { view?.visibility = View.INVISIBLE }

    fun showAgain() { view?.visibility = View.VISIBLE }

    fun destroy() {
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null; language = null
    }
}
