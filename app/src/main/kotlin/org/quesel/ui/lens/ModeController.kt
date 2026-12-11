package org.quesel.ui.lens

import org.quesel.ui.LensActivity

/**
 * The overlay's mode transitions: Text and Translate are independent toggles, Text's drag can
 * circle instead of selecting words, and the work each change starts or clears lives in the
 * selection and translation controllers. Keeping the state machine here leaves the bar and the
 * activity to wire clicks only.
 */
internal class ModeController(private val activity: LensActivity) {
    private val lens get() = activity.lens
    private val selection get() = activity.selection

    fun toggleText() = setText(!lens.modes.text)

    /** [stay]: leaving Text from the panel keeps the panel open where it is. */
    fun setText(on: Boolean, stay: Boolean = false) {
        val m = lens.modes
        if (on == m.text) return
        if (on) {
            if (m.translate) {
                lens.modes = m.copy(text = true)
                // The screen's own words, for when a tap shows the original under the translation.
                if (lens.originalWords.isEmpty()) selection.loadWords()
                activity.panel.syncBar(); activity.syncReading()
            } else selection.enterText()
        } else if (m.translate) {
            activity.menu.dismissTextBar()
            lens.modes = m.copy(text = false)
            activity.panel.syncBar(); activity.syncReading()
        } else selection.enterSelect(stay)
    }

    /** The bar's Translate toggle; with Text on both stay on, with it off Translate compares by tap. */
    fun toggleTranslate() = setTranslate(!lens.modes.translate)

    fun setTranslate(on: Boolean) {
        val m = lens.modes
        if (on == m.translate) return
        if (on) { activity.actions.enterTranslate(); return }
        lens.modes = m.copy(translate = false)
        lens.overlays = emptyList()
        if (m.text) selection.enterText() else selection.enterSelect()
    }

    /** Translate's session switch: a drag circles a region; off, a drag does nothing and a tap compares. */
    fun toggleCircle() {
        val m = lens.modes
        if (!m.translate || m.text) return
        activity.menu.dismissTextBar()
        lens.modes = m.copy(circle = !m.circle)
        selection.clearSelectionState()
        activity.panel.syncBar()
    }
}
