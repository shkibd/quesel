package org.quesel.capture

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.quesel.Prefs
import org.quesel.R

/**
 * The control of live translation, in the floating bar's style: the language button ("Auto → EN",
 * opens the language picker) and a close button, in one pill near the bottom of the screen. An
 * accessibility overlay window over the running app, removed with the mode.
 *
 * Started from the overlay's floating bar, the pill grows out of the bar's tool island ([Origin]).
 * The real pill window is laid out first, transparent; a touch-through copy in a second,
 * full-screen window then morphs from the island to the pill's exact place, and the real pill
 * takes over before the copy goes, so neither window ever has to change size.
 */
class LiveControl(svc: Context, private val onLanguage: () -> Unit, private val onClose: () -> Unit) {
    /**
     * Where the pill starts: the island's bounds on the screen and a picture of its buttons.
     * [shown] runs when the morph's first frame is about to be drawn over the island, so the
     * overlay can hide the island and close without a gap on a slow phone.
     */
    class Origin(val bounds: Rect, val picture: Bitmap?, var shown: (() -> Unit)? = null)

    companion object {
        /** The [Origin] of a pill that grows out of [island], a card whose first child holds its buttons. */
        fun originOf(island: ViewGroup, shown: () -> Unit): Origin {
            val at = IntArray(2).also { island.getLocationOnScreen(it) }
            val picture = island.getChildAt(0)?.takeIf { it.width > 0 && it.height > 0 }?.let { v ->
                runCatching { Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) } }.getOrNull()
            }
            return Origin(Rect(at[0], at[1], at[0] + island.width, at[1] + island.height), picture, shown)
        }
    }

    private val wm = svc.getSystemService(WindowManager::class.java)
    /** The app's Material theme; services get no activity theme of their own. */
    val context: Context = org.quesel.ui.Theming.themed(svc)
    private var view: View? = null
    private var ghost: View? = null
    private var language: MaterialButton? = null
    private var ghostLanguage: MaterialButton? = null
    private var morph: ValueAnimator? = null
    private val d = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    fun show(label: String, from: Origin? = null) {
        if (view != null) { setLabel(label); from?.let(::release); return }
        val (row, lang) = buttons(interactive = true)
        val card = card().apply { addView(row, FrameLayout.LayoutParams(-2, dp(56))) }
        language = lang
        // The card's shadow needs room inside the window.
        val frame = FrameLayout(context).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8)); clipToPadding = false
            addView(card)
        }
        setLabel(label)
        val morphing = from != null && Prefs.animations && !from.bounds.isEmpty
        if (morphing) frame.alpha = 0f
        if (runCatching { wm.addView(frame, pillParams()) }.isFailure) { from?.let(::release); return }
        view = frame
        if (!morphing) { from?.let(::release); return }
        onFirstDraw(frame) {
            val at = IntArray(2).also { card.getLocationOnScreen(it) }
            startMorph(from!!, Rect(at[0], at[1], at[0] + card.width, at[1] + card.height), label)
        }
    }

    private fun startMorph(from: Origin, end: Rect, label: String) {
        if (view == null) { release(from); return }
        val (row, lang) = buttons(interactive = false)
        ghostLanguage = lang
        lang.text = label
        val picture = from.picture?.let { ImageView(context).apply { setImageBitmap(it) } }
        val card = card().apply {
            clipToOutline = true
            picture?.let { addView(it, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) }
            // Laid out at its final width from the start, so the labels never reflow while it grows.
            addView(row, FrameLayout.LayoutParams(end.width(), end.height(), Gravity.CENTER))
        }
        row.alpha = 0f
        val frame = FrameLayout(context).apply { clipChildren = false; addView(card, FrameLayout.LayoutParams(0, 0)) }
        val start = from.bounds
        place(card, start)
        if (runCatching { wm.addView(frame, ghostParams()) }.isFailure) { release(from); view?.alpha = 1f; return }
        ghost = frame
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                fun lerp(a: Int, b: Int) = a + ((b - a) * f).toInt()
                place(card, Rect(lerp(start.left, end.left), lerp(start.top, end.top), lerp(start.right, end.right), lerp(start.bottom, end.bottom)))
                picture?.alpha = (1f - f / 0.4f).coerceIn(0f, 1f)
                row.alpha = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    morph = null
                    val real = view ?: return dropGhost(from)
                    real.alpha = 1f
                    // Two frames of overlap: the real pill is on screen before the copy goes.
                    real.postOnAnimation { real.postOnAnimation { dropGhost(from) } }
                }
            })
        }
        morph = anim
        onFirstDraw(frame) {
            if (morph !== anim) return@onFirstDraw
            anim.start()
            from.shown?.invoke(); from.shown = null
        }
    }

    private fun dropGhost(from: Origin) {
        ghost?.let { runCatching { wm.removeViewImmediate(it) } }
        ghost = null; ghostLanguage = null
        release(from)
    }

    /** Frees the island picture and lets the overlay close, whatever happened to the morph. */
    private fun release(from: Origin) {
        from.shown?.invoke(); from.shown = null
        from.picture?.recycle()
    }

    private fun buttons(interactive: Boolean): Pair<LinearLayout, MaterialButton> {
        val lang = MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            setIconResource(R.drawable.ic_translate)
            iconPadding = dp(8)
            maxLines = 1
            if (interactive) setOnClickListener { onLanguage() } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val close = MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_close)
            if (interactive) {
                contentDescription = "Stop live translation"
                tooltipText = "Stop live translation"
                setOnClickListener { onClose() }
            } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
            addView(lang, LinearLayout.LayoutParams(-2, -2))
            addView(close, LinearLayout.LayoutParams(-2, -2))
        }
        return row to lang
    }

    private fun card() = MaterialCardView(context).apply {
        radius = 28 * d
        cardElevation = 6 * d
        setCardBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF2B2930.toInt()))
        strokeWidth = 0
    }

    private fun onFirstDraw(v: View, run: () -> Unit) {
        v.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                v.viewTreeObserver.removeOnPreDrawListener(this)
                run()
                return true
            }
        })
    }

    /** Puts the card at [r] in screen coordinates (the copy's window starts at the screen's origin). */
    private fun place(card: View, r: Rect) {
        val lp = card.layoutParams as FrameLayout.LayoutParams
        if (lp.width != r.width() || lp.height != r.height()) {
            lp.width = r.width(); lp.height = r.height(); card.layoutParams = lp
        }
        card.translationX = r.left.toFloat(); card.translationY = r.top.toFloat()
    }

    private fun pillParams() = WindowManager.LayoutParams(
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

    /** The whole screen, touch-through, for the morph only. */
    private fun ghostParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    fun setLabel(label: String) {
        language?.apply { text = label; contentDescription = "Translation language, $label" }
        ghostLanguage?.text = label
    }

    /** For a screenshot that must not contain the control (Android 13 and older). */
    fun hide() { view?.visibility = View.INVISIBLE; ghost?.visibility = View.INVISIBLE }

    fun showAgain() { view?.visibility = View.VISIBLE; ghost?.visibility = View.VISIBLE }

    fun destroy() {
        val v = view
        view = null; language = null
        morph?.cancel(); morph = null
        ghost?.let { runCatching { wm.removeViewImmediate(it) } }
        ghost = null; ghostLanguage = null
        v?.let { runCatching { wm.removeViewImmediate(it) } }
    }
}
