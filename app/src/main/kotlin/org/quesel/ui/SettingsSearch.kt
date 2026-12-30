package org.quesel.ui

import android.content.Context
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import org.quesel.R
import org.quesel.capture.Triggers
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.core.settings.SearchMatch
import org.quesel.net.SearchList
import org.xmlpull.v1.XmlPullParser

/** Search across every settings page: XML pages, code-built pages and the trigger settings. */
class SearchFragment : M3PreferenceFragment() {
    override val pageTitle get() = getString(R.string.set_search_settings)

    private class Entry(
        val section: String,
        val key: String?,
        val title: String,
        val summary: String,
        val group: String = "",
        val visible: () -> Boolean = { true },
        /** The choices of the setting, or other names of what it is about; one that matched is shown. */
        val names: List<String> = emptyList(),
        /** Words people look for it with that are not on the screen. */
        aliases: String = "",
        val open: () -> Fragment,
    ) {
        /** The searchable text, normalized once when the index is built. */
        val hay: String = SearchMatch.fold("$title $summary $section $group ${names.joinToString(" ")} $aliases")
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        update(arguments?.getString("q").orEmpty())
    }

    fun update(q: String) {
        if (!isAdded) return
        arguments = bundleOf("q" to q)
        val screen = preferenceScreen ?: return
        screen.removeAll()
        val match = SearchMatch(q)
        // A preference hidden by the current choices has no visible target on its page.
        val hits = index(requireContext()).filter { it.visible() && match.matches(it.hay) }.sortedBy { match.rank(it.title) }
        for (e in hits) screen.addPreference(Preference(requireContext()).apply {
            isIconSpaceReserved = false
            title = e.title
            val more = (if (match.rank(e.title) > 2) match.named(e.names) else null) ?: e.summary
            summary = e.section + (if (e.group.isNotBlank() && e.group != e.section) " › " + e.group else "") +
                (if (more.isNotBlank()) " · $more" else "")
            setOnPreferenceClickListener {
                (activity as? SettingsActivity)?.openFromSearch(e.open()); true
            }
        })
        if (hits.isEmpty()) screen.addPreference(Preference(requireContext()).apply {
            isIconSpaceReserved = false; isSelectable = false; title = getString(R.string.set_no_settings_match, q)
        })
    }

    companion object {
        const val TAG = "search"
        private var cache: Pair<List<Entry>, List<String>>? = null

        /**
         * Reads the pages' XML and the pages built in code once. The ids of the triggers, the
         * services and the AI providers are part of the key: adding or removing one rebuilds the
         * index, not only a process restart.
         */
        private fun index(ctx: Context): List<Entry> {
            val now = Triggers.all.map { it.id } + SearchList.entries.flatMap { l -> l.order.map(l::name) } + ChatProviders.pairs().map { it.second }
            cache?.let { (entries, ids) -> if (ids == now) return entries }
            // The cache lives for the process: build from the application context so no Activity
            // is retained by the entries or their open lambdas.
            return buildIndex(ctx.applicationContext).also { cache = it to now }
        }

        private fun buildIndex(ctx: Context): List<Entry> = buildList {
            val res = ctx.resources
            val root = res.getXml(R.xml.settings_root)
            fun attr(p: XmlPullParser, name: String): String? {
                for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == name) {
                    val id = (p as android.content.res.XmlResourceParser).getAttributeResourceValue(i, 0)
                    return if (id != 0) res.getString(id) else p.getAttributeValue(i)
                }
                return null
            }
            /** The choices a list preference offers. */
            fun choices(p: XmlPullParser): List<String> {
                for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == "entries") {
                    val id = (p as android.content.res.XmlResourceParser).getAttributeResourceValue(i, 0)
                    return if (id != 0) res.getStringArray(id).toList() else emptyList()
                }
                return emptyList()
            }
            val pages = ArrayList<Pair<SettingsPage, String>>() // page, title
            var rowTitle: String? = null
            try {
                while (root.next() != XmlPullParser.END_DOCUMENT) {
                    if (root.eventType != XmlPullParser.START_TAG) continue
                    when (root.name) {
                        "Preference", DotPreference::class.java.name -> {
                            val title = attr(root, "title") ?: continue
                            rowTitle = title
                            val key = attr(root, "key")
                            val fragment = attr(root, "fragment")
                            when {
                                fragment?.endsWith("QuickSetupFragment") == true ->
                                    add(Entry(ctx.getString(R.string.set_settings), key, title, attr(root, "summary") ?: "", aliases = ctx.getString(R.string.set_find_setup)) { QuickSetupFragment() })
                                fragment?.endsWith("ModelsFragment") == true -> {
                                    // ModelsFragment has no focus extra; three entry points cover it.
                                    add(Entry(title, key, title, ctx.getString(R.string.set_models_search_summary)) { ModelsFragment() })
                                    add(Entry(ctx.getString(R.string.set_on_device_models), null, ctx.getString(R.string.set_text_recognition), ctx.getString(R.string.set_text_search_summary),
                                        names = QueselOcrPart.entries.filter { it.isScript }.map { OcrParts.title(ctx, it) }, aliases = ctx.getString(R.string.set_find_text)) { ModelsTextFragment() })
                                    add(Entry(ctx.getString(R.string.set_on_device_models), null, ctx.getString(R.string.set_translation_models), ctx.getString(R.string.set_translation_search_summary)) { ModelsTranslationFragment() })
                                    for (l in TranslationNames.all()) add(Entry(ctx.getString(R.string.set_on_device_models), null, l.name, "", ctx.getString(R.string.set_translation_languages), names = listOf(l.own)) {
                                        ModelsTranslationFragment().apply { arguments = bundleOf(ModelsTranslationFragment.LANGUAGE to l.code) }
                                    })
                                }
                                fragment == null -> {
                                    val settingsTitle = ctx.getString(R.string.set_settings)
                                    add(Entry(settingsTitle, key, title, attr(root, "summary") ?: "") { SettingsPage.ROOT.fragment(settingsTitle, key) })
                                }
                            }
                        }
                        "extra" -> if (attr(root, "name") == SettingsPage.ARG) {
                            val page = SettingsPage.of(attr(root, "value")) ?: continue
                            rowTitle?.let { pages += page to it }
                        }
                    }
                }
            } finally { root.close() }
            for ((page, title) in pages) {
                val p = res.getXml(page.xml)
                var group = ""
                val prefs = ArrayList<Entry>()
                try {
                    while (p.next() != XmlPullParser.END_DOCUMENT) {
                        if (p.eventType != XmlPullParser.START_TAG || p.name == "PreferenceScreen") continue
                        if (p.name == "PreferenceCategory") { group = attr(p, "title") ?: ""; continue }
                        val prefTitle = attr(p, "title") ?: continue
                        val key = attr(p, "key")
                        val fragment = attr(p, "fragment")
                        // Rows that open a code-built subpage open that page, not a scroll target.
                        val open: () -> Fragment = when {
                            fragment?.endsWith("AppPickerFragment") == true -> ({ AppPickerFragment() })
                            fragment?.endsWith("BlocklistsFragment") == true -> ({ BlocklistsFragment() })
                            fragment?.endsWith("AiEndpointsFragment") == true -> ({ AiEndpointsFragment() })
                            fragment?.endsWith("WebServicesFragment") == true -> ({ WebServicesFragment() })
                            fragment?.endsWith("ImageServicesFragment") == true -> ({ ImageServicesFragment() })
                            else -> ({ page.fragment(title, key) })
                        }
                        prefs += Entry(title, key, prefTitle, attr(p, "summary") ?: "", group,
                            visible = { SettingVisibility.shows(key) }, names = choices(p), open = open)
                    }
                } finally { p.close() }
                add(Entry(title, null, title, "", "", open = { page.fragment(title) }))
                addAll(prefs)
            }
            // TriggerFragment is built in code: list the settings it offers for every trigger.
            val activation = ctx.getString(R.string.set_activation)
            Triggers.all.forEachIndexed { n, t ->
                val triggerTitle = ctx.getString(R.string.set_trigger_n, n + 1)
                val fields = listOf(
                    "enabled" to ctx.getString(R.string.set_on), "edge" to ctx.getString(R.string.set_edge),
                    "gesture" to ctx.getString(R.string.set_gesture), "mode" to ctx.getString(R.string.set_open_in),
                    "length" to ctx.getString(R.string.set_length), "thickness" to ctx.getString(R.string.set_thickness),
                    "offset" to ctx.getString(R.string.set_offset),
                    "hold" to ctx.getString(R.string.set_hold_duration), "open" to ctx.getString(R.string.set_open_overlay),
                    "visible" to ctx.getString(R.string.set_show_strip),
                    "passthrough" to ctx.getString(R.string.set_passthrough), "haptic" to ctx.getString(R.string.set_haptic_feedback),
                )
                for ((name, title) in fields) {
                    val visible = { name != "hold" && name != "open" || t.gestureOrNull == TriggerGesture.HOLD }
                    add(Entry(activation, t.key(name), title, "", triggerTitle, visible = visible) {
                        TriggerFragment().apply { arguments = bundleOf("id" to t.id, "title" to triggerTitle, "focus" to t.key(name)) }
                    })
                }
            }
            for ((list, search, page) in listOf(Triple(SearchList.WEB, R.string.set_web_search, ::WebServicesFragment), Triple(SearchList.IMAGE, R.string.set_image_search, ::ImageServicesFragment))) {
                for (id in list.order) add(Entry(ctx.getString(R.string.set_search), null, list.name(id), "", ctx.getString(search)) { page() })
                add(Entry(ctx.getString(R.string.set_search), null, ctx.getString(R.string.set_service_add), ctx.getString(R.string.set_service_search_summary), ctx.getString(search)) { page() })
            }
            add(Entry(ctx.getString(R.string.set_ai_assistant), null, ctx.getString(R.string.set_add_endpoint), ctx.getString(R.string.set_add_endpoint_summary)) { AiEndpointsFragment() })
            for ((_, name) in ChatProviders.pairs()) add(Entry(ctx.getString(R.string.set_ai_assistant), null, name, "", ctx.getString(R.string.set_ai_chat)) { ChatOrderFragment() })
            add(Entry(activation, null, ctx.getString(R.string.set_trigger_settings), ctx.getString(R.string.set_trigger_search_summary)) { SettingsPage.ACTIVATION.fragment(activation) })
        }
    }
}
