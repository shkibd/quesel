package org.quesel.core.net

/**
 * Whether a text may be translated with another language's model than the one it was read as.
 * Languages that resemble each other are confused (Polish read as Slovak or Czech), and then the
 * other model is the right one. Spanish in a German model comes out as nonsense, though, and that
 * is worse than leaving it as it is and saying what is missing.
 */
object OtherModel {
    /** [letters] of a text for which the classifier finds each language as likely as in [chances]. */
    fun fits(letters: Int, chances: Map<String, Float>, language: String): Boolean {
        // A word or two are read almost at random.
        if (letters < CAPTION) return true
        val top = chances.values.maxOrNull() ?: return true
        return (chances[language] ?: 0f) >= RESEMBLES * top
    }

    private const val CAPTION = 20
    private const val RESEMBLES = 0.05f
}
