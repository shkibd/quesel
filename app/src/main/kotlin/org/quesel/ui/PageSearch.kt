package org.quesel.ui

import androidx.annotation.StringRes
import java.util.Locale
import org.quesel.core.ml.PackKind
import org.quesel.core.settings.SearchMatch
import org.quesel.ml.Models
import org.quesel.ml.Pack

/** A settings page with a long list: the toolbar's search looks through it instead of through all settings. */
internal interface PageSearch {
    @get:StringRes val searchHint: Int
    /** Shows only what matches [query]; everything for an empty one. */
    fun filter(query: String)
}

/** What the languages of the translation models are called, in the app's language and in their own. */
internal object TranslationNames {
    class Language(val code: String, val name: String, val own: String)

    private fun language(code: String): Language = Locale.forLanguageTag(code).let { Language(code, it.displayName, it.getDisplayName(it)) }

    /** Every language there is a model for, but English, which every model has. */
    fun all(): List<Language> = Models.packs.filter { it.kindType == PackKind.MT && it.bergamot }
        .flatMap { listOfNotNull(it.src, it.tgt) }.distinct().filter { it != "en" }.map(::language).sortedBy { it.name }

    /** Everything [pack] can be looked for with. */
    fun of(pack: Pack): String = SearchMatch.fold((listOf(pack.title) + listOfNotNull(pack.src, pack.tgt).map(::language).flatMap { listOf(it.code, it.name, it.own) }).joinToString(" "))
}
