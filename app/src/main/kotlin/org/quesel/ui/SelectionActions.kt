package org.quesel.ui

import org.quesel.Prefs
import org.quesel.core.net.ProviderOrder

/**
 * The actions offered for a selection, in the user's order. An id is kept even while its action
 * does not apply (copy without selected text), so the same position holds the text or the
 * read/translate alternative and an order survives the presence or absence of text.
 */
object SelectionActions {
    /** Every action id, in the order shown before the user changes it. */
    val IDS = listOf("image", "chat", "copy", "read", "translate", "search_text", "save", "share")

    val NAMES = mapOf(
        "image" to "Search image",
        "chat" to "AI chat",
        "copy" to "Copy text",
        "read" to "Read text",
        "translate" to "Translate",
        "search_text" to "Search text",
        "save" to "Save",
        "share" to "Share",
    )

    /** The saved order, with an action added in a later version appended. */
    fun order(stored: String = Prefs.actionOrder): List<String> = ProviderOrder.resolve(stored, IDS)

    fun label(id: String) = NAMES[id] ?: id
}
