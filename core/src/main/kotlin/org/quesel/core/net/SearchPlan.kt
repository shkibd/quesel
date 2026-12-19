package org.quesel.core.net

/**
 * What the overlay's search field sends when it is submitted. The decision lives here so the
 * field's hint and the submitted search cannot disagree.
 */
sealed interface SearchPlan {
    /** A web search: the typed words, with the selected text when [includesSelection]. */
    data class Text(
        val provider: String,
        val includesSelection: Boolean,
        val includesWords: Boolean,
    ) : SearchPlan

    /**
     * A reverse image search of the selected image. [withWords] is true when words were typed
     * and the provider can refine its search with them.
     */
    data class Image(val provider: String, val withWords: Boolean) : SearchPlan

    /** The route is decided, but its network feature is off, offline or unmetered-only now. */
    data class Blocked(val image: Boolean, val offline: Boolean) : SearchPlan

    /** The chosen image or text provider still needs its address/setup before it can run. */
    data class NotConfigured(val image: Boolean, val provider: String) : SearchPlan

    data object None : SearchPlan

    companion object {
        /**
         * [selection]: the overlay has a selected area; [selectionText]: the text read from it,
         * when the read finished; [words]: what is typed in the search field. [imageConfigured],
         * [textConfigured] say whether the chosen provider has what it needs; [textAllowed] and
         * [offline] apply to the text route (the image route already folds its own policy into
         * [imageAllowed]).
         */
        fun resolve(selection: Boolean, selectionText: String?, words: String, imageAllowed: Boolean,
                    imageProvider: String, textProvider: String, textAllowed: Boolean = true,
                    imageConfigured: Boolean = true, textConfigured: Boolean = true, offline: Boolean = false): SearchPlan {
            val typed = words.trim()
            if (selection && typed.isNotEmpty() && imageAllowed) {
                if (!imageConfigured) return NotConfigured(image = true, provider = imageProvider)
                return Image(imageProvider, withWords = ImageProvider.of(imageProvider)?.queryParam != null)
            }
            val text = {
                when {
                    !textAllowed -> Blocked(image = false, offline = offline)
                    !textConfigured -> NotConfigured(image = false, provider = textProvider)
                    else -> Text(textProvider, includesSelection = selection && selectionText != null, includesWords = typed.isNotEmpty())
                }
            }
            if (typed.isNotEmpty()) return text()
            if (selection && selectionText?.isNotBlank() == true) {
                val plan = text()
                return if (plan is Text) plan.copy(includesSelection = true, includesWords = false) else plan
            }
            return None
        }
    }
}
