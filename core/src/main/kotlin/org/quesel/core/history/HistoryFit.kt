package org.quesel.core.history

import org.quesel.core.net.TextSearch

/** What a history entry keeps of a long result (review 6 #9). */
object HistoryFit {
    /**
     * Whether an entry's result page can be built again from its whole text: a web search with a
     * built-in provider, whose address never changes, or Google Translate's page. SearXNG and a
     * custom template are not: their address is a setting, and reopening must not send a saved
     * query to whatever server (or fallback) the settings name today.
     */
    fun rebuildable(kind: HistoryKind, provider: String) =
        (kind == HistoryKind.TEXT && TextSearch.builtIn(provider, "") != null) || (kind == HistoryKind.TRANSLATE && provider == "gt")

    /** What an entry keeps of a result: [text] and [url] as stored, and whether either was cut. */
    data class Fitted(val text: String, val url: String, val shortened: Boolean)

    /**
     * [text] and [url] within the stored limits. An address is kept whole or not at all: a cut one
     * would reopen a different page (or half a character). Without it, an entry whose page can be
     * built again from its whole text ([rebuildable]) still reopens; otherwise it is [Fitted.shortened]
     * and can only be copied. Text is never cut inside a surrogate pair.
     */
    fun fit(text: String, url: String, rebuildable: Boolean, maxText: Int, maxUrl: Int): Fitted {
        val textCut = text.length > maxText
        val keptText = if (!textCut) text else text.take(if (Character.isHighSurrogate(text[maxText - 1])) maxText - 1 else maxText)
        val urlKept = url.length <= maxUrl
        return Fitted(keptText, if (urlKept) url else "", textCut || (!urlKept && !rebuildable))
    }

    /**
     * Whether a search from [source] (empty: unknown) may be kept: not from an excluded app, and
     * not from an unknown one while any app is excluded. The store checks it when an entry is asked
     * for and again when it is written, so an app excluded in between keeps nothing.
     */
    fun eligible(source: String, excluded: Set<String>): Boolean =
        source !in excluded && !(source.isEmpty() && excluded.isNotEmpty())
}
