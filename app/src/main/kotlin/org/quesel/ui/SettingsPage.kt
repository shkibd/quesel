package org.quesel.ui

import androidx.annotation.XmlRes
import androidx.core.os.bundleOf
import org.quesel.R

/**
 * The settings screens. [id] is the string form, used only at the boundaries: the "xml" extra in
 * `settings_root.xml` and the fragment arguments that survive a recreation.
 */
enum class SettingsPage(val id: String, @XmlRes val xml: Int) {
    ROOT("settings_root", R.xml.settings_root),
    ACTIVATION("pref_activation", R.xml.pref_activation),
    AI("pref_ai", R.xml.pref_ai),
    APPEARANCE("pref_appearance", R.xml.pref_appearance),
    BACKUP("pref_backup", R.xml.pref_backup),
    HISTORY("pref_history", R.xml.pref_history),
    NETWORK("pref_network", R.xml.pref_network),
    OVERLAY("pref_overlay", R.xml.pref_overlay),
    SEARCH("pref_search", R.xml.pref_search),
    SOUND("pref_sound", R.xml.pref_sound),
    TRANSLATION("pref_translation", R.xml.pref_translation);

    /** A screen showing this page, scrolled to the preference [focus] when given. */
    fun fragment(title: String, focus: String? = null) = SectionFragment().also {
        // Not apply: inside it `id` would be the fragment's own view id.
        it.arguments = bundleOf(ARG to id, "title" to title, "focus" to focus)
    }

    companion object {
        /** The argument and `settings_root.xml` extra that name the page. */
        const val ARG = "xml"
        fun of(id: String?): SettingsPage? = entries.firstOrNull { it.id == id }
    }
}
