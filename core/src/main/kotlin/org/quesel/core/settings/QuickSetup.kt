package org.quesel.core.settings

import org.quesel.core.ocr.Script

/**
 * What the quick setup page offers for the phone's languages (translation pack codes, from
 * [org.quesel.core.mt.MtLanguages.code], in the phone's order of preference).
 */
object QuickSetup {
    /** Latin first, since English shows up on nearly every screen, then the scripts of the phone's languages. */
    fun scripts(languages: List<String>): List<Script> =
        (listOf(Script.LATIN) + languages.map(Script::forLanguage)).distinct()

    /**
     * Translation pairs as (source, target). Translating into [target] from English needs only the
     * English pack, and other languages pivot through English, so that pack comes first; with English
     * as the target, the phone's other languages are the ones a user is likely to meet.
     */
    fun translations(languages: List<String>, target: String): List<Pair<String, String>> =
        if (target != "en") listOf("en" to target)
        else languages.filter { it != "en" }.distinct().map { it to "en" }
}
