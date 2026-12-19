package org.quesel.net

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.core.net.Feature
import org.quesel.AiEndpoint
import org.quesel.App
import org.quesel.R
import java.io.IOException
import java.util.concurrent.CancellationException

/** One OpenAI-compatible chat completion; also the cloud AI translation engine. */
object AiChat {
    /**
     * Works with OpenAI, OpenRouter, Ollama, llama.cpp, vLLM... [key] is read only on a cache
     * miss, after the cache key took the key revision: a repeated prompt or image is answered from
     * Net's RAM cache without a Keystore call or the multi-MB Base64/JSON body. [validate] runs inside the
     * cached computation: a reply it rejects throws and is not stored, so the next try asks the
     * endpoint again instead of replaying it. [cancellation] is checked before the image encoding
     * (before and after each image), the key lookup and the serialization, and again right before
     * transport: a superseded chat pays for none of them and sends nothing.
     */
    fun ask(endpoint: AiEndpoint, key: () -> String?, prompt: String, jpegs: List<ByteArray>,
            feature: Feature = Feature.AI, validate: ((String) -> Unit)? = null,
            cancellation: Cancellation = Cancellation.NONE): String {
        if (endpoint.url.isEmpty() || endpoint.model.isEmpty()) throw IOException(App.instance.getString(R.string.net_no_ai_endpoint))
        if (cancellation.isCancelled()) throw CancellationException("AI request superseded")
        // The key covers the same inputs as the request body (endpoint, model, feature, prompt,
        // image bytes) but is built from the raw parts, never from the Base64 body. The endpoint id
        // and key revision keep two entries for the same server and model (two accounts) apart,
        // and an answer made with an older key from being replayed after the key changed.
        val cacheKey = buildString {
            append("ai:").append(endpoint.id).append(':').append(org.quesel.ApiKeys.revision()).append(':')
            append(endpoint.url).append(':').append(endpoint.model).append(':').append(feature)
            append(':').append(prompt.length)
            for (jpeg in jpegs) append(':').append(jpeg.size)
            append(':').append(Net.sha256(prompt.toByteArray(), *jpegs.toTypedArray()))
        }
        return Net.cached(cacheKey) {
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
            for (jpeg in jpegs) {
                // Base64 of a multi-MB picture is the expensive part: a superseded chat must not
                // pay for the next one.
                if (cancellation.isCancelled()) throw CancellationException("AI request superseded")
                content.put(JSONObject().put("type", "image_url").put("image_url",
                    JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP))))
                if (cancellation.isCancelled()) throw CancellationException("AI request superseded")
            }
            val body = JSONObject().put("model", endpoint.model)
            if (reasoningModel(endpoint.model)) {
                // o1/o3/o4/gpt-5 style: max_tokens is rejected and temperature must stay at its default.
                // The budget includes the model's thinking, so it is larger than a plain chat answer.
                body.put("max_completion_tokens", 4096)
            } else {
                body.put("max_tokens", 2048).put("temperature", 0.2)
            }
            body.put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            // The key read happens after the whole body was built: the work may be superseded now.
            if (cancellation.isCancelled()) throw CancellationException("AI request superseded")
            val bearer = key()?.takeIf { it.isNotBlank() }
            // A key never travels unencrypted, whatever an imported settings file says.
            if (bearer != null && !endpoint.url.startsWith("https://", ignoreCase = true))
                throw IOException(App.instance.getString(R.string.net_ai_plain_http))
            val headers = bearer?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
            // The JSON string and its bytes are the last costly steps before transport.
            val json = body.toString()
            if (cancellation.isCancelled()) throw CancellationException("AI request superseded")
            val bytes = json.toByteArray()
            if (cancellation.isCancelled()) throw CancellationException("AI request superseded")
            val r = Net.request(feature, "${endpoint.url}/chat/completions", "POST", headers,
                bytes, "application/json", 2 shl 20)
            // Only the start of an error body is shown: a huge page must not be decoded for it.
            if (r.code != 200) throw IOException(App.instance.getString(R.string.net_ai_http_error, r.code, String(r.body, 0, minOf(r.body.size, 4096)).take(200)))
            // Reasoning models spend part of the token budget thinking; say so when the answer was cut.
            val choice = JSONObject(r.text).getJSONArray("choices").getJSONObject(0)
            val message = choice.getJSONObject("message")
            // No content (a tool call, a refusal, an empty reply) is a failure, so nothing is cached.
            val text = (if (message.isNull("content")) "" else message.optString("content")).trim()
            if (text.isEmpty()) {
                val refusal = if (message.isNull("refusal")) "" else message.optString("refusal").take(200)
                val finish = choice.optString("finish_reason")
                throw IOException(refusal.ifBlank {
                    if (finish.isBlank()) App.instance.getString(R.string.net_ai_no_answer_no_reason)
                    else App.instance.getString(R.string.net_ai_no_answer, finish)
                })
            }
            // A checker such as the AI translator's reply shape runs on the raw answer, before
            // the cut-off notice wraps it: a rejected answer must not stay in the cache and be
            // replayed on a retry.
            validate?.invoke(text)
            if (choice.optString("finish_reason") == "length") App.instance.getString(R.string.net_ai_cut_off, text) else text
        }
    }

    /**
     * Whether [model] is an OpenAI reasoning family that needs max_completion_tokens and rejects
     * a fixed temperature. OpenRouter-style "openai/o1" prefixes are ignored.
     */
    internal fun reasoningModel(model: String): Boolean = org.quesel.core.net.ReasoningModels.matches(model)
}
