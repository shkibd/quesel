package org.quesel.ui

import android.graphics.drawable.Drawable
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import org.quesel.R
import org.quesel.core.net.Translator
import org.quesel.net.SearchList
import org.quesel.ui.lens.ResultKind

/** Settings → Appearance → Provider icons: every provider the panel can offer, each with its icon and what its row shows of it. */
class ProviderIconsFragment : M3PreferenceFragment() {
    private val icons = ProviderIconPick(this) { kind, id -> findPreference<Preference>("$kind/$id")?.let { sync(it, kind, id, it.title.toString()) } }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        icons.restore(savedInstanceState)
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        for ((of, title) in TITLES) {
            val group = PreferenceCategory(requireContext()).apply { setTitle(title); isIconSpaceReserved = false }
            preferenceScreen.addPreference(group)
            for ((provider, name) in providers(of)) group.addPreference(row(of, provider, name))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        icons.save(outState)
    }

    private fun providers(kind: ResultKind): List<Pair<String, String>> = when (kind) {
        ResultKind.IMAGE -> SearchList.IMAGE.order.map { it to SearchList.IMAGE.name(it) }
        ResultKind.TEXT -> SearchList.WEB.order.map { it to SearchList.WEB.name(it) }
        ResultKind.CHAT -> ChatProviders.pairs()
        ResultKind.TRANSLATE -> Translator.entries.map { it.id to it.label } + ("gt" to getString(R.string.ov_google_translate_web))
        ResultKind.SOUND -> listOf("shazam" to getString(R.string.ov_shazam), SoundPage.ID to SoundPage.name)
    }

    private fun row(kind: ResultKind, id: String, name: String) = Preference(requireContext()).apply {
        key = "$kind/$id"
        isPersistent = false
        title = name
        sync(this, kind, id, name)
        setOnPreferenceClickListener { icons.open(kind, id, name); true }
    }

    private fun sync(row: Preference, kind: ResultKind, id: String, name: String) {
        val chosen = ProviderIcons.chosen(kind, id)
        row.summary = ProviderLooks.chosen(kind, id)?.let { ProviderLooks.label(requireContext(), it) }
        ProviderIcons.show(requireContext(), kind, id, name) { icon: Drawable, picture ->
            // A picture read late may already have been replaced.
            if (!isAdded || ProviderIcons.chosen(kind, id) != chosen) return@show
            row.icon = icon.mutate().apply { if (!picture) setTint(requireContext().themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) }
        }
    }

    private companion object {
        val TITLES = listOf(
            ResultKind.IMAGE to R.string.set_image_search,
            ResultKind.TEXT to R.string.set_web_search,
            ResultKind.CHAT to R.string.set_provider_icons_chat,
            ResultKind.TRANSLATE to R.string.set_translation,
            ResultKind.SOUND to R.string.set_sound_search,
        )
    }
}
