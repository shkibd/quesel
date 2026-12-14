package org.quesel.core.settings

/**
 * What a tap on the floating bar's bottom arrow does; [wire] is the `pull_action` setting.
 * An unknown stored value is [HIDE_CONTROLS], the arrow's new default.
 */
enum class PullAction(val wire: String) {
    HIDE_CONTROLS("hide"),
    OPEN_PANEL("panel"),
    ;

    companion object {
        fun of(wire: String?): PullAction? = entries.firstOrNull { it.wire == wire }
    }
}
