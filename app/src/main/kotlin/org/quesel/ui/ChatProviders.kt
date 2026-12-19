package org.quesel.ui

import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.AiChatOrder

/** The AI chat providers in the user's order: the web chat sites and the custom endpoints. */
object ChatProviders {
    fun order(): List<String> = AiChatOrder.resolve(Prefs.chatOrder, AiEndpoints.usable.map { it.id })

    fun label(id: String): String = when (id) {
        AiChatOrder.DUCKAI -> App.instance.getString(R.string.set_duck_ai)
        AiChatOrder.BRAVE -> App.instance.getString(R.string.set_ask_brave)
        else -> AiChatOrder.endpoint(id)?.let { AiEndpoints.get(it)?.name } ?: id
    }

    /** The endpoint behind an `ai:` provider id, when it can answer. */
    fun endpoint(id: String): AiEndpoint? =
        AiChatOrder.endpoint(id)?.let { AiEndpoints.get(it) }?.takeIf { it.model.isNotEmpty() }

    fun pairs(): List<Pair<String, String>> = order().map { it to label(it) }

    fun first(): String = order().first()
}

