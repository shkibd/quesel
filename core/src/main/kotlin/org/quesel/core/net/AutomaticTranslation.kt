package org.quesel.core.net

/**
 * The one automatic translation of a selection answer. Early accessibility text is shown at
 * once, but the screen read may still replace it with more lines, so that answer does not start
 * the automatic remote action: the settled answer does, once. A re-answer of the same selection
 * updates the display without a second request or history entry. An explicit user translation
 * does not go through this.
 *
 * A new run (another rectangle, an explicit retry) resets it. Not thread-safe by itself: the
 * answer controller touches it on the UI thread only.
 */
class AutomaticTranslation {
    private var spent = false

    /** A new run is due again. */
    fun reset() {
        spent = false
    }

    /**
     * Whether this answer may start the automatic translation now. Early input that the screen
     * read can still replace is not settled and leaves the action for the settled answer; once
     * spent, no later answer of the same run starts it again.
     */
    fun take(settled: Boolean): Boolean {
        if (spent || !settled) return false
        spent = true
        return true
    }
}
