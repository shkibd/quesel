package org.quesel.ui.lens

import android.content.Context
import android.view.View
import android.widget.TextView
import com.google.android.material.textfield.TextInputLayout
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.SearchPlan
import org.quesel.core.net.TextEngine
import org.quesel.core.net.TextSearch
import org.quesel.core.net.TextSearchPage
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.Motion

/** The route decision for the search field, reading the current policy and provider setup. */
internal fun searchPlanNow(selection: Boolean, selectionText: String?, words: String): SearchPlan {
    // In-app results always come from SearXNG, whatever the browser provider is.
    val textProvider = if (Prefs.textInApp && Prefs.searxUrl.isNotEmpty()) TextEngine.SEARXNG.id else Prefs.textEngine
    val imageProvider = Prefs.imageEngine
    return SearchPlan.resolve(
        selection = selection,
        selectionText = selectionText,
        words = words,
        imageAllowed = Net.allowed(Feature.IMAGE),
        imageProvider = imageProvider,
        textProvider = textProvider,
        textAllowed = Net.allowed(Feature.SEARCH),
        imageConfigured = imageProvider != ImageProvider.CUSTOM.id || Prefs.imageCustomUrl.isNotBlank(),
        textConfigured = TextSearch.resolve(textProvider, Prefs.searxUrl, Prefs.textCustomUrl, "") is TextSearchPage.Page,
        offline = Prefs.offline,
    )
}

/** The decision [LensActions.submitQuery] takes, shared with the field's hint. */
internal fun LensActivity.searchPlan(words: String? = null): SearchPlan =
    searchPlanNow(selRect != null, selText, words ?: queryField.text?.toString().orEmpty())

/** The message a blocked search route reports, both in the hint and when submitted. */
internal fun searchBlockedMessage(ctx: Context, plan: SearchPlan.Blocked): String = ctx.getString(
    when {
        plan.offline -> R.string.net_offline_on
        plan.image -> R.string.ov_image_search_disabled
        else -> R.string.ov_web_search_disabled
    },
)

/** The search field's helper line: what submitting it sends, where, or why it would not send. */
internal fun searchHintText(ctx: Context, plan: SearchPlan): String? = when (plan) {
    is SearchPlan.Image -> ctx.getString(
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
        ctx.getString(id, provider)
    }
    is SearchPlan.Blocked -> searchBlockedMessage(ctx, plan)
    is SearchPlan.NotConfigured -> if (plan.image) ctx.getString(R.string.ov_custom_endpoint_not_set)
        else ctx.getString(
            if (plan.provider == TextEngine.SEARXNG.id) R.string.ov_searx_not_configured
            else R.string.ov_custom_search_not_configured,
        )
    SearchPlan.None -> null
}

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
    syncImageActions()
    val layout = findViewById<TextInputLayout>(R.id.query_layout) ?: return
    // On Google's AI Mode the field asks a follow-up question there.
    val asks = panel.google.asking
    queryField.hint = getString(if (asks) R.string.ov_google_ask else R.string.search_hint)
    // Without a selection the field behaves as before: no hint, whatever is typed.
    val text = if (asks || selRect == null) null else searchHintText(this, searchPlan())
    val fresh = layout.helperText == null
    layout.helperText = text
    if (text != null) layout.findViewById<TextView>(com.google.android.material.R.id.textinput_helper_text)?.let {
        it.setSingleLine(false)
        it.maxLines = Int.MAX_VALUE
        it.ellipsize = null
        // The rows below are still where a new line appears (glide).
        if (fresh && Prefs.animations) (it.parent as View).run {
            alpha = 0f
            animate().alpha(1f).setStartDelay(Motion.short2(context).toLong()).setDuration(Motion.medium2(context).toLong()).start()
        }
    }
    // Fit uses the measured field and helper height; recompute once this text has been laid out.
    layout.post { if (sheetReady) chrome.keyboardLift.fit() }
}
