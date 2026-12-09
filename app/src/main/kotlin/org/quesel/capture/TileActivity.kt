package org.quesel.capture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.quesel.App
import org.quesel.core.capture.CaptureMode
import org.quesel.ui.SettingsActivity

/**
 * The immediate-finish activity a Quick Settings tile launches with startActivityAndCollapse.
 * Its only job is to make the system collapse the notification shade: it leaves at once (the
 * screenshot must show the app underneath, not this window), waits for the shade animation to
 * end, then asks [EdgeService] for the frame in the tile's mode.
 */
class TileActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = CaptureMode.of(intent.getStringExtra(EXTRA_MODE)) ?: CaptureMode.SELECT
        // This activity is finishing (noHistory); delayed work must not keep it or use it as a
        // context. The service and the application context outlive it.
        val app = applicationContext
        finish()
        App.main.postDelayed({
            val service = EdgeService.instance
            if (service != null) {
                service.capture(mode)
            } else {
                app.startActivity(Intent(app, SettingsActivity::class.java)
                    .putExtra("open", "activation")
                    .putExtra("activation_message", TileActions.A11Y_OFF)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, SHADE_GONE_MS)
    }

    companion object {
        const val EXTRA_MODE = "org.quesel.extra.TILE_MODE"
        /** Enough for the notification shade's slide-down animation on a busy device. */
        private const val SHADE_GONE_MS = 600L
    }
}
