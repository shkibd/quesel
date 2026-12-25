package org.quesel.ui

import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import org.quesel.App
import org.quesel.R
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.TextEngine
import org.quesel.core.net.Translator
import org.quesel.core.ui.ProviderIcon
import org.quesel.runSafely
import org.quesel.ui.lens.ResultKind

/** Settings → Appearance → Provider icons: every provider the panel can offer, each with its icon to change. */
class ProviderIconsFragment : M3PreferenceFragment() {
    /** The provider a picture is being picked for, also when the app was stopped meanwhile. */
    private var picking: Pair<ResultKind, String>? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument(), ::picked)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val kind = ResultKind.ofOrNull(savedInstanceState?.getString("picking_kind"))
        val id = savedInstanceState?.getString("picking_id")
        if (kind != null && id != null) picking = kind to id
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        for ((of, title) in TITLES) {
            val group = PreferenceCategory(requireContext()).apply { setTitle(title); isIconSpaceReserved = false }
            preferenceScreen.addPreference(group)
            for ((provider, name) in providers(of)) group.addPreference(row(of, provider, name))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        picking?.let { (kind, id) -> outState.putString("picking_kind", kind.id); outState.putString("picking_id", id) }
    }

    private fun providers(kind: ResultKind): List<Pair<String, String>> = when (kind) {
        ResultKind.IMAGE -> ImageProvider.entries.map { it.id to it.label }
        ResultKind.TEXT -> TextEngine.entries.map { it.id to it.label }
        ResultKind.CHAT -> ChatProviders.pairs()
        ResultKind.TRANSLATE -> Translator.entries.map { it.id to it.label } + ("gt" to getString(R.string.ov_google_translate_web))
        ResultKind.SOUND -> listOf("shazam" to getString(R.string.ov_shazam), SoundPage.ID to SoundPage.name)
    }

    private fun row(kind: ResultKind, id: String, name: String) = Preference(requireContext()).apply {
        key = "$kind/$id"
        isPersistent = false
        title = name
        sync(this, kind, id, name)
        setOnPreferenceClickListener {
            val chosen = ProviderIcons.chosen(kind, id)
            ProviderIconSheet.show(requireContext(), name, chosen ?: ProviderIcons.usual(kind, id, name), chosen != null,
                onPicture = { picking = kind to id; picker.launch(arrayOf("image/*")) },
                onPick = { ProviderIcons.choose(kind, id, it); sync(this, kind, id, name) })
            true
        }
    }

    private fun sync(row: Preference, kind: ResultKind, id: String, name: String) {
        val chosen = ProviderIcons.chosen(kind, id)
        ProviderIcons.show(requireContext(), kind, id, name) { icon: Drawable, picture ->
            // A picture read late may already have been replaced.
            if (!isAdded || ProviderIcons.chosen(kind, id) != chosen) return@show
            row.icon = icon.mutate().apply { if (!picture) setTint(requireContext().themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) }
        }
    }

    private fun picked(uri: Uri?) {
        val (kind, id) = picking ?: return
        picking = null
        val resolver = context?.contentResolver ?: return
        uri ?: return
        App.io.execute {
            val kept = runSafely { ProviderIcons.keep(resolver, uri) }
            App.ui {
                kept.onSuccess { icon: ProviderIcon -> ProviderIcons.choose(kind, id, icon) }
                if (!isUiLive) return@ui
                kept.onFailure { snack(getString(R.string.set_icon_picture_failed, it.message)) }
                findPreference<Preference>("$kind/$id")?.let { sync(it, kind, id, it.title.toString()) }
            }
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
