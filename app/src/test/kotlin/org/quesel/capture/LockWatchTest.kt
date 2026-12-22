package org.quesel.capture

import android.content.Context
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which broadcasts reach the lock watch: pins and the bubble come back only when the unlock does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockWatchTest {
    private fun exported(action: String): List<Boolean> =
        shadowOf(RuntimeEnvironment.getApplication()).registeredReceivers
            .filter { it.broadcastReceiver.javaClass.name.startsWith(LockWatch::class.java.name) && it.intentFilter.hasAction(action) }
            .map { it.flags and Context.RECEIVER_EXPORTED != 0 }

    /** SystemUI sends the unlock under its own uid: an unexported receiver never gets it. */
    @Test fun theUnlockReachesTheReceiver() {
        val watch = LockWatch(Robolectric.buildService(EdgeService::class.java).get())
        watch.register()
        assertEquals(listOf(true), exported(Intent.ACTION_USER_PRESENT))
        assertEquals(listOf(false), exported(Intent.ACTION_SCREEN_OFF))
        watch.unregister()
        assertTrue(exported(Intent.ACTION_USER_PRESENT).isEmpty() && exported(Intent.ACTION_SCREEN_OFF).isEmpty())
    }
}
