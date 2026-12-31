package org.quesel.capture

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.settings.AudioSourceKind
import org.quesel.runSafely
import org.quesel.ui.Motion
import org.quesel.ui.dp
import org.quesel.ui.motionDuration
import kotlin.math.abs

/**
 * The bar of [LiveSound]: an accessibility overlay window near the bottom of the screen, over an
 * app that stays usable. It can be dragged up and down, off the player's own buttons.
 */
internal class LiveSoundBar(svc: Context, private val onSource: (AudioSourceKind) -> Unit, private val onStart: () -> Unit,
                            private val onStop: () -> Unit, private val onSwitch: (AudioSourceKind) -> Unit,
                            private val onMore: () -> Unit, private val onClose: () -> Unit) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    /** The app's Material theme; services get no activity theme of their own. */
    private val context: Context = org.quesel.ui.serviceTheme(svc)
    private val frame = View.inflate(context, R.layout.live_sound, null) as DragFrame
    private val card: MaterialCardView = frame.findViewById(R.id.live_sound_card)
    private val progress: View = card.findViewById(R.id.live_sound_progress)
    private val text: View = card.findViewById(R.id.live_sound_text)
    private val title: TextView = card.findViewById(R.id.live_sound_title)
    private val detail: TextView = card.findViewById(R.id.live_sound_detail)
    private val record: MaterialButton = card.findViewById(R.id.live_sound_record)
    private val sources: MaterialButtonToggleGroup = card.findViewById(R.id.live_sound_sources)
    private val phone: MaterialButton = card.findViewById(R.id.live_sound_phone)
    private val mic: MaterialButton = card.findViewById(R.id.live_sound_mic)
    private val actions: View = card.findViewById(R.id.live_sound_actions)
    private val more: MaterialButton = card.findViewById(R.id.live_sound_more)
    private val lp = OverlayWindow.params(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
    ).apply { y = restingY() }
    private var added = false

    init {
        frame.position = { lp.y }
        frame.onDrag = ::drag
        card.findViewById<View>(R.id.live_sound_close).apply { tooltipText = contentDescription; setOnClickListener { onClose() } }
        card.findViewById<View>(R.id.live_sound_again).setOnClickListener { onStart() }
        sources.addOnButtonCheckedListener { _, id, on ->
            if (on) { onSource(if (id == R.id.live_sound_mic) AudioSourceKind.MICROPHONE else AudioSourceKind.PLAYBACK); fit() }
        }
    }

    /** Shows the bar; false when the window could not be added, so the mode must not run. */
    fun show(source: AudioSourceKind): Boolean {
        ready(source)
        if (logged("sound search bar") { wm.addView(frame, lp) }.isFailure) return false
        added = true
        frame.post(::fit) // the buttons know their size only in a window
        if (Prefs.animations) {
            card.alpha = 0f; card.scaleX = 0.92f; card.scaleY = 0.92f
            card.post {
                card.pivotX = card.width / 2f; card.pivotY = card.height.toFloat()
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.medium2(context).toLong())
                    .setInterpolator(Motion.standard(context)).start()
            }
        }
        return true
    }

    /** The two sources with [source] picked, Start and close. */
    fun ready(source: AudioSourceKind) {
        progress.isVisible = false; text.isVisible = false; actions.isVisible = false; sources.isVisible = true
        sources.check(if (source == AudioSourceKind.MICROPHONE) R.id.live_sound_mic else R.id.live_sound_phone)
        button(R.string.ov_sound_start, R.drawable.ic_record, onStart)
        fit()
    }

    fun recording(main: String, sub: String?) {
        progress.isVisible = true; actions.isVisible = false; sources.isVisible = false
        button(R.string.ov_stop, R.drawable.ic_stop, onStop)
        say(main, sub)
        fit()
    }

    /** The recording is over, and its answer is on the way: only closing is left. */
    fun searching() {
        progress.isVisible = true; actions.isVisible = false; sources.isVisible = false; record.isVisible = false
        say(context.getString(R.string.ov_sound_searching), null)
        fit()
    }

    /** An answer, with the full card behind its second button, or the other source to pick [instead]. */
    fun answer(main: String, sub: String?, instead: AudioSourceKind? = null) {
        progress.isVisible = false; record.isVisible = false; sources.isVisible = false; actions.isVisible = true
        say(main, sub)
        val (label, icon) = when (instead) {
            null -> R.string.ov_sound_more to R.drawable.ic_open
            AudioSourceKind.MICROPHONE -> R.string.ov_sound_mic to R.drawable.ic_mic
            AudioSourceKind.PLAYBACK -> R.string.ov_sound_playback to R.drawable.ic_device
        }
        more.setText(label); more.setIconResource(icon)
        more.setOnClickListener { if (instead == null) onMore() else onSwitch(instead) }
        fit()
    }

    private fun button(label: Int, icon: Int, run: () -> Unit) {
        record.isVisible = true
        label(record, true, label); record.setIconResource(icon); record.setOnClickListener { run() }
    }

    /** A button's words go when there is no room for them; its icon and what it is called stay. */
    private fun label(b: MaterialButton, on: Boolean, name: Int) {
        val words = context.getString(name)
        b.text = if (on) words else null
        // Without words the space around them would leave the icon off the middle.
        b.iconPadding = if (on) context.dp(8) else 0
        if (b === record) b.setPaddingRelative(context.dp(16), b.paddingTop, context.dp(if (on) 24 else 16), b.paddingBottom)
        b.contentDescription = words; b.tooltipText = words
    }

    private fun least(b: MaterialButton, width: Int) {
        val w = maxOf(width, context.dp(48))
        b.minWidth = w; b.minimumWidth = w
    }

    private fun say(main: String, sub: String?) {
        text.isVisible = true
        title.maxLines = if (sub == null) 4 else 2
        title.text = main
        detail.text = sub; detail.isVisible = !sub.isNullOrEmpty()
    }

    /**
     * Gives the window the card's own width: Android first lays a wrapping window out at a
     * dialog's 320 dp and keeps that, which squeezes the buttons next to a longer text.
     */
    private fun fit() {
        if (!added) return
        val room = minOf(OverlayWindow.area(wm).width(), context.dp(MAX_WIDTH_DP)) - frame.paddingLeft - frame.paddingRight
        if (sources.isVisible) {
            // The source that is not picked loses its word first, then Start, whose dot says enough.
            val picked = sources.checkedButtonId
            val widest = listOf(phone to R.string.ov_sound_playback, mic to R.string.ov_sound_mic).maxOf { (b, name) ->
                label(b, true, name); least(b, 0)
                b.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); b.measuredWidth
            }
            for (words in Words.entries) {
                // With one source named, the bar must stay as wide whichever that is.
                val alone = words == Words.PICKED || words == Words.PICKED_ONLY
                least(phone, if (alone && picked == phone.id) widest else 0); least(mic, if (alone && picked == mic.id) widest else 0)
                label(record, words <= Words.PICKED, R.string.ov_sound_start)
                label(phone, words == Words.ALL || (words != Words.NONE && picked == phone.id), R.string.ov_sound_playback)
                label(mic, words == Words.ALL || (words != Words.NONE && picked == mic.id), R.string.ov_sound_mic)
                card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                if (card.measuredWidth <= room) break
            }
        }
        card.measure(View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        lp.width = card.measuredWidth + frame.paddingLeft + frame.paddingRight
        update()
    }

    private fun update() { runSafely { wm.updateViewLayout(frame, lp) } } // on its way out: nothing to change

    /** Out of the way of a system prompt or a screenshot, without losing its place. */
    fun setVisible(on: Boolean) { frame.visibility = if (on) View.VISIBLE else View.INVISIBLE }

    /** Back above the bottom edge: the old height can be off a rotated screen. */
    fun rotated() { lp.y = restingY(); fit() }

    /** Fades out before it goes; [then] runs once it is off the screen, and so off a screenshot. */
    fun leave(then: () -> Unit) {
        if (!added || !Prefs.animations) { destroy(); then(); return }
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        update()
        card.animate().cancel()
        card.pivotX = card.width / 2f; card.pivotY = card.height.toFloat()
        card.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f)
            .setDuration(context.motionDuration(com.google.android.material.R.attr.motionDurationShort4, 200))
            .setInterpolator(Motion.standard(context)).withEndAction { destroy(); then() }.start()
    }

    fun destroy() {
        if (added) runSafely { wm.removeViewImmediate(frame) } // already detached by the system: harmless
        added = false
    }

    private fun restingY() = OverlayWindow.bottomInset(wm) + context.dp(48)

    /** Follows a drag, [up] pixels above where it began. */
    private fun drag(from: Int, up: Int) {
        val highest = (OverlayWindow.area(wm).height() - frame.height).coerceAtLeast(0)
        lp.y = (from + up).coerceIn(0, highest + OverlayWindow.bottomInset(wm))
        update()
    }

    /** Which buttons are named while the bar waits for Start, from the widest screen to the narrowest. */
    private enum class Words { ALL, PICKED, PICKED_ONLY, NONE }

    private companion object {
        const val MAX_WIDTH_DP = 440
    }
}

/** Reports a vertical drag that starts anywhere on it, buttons included; taps reach the buttons. */
internal class DragFrame(themed: Context, attrs: AttributeSet?) : FrameLayout(themed, attrs) {
    /** Where the window is when a drag begins. */
    var position: () -> Int = { 0 }
    /** Gets that position and how far up the finger went since, in pixels. */
    var onDrag: (from: Int, up: Int) -> Unit = { _, _ -> }

    private val slop = ViewConfiguration.get(themed).scaledTouchSlop
    private var downY = 0f
    private var from = 0

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { downY = e.rawY; from = position() }
        return e.actionMasked == MotionEvent.ACTION_MOVE && abs(e.rawY - downY) > slop
    }

    @SuppressLint("ClickableViewAccessibility") // a drag only moves the bar; nothing here is a click
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_MOVE) onDrag(from, (downY - e.rawY).toInt())
        return true
    }
}
