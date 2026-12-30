package org.quesel.ui

import android.os.Bundle
import androidx.preference.Preference
import java.util.Locale
import org.quesel.App
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.settings.SearchMatch
import org.quesel.ml.Models
import org.quesel.ml.Pack

/**
 * Firefox Translations packs: installed ones first, then the rest, with the total installed size.
 * The toolbar's search narrows this list; its last row searches all settings instead.
 */
class ModelsTranslationFragment : ModelPackFragment(), PageSearch {
    override val searchHint get() = R.string.set_search_languages
    private var filter = ""
    /** The language a settings search led here for, until its row was shown. */
    private var wanted: String? = null

    override fun filter(query: String) {
        if (filter == query) return
        filter = query
        build(Models.snapshot()?.installed ?: emptySet())
    }

    override val pageTitle get() = getString(R.string.set_translation_languages)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(preferenceManager.context)
        if (savedInstanceState == null) wanted = arguments?.getString(LANGUAGE)
        // A cold snapshot builds the available list; onResume rebuilds it from the IO snapshot.
        build(Models.snapshot()?.installed ?: emptySet())
    }

    /** Categories are rebuilt on every change, so an installed pack moves out of "Available". */
    private fun build(ids: Set<String>) {
        val ctx = preferenceManager.context
        val screen = preferenceScreen ?: return
        screen.removeAll()
        resetItems()
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        if (!org.quesel.ml.BergamotModel.available) screen.addPreference(Preference(ctx).apply {
            isIconSpaceReserved = false; isSelectable = false
            summary = getString(R.string.set_not_available_cpu, Models.abi ?: getString(R.string.set_unknown))
        })
        val packs = Models.packs.filter { it.kindType == PackKind.MT && it.bergamot }.sortedBy { it.title.lowercase(Locale.ROOT) }
        val installed = packs.filter { it.id in ids }
        findPreference<Preference>("header")?.summary = translationHeader(ctx, packs, installed)
        val match = SearchMatch(filter)
        if (!match.isEmpty) { found(packs.filter { match.matches(TranslationNames.of(it)) }, ids); return }
        val available = packs - installed.toSet()
        if (installed.isEmpty()) screen.addPreference(note(getString(R.string.set_no_mt_packs)))
        else category(screen, getString(R.string.set_installed_count, installed.size)) {
            installed.forEach { addPreference(item(it.id, it.title, null, installed = true)) }
        }
        if (available.isNotEmpty()) category(screen, getString(R.string.set_available_count, available.size)) {
            available.forEach { addPreference(item(it.id, it.title, null, installed = false)) }
        }
        wanted?.let { code -> packs.firstOrNull { it.src == code || it.tgt == code }?.let { scrollToPreference("pack_${it.id}") } }
    }

    /** The rows that match, the ones on the phone first. */
    private fun found(packs: List<Pack>, ids: Set<String>) {
        val screen = preferenceScreen ?: return
        if (packs.isEmpty()) screen.addPreference(note(getString(R.string.set_no_language_match, filter)))
        for (p in packs.sortedByDescending { it.id in ids }) screen.addPreference(item(p.id, p.title, null, installed = p.id in ids))
        screen.addPreference(Preference(preferenceManager.context).apply {
            isIconSpaceReserved = false; title = getString(R.string.set_search_all_settings)
            setOnPreferenceClickListener { (activity as? SettingsActivity)?.searchEverything(); true }
        })
    }

    private fun note(text: String) = Preference(preferenceManager.context).apply {
        isIconSpaceReserved = false; isSelectable = false; summary = text
    }

    override fun onModelChanged() {
        App.io.execute {
            val ids = Models.snapshotBlocking().installed
            App.ui { if (isAdded) { build(ids); wanted = null } }
        }
    }

    companion object {
        /** Argument: the code of a language whose rows to show. */
        const val LANGUAGE = "language"
    }
}

