package org.quesel.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Optional trigger: when Quesel is the default digital assistant, the OS invokes it with the
 * standard assistant gesture (long-press home / navigation handle / power, depending on device)
 * and hands over a screenshot itself — no accessibility service needed for that path.
 */
class AssistService : VoiceInteractionService()

class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

class AssistSession(c: Context) : VoiceInteractionSession(c) {
    private var got = false

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (got) return
        got = true
        val svc = EdgeService.instance
        if (svc != null) {
            // With the accessibility service on, the OS screenshot is not used: it may already
            // contain a live overlay, the Stop pill or pins, and it would skip the excluded-apps
            // check. The service ends a running mode, closes an open overlay, hides Quesel's
            // windows, checks the exclusions and then takes its own frame.
            restore()
            svc.capture(null)
        } else if (screenshot != null) {
            // Without the service nothing can tell which app is on screen: the source stays
            // unknown and the exclusions cannot apply.
            // No accessibility read belongs to this frame: never merge an older one into it.
            ScreenText.clear()
            Shot.set(screenshot.copy(screenshot.config ?: Bitmap.Config.ARGB_8888, false) ?: screenshot)
            startAssistantActivity(Intent(context, org.quesel.ui.LensActivity::class.java))
        } else {
            // "Use screenshot" is off in the assistant settings and the service is off: explain
            // what to switch on.
            startAssistantActivity(Intent(context, org.quesel.ui.LensActivity::class.java).putExtra("no_screenshot", true))
        }
        finish()
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Best effort: the OS takes the assistant screenshot around session start, so remove the
        // bubble and the pins before they can be composited into the frame.
        EdgeService.instance?.bubble?.hideForCapture()
        Pins.hideForAssistant()
        hidden = true
        if (showFlags and SHOW_WITH_SCREENSHOT == 0) onHandleScreenshot(null)
    }

    override fun onHide() {
        super.onHide()
        restore()
    }

    // finish() does not promise onHide: restore on destroy as well.
    override fun onDestroy() {
        restore()
        super.onDestroy()
    }

    private var hidden = false

    /** Brings the pins and the bubble back once (the service's own capture hides them again). */
    private fun restore() {
        if (!hidden) return
        hidden = false
        Pins.showAfterAssistant()
        EdgeService.instance?.bubble?.restoreAfterCapture()
    }
}

/** Required by the platform for an assistant to be selectable; Quesel does no speech input. */
class NoSpeechService : RecognitionService() {
    override fun onStartListening(intent: Intent?, cb: Callback?) { cb?.error(SpeechRecognizer.ERROR_CLIENT) }
    override fun onCancel(cb: Callback?) = Unit
    override fun onStopListening(cb: Callback?) = Unit
}
