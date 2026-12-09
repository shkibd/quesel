package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review finding 1: the base `ModelStamps.check` called `Runtime.unloadAll()` while holding the
 * ModelStamps monitor, and `Runtime.session` called into ModelStamps while holding the Runtime
 * monitor (a lock inversion). The two `check`/`current` shapes are copied here with a stub
 * runtime to show whether the unload runs with the stamp monitor held.
 */
class ModelStampsLockTest {
    private class StubRuntime {
        @Volatile var unloads = 0
        @Volatile var heldStampMonitor = false
        fun unload(stamps: Any) {
            unloads++
            heldStampMonitor = Thread.holdsLock(stamps)
        }
    }

    /** The base shape (17d54e6 ml/ModelStamps.kt): unload inside the synchronized check. */
    private class OldStamps(val runtime: StubRuntime) {
        @Synchronized fun check(bad: Boolean) { if (bad) runtime.unload(this) }
        fun current(bad: Boolean) { check(bad) }
    }

    /** The new shape (ml/ModelStamps.kt): check returns the mismatch, current unloads after it. */
    private class NewStamps(val runtime: StubRuntime) {
        @Synchronized private fun check(bad: Boolean): Boolean = bad

        fun current(bad: Boolean) {
            val deleted = check(bad)
            if (deleted) runtime.unload(this)
        }

        fun verify(files: List<Boolean>) {
            var deleted = false
            for (bad in files) deleted = check(bad) || deleted
            if (deleted) runtime.unload(this)
        }
    }

    @Test
    fun theOldCheckUnloadedWithTheStampMonitorHeld() {
        val runtime = StubRuntime()
        OldStamps(runtime).current(bad = true)
        assertEquals(1, runtime.unloads)
        assertTrue("the base code called Runtime.unloadAll() under the ModelStamps monitor", runtime.heldStampMonitor)
    }

    @Test
    fun theNewCheckUnloadsAfterReleasingTheStampMonitor() {
        val runtime = StubRuntime()
        NewStamps(runtime).current(bad = true)
        assertEquals(1, runtime.unloads)
        assertFalse("Runtime.unloadAll() must run outside the ModelStamps monitor", runtime.heldStampMonitor)
    }

    @Test
    fun aGoodFileDoesNotUnload() {
        val runtime = StubRuntime()
        NewStamps(runtime).current(bad = false)
        assertEquals(0, runtime.unloads)
    }

    @Test
    fun verifyUnloadsOnceAfterAllFiles() {
        val runtime = StubRuntime()
        NewStamps(runtime).verify(listOf(true, false, true))
        assertEquals(1, runtime.unloads)
        assertFalse(runtime.heldStampMonitor)
    }
}
