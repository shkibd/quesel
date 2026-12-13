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

    data object None : SearchPlan

    companion object {
        /**
         * [selection]: the overlay has a selected area; [selectionText]: the text read from it,
         * when the read finished; [words]: what is typed in the search field.
         */
        fun resolve(selection: Boolean, selectionText: String?, words: String, imageAllowed: Boolean,
                    imageProvider: String, textProvider: String): SearchPlan {
            val typed = words.trim()
            if (selection && typed.isNotEmpty() && imageAllowed) {
                return Image(imageProvider, withWords = ImageProvider.of(imageProvider)?.queryParam != null)
            }
            if (typed.isNotEmpty()) return Text(textProvider, includesSelection = selection && selectionText != null, includesWords = true)
            if (selection && selectionText?.isNotBlank() == true) return Text(textProvider, includesSelection = true, includesWords = false)
            return None
        }
    }
}
