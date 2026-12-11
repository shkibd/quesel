package org.quesel.ui.lens

/** The overlay's three modes: a selection, text selection over the screen, or whole-screen translation. */
enum class LensMode { SELECT, TEXT, TRANSLATE }

/**
 * The overlay's explicit mode state: Text and Translate are independent toggles, so translated
 * text can be selected, and Text's drag can circle a region instead of choosing words. [mode] is
 * the derived single mode older code asks about; Translate wins when both are on.
 */
data class OverlayModes(
    val text: Boolean = false,
    val translate: Boolean = false,
    /** Text mode's session toggle: drags circle a region instead of selecting words. */
    val circle: Boolean = false,
) {
    val mode: LensMode get() = when {
        translate -> LensMode.TRANSLATE
        text -> LensMode.TEXT
        else -> LensMode.SELECT
    }

    /** The drag selects words: the original screen's, or the translation's when both are on. */
    val translatedWords: Boolean get() = text && translate
    /** Text's circle toggle applies only while Text is the single mode; both on always selects words. */
    val circleDrag: Boolean get() = text && !translate && circle
}

/** What a result page shows; [feature] is the network setting its page loads under. */
enum class ResultKind(val id: String, val feature: org.quesel.core.net.Feature) {
    IMAGE("image", org.quesel.core.net.Feature.IMAGE), TEXT("text", org.quesel.core.net.Feature.SEARCH),
    TRANSLATE("translate", org.quesel.core.net.Feature.TRANSLATE), CHAT("chat", org.quesel.core.net.Feature.AI);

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
