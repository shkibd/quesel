package org.quesel.core.net

import org.quesel.core.json.MiniJson

/**
 * The shape check of a Cloud Vision `TEXT_DETECTION` answer before it goes into the answer
 * cache. A per-image error or unreadable JSON must be requested again later; an answer without
 * text is a valid result (an empty image is not a failure), and an empty or missing `responses`
 * list is not, exactly as the app parser treats them.
 *
 * The walk mirrors every place where the app's `CloudVisionParser.parse` throws, so a cached
 * answer is one that parser accepts.
 */
sealed class CloudVisionReply {
    /** A complete answer, with or without recognised text. */
    object Valid : CloudVisionReply()

    /** No `responses` list, or an empty one: the provider did not answer the one image sent. */
    object Empty : CloudVisionReply()

    /** The JSON, or the shape the parser walks, is not what a Vision answer looks like. */
    data class Malformed(val reason: String) : CloudVisionReply()

    /** The provider answered with a per-image [error] instead of annotations. */
    data class ImageError(val message: String) : CloudVisionReply()

    companion object {
        fun check(json: String): CloudVisionReply {
            val root = try {
                MiniJson.parse(json)
            } catch (e: IllegalArgumentException) {
                // Malformed JSON is the expected failure the check exists for.
                return Malformed(e.message ?: "not JSON")
            }
            val body = root as? Map<*, *> ?: return Malformed("not a JSON object")
            val responses = body["responses"] as? List<*> ?: return Empty
            if (responses.isEmpty()) return Empty
            val response = responses[0] as? Map<*, *> ?: return Malformed("a response is not an object")
            (response["error"] as? Map<*, *>)?.let { error ->
                return ImageError(error["message"]?.toString().orEmpty())
            }
            val pages = (response["fullTextAnnotation"] as? Map<*, *>)?.get("pages") as? List<*> ?: return Valid
            for (page in pages) {
                val blocks = page as? Map<*, *> ?: return Malformed("a page is not an object")
                for (block in blocks["blocks"] as? List<*> ?: continue) {
                    val paragraphs = block as? Map<*, *> ?: return Malformed("a block is not an object")
                    for (paragraph in paragraphs["paragraphs"] as? List<*> ?: continue) {
                        val words = paragraph as? Map<*, *> ?: return Malformed("a paragraph is not an object")
                        for (word in words["words"] as? List<*> ?: continue) {
                            val symbols = word as? Map<*, *> ?: return Malformed("a word is not an object")
                            // A word without symbols still has its box read by the parser.
                            for (symbol in symbols["symbols"] as? List<*> ?: emptyList<Any?>()) {
                                if (symbol !is Map<*, *>) return Malformed("a symbol is not an object")
                            }
                            val vertices = ((word["boundingBox"] as? Map<*, *>)?.get("vertices") as? List<*>)
                            if (vertices != null && vertices.size == 4) {
                                for (vertex in vertices) {
                                    if (vertex !is Map<*, *>) return Malformed("a vertex is not an object")
                                }
                            }
                        }
                    }
                }
            }
            return Valid
        }
    }
}
