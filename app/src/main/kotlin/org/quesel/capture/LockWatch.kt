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
 * leaves with it for good ([ScreenOffPurge]).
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
        ContextCompat.registerReceiver(svc, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        // SystemUI sends the unlock under its own uid, which an unexported receiver never hears.
        // Exporting is safe: Android lets no ordinary app send this protected broadcast.
        ContextCompat.registerReceiver(svc, receiver, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED)
        set(svc.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true)
    }

    // Fails only when the receiver was never registered (destroyed before it connected).
    fun unregister() { runSafely { svc.unregisterReceiver(receiver) } }

    fun set(locked: Boolean) {
        this.locked = locked
        // What Quesel keeps about the screen leaves with it; see ScreenOffPurge, which also runs
        // on its own for a screen-off while this service is not bound.
        if (locked) ScreenOffPurge.purge()
        Pins.setLocked(locked)
        svc.bubble?.setLocked(locked)
    }
}
