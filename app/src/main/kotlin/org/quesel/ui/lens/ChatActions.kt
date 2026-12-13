package org.quesel.ui.lens

import android.graphics.Rect
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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

    /** The areas choice for the current multi-area chat: true all, false the active one; null not asked yet. */
    private var chatAllAreas: Boolean? = null

    /** Opens the first provider in the AI chat order, or [id] when one was picked in the panel. */
    fun chat(id: String? = null, whole: Boolean? = null) {
        activity.ensureSheet()
        // Asking about areas before the feature is allowed would promise a chat that cannot run.
        if (!Net.allowed(Feature.AI)) { activity.fail(BlockedException(activity.getString(R.string.ov_ai_disabled))) {}; return }
        // A provider picked in the panel, or a retry, keeps what the first request sent.
        val all = whole ?: (id != null && chatWhole)
        chatWhole = all
        if (all) {
            send(id, listOfNotNull(frames.frame?.let { Rect(0, 0, it.width, it.height) }))
            return
        }
        if (areas.size > 1) {
            // A first request is not repeated: a retry or another provider keeps its areas choice.
            val chosen = if (id != null) chatAllAreas else null
            if (chosen == null) {
                askAreas(id ?: ChatProviders.first()) { allAreas ->
                    chatAllAreas = allAreas
                    send(id, if (allAreas) areas.areas.map { Rect(it.rect) } else listOfNotNull(activity.selRect))
                }
                return
            }
            send(id, if (chosen) areas.areas.map { Rect(it.rect) } else listOfNotNull(activity.selRect))
            return
        }
        send(id, listOfNotNull(activity.selRect))
    }

    /** Several areas would all go as separate images or in one: say how many and offer the active one. */
    private fun askAreas(target: String, then: (Boolean) -> Unit) {
        val count = areas.size
        if (count <= 1) { then(true); return }
        val provider = ChatProviders.label(target)
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.resources.getQuantityString(R.plurals.ov_chat_areas_title, count, count, provider))
            .setPositiveButton(activity.getString(R.string.ov_chat_send_all)) { _, _ -> then(true) }
            .setNeutralButton(activity.getString(R.string.ov_chat_send_active)) { _, _ -> then(false) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Sends [rects] to the provider [id] (default: the first in the chat order). */
    private fun send(id: String?, rects: List<Rect>) {
        if (rects.isEmpty()) return
        val watch = if (rects.size > 1) areas.areas.toList() else listOfNotNull(areas.current)
        val target = id ?: ChatProviders.first()
        val endpoint = ChatProviders.endpoint(target)
        val q = activity.queryField.text?.toString()?.trim().orEmpty().ifBlank { Prefs.chatPrompt }
        if (endpoint != null) {
            panel.unloadChatPage()
            activity.aiChat.open(endpoint, rects, q, watch)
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
        activity.workCtl.guarded(activity.getString(R.string.ov_opening_site, site.name), { isCurrent ->
            val jpegs = if (separate) rects.map { frames.selectionJpeg(it) } else listOf(frames.selectionJpeg(null, rects))
            if (!isCurrent()) throw CancellationException("chat superseded")
            ChatSites.script(site, jpegs, prompt)
        }, watch = watch, dropped = { ChatHandoff.release(it.token) }) { r ->
            r.onSuccess { prepared ->
                val w = panel.web ?: run { ChatHandoff.release(prepared.token); return@onSuccess }
                panel.setChatFill(ChatSites.Fill(w, site, prepared) { state ->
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
