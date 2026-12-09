package org.quesel.ui.lens

import java.util.concurrent.atomic.AtomicInteger

/** The overlay's three modes: a selection, text selection over the screen, or whole-screen translation. */
enum class LensMode { SELECT, TEXT, TRANSLATE }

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

/**
 * A generation token written on the UI thread and read from workers: the worker gets the value
 * [next] returned and checks it with [isCurrent]; a newer interaction makes the old one stale.
 */
class Token {
    private val value = AtomicInteger()
    val current: Int get() = value.get()
    fun next(): Int = value.incrementAndGet()
    fun isCurrent(token: Int): Boolean = value.get() == token
}
