package org.quesel.core.ui

/**
 * The per-block overlay array whole-screen Translate used before the per-frame publisher: each
 * finished block replaces its slot and the shown set was `shown.filterNotNull()` at every
 * callback. Copied from LensActions.enterTranslate at a8d7256, without the Android redraw.
 */
class OldOverlaySlots(private val count: Int) {
    private val shown = arrayOfNulls<String>(count)

    fun put(index: Int, block: String) { shown[index] = block }

    fun snapshot(): List<String> = shown.filterNotNull()
}
