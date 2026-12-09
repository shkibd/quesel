package org.quesel.ml

import org.quesel.BuildConfig

/**
 * Test-build overrides for the Bench sweeps. Release builds ignore every write, so production
 * code can never change engine behaviour through them.
 */
internal object DebugOptions {
    @Volatile var workers: Int? = null
        set(value) { if (BuildConfig.TEST_HOOKS) field = value }
    @Volatile var powersave = 0
        set(value) { if (BuildConfig.TEST_HOOKS) field = value }
    @Volatile var recThreads: Int? = null
        set(value) { if (BuildConfig.TEST_HOOKS) field = value }
}
