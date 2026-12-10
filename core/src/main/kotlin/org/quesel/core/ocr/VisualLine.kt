package org.quesel.core.ocr

/**
 * Tracks one visual line while the accessibility reader appends the per-character boxes of a
 * text node, and decides where the line wraps. The line's scripts decide its direction: Arabic
 * and Hebrew characters advance leftwards, so a wrapped right-to-left line starts at the right
 * edge, while a left-to-right line starts at the left edge.
 *
 * A change of script is a bidi run boundary, not a line break: the reader cannot tell a run
 * boundary from a wrap by geometry alone, so only characters that continue the current run are
 * checked horizontally; a wrap to a line of another script is found by the vertical check.
 */
class VisualLine {
    enum class Direction { NEUTRAL, LTR, RTL }

    private var direction = Direction.NEUTRAL
    private var lastLeft = 0f
    private var lastRight = 0f

    /** Forgets the current line; call whenever the reader starts a new line for another reason. */
    fun reset() {
        direction = Direction.NEUTRAL
        lastLeft = 0f
        lastRight = 0f
    }

    /**
     * Whether the box of [codePoint] starts a new visual line after the characters remembered so
     * far. [lineTop] and [lineBottom] are the bounds of those characters.
     */
    fun startsNewLine(
        codePoint: Int,
        lineTop: Float,
        lineBottom: Float,
        nextLeft: Float,
        nextTop: Float,
        nextRight: Float,
        nextBottom: Float,
    ): Boolean {
        val centerY = (nextTop + nextBottom) * 0.5f
        if (centerY < lineTop || centerY > lineBottom) return true
        val next = direction(codePoint)
        val height = nextBottom - nextTop
        // No strong character yet: the first one decides the line's direction, so judge the gap
        // before it with that direction. A digit/punctuation prefix of a right-to-left line must
        // not be split by the old rightward rule.
        if (direction == Direction.NEUTRAL) {
            return if (next == Direction.RTL) nextRight > lastLeft + height
            else nextLeft < lastRight - height
        }
        // Within one run the characters advance one way; a jump back by more than the character
        // height means the next line's first character, not the next character.
        if (next == Direction.NEUTRAL || next == direction) {
            return if (direction == Direction.RTL) nextRight > lastLeft + height
            else nextLeft < lastRight - height
        }
        return false
    }

    fun startsNewLine(
        ch: Char,
        lineTop: Float,
        lineBottom: Float,
        nextLeft: Float,
        nextTop: Float,
        nextRight: Float,
        nextBottom: Float,
    ): Boolean = startsNewLine(ch.code, lineTop, lineBottom, nextLeft, nextTop, nextRight, nextBottom)

    /** Records a code point that was placed on the current line. */
    fun remember(codePoint: Int, left: Float, right: Float) {
        val next = direction(codePoint)
        if (next != Direction.NEUTRAL) direction = next
        lastLeft = left
        lastRight = right
    }

    fun remember(ch: Char, left: Float, right: Float) = remember(ch.code, left, right)

    companion object {
        /** The strong script direction of [codePoint]; digits, spaces and punctuation are neutral. */
        fun direction(codePoint: Int): Direction = when (Character.getDirectionality(codePoint)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> Direction.LTR
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> Direction.RTL
            else -> Direction.NEUTRAL
        }

        /** BMP convenience overload; supplementary planes need [direction] with a code point. */
        fun direction(ch: Char): Direction = direction(ch.code)
    }
}
