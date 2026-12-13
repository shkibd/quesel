package org.quesel.ui

import android.graphics.Rect
import android.text.format.Formatter
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.AiChatOrder
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.ui.lens.ResultsRenderer

/** The AI chat providers in the user's order: the web chat sites and the custom endpoints. */
object ChatProviders {
    fun order(): List<String> = AiChatOrder.resolve(Prefs.chatOrder, AiEndpoints.usable.map { it.id })

    fun label(id: String): String = when (id) {
        AiChatOrder.DUCKAI -> App.instance.getString(R.string.set_duck_ai)
        AiChatOrder.BRAVE -> App.instance.getString(R.string.set_ask_brave)
        else -> AiChatOrder.endpoint(id)?.let { AiEndpoints.get(it)?.name } ?: id
    }

    /** The endpoint behind an `ai:` provider id, when it can answer. */
    fun endpoint(id: String): AiEndpoint? =
        AiChatOrder.endpoint(id)?.let { AiEndpoints.get(it) }?.takeIf { it.model.isNotEmpty() }

    fun pairs(): List<Pair<String, String>> = order().map { it to label(it) }

    fun first(): String = order().first()
}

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
    private val run: (label: String, task: (isCurrent: () -> Boolean) -> String,
                      watch: List<SelectionAreas.Area>, done: (Result<String>) -> Unit) -> Unit,
    private val encode: (Rect) -> ByteArray,
    private val record: (provider: String, prompt: String, rects: List<Rect>) -> Unit,
    private val fail: (Throwable, retry: () -> Unit) -> Unit,
) {
    fun open(endpoint: AiEndpoint, rects: List<Rect>, question: String,
             watch: List<SelectionAreas.Area> = emptyList()) {
        val prompt = if (rects.size > 1) "These ${rects.size} images are separate selected areas of the same screen. $question" else question
        val id = endpoint.id
        val sentBytes = AtomicLong() // counted on the request's thread: other requests do not count
        show(AiChatOrder.endpointId(endpoint.id))
        run(renderer.context.getString(R.string.set_asking, endpoint.name), { current ->
            // Separate areas go as separate images in one request.
            val jpegs = rects.map(encode)
            if (!current()) throw CancellationException("AI request superseded")
            val s0 = Net.sentByThisThread() // the key below is read only on a cache miss
            try { Engines.ask(endpoint, { AiEndpoints.key(endpoint) }, prompt, jpegs) } finally { sentBytes.set(Net.sentByThisThread() - s0) }
        }, watch) { r ->
            r.onSuccess { answer ->
                renderer.clear()
                show(AiChatOrder.endpointId(endpoint.id))
                renderer.section(renderer.context.getString(R.string.set_answer))
                renderer.status(renderer.context.getString(R.string.set_status_sent, endpoint.model, Formatter.formatShortFileSize(renderer.context, sentBytes.get())))
                renderer.textCard(answer, markdown = true)
                record(endpoint.name, prompt, rects)
            }.onFailure { fail(it) {
                // The endpoint may have been edited or deleted while the answer ran: resolve it
                // again, and say so when it is gone.
                val current = AiEndpoints.get(id)
                if (current != null) {
                    open(current, rects, question, watch)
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
