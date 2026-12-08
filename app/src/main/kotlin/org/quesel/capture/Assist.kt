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
        // The OS screenshot may already contain a live overlay or Stop pill: discard it and take
        // a clean one through the service after ending the mode.
        val svc = EdgeService.instance
        if (svc != null && EdgeModes.modeActive) {
            EdgeModes.stopAllForCapture(svc)
            svc.capture(null)
        } else if (screenshot != null) {
            svc?.let { ScreenText.start(it) }
            // The assistant hands over no package name: the source stays unknown (a guess from the
            // accessibility service could be stale and attribute the screen to the wrong app).
            Shot.set(screenshot.copy(screenshot.config ?: Bitmap.Config.ARGB_8888, false) ?: screenshot)
            startAssistantActivity(Intent(context, org.quesel.ui.LensActivity::class.java))
        } else {
            // "Use screenshot" is off in the assistant settings: fall back to the accessibility
            // service if it is enabled, otherwise explain what to switch on.
            if (svc != null) svc.capture(null)
            else startAssistantActivity(Intent(context, org.quesel.ui.LensActivity::class.java).putExtra("no_screenshot", true))
        }
        finish()
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Best effort: the OS takes the assistant screenshot around session start, so remove the
        // bubble and the pins before they can be composited into the frame.
        EdgeService.instance?.bubble?.hideForCapture()
        Pins.hideForAssistant()
        if (showFlags and SHOW_WITH_SCREENSHOT == 0) onHandleScreenshot(null)
    }

    override fun onHide() {
        super.onHide()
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
