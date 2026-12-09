package org.quesel.capture

import android.graphics.Bitmap
import android.graphics.RectF

/**
 * Pinned selections: cropped images kept above other apps in accessibility overlay windows,
 * owned by the running [EdgeService] (no SYSTEM_ALERT_WINDOW). They are dragged, resized with a
 * pinch or the bottom-right grip, dimmed by a long press and closed with the focusable × button.
 * At most [MAX] exist, and they live only in this process's memory: [clear] runs when the
 * accessibility service stops or is turned off.
 *
 * A new pin can rise from where the frozen screen showed the selection ([add] with [revealFrom]);
 * the [PinReveal] window does that, then hands the image to the pin's own window.
 */
object Pins {
    const val MAX = 5
    private val pins = ArrayList<Pin>()
    private val reveals = ArrayList<PinReveal>()
    private var hiddenForShot = false
    private var hiddenForAssistant = false
    /** Accessibility overlays are drawn above the lock screen: pinned crops wait for the unlock. */
    private var hiddenForLock = false
    private val shown get() = !hiddenForShot && !hiddenForAssistant && !hiddenForLock

    val full: Boolean get() = pins.size >= MAX

    /**
     * Adds [bitmap] (owned by the pin from now on) at screen position [left], [top]. When
     * [revealFrom] is set, the image first animates from that screen rectangle into the pin.
     */
    fun add(bitmap: Bitmap, left: Int, top: Int, revealFrom: RectF? = null): Boolean {
        val service = EdgeService.instance ?: return false
        if (pins.size >= MAX) return false
        // A bitmap the pin cannot measure (already recycled) is refused without a window.
        val pin = runCatching { Pin(service, bitmap, left, top) }.getOrNull() ?: return false
        pins += pin
        if (revealFrom != null) {
            var reveal: PinReveal? = null
            val r = PinReveal(service, bitmap, revealFrom, pin.bounds()) {
                reveal?.let { reveals.remove(it) }
                finish(pin)
            }
            reveal = r
            // A reveal that cannot be shown only skips the animation; the pin still appears.
            if (runCatching { r.start() }.getOrDefault(false)) {
                reveals += r
                r.setVisible(shown)
                return true
            }
        }
        return finish(pin)
    }

    private fun finish(pin: Pin): Boolean {
        if (pin !in pins) return false
        if (!pin.show()) { pins.remove(pin); pin.close(); return false }
        pin.setVisible(shown)
        return true
    }

    internal fun remove(pin: Pin) {
        if (pins.remove(pin)) pin.close()
    }

    /** Removes every pin; called when the accessibility service goes away. */
    fun clear() {
        reveals.toList().forEach { it.cancel() }
        reveals.clear()
        for (p in pins.toList()) p.close()
        pins.clear()
        hiddenForShot = false
        hiddenForAssistant = false
        hiddenForLock = false
    }

    /** The screen went off or locked ([locked]), or the user unlocked it. */
    fun setLocked(locked: Boolean) { hiddenForLock = locked; applyVisibility() }

    fun any() = pins.isNotEmpty() && shown

    /** Hides or shows every pin for a screenshot, independently of the assistant's own hiding. */
    fun hideForShot() { hiddenForShot = true; applyVisibility() }

    fun showAfterShot() { hiddenForShot = false; applyVisibility() }

    /**
     * The assistant hides pins before the system may take its own screenshot and keeps them hidden
     * until the session ends; an in-flight [EdgeService.capture] keeps its own reason set, so the
     * pins stay hidden until both are done.
     */
    fun hideForAssistant() { hiddenForAssistant = true; applyVisibility() }

    fun showAfterAssistant() { hiddenForAssistant = false; applyVisibility() }

    private fun applyVisibility() {
        for (p in pins) p.setVisible(shown)
        for (r in reveals) r.setVisible(shown)
    }

    /** Re-clamps pins after a rotation or fold. */
    fun onConfigurationChanged() {
        for (r in reveals.toList()) r.finishNow()
        reveals.clear()
        for (p in pins) p.refreshBounds()
    }
}
