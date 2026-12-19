package org.quesel.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

/**
 * Drops everything Quesel keeps in memory about the screen when it goes off: the history key and
 * its decrypted entries, the cached answers (screen text, translations, AI replies, cloud OCR),
 * the pictures of a pending chat hand-over, and a screenshot that no overlay has taken yet.
 *
 * It is registered for the whole process from [org.quesel.App], not by [EdgeService]: sharing to
 * Quesel and the text-selection menu fill the same caches while the accessibility service is off.
 * [LockWatch] also calls [purge] for a lock that keeps the screen on (lockdown), which sends no
 * ACTION_SCREEN_OFF. Runs on the main thread.
 */
internal object ScreenOffPurge {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) purge()
        }
    }

    fun register(app: Context) {
        // The system delivers its own protected broadcasts to a receiver that is not exported.
        ContextCompat.registerReceiver(app, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun purge() {
        // The history key works only while unlocked; the parsed entries go with it.
        org.quesel.history.HistoryKey.forget()
        org.quesel.history.HistoryStore.release()
        org.quesel.net.Net.clearCache()
        org.quesel.net.CloudOcr.clearCache()
        org.quesel.capture.ShareProvider.clear()
        org.quesel.ui.EntityFinder.clear()
        org.quesel.ml.LocalMt.clearCache()
        org.quesel.ml.LangId.clearCache()
        org.quesel.ui.ChatHandoff.clear()
        // A screenshot parked for an overlay that has not opened, the app text read for it, and a
        // frame held for an edge hold that the screen-off ended.
        Shot.clear()
        ScreenText.clear()
        EdgeService.instance?.dropHeld()
        // A long capture whose frames are still being stitched must not open after the lock.
        EdgeModes.onLocked()
        // An overlay that was waiting for the finger to lift must not wait for ever: with no grace
        // left, a stopped overlay closes itself instead of re-checking every 500 ms.
        Shot.graceUntil = 0
    }
}
