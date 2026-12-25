package org.quesel.ui

import android.graphics.Rect
import android.text.format.Formatter
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.R
import org.quesel.core.net.AiChatOrder
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.ui.lens.ResultsRenderer

/**
 * The AI chat panel for a custom endpoint. Such an endpoint has no page to show, so the answer
 * is a Markdown card; the provider row stays above it, and picking another provider sends the
 * selection to that one only. It gets the renderer, the guarded-work runner and the panel's chat
 * row as narrow collaborators, not the whole activity.
 */
class AiChat(
    private val renderer: ResultsRenderer,
    private val chatPanel: (current: String, providers: List<Pair<String, String>>, pick: (String) -> Unit) -> Unit,
    private val pick: (String) -> Unit,
    private val run: (label: String, task: (org.quesel.net.Cancellation) -> String,
                      watch: List<SelectionAreas.Area>, done: (Result<String>) -> Unit) -> Unit,
    private val encode: (Rect) -> ByteArray,
    private val record: (provider: String, prompt: String, rects: List<Rect>) -> Unit,
    private val fail: (Throwable, retry: () -> Unit) -> Unit,
    private val currentAreas: () -> List<SelectionAreas.Area> = { emptyList() },
    private val wholeRect: () -> Rect? = { null },
) {
    fun open(endpoint: AiEndpoint, rects: List<Rect>, question: String,
             watch: List<SelectionAreas.Area> = emptyList(), whole: Boolean = false) {
        val prompt = if (rects.size > 1) "These ${rects.size} images are separate selected areas of the same screen. $question" else question
        val id = endpoint.id
        val sentBytes = AtomicLong() // counted on the request's thread: other requests do not count
        show(AiChatOrder.endpointId(endpoint.id))
        run(renderer.context.getString(R.string.set_asking, endpoint.name), { ticket ->
            // Separate areas go as separate images in one request; a stale request encodes nothing.
            val jpegs = ArrayList<ByteArray>(rects.size)
            for (rect in rects) {
                if (ticket.isCancelled()) throw CancellationException("AI request superseded")
                val jpeg = encode(rect)
                if (ticket.isCancelled()) throw CancellationException("AI request superseded")
                jpegs += jpeg
            }
            if (ticket.isCancelled()) throw CancellationException("AI request superseded")
            // The key is read only on a cache miss, after the cache key took the key revision.
            Net.countSent(sentBytes) { Engines.ask(endpoint, { AiEndpoints.key(endpoint) }, prompt, jpegs, cancellation = ticket) }
        }, watch) { r ->
            r.onSuccess { answer ->
                renderer.clear()
                show(AiChatOrder.endpointId(endpoint.id))
                renderer.section(renderer.context.getString(R.string.set_answer))
                renderer.answered(renderer.context.getString(R.string.set_status_sent, endpoint.model, Formatter.formatShortFileSize(renderer.context, sentBytes.get())))
                renderer.textCard(answer, markdown = true)
                record(endpoint.name, prompt, rects)
            }.onFailure { fail(it) {
                // The endpoint may have been edited or deleted while the answer ran: resolve it
                // again, and say so when it is gone.
                val current = AiEndpoints.get(id)
                if (current != null) {
                    // Rebuild the scope from what is enabled now, never from the failed request's
                    // captured rectangles: a toggled-off or resized area must not be resent.
                    val areas = currentAreas()
                    val next = if (whole) listOfNotNull(wholeRect()) else areas.map { Rect(it.rect) }
                    if (next.isNotEmpty()) open(current, next, question, if (whole) watch else areas, whole)
                } else {
                    // No retry action: the endpoint is gone, so a retry could only fail again.
                    renderer.clear()
                    renderer.card(renderer.context.getString(R.string.net_no_ai_endpoint), null, null)
                }
            } }
        }
    }

    private fun show(current: String) = chatPanel(current, ChatProviders.pairs(), pick)
}
