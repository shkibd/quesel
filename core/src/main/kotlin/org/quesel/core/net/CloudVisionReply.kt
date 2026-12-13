package org.quesel.core.net

/**
 * The shape check of a Cloud Vision `TEXT_DETECTION` answer before it goes into the answer
 * cache. A per-image error or unreadable JSON must be requested again later; an answer without
 * text is a valid result (an empty image is not a failure), and an empty or missing `responses`
 * list is not, exactly as the app parser treats them.
 *
 * [check] is the verdict-only view of [CloudVisionRead.parse]'s one walk, so the check and the
 * parse cannot disagree.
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
        fun check(json: String): CloudVisionReply = when (val answer = CloudVisionRead.parse(json)) {
            is CloudVisionRead.Text -> Valid
            CloudVisionRead.Empty -> Empty
            is CloudVisionRead.Malformed -> Malformed(answer.reason)
            is CloudVisionRead.ImageError -> ImageError(answer.message)
        }
    }
}
