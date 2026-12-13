package org.quesel.ui

import android.content.Context
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import java.util.Locale
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.Triggers
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.settings.BubbleStyle
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.CapturePalette
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor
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
        val open: () -> Fragment,
    ) {
        /** The searchable text, normalized once when the index is built. */
        val hay: String = "$title $summary $section $group".lowercase(Locale.ROOT)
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
        val words = q.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
        val hits = index(requireContext()).filter { e ->
            // A preference hidden by the current choices has no visible target on its page.
            if (!e.visible()) return@filter false
            words.all { it in e.hay }
        }
        for (e in hits) screen.addPreference(Preference(requireContext()).apply {
            isIconSpaceReserved = false
            title = e.title
            summary = e.section + (if (e.group.isNotBlank() && e.group != e.section) " › " + e.group else "") +
                (if (e.summary.isNotBlank()) " · " + e.summary else "")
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
         * Reads the pages' XML and the pages built in code once. The trigger ids are part of the
         * key: adding or removing a trigger rebuilds the index, not only a process restart.
         */
        private fun index(ctx: Context): List<Entry> {
            val triggerIds = Triggers.all.map { it.id }
            cache?.let { (entries, ids) -> if (ids == triggerIds) return entries }
            // The cache lives for the process: build from the application context so no Activity
            // is retained by the entries or their open lambdas.
            return buildIndex(ctx.applicationContext, triggerIds).also { cache = it to triggerIds }
        }

        /** Mirrors SectionFragment.visibility() for the keys the search can offer. */
        private fun visibleKey(key: String?): Boolean = when {
            key == null -> true
            key == "theme_custom" -> Prefs.themeColor == ThemeColor.CUSTOM
            key == "theme_bg_custom" -> Prefs.themeBackground == ThemeBackground.CUSTOM
            key == "capture_palette" -> Prefs.captureFilter == CaptureFilter.GLOW
            key == "capture_c1" || key == "capture_c2" || key == "capture_c3" ->
                Prefs.captureFilter == CaptureFilter.GLOW && Prefs.capturePalette == CapturePalette.CUSTOM
            key == "capture_strength" || key == "capture_grain" -> Prefs.captureFilter != CaptureFilter.NONE
            key == "bubble_system_settings" -> Prefs.bubbleStyle == BubbleStyle.SYSTEM
            else -> Theming.FILTER_COLORS.entries.firstOrNull { it.value.first == key }
                ?.let { Prefs.captureFilter == it.key } ?: true
        }


        private fun buildIndex(ctx: Context, triggerIds: List<String>): List<Entry> = buildList {
            val res = ctx.resources
            val root = res.getXml(R.xml.settings_root)
            fun attr(p: XmlPullParser, name: String): String? {
                for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == name) {
                    val id = (p as android.content.res.XmlResourceParser).getAttributeResourceValue(i, 0)
                    return if (id != 0) res.getString(id) else p.getAttributeValue(i)
                }
                return null
            }
            val pages = ArrayList<Pair<SettingsPage, String>>() // page, title
            var rowTitle: String? = null
            try {
                while (root.next() != XmlPullParser.END_DOCUMENT) {
                    if (root.eventType != XmlPullParser.START_TAG) continue
                    when (root.name) {
                        "Preference" -> {
                            val title = attr(root, "title") ?: continue
                            rowTitle = title
                            val key = attr(root, "key")
                            val fragment = attr(root, "fragment")
                            when {
                                fragment?.endsWith("ModelsFragment") == true -> {
                                    // ModelsFragment has no focus extra; three entry points cover it.
                                    add(Entry(title, key, title, ctx.getString(R.string.set_models_search_summary)) { ModelsFragment() })
                                    add(Entry(ctx.getString(R.string.set_on_device_models), null, ctx.getString(R.string.set_text_recognition), ctx.getString(R.string.set_text_search_summary)) { ModelsTextFragment() })
                                    add(Entry(ctx.getString(R.string.set_on_device_models), null, ctx.getString(R.string.set_translation_models), ctx.getString(R.string.set_translation_search_summary)) { ModelsTranslationFragment() })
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
                            fragment?.endsWith("BlocklistPresetsFragment") == true -> ({ BlocklistPresetsFragment() })
                            fragment?.endsWith("AiEndpointsFragment") == true -> ({ AiEndpointsFragment() })
                            else -> ({ page.fragment(title, key) })
                        }
                        prefs += Entry(title, key, prefTitle, attr(p, "summary") ?: "", group,
                            visible = { visibleKey(key) }, open = open)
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
            add(Entry(ctx.getString(R.string.set_ai_assistant), null, ctx.getString(R.string.set_add_endpoint), ctx.getString(R.string.set_add_endpoint_summary)) { AiEndpointsFragment() })
            add(Entry(activation, null, ctx.getString(R.string.set_trigger_settings), ctx.getString(R.string.set_trigger_search_summary)) { SettingsPage.ACTIVATION.fragment(activation) })
        }
    }
}
