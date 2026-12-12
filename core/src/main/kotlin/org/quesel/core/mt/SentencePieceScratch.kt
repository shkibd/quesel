package org.quesel.core.mt

/**
 * Viterbi working arrays for one [SentencePiece.encode] call. A cached translator is shared by
 * concurrent translations, so the scratch belongs to the call, not to the model instance.
 */
internal class SentencePieceScratch {
    var best = FloatArray(0)
    var previous = IntArray(0)
    var chosenPiece = IntArray(0)
    var reversed = IntArray(0)

    /** Sizes the arrays for [length] code units and marks every position unreachable. */
    fun reset(length: Int) {
        val slots = length + 1
        if (best.size < slots) {
            best = FloatArray(slots)
            previous = IntArray(slots)
            chosenPiece = IntArray(slots)
        }
        if (reversed.size < length) reversed = IntArray(length)
        java.util.Arrays.fill(best, 0, slots, Float.NEGATIVE_INFINITY)
    }
}
