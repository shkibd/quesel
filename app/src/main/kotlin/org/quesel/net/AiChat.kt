package org.quesel.net

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.core.net.Feature
import org.quesel.AiEndpoint
import org.quesel.App
import org.quesel.R
import java.io.IOException

/** One OpenAI-compatible chat completion; also the cloud AI translation engine. */
object AiChat {
    /** Works with OpenAI, OpenRouter, Ollama, llama.cpp, vLLM... */
    fun ask(endpoint: AiEndpoint, key: String?, prompt: String, jpegs: List<ByteArray>, feature: Feature = Feature.AI): String {
        if (endpoint.url.isEmpty() || endpoint.model.isEmpty()) throw IOException(App.instance.getString(R.string.net_no_ai_endpoint))
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
        for (jpeg in jpegs) content.put(JSONObject().put("type", "image_url").put("image_url",
            JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP))))
        val body = JSONObject().put("model", endpoint.model)
        if (reasoningModel(endpoint.model)) {
            // o1/o3/o4/gpt-5 style: max_tokens is rejected and temperature must stay at its default.
            // The budget includes the model's thinking, so it is larger than a plain chat answer.
            body.put("max_completion_tokens", 4096)
        } else {
            body.put("max_tokens", 2048).put("temperature", 0.2)
        }
        body.put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val bearer = key?.takeIf { it.isNotBlank() }
        // A key never travels unencrypted, whatever an imported settings file says.
        if (bearer != null && !endpoint.url.startsWith("https://", ignoreCase = true))
            throw IOException(App.instance.getString(R.string.net_ai_plain_http))
        val headers = bearer?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
        // The body carries the base64 images: serialise it once and reuse the bytes for the
        // cache hash and the request instead of building two multi-MB copies.
        val bodyBytes = body.toString().toByteArray()
        val cacheKey = "ai:${endpoint.url}:${endpoint.model}:$feature:" + Net.sha256(bodyBytes)
        return Net.cached(cacheKey) {
            val r = Net.request(feature, "${endpoint.url}/chat/completions", "POST", headers,
                bodyBytes, "application/json", 2 shl 20)
            if (r.code != 200) throw IOException(App.instance.getString(R.string.net_ai_http_error, r.code, r.text.take(200)))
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
            if (choice.optString("finish_reason") == "length") App.instance.getString(R.string.net_ai_cut_off, text) else text
        }
    }

    /**
     * Whether [model] is an OpenAI reasoning family that needs max_completion_tokens and rejects
     * a fixed temperature. OpenRouter-style "openai/o1" prefixes are ignored.
     */
    internal fun reasoningModel(model: String): Boolean {
        val m = model.lowercase().substringAfterLast('/')
        return m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") || m.startsWith("gpt-5")
    }
}
