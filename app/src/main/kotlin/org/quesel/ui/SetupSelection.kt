package org.quesel.ui

import android.view.View
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.AiChatOrder
import org.quesel.core.net.Translator
import org.quesel.core.settings.AfterSelection
import org.quesel.net.Engines
import org.quesel.net.SearchList
import org.quesel.net.translatorKind

/**
 * What a circled area does first, on the quick setup page: the action, and the provider it goes
 * to when it has one. These are the same settings as on the Overlay, Search, Translation and AI
 * pages. [open] shows the page where another provider is added.
 */
internal class SetupSelection(root: View, private val open: (Fragment) -> Unit) {
    /** The providers of one action: [now] is in use, [choose] takes another, [more] is the page to add one. */
    private class Providers(@StringRes val label: Int, val all: List<Pair<String, String>>, val now: String,
                            @StringRes val add: Int, val more: () -> Fragment, val choose: (String) -> Unit) {
        val name get() = all.firstOrNull { it.first == now }?.second ?: now
    }

    private val c = root.context
    private val action = root.findViewById<MaterialAutoCompleteTextView>(R.id.after_action)
    private val provider = root.findViewById<MaterialAutoCompleteTextView>(R.id.after_provider)
    private val actionField = root.findViewById<TextInputLayout>(R.id.after_action_layout)
    private val providerField = root.findViewById<TextInputLayout>(R.id.after_provider_layout)
    private val actions = c.resources.getStringArray(R.array.after_select_values).toList().zip(c.resources.getStringArray(R.array.after_select_names).toList())

    init {
        // The settings are the state: a restored text would leave only itself in the list.
        action.isSaveEnabled = false; provider.isSaveEnabled = false
        action.setOnItemClickListener { _, _, at, _ -> Prefs.put("after_select", actions[at].first); show() }
    }

    /** Fills both lists from the settings; also after a visit to another page. */
    fun show() {
        val now = Prefs.afterSelection
        action.setSimpleItems(actions.map { it.second }.toTypedArray())
        action.setText(actions.firstOrNull { it.first == now.wire }?.second.orEmpty(), false)
        val on = providers(now)
        actionField.helperText = c.getString(when (now) {
            AfterSelection.TEXT -> R.string.set_setup_after_text
            AfterSelection.TRANSLATE -> if (Prefs.translatorKind == Translator.LOCAL) R.string.set_setup_after_translate_local else R.string.set_setup_after_send_text
            AfterSelection.SEARCH -> R.string.set_setup_after_send_text
            AfterSelection.IMAGE -> if (Prefs.imageFallbackOn) R.string.set_setup_after_send_image_fallback else R.string.set_setup_after_send_image
            AfterSelection.CHAT -> R.string.set_setup_after_send_image
            AfterSelection.NONE -> R.string.set_setup_after_none
        }, on?.name)
        providerField.visibility = if (on == null) View.GONE else View.VISIBLE
        if (on == null) return
        providerField.hint = c.getString(on.label)
        provider.setSimpleItems((on.all.map { it.second } + c.getString(on.add)).toTypedArray())
        provider.setText(on.name, false)
        provider.setOnItemClickListener { _, _, at, _ ->
            val picked = on.all.getOrNull(at)
            // The last row is no provider: the field keeps the one in use.
            if (picked == null) { provider.setText(on.name, false); open(on.more()) } else { on.choose(picked.first); show() }
        }
    }

    private fun providers(action: AfterSelection): Providers? = when (action) {
        AfterSelection.TEXT, AfterSelection.NONE -> null
        AfterSelection.IMAGE -> search(SearchList.IMAGE) { ImageServicesFragment() }
        AfterSelection.SEARCH -> search(SearchList.WEB) { WebServicesFragment() }
        AfterSelection.TRANSLATE -> Providers(R.string.set_setup_translate_with,
            Engines.TRANSLATORS.filter { it == Prefs.translatorKind.id || Engines.translatorReady(it) }.map { it to (Engines.TRANSLATOR_NAMES[it] ?: it) },
            Prefs.translatorKind.id, R.string.set_setup_add_translator,
            { SettingsPage.TRANSLATION.fragment(c.getString(R.string.set_translation)) }) { Prefs.put("translate_engine", it) }
        AfterSelection.CHAT -> Providers(R.string.set_setup_ask, ChatProviders.pairs(), ChatProviders.first(),
            R.string.set_setup_add_chat, { AiEndpointsFragment() }) { id ->
            // Areas are asked about with the first provider in the order.
            Prefs.put("chat_order", AiChatOrder.store(listOf(id) + (ChatProviders.order() - id)))
        }
    }

    private fun search(list: SearchList, more: () -> Fragment) =
        Providers(R.string.set_setup_search_with, list.offered(), list.chosen, R.string.set_setup_add_service, more, list::choose)
}
