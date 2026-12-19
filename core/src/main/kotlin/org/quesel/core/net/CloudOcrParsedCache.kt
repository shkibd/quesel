package org.quesel.core.net

import org.quesel.core.ocr.TextLine

/**
 * The parsed lines of a cached cloud OCR answer, held only while its raw answer lives in the
 * caller's cache. Pure scheduling: [now] is the clock, [rawDeadline] returns when the raw answer
 * under ([key], [value]) expires (null when it is gone, checked by identity), and [arm] asks the
 * caller's sweep to run at a deadline.
 *
 * A first parse is stored before the raw answer is committed ([putPending]) and scheduled only
 * after that commit ([commit]); a reparse runs after the raw answer exists and schedules from
 * its actual deadline ([putReparsed]).
 */
class CloudOcrParsedCache(
    private val now: () -> Long,
    private val rawDeadline: (String, String) -> Long?,
    private val arm: (Long) -> Unit,
) {
    private class Parse(val key: String, val json: String, val lines: List<TextLine>)

    private var parse: Parse? = null
    /** Counts clears: a parse from an answer fetched or read before a clear is not stored after it. */
    private var generation = 0

    @Synchronized fun generation(): Int = generation

    /** Stores [lines] for an answer that is still being committed; false when a clear happened. */
    fun putPending(key: String, json: String, lines: List<TextLine>, generation: Int): Boolean {
        synchronized(this) {
            if (generation != this.generation) return false
            parse = Parse(key, json, lines)
            return true
        }
    }

    /** The raw answer was committed: arm the sweep from its actual deadline, or drop the parse. */
    fun commit(key: String, json: String): Boolean {
        val p = synchronized(this) { parse }?.takeIf { it.key == key && it.json === json } ?: return false
        return schedule(p)
    }

    /** Stores and arms a reparse of an answer that is already in the raw cache. */
    fun putReparsed(key: String, json: String, lines: List<TextLine>, generation: Int): Boolean {
        val p = Parse(key, json, lines)
        synchronized(this) {
            if (generation != this.generation) return false
            parse = p
        }
        return schedule(p)
    }

    fun get(key: String, json: String): List<TextLine>? {
        val p = synchronized(this) { parse }?.takeIf { it.json === json && it.key == key } ?: return null
        if (deadline(p) == null) {
            drop(p)
            return null
        }
        return p.lines
    }

    /** When [parse]'s raw answer expires, or null after dropping an expired parse. */
    fun dropExpired(): Long? {
        val p = synchronized(this) { parse } ?: return null
        return deadline(p) ?: run { drop(p); null }
    }

    /** Drops the parse now (a clear, a memory trim). */
    @Synchronized fun clear() {
        generation++
        parse = null
    }

    private fun schedule(p: Parse): Boolean {
        val d = deadline(p)
        if (d == null) {
            drop(p)
            return false
        }
        // Only the parse still in the slot keeps the schedule; a newer parse arms its own.
        if (synchronized(this) { parse === p }) arm(d)
        return true
    }

    /** When [p]'s answer leaves the raw cache, or null when it is already gone. */
    private fun deadline(p: Parse): Long? = rawDeadline(p.key, p.json)?.takeIf { it > now() }

    /** Drops [p] unless a newer parse has replaced it meanwhile. */
    @Synchronized private fun drop(p: Parse) {
        if (parse === p) parse = null
    }
}
