package org.quesel.core.ocr

/**
 * Decides which recognised lines are real text. Icons, textures and rows of round app icons
 * come back as short or ring-shaped "text" with middling confidence; real reads score higher.
 */
object ReadFilter {
    /** Below this a line is dropped outright. */
    const val MIN_CONFIDENCE = 0.5f

    /** At or above this even a short or ring-only line is trusted. */
    const val SURE_CONFIDENCE = 0.85f

    // Glyphs a recogniser reads for round icons (a dock of app icons read as "00000").
    private const val RINGS = "0oO°º○◯"

    fun keep(text: String, confidence: Float): Boolean {
        if (confidence < MIN_CONFIDENCE) return false
        if (confidence >= SURE_CONFIDENCE) return true
        val t = text.trim()
        return t.length > 2 && !ringsOnly(t)
    }

    /** True when the line has only ring-shaped glyphs (spaces between them allowed). */
    fun ringsOnly(text: String): Boolean =
        text.any { it in RINGS } && text.all { it in RINGS || it.isWhitespace() }
}
