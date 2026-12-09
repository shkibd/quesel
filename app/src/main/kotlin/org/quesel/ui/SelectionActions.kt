package org.quesel.ui

import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.ProviderOrder

/**
 * The actions offered for a selection, in the user's order. An id is kept even while its action
 * does not apply (copy without selected text), so the same position holds the text or the
 * read/translate alternative and an order survives the presence or absence of text.
 */
object SelectionActions {
    /** One action of the selection menu; [id] is its name in the stored order. */
    enum class Action(val id: String) {
        IMAGE("image"), CHAT("chat"), COPY("copy"), READ("read"), TRANSLATE("translate"),
        SEARCH_TEXT("search_text"), SAVE("save"), SHARE("share");

        companion object {
            fun of(id: String): Action? = entries.firstOrNull { it.id == id }
        }
    }

    /** Every action id, in the order shown before the user changes it. */
    val IDS = Action.entries.map { it.id }

    val NAMES = mapOf(
        "image" to R.string.set_search_image,
        "chat" to R.string.set_ai_chat,
        "copy" to R.string.set_copy_text,
        "read" to R.string.set_read_text,
        "translate" to R.string.set_translate,
        "search_text" to R.string.set_search_text,
        "save" to R.string.set_save,
        "share" to R.string.set_share,
    )

    /** The saved order, with an action added in a later version appended. */
    fun order(stored: String = Prefs.actionOrder): List<String> = ProviderOrder.resolve(stored, IDS)

    /** The saved order as actions, for the menu itself. */
    fun actions(): List<Action> = order().mapNotNull(Action::of)

    fun label(id: String) = NAMES[id]?.let { App.instance.getString(it) } ?: id
}
