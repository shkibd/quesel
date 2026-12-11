package org.quesel.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import org.quesel.runSafely

/**
 * The screen going off and the user unlocking, for [EdgeService]. Pins and the bubble are
 * accessibility overlays, which Android draws above the lock screen: they leave with the screen
 * and come back only once the user has unlocked. What Quesel keeps in memory about the screen
 * leaves with it for good.
 */
internal class LockWatch(private val svc: EdgeService) {
    var locked = false
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_SCREEN_OFF -> set(true)
                Intent.ACTION_USER_PRESENT -> set(false)
            }
        }
    }

    fun register() {
        // Screen-off and user-present come from the system, which reaches unexported receivers.
        ContextCompat.registerReceiver(svc, receiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        set(svc.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true)
    }

    // Fails only when the receiver was never registered (destroyed before it connected).
    fun unregister() { runSafely { svc.unregisterReceiver(receiver) } }

    fun set(locked: Boolean) {
        this.locked = locked
        if (locked) {
            // The history key works only while unlocked; the parsed entries go with it.
            org.quesel.history.HistoryKey.forget(); org.quesel.history.HistoryStore.release()
            // So do the answers kept in memory (screen text, translations, AI replies) and the
            // pictures of a pending chat hand-over: none of them outlives the screen going off.
            org.quesel.net.Net.clearCache()
            org.quesel.net.CloudOcr.clearCache()
            org.quesel.ml.LocalMt.clearCache()
            org.quesel.ml.LangId.clearCache()
            org.quesel.ui.ChatHandoff.clear()
        }
        Pins.setLocked(locked)
        svc.bubble?.setLocked(locked)
    }
}
