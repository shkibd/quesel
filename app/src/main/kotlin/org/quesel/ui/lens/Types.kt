package org.quesel.ui.lens

/** The overlay's three modes: a selection, text selection over the screen, or whole-screen translation. */
enum class LensMode { SELECT, TEXT, TRANSLATE }

/**
 * The overlay's explicit mode state: Text and Translate are independent toggles, so translated
 * text can be selected; in Translate alone the circle switch makes a drag circle a region.
 * [mode] is the derived single mode older code asks about; Translate wins when both are on.
 */
data class OverlayModes(
    val text: Boolean = false,
    val translate: Boolean = false,
    /** The session's circle switch, used in Translate alone (Text's drags select words). */
    val circle: Boolean = false,
) {
    val mode: LensMode get() = when {
        translate -> LensMode.TRANSLATE
        text -> LensMode.TEXT
        else -> LensMode.SELECT
    }

    /** A drag circles a region: in Select always, in Translate alone when the switch is on. */
    val circleDrag: Boolean get() = circle && translate && !text
}

/** What a result page shows; [feature] is the network setting its page loads under. */
enum class ResultKind(val id: String, val feature: org.quesel.core.net.Feature) {
    IMAGE("image", org.quesel.core.net.Feature.IMAGE), TEXT("text", org.quesel.core.net.Feature.SEARCH),
    TRANSLATE("translate", org.quesel.core.net.Feature.TRANSLATE), CHAT("chat", org.quesel.core.net.Feature.AI),
    SOUND("sound", org.quesel.core.net.Feature.SOUND);

    companion object {
        /** The enum for a stored/extra string; [TEXT] when an old value is unknown. */
        fun of(id: String?): ResultKind = entries.firstOrNull { it.id == id } ?: TEXT
        fun ofOrNull(id: String?): ResultKind? = entries.firstOrNull { it.id == id }
    }
}

/** What happens right after a region is selected: the setting's own type, read through `Prefs.afterSelection`. */
typealias SelectionAction = org.quesel.core.settings.AfterSelection

/** What the panel is doing; the sheet's own int state is only one part of it. */
sealed interface PanelState {
    data object Hidden : PanelState
    data object Bar : PanelState
    data class Sheet(val behaviorState: Int) : PanelState
    data class Results(val kind: ResultKind) : PanelState
}
