package org.quesel.core.ocr

/**
 * The accessibility character-box rule: the screen reader discarded a node's boxes when fewer
 * than a third of them were distinct (`boxes.size >= 2 && boxes.distinct().size * 3 < boxes.size`).
 * [add] replaces the take/filter/distinct lists of that expression with a counter that stops as
 * soon as the answer can no longer become true. Two or three letters that share one box count too:
 * a browser gives a short heading the box of its whole row.
 */
class BoxCounter {
    private val seen = HashSet<Any?>()
    private var limit = 0
    private var count = 0
    private var distinct = 0
    private var settled = false

    /** Starts one node's count; at most [limit] boxes can still change the answer. */
    fun reset(limit: Int) {
        this.limit = limit; count = 0; distinct = 0; settled = false; seen.clear()
    }

    fun add(box: Any?) {
        if (settled) return
        count++
        // HashSet equality is what distinct() used; a node's boxes are scanned once, so it is
        // cleared per node rather than allocated per node.
        if (seen.add(box)) distinct++
        if (distinct > 1 && distinct * 3 >= limit) settled = true
    }

    fun mostlyDuplicated(): Boolean = !settled && count >= 2 && (distinct == 1 || distinct * 3 < count)
}
