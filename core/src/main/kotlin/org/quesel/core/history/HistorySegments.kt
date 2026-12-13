package org.quesel.core.history

import org.quesel.core.io.replaceDurably
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * The history log split into numbered segment files of at most [size] lines (`<seq>.jsonl` in
 * [dir]), so that dropping the oldest entry at the cap, or deleting one entry, rewrites one small
 * segment instead of re-encrypting the whole history (review 6). Lines are opaque here: the
 * caller seals and parses them. Every method throws [IOException] and changes a file only through
 * a durable replace or an append, so a crash leaves each segment old or new, never cut short
 * (an append cut off by a crash costs that one line, which the reader skips).
 */
class HistorySegments(private val dir: File, private val size: Int = SIZE) {
    /** One segment file: its number and its non-blank lines. */
    class Segment(val seq: Long, val lines: List<String>)

    /** Every segment, oldest first. */
    fun read(): List<Segment> = seqs().map { Segment(it, file(it).readLines().filter(String::isNotBlank)) }

    /** Appends [line] to the newest segment, or to a new one when that is full; returns its number. */
    fun append(line: String): Long {
        dir.mkdirs()
        val last = seqs().lastOrNull()
        val seq = if (last != null && lineCount(file(last)) < size) last else (last ?: 0L) + 1
        val f = file(seq)
        // A line cut off by a crash would swallow this one: start a new line after it.
        val lead = if (endsMidLine(f)) "\n" else ""
        f.appendText(lead + line + "\n")
        return seq
    }

    /** Replaces segment [seq] with [lines]; no lines deletes it. */
    fun replace(seq: Long, lines: List<String>) {
        val f = file(seq)
        if (lines.isEmpty()) { if (f.exists() && !f.delete()) throw IOException("cannot delete ${f.name}"); return }
        dir.mkdirs()
        f.replaceDurably(lines.joinToString("") { it + "\n" }.toByteArray())
    }

    /**
     * Replaces every segment with [lines] in full segments, numbered after the current ones (a
     * crash midway leaves old and new segments both readable: duplicates, which the reader drops
     * by id). Then the old ones go.
     */
    fun replaceAll(lines: List<String>) {
        val old = seqs()
        var seq = (old.lastOrNull() ?: 0L) + 1
        for (chunk in lines.chunked(size)) replace(seq++, chunk)
        for (s in old) replace(s, emptyList())
    }

    /** Deletes every segment and temporary file; true when none is left (false when the folder cannot be listed). */
    fun wipe(): Boolean {
        if (!dir.exists()) return true
        val files = dir.listFiles() ?: return false
        return files.map { it.delete() }.all { it }
    }

    /**
     * The segment numbers, oldest first. No folder is an empty history; a folder that cannot be
     * listed (not a directory, no access) is an error, never an empty one: a history read as empty
     * would be rewritten from nothing, and its thumbnails swept as orphans.
     */
    private fun seqs(): List<Long> {
        if (!dir.exists()) return emptyList()
        val names = dir.list() ?: throw IOException("cannot list ${dir.name}")
        return names.mapNotNull { n -> n.removeSuffix(".jsonl").takeIf { it != n }?.toLongOrNull() }.sorted()
    }

    private fun file(seq: Long) = File(dir, "$seq.jsonl")

    private fun lineCount(f: File): Int = if (!f.isFile) 0 else f.readLines().count(String::isNotBlank)

    private fun endsMidLine(f: File): Boolean {
        if (!f.isFile || f.length() == 0L) return false
        return RandomAccessFile(f, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
    }

    companion object {
        /** About 35 kB of sealed lines: what an append at the cap rewrites at most. */
        const val SIZE = 50

        /**
         * To store only the ids in [keep]: each segment of [layout] (number to the ids it holds)
         * that loses one, with the ids it keeps, in order. The others stay as they are.
         */
        fun rewrites(layout: Map<Long, List<Long>>, keep: Set<Long>): Map<Long, List<Long>> =
            layout.filterValues { ids -> !ids.all { it in keep } }.mapValues { (_, ids) -> ids.filter { it in keep } }
    }
}
