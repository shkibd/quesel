package org.quesel.ui

import android.graphics.Rect
import android.text.format.Formatter
import android.widget.LinearLayout
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.Prefs
import org.quesel.core.net.AiChatOrder
import org.quesel.net.Engines
import org.quesel.net.Net
import java.util.concurrent.CancellationException

/** The AI chat providers in the user's order: the web chat sites and the custom endpoints. */
object ChatProviders {
    fun order(): List<String> = AiChatOrder.resolve(Prefs.chatOrder, AiEndpoints.usable.map { it.id })

    fun label(id: String): String = when (id) {
        AiChatOrder.DUCKAI -> "Duck.ai"
        AiChatOrder.BRAVE -> "Ask Brave"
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
 * selection to that one only.
 */
class AiChat(
    private val lens: LensActivity,
    private val results: LinearLayout,
    private val pick: (String) -> Unit,
    private val encode: (Rect) -> ByteArray,
    private val record: (provider: String, prompt: String, rects: List<Rect>) -> Unit,
) {
    fun open(endpoint: AiEndpoint, rects: List<Rect>, question: String,
             watch: List<SelectionAreas.Area> = emptyList()) {
        val prompt = if (rects.size > 1) "These ${rects.size} images are separate selected areas of the same screen. $question" else question
        val sent0 = Net.sent.get()
        show(AiChatOrder.endpointId(endpoint.id))
        lens.workGuarded("Asking ${endpoint.name}…", { current ->
            // Separate areas go as separate images in one request.
            val jpegs = rects.map(encode)
            if (!current()) throw CancellationException("AI request superseded")
            Engines.ask(endpoint, AiEndpoints.key(endpoint.id), prompt, jpegs)
        }, watch = watch) { r ->
            r.onSuccess { answer ->
                results.removeAllViews()
                show(AiChatOrder.endpointId(endpoint.id))
                lens.section("Answer")
                lens.status("${endpoint.model} · ${Formatter.formatShortFileSize(lens, Net.sent.get() - sent0)} sent")
                lens.textCard(answer, markdown = true)
                record(endpoint.name, prompt, rects)
            }.onFailure { lens.fail(it) { open(endpoint, rects, question, watch) } }
        }
    }

    private fun show(current: String) = lens.chatPanel(current, ChatProviders.pairs(), pick)
}
