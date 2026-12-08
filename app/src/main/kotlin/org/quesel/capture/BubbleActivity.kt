package org.quesel.capture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.quesel.App
import org.quesel.ui.SettingsActivity

/**
 * The transparent activity a system bubble opens. It leaves at once so the captured frame shows
 * the app underneath. The capture is requested after the window has left, through the live
 * [EdgeService] and its [Bubble], so the bubble stays hidden for the whole capture and the
 * setting keeps its visibility rules; the bubble returns after the frame is safe. If the service
 * is not running, the activation page explains what to turn on.
 */
class BubbleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The bubble is expanded by the time this opens; hide it at once so neither the window
        // exit nor a service rebound can leave it on screen until the capture has taken its frame.
        val first = EdgeService.instance?.bubble
        if (first != null) first.hideForCapture() else SystemBubble.hide(this)
        finish()
        val app = applicationContext
        App.main.postDelayed({
            // Read the live instance at capture time: the service may have been rebound meanwhile.
            val svc = EdgeService.instance
            if (svc == null) {
                SystemBubble.hide(app)
                startActivity(Intent(app, SettingsActivity::class.java)
                    .putExtra("open", "activation")
                    .putExtra("activation_message", "Turn on the Quesel accessibility service to capture from the bubble.")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return@postDelayed
            }
            val bubble = svc.bubble
            if (bubble != null) bubble.hideForCapture() else SystemBubble.hide(app)
            svc.capture(null) {
                if (bubble != null) bubble.restoreAfterCapture()
                else App.main.postDelayed({ SystemBubble.show(app) }, RESTORE_MS)
            }
        }, GONE_MS)
    }

    companion object {
        /** One frame for this window to leave the display. */
        private const val GONE_MS = 250L
        /** Fallback restore when the service has no Bubble object. */
        private const val RESTORE_MS = 700L
    }
}
