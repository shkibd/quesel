package org.quesel.ui

import android.os.Bundle
import androidx.preference.Preference
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.ml.Models
import java.util.Locale

/** Firefox Translations packs: installed ones first, then the rest, with the total installed size. */
class ModelsTranslationFragment : ModelPackFragment() {
    override val pageTitle get() = "Translation languages"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(preferenceManager.context)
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
            summary = "Not available for this phone's processor (${Models.abi ?: "unknown"})"
        })
        val packs = Models.packs.filter { it.kindType == PackKind.MT && it.bergamot }.sortedBy { it.title.lowercase(Locale.ROOT) }
        val installed = packs.filter { it.id in ids }
        val available = packs - installed.toSet()
        if (installed.isEmpty()) screen.addPreference(note("No Firefox Translations packs installed yet."))
        else category(screen, "Installed (${installed.size})") {
            installed.forEach { addPreference(item(it.id, it.title, null, installed = true)) }
        }
        if (available.isNotEmpty()) category(screen, "Available (${available.size})") {
            available.forEach { addPreference(item(it.id, it.title, null, installed = false)) }
        }
        findPreference<Preference>("header")?.summary = translationHeader(ctx, packs, installed)
    }

    private fun note(text: String) = Preference(preferenceManager.context).apply {
        isIconSpaceReserved = false; isSelectable = false; summary = text
    }

    override fun onModelChanged() {
        App.io.execute {
            val ids = Models.snapshotBlocking().installed
            App.ui { if (isAdded) build(ids) }
        }
    }
}

