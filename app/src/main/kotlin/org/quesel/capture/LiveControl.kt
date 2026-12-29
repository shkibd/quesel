package org.quesel.capture

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.ui.Motion
import org.quesel.ui.dp
import org.quesel.ui.dpF
import org.quesel.ui.themeColor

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
class LiveControl(svc: Context, private val onLanguage: () -> Unit, private val onClose: () -> Unit, private val onOutside: () -> Unit) {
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
                // Without the picture the morph still runs; only the cross-fade is lost.
                runCatching { Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) } }.getOrNull()
            }
            return Origin(Rect(at[0], at[1], at[0] + island.width, at[1] + island.height), picture, shown)
        }
    }

    private val wm = svc.getSystemService(WindowManager::class.java)
    /** The app's Material theme; services get no activity theme of their own. */
    val context: Context = org.quesel.ui.serviceTheme(svc)
    private var view: View? = null
    private var ghost: View? = null
    private var language: MaterialButton? = null
    private var label = ""
    private var download: LiveOfferButton? = null
    private var ghostLanguage: MaterialButton? = null
    private var morph: ValueAnimator? = null
    /** The pill is still growing: a window over the whole screen, which no picture must show. */
    val morphing: Boolean get() = ghost != null

    /** Shows the pill; false when the window could not be added, so the mode must not run. */
    fun show(label: String, from: Origin? = null): Boolean {
        if (view != null) { setLabel(label); from?.let(::release); return true }
        val (row, lang) = buttons(interactive = true)
        val card = card().apply { addView(row, FrameLayout.LayoutParams(-2, context.dp(56))) }
        language = lang
        // The card's shadow needs room inside the window.
        val frame = LivePill(context) { onOutside() }.apply {
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8)); clipToPadding = false
            addView(card)
        }
        setLabel(label)
        val morphing = from != null && Prefs.animations && !from.bounds.isEmpty
        if (morphing) frame.alpha = 0f
        if (logged("live translation control") { wm.addView(frame, pillParams()) }.isFailure) {
            // Nothing was shown: the overlay keeps its own UI instead of being told to close.
            from?.let { release(it, handOver = false) }; return false
        }
        view = frame
        if (!morphing || from == null) { from?.let(::release); return true }
        onFirstDraw(frame) {
            val at = IntArray(2).also { card.getLocationOnScreen(it) }
            startMorph(from, Rect(at[0], at[1], at[0] + card.width, at[1] + card.height), label)
        }
        return true
    }

    private fun startMorph(from: Origin, end: Rect, label: String) {
        if (view == null) { release(from); return }
        val (row, lang) = buttons(interactive = false)
        ghostLanguage = lang
        lang.text = label
        val picture = from.picture?.let { ImageView(context).apply { setImageBitmap(it) } } // theme-coloured parent, no text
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
        if (logged("live translation morph") { wm.addView(frame, ghostParams()) }.isFailure) {
            release(from); view?.alpha = 1f; return
        }
        ghost = frame
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.long2(context).toLong()
            interpolator = Motion.emphasized(context)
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
        ghost?.let { runSafely { wm.removeViewImmediate(it) } } // the window may already be gone
        ghost = null; ghostLanguage = null
        release(from)
    }

    /** Frees the picture; [handOver] tells the overlay to close once the pill is really there. */
    private fun release(from: Origin, handOver: Boolean = true) {
        if (handOver) from.shown?.invoke()
        from.shown = null
        from.picture?.recycle()
    }

    private fun buttons(interactive: Boolean): Pair<LinearLayout, MaterialButton> {
        val lang = MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            setIconResource(R.drawable.ic_translate)
            minWidth = context.dp(48); minimumWidth = context.dp(48) // without its text it is an icon
            iconPadding = context.dp(8)
            maxLines = 1
            if (interactive) setOnClickListener { onLanguage() } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val close = MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_close)
            if (interactive) {
                contentDescription = context.getString(R.string.ov_stop_live_translation)
                tooltipText = context.getString(R.string.ov_stop_live_translation)
                setOnClickListener { onClose() }
            } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(8), 0, context.dp(4), 0)
            addView(lang, LinearLayout.LayoutParams(-2, -2))
            if (interactive) addView(LiveOfferButton(context).also { download = it }, LinearLayout.LayoutParams(-2, -2))
            addView(close, LinearLayout.LayoutParams(-2, -2))
        }
        return row to lang
    }

    /** A model to download, beside the language; null takes it away, and without [onTap] it only tells how far it is. */
    fun offer(text: String?, description: String? = text, onTap: (() -> Unit)? = null) {
        val lang = language ?: return
        val b = download ?: return
        lang.text = label
        b.offer(text, description, onTap)
        if (text == null) return
        // On a narrow screen the language gives way first, so that the size can be read and the button to stop stays whole.
        fun width(v: View): Int { v.measure(0, 0); return v.measuredWidth }
        val room = wm.currentWindowMetrics.bounds.width() - context.dp(16) - context.dp(60)
        b.maxWidth = Int.MAX_VALUE
        if (width(lang) + width(b) > room) lang.text = null
        b.maxWidth = room - width(lang)
    }

    private fun card() = MaterialCardView(context).apply {
        radius = context.dpF(28f)
        cardElevation = context.dpF(6f)
        setCardBackgroundColor(context.themeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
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

    private fun pillParams() = OverlayWindow.params(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        watchOutsideTouch = true, gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
    ).apply {
        // The 48 dp gap is above the navigation bar or gesture handle, not from the display edge.
        y = OverlayWindow.bottomInset(wm) + context.dp(48)
    }

    /** The whole screen, touch-through, for the morph only. */
    private fun ghostParams() = OverlayWindow.params(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        touchable = false, gravity = Gravity.TOP or Gravity.START,
    )

    fun setLabel(label: String) {
        this.label = label
        language?.apply { if (download?.visibility != View.VISIBLE) text = label; contentDescription = context.getString(R.string.ov_translation_language_desc, label) }
        ghostLanguage?.text = label
    }

    fun destroy() {
        val v = view
        view = null; language = null; download = null
        morph?.cancel(); morph = null
        ghost?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
        ghost = null; ghostLanguage = null
        v?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
    }
}
