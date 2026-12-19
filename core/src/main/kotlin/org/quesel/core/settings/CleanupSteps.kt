package org.quesel.core.settings

/**
 * Runs idempotent clean-up steps that follow a settings change already applied to the
 * preferences. Each step runs in order and is retried once on failure; the names of the steps
 * that still failed are returned so the caller can report partial completion and retry only them.
 */
class CleanupSteps(private val steps: List<Pair<String, () -> Unit>>) {
    /** Runs every step; returns the names that still failed after the retry. */
    fun run(): List<String> {
        val failed = ArrayList<String>()
        for ((name, step) in steps) if (!attempt(step)) failed += name
        return failed
    }

    /** Runs only the named steps again; returns the names that still failed. */
    fun retry(names: List<String>): List<String> {
        val wanted = names.toSet()
        val failed = ArrayList<String>()
        for ((name, step) in steps) if (name in wanted && !attempt(step)) failed += name
        return failed
    }

    private fun attempt(step: () -> Unit): Boolean {
        try {
            step()
        } catch (_: Exception) {
            // The step is idempotent: retry once; a second failure is reported by name.
            return try {
                step()
                true
            } catch (_: Exception) {
                false
            }
        }
        return true
    }
}
