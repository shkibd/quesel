package org.quesel.ui.lens

import com.google.android.material.textfield.TextInputLayout
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.SearchPlan
import org.quesel.core.net.TextEngine
import org.quesel.core.net.TextSearchPage
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.ui.LensActivity

/** The decision [LensActions.submitQuery] takes, shared with the field's hint. */
internal fun LensActivity.searchPlan(words: String? = null): SearchPlan = SearchPlan.resolve(
    selection = selRect != null,
    selectionText = selText,
    words = words ?: queryField.text?.toString().orEmpty(),
    imageAllowed = Net.allowed(Feature.IMAGE),
    imageProvider = Prefs.imageEngine,
    // In-app results always come from SearXNG, whatever the browser provider is.
    textProvider = if (Prefs.textInApp && Prefs.searxUrl.isNotEmpty()) TextEngine.SEARXNG.id else Prefs.textEngine,
)

/** The chosen provider has no address: say so and offer the setting instead of searching. */
internal fun LensActivity.textSearchNotConfigured(engine: TextEngine) {
    val message = getString(if (engine == TextEngine.SEARXNG) R.string.ov_searx_not_configured
        else R.string.ov_custom_search_not_configured)
    results.removeAllViews()
    renderer.card(message, getString(R.string.ov_settings)) { openSettings("search") }
    panel.raise()
}

/** The page a text search really opens, or null when its provider is not set up (and said so). */
internal fun LensActivity.textSearchPage(q: String, engine: String): TextSearchPage.Page? {
    val plan = Engines.textSearch(q, engine)
    if (plan is TextSearchPage.NotConfigured) { textSearchNotConfigured(plan.engine); return null }
    return plan as TextSearchPage.Page
}

/** The search field's helper line: what submitting it sends and where, for the current selection, words and providers. */
internal fun LensActivity.syncSearchHint() {
    if (!sheetReady) return
    val layout = findViewById<TextInputLayout>(R.id.query_layout) ?: return
    // Without a selection the field behaves as before: no hint, whatever is typed.
    if (selRect == null) { layout.helperText = null; return }
    layout.helperText = when (val plan = searchPlan()) {
        is SearchPlan.Image -> getString(
            if (plan.withWords) R.string.ov_search_hint_image_words else R.string.ov_search_hint_image,
            Engines.IMAGE_NAMES[plan.provider] ?: plan.provider,
        )
        is SearchPlan.Text -> {
            val provider = TextEngine.of(plan.provider)?.label ?: TextEngine.DUCKDUCKGO.label
            val id = when {
                plan.includesSelection && plan.includesWords -> R.string.ov_search_hint_text_selection_words
                plan.includesSelection -> R.string.ov_search_hint_text_selection
                else -> R.string.ov_search_hint_text_words
            }
            getString(id, provider)
        }
        SearchPlan.None -> null
    }
}
