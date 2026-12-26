package org.quesel.ui.lens

import android.content.Context
import android.widget.TextView
import androidx.core.view.isVisible
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.SearchPlan
import org.quesel.core.net.TextSearchPage
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.net.SearchList
import org.quesel.ui.LensActivity
import org.quesel.ui.Motion

/** The route decision for the search field, reading the current policy and provider setup. */
internal fun searchPlanNow(selection: Boolean, selectionText: String?, words: String): SearchPlan {
    val textProvider = Prefs.textEngine
    val imageProvider = Prefs.imageEngine
    return SearchPlan.resolve(
        selection = selection,
        selectionText = selectionText,
        words = words,
        imageAllowed = Net.allowed(Feature.IMAGE),
        imageProvider = imageProvider,
        textProvider = textProvider,
        textAllowed = Net.allowed(Feature.SEARCH),
        imageConfigured = imageProvider in SearchList.IMAGE.order,
        textConfigured = Engines.textSearch("", textProvider) is TextSearchPage.Page,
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
        SearchList.IMAGE.name(plan.provider),
    )
    is SearchPlan.Text -> {
        val provider = SearchList.WEB.name(plan.provider)
        val id = when {
            plan.includesSelection && plan.includesWords -> R.string.ov_search_hint_text_selection_words
            plan.includesSelection -> R.string.ov_search_hint_text_selection
            else -> R.string.ov_search_hint_text_words
        }
        ctx.getString(id, provider)
    }
    is SearchPlan.Blocked -> searchBlockedMessage(ctx, plan)
    is SearchPlan.NotConfigured -> ctx.getString(if (plan.image) R.string.ov_image_service_missing else R.string.ov_web_service_missing)
    SearchPlan.None -> null
}

/** The chosen service is gone: say so and offer the setting instead of searching. */
internal fun LensActivity.textSearchNotConfigured() {
    results.removeAllViews()
    renderer.card(getString(R.string.ov_web_service_missing), getString(R.string.ov_settings)) { openSettings("search") }
    panel.raise()
}

/** The page a text search really opens, or null when its provider is not set up (and said so). */
internal fun LensActivity.textSearchPage(q: String, engine: String): TextSearchPage.Page? {
    val plan = Engines.textSearch(q, engine)
    if (plan is TextSearchPage.NotConfigured) { textSearchNotConfigured(); return null }
    return plan as TextSearchPage.Page
}

/** The search field's helper line: what submitting it sends and where, for the current selection, words and providers. */
internal fun LensActivity.syncSearchHint() {
    if (!sheetReady) return
    syncImageActions()
    val line = findViewById<TextView>(R.id.query_hint) ?: return
    // On Google's AI Mode the field asks a follow-up question there.
    val asks = panel.native.asking
    queryField.hint = getString(if (asks) R.string.ov_google_ask else R.string.search_hint)
    // Without a selection the field behaves as before: no hint, whatever is typed.
    val text = if (asks || selRect == null) null else searchHintText(this, searchPlan())
    val fresh = text != null && !line.isVisible
    if (text != null && line.text.toString() != text) line.text = text
    line.isVisible = text != null
    // The rows below are still where a new line appears (glide).
    if (fresh && Prefs.animations) {
        line.alpha = 0f
        line.animate().alpha(1f).setStartDelay(Motion.short2(this).toLong()).setDuration(Motion.medium2(this).toLong()).start()
    }
    // Fit uses the measured field and hint; recompute once this text has been laid out.
    line.post { if (sheetReady) chrome.keyboardLift.fit() }
}
