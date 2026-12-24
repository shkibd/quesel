package org.quesel.ui.lens

import android.graphics.Rect
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.ml.LocalOcr
import org.quesel.net.BlockedException
import org.quesel.net.Net
import org.quesel.ui.ChatHandoff
import org.quesel.ui.ChatProviders
import org.quesel.ui.ChatSites
import org.quesel.ui.LensActivity
import org.quesel.ui.SelectionAreas
import java.util.concurrent.CancellationException

/** The AI chat panel: custom endpoints directly, web chat sites through their hand-over script. */
class ChatActions(private val activity: LensActivity) {
    private val panel get() = activity.panel
    private val areas get() = activity.areas
    private val frames get() = activity.frames
    private val renderer get() = activity.renderer

    /** The current AI chat was asked about the whole screen (the screen button), not a selection. */
    private var chatWhole = false

    /** Opens the first provider in the AI chat order, or [id] when one was picked in the panel. */
    fun chat(id: String? = null, whole: Boolean? = null) {
        activity.ensureSheet()
        // Asking about areas before the feature is allowed would promise a chat that cannot run.
        if (!Net.allowed(Feature.AI)) { activity.fail(BlockedException(activity.getString(R.string.ov_ai_disabled))) {}; return }
        // The screen button asks about the whole screen; the action chips send every area that is on.
        // A retry or another provider of a whole-screen chat keeps the whole screen.
        val all = whole ?: (id != null && chatWhole)
        if (all) {
            chatWhole = true
            send(id, listOfNotNull(frames.frame?.let { Rect(0, 0, it.width, it.height) }), listOfNotNull(areas.current), whole = true)
            return
        }
        chatWhole = false
        send(id, areas.selected.map { Rect(it.rect) }, areas.selected, whole = false)
    }

    /** Sends [rects] to the provider [id] (default: the first in the chat order), keeping [watch]. */
    private fun send(id: String?, rects: List<Rect>, watch: List<SelectionAreas.Area>, whole: Boolean) {
        if (rects.isEmpty()) return
        val target = id ?: ChatProviders.first()
        val endpoint = ChatProviders.endpoint(target)
        val q = activity.queryField.text?.toString()?.trim().orEmpty().ifBlank { Prefs.chatPrompt }
        if (endpoint != null) {
            panel.unloadChatPage()
            activity.aiChat.open(endpoint, rects, q, watch, whole)
            return
        }
        // A stale id (its endpoint was deleted) must not be handed to ChatSites.site(), whose
        // fallback is Duck.ai: the wrong provider would get the selection.
        if (ChatSites.ALL.none { it.id == target }) {
            panel.closeWeb(quiet = true)
            activity.results.removeAllViews()
            renderer.card(activity.getString(R.string.ov_ai_provider_gone), activity.getString(R.string.ov_settings)) { activity.openSettings() }
            panel.raise()
            return
        }
        chatSite(target, rects, q, watch)
    }

    /** Opens an AI chat site in the panel and gives it the selected areas and the question there. */
    private fun chatSite(id: String, rects: List<Rect>, q: String, watch: List<SelectionAreas.Area>) {
        val site = ChatSites.site(id)
        val separate = site.manyImages && rects.size > 1
        val prompt = when {
            separate -> "These ${rects.size} images are separate selected areas of the same screen. $q"
            rects.size > 1 -> "This image combines ${rects.size} separate selected areas of the same screen. $q"
            else -> q
        }
        val keepWhole = chatWhole
        val pagePick = { next: String -> chat(next, if (keepWhole) true else null) }
        panel.cancelChatFill()
        panel.showWeb(ResultKind.CHAT, ChatProviders.pairs(), site.id) { chat(it) }
        // The chat belongs to this area: switching away and back reopens its page and provider row.
        panel.setPage(ResultKind.CHAT, ChatProviders.pairs(), site.id, site.url, pick = pagePick)
        panel.show(BottomSheetBehavior.STATE_EXPANDED)
        activity.workCtl.guarded(activity.getString(R.string.ov_opening_site, site.name), { cancellation ->
            val jpegs = if (separate) rects.map { frames.selectionJpeg(it) } else listOf(frames.selectionJpeg(null, rects))
            if (cancellation.isCancelled()) throw CancellationException("chat superseded")
            ChatSites.script(site, jpegs, prompt)
        }, watch = watch, dropped = { ChatHandoff.release(it.token) }) { r ->
            r.onSuccess { prepared ->
                val w = panel.web ?: run { ChatHandoff.release(prepared.token); return@onSuccess }
                panel.setChatFill(ChatSites.Fill(w, site.host, prepared) { state ->
                    if (state != "sent") { activity.notify(ChatSites.problem(state, site)); return@Fill }
                    // Keep the conversation's address (when the page moved) for a return to the area.
                    panel.setPage(ResultKind.CHAT, ChatProviders.pairs(), site.id, w.url ?: site.url, pick = pagePick)
                    recordAiChat(site.name, prompt, rects)
                })
                panel.loadWeb(site.url)
            }.onFailure { e -> panel.webError(e) { chat(id) } }
        }
    }

    /** A whole-screen chat keeps no thumbnail: the setting promises one of the selected area only. */
    fun recordAiChat(provider: String, prompt: String, rects: List<Rect>) {
        activity.recordHistory(org.quesel.core.history.HistoryKind.AI, provider, prompt,
            thumb = if (!chatWhole && rects.size == 1) rects.singleOrNull() else null)
    }
}
