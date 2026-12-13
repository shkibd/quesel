package org.quesel.core.ui

/**
 * The overlay blocks of one translation run, one slot per block in reading order. A block that
 * arrives twice (a fallback engine after a partial failure) replaces the earlier one; the shown
 * set is every slot that has arrived. Keeping the slots here makes one list for the whole run,
 * however many per-frame snapshots were drawn before it.
 */
class OverlaySlots<T : Any>(private val count: Int) {
    private val slots = arrayOfNulls<Any?>(count)

    /** Stores [block] at [index]; a repeated index replaces the earlier block. */
    fun put(index: Int, block: T) { slots[index] = block }

    /** Empties every slot: the blocks of a failed attempt are taken back. */
    fun clear() = slots.fill(null)

    /** Whether any block has arrived yet. */
    fun any(): Boolean = slots.any { it != null }

    /** The blocks that have arrived, in reading order. */
    fun snapshot(): List<T> {
        val out = ArrayList<T>(slots.size)
        for (slot in slots) {
            if (slot != null) {
                @Suppress("UNCHECKED_CAST")
                out += slot as T
            }
        }
        return out
    }
}
