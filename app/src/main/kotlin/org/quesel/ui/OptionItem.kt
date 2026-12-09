package org.quesel.ui

/**
 * One option of an option row. [Action] runs on tap; [Toggle] is a single-choice item whose
 * selected state the row draws, with an optional remove control for the area tabs.
 */
sealed class Opt {
    abstract val label: String
    abstract val icon: Int?
    abstract val onClick: () -> Unit
    open val onClose: (() -> Unit)? get() = null

    class Action(
        override val label: String,
        override val icon: Int? = null,
        override val onClick: () -> Unit,
    ) : Opt()

    class Toggle(
        override val label: String,
        override val icon: Int? = null,
        val selected: Boolean,
        override val onClose: (() -> Unit)? = null,
        override val onClick: () -> Unit,
    ) : Opt()
}
