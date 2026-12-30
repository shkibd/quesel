package org.quesel.ui.lens

import android.graphics.RectF
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.RetryDecision
import org.quesel.core.net.SelectionRetry
import org.quesel.net.CloudOcr
import org.quesel.net.Net
import org.quesel.ui.SelectionAreas

/**
 * Switching to an area (a tap inside it) and removal of the overlay's areas. Both end in
 * [activate], so an area interrupted while another was shown is re-evaluated the same way
 * whichever path brings it back. These are extensions on [SelectionController] so its area state
 * stays in one place and the callbacks remain ordinary method calls.
 */
internal fun SelectionController.switchArea(i: Int) {
    val to = activity.areas.areas.getOrNull(i) ?: return
    if (i == activity.areas.active) return
    stopAdding()
    val from = activity.areas.current
    val wasBusy = activity.busyNow
    if (activity.panel.webKind != null) activity.panel.closeWeb(quiet = true)
    if (wasBusy) markInterrupted(from)
    // A pending smart selection belongs to the area it started in, even if the next one has
    // exactly the same bounds.
    activity.gen.next(); activity.smartGen.next(); activity.busy(false, null)
    from?.panel?.stash(activity.results)
    activity.areas.active = i
    activate(to)
}

/**
 * Makes [to] the shown area: restores its panel views, or repeats an action that may run again
 * by itself. The stored plan and the current route are re-evaluated here, so a provider or
 * source change while the area was away turns an automatic retry back into "Run again".
 */
private fun SelectionController.activate(to: SelectionAreas.Area) {
    stopAdding()
    activity.selText = to.text
    activity.lens.setSelection(RectF(to.rectF)); syncAreas(); reveal(to.rectF)
    setSelectionActions(); activity.panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
    val retry = to.state == SelectionAreas.AreaState.NEEDS_RERUN && retryDecision(to) == RetryDecision.AUTOMATIC
    if (retry) { to.state = SelectionAreas.AreaState.FRESH; onSelection(RectF(to.rectF), to.action, plan = to.translationPlan) }
    else { if (to.state == SelectionAreas.AreaState.NEEDS_RERUN) to.state = SelectionAreas.AreaState.INTERRUPTED; showResults(to) }
}

/** Removes one area, from its tab's or its toolbar's close icon; removing the last one clears the selection. */
internal fun SelectionController.removeArea(i: Int) {
    stopAdding()
    val areas = activity.areas
    val gone = areas.areas.getOrNull(i) ?: return
    val wasActive = i == areas.active
    // Only work that uses the removed area (its own, or an upload of all areas) is cancelled;
    // another area's running read or upload is left alone.
    val affected = wasActive || (activity.busyNow && gone in activity.busyAreas)
    if (affected) { activity.gen.next(); activity.busy(false, null) }
    if (wasActive) activity.smartGen.next()
    if (wasActive && activity.panel.webKind != null) activity.panel.closeWeb(quiet = true)
    areas.remove(i)
    activity.codeChips.drop(gone)
    if (areas.size == 0) { deselected(); return }
    // Removing the shown area can point the active index at one that is off; the panel's live
    // column must belong to an area that is on (turn the first one on if none is).
    if (areas.current?.on != true) {
        val next = areas.selected.firstOrNull() ?: areas.areas.first().also { it.on = true }
        areas.active = areas.areas.indexOf(next)
    }
    syncAreas()
    if (!wasActive) {
        if (affected) {
            // The active area's all-areas page was stopped; its own views are still in the
            // panel, so just drop the page and say why nothing arrives.
            if (activity.panel.webKind != null) activity.panel.closeWeb()
            activity.results.removeAllViews()
            activity.renderer.note(activity.getString(R.string.ov_all_areas_interrupted))
        }
        setSelectionActions(); return
    }
    val a = areas.current ?: return
    // The same activation as a tab tap: an interrupted area may rerun here too, otherwise its
    // "Run again" card replaces the cancelled progress the removed area left behind.
    activity.results.removeAllViews()
    activate(a)
}

/** Restores the area's panel views, its result page and any interrupted-action notice. */
private fun SelectionController.showResults(a: SelectionAreas.Area) {
    activity.selText = a.text; activity.quietAdds = true
    // The containers hold the other areas' kept views; clearing them first frees this one's
    // views before restore gives them back to the live column.
    syncAreaSections()
    val empty = a.panel.restore(activity.results)
    activity.quietAdds = false
    syncAreaSections()
    activity.syncSearchHint()
    if (empty) activity.renderer.note(activity.getString(R.string.ov_choose_area, activity.areas.active + 1))
    if (a.state == SelectionAreas.AreaState.INTERRUPTED) {
        a.state = SelectionAreas.AreaState.FRESH
        val text = when (a.action) {
            SelectionAction.IMAGE -> R.string.ov_interrupted_image_search
            SelectionAction.TRANSLATE -> R.string.ov_interrupted_translation
            SelectionAction.SEARCH -> R.string.ov_interrupted_web_search
            SelectionAction.CHAT -> R.string.ov_interrupted_chat
            else -> R.string.ov_interrupted_text_read
        }
        activity.renderer.card(activity.getString(text), activity.getString(R.string.ov_run_again)) {
            if (activity.areas.current === a) onSelection(a.rectF, a.action)
        }
    }
    a.panel.page?.let { p ->
        // Cards have no page: only the provider row goes above the restored ones.
        if (p.url.isEmpty()) activity.panel.cardPanel(p.kind, p.current, p.providers, p.pick)
        else { activity.panel.showWeb(p.kind, p.providers, p.current, p.pick); activity.panel.loadWeb(p.url) }
    }
}

/**
 * Marks an area whose running action was cancelled by a switch. A local read may run again
 * by itself; an online action only runs again when the user taps "Run again".
 */
internal fun SelectionController.markInterrupted(a: SelectionAreas.Area?) {
    a ?: return
    a.state = if (retryDecision(a) == RetryDecision.AUTOMATIC) SelectionAreas.AreaState.NEEDS_RERUN else SelectionAreas.AreaState.INTERRUPTED
}

/** Whether [a] may repeat its action by itself now; its stored plan and the current route decide. */
private fun SelectionController.retryDecision(a: SelectionAreas.Area): RetryDecision =
    SelectionRetry.afterInterruption(a.action, a.translationPlan,
        activity.actions.currentTranslationPlan(), activity.online && CloudOcr.ready && Net.allowed(Feature.OCR))

/** A source switch drops every area's stored plan, not only the active one's: each named the source just left. */
internal fun SelectionController.sourceSwitched() {
    activity.areas.areas.forEach { it.translationPlan = null }
}
