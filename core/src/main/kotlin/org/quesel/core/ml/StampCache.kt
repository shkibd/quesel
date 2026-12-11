package org.quesel.core.ml

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Answers of "is this file the one pinned with this SHA-256", remembered for one snapshot of the
 * file and its stamp. A snapshot is the path, length and lastModified of both: replacing either
 * file makes the old answer miss, so rebuilding the install snapshot does not read every stamp.
 * One entry per path, so a catalogue update cannot grow the map. Synchronized only for the map;
 * snapshots and stamp reads happen outside the lock.
 */
class StampCache {
    private data class Snapshot(
        val path: String, val length: Long, val modified: Long,
        val stampLength: Long, val stampModified: Long, val hasStamp: Boolean,
    )
    private data class Answer(val snapshot: Snapshot, val expected: String, val value: Boolean)
    private val answers = HashMap<String, Answer>()

    /** The remembered answer, or null when [f] or its [stamp] changed and it must be read. */
    fun lookup(f: File, stamp: File, expected: String): Boolean? {
        val snapshot = snapshot(f, stamp) ?: return null
        synchronized(this) {
            val answer = answers[f.path] ?: return null
            return if (answer.snapshot == snapshot && answer.expected == expected) answer.value else null
        }
    }

    /**
     * Reads [stamp] and remembers whether it holds [expected]. The answer is cached only when the
     * file did not change while it was read; an unreadable stamp is not a match, as before.
     */
    fun answer(f: File, stamp: File, expected: String): Boolean {
        val snapshot = snapshot(f, stamp) ?: return false
        val value = try {
            stamp.readText().trim().equals(expected, true)
        } catch (e: IOException) {
            return false
        }
        synchronized(this) {
            if (snapshot(f, stamp) == snapshot) answers[f.path] = Answer(snapshot, expected, value)
        }
        return value
    }

    fun invalidate(path: String) { synchronized(this) { answers.remove(path) } }

    fun clear() { synchronized(this) { answers.clear() } }

    /** Entries kept, for tests. */
    fun size(): Int = synchronized(this) { answers.size }

    private fun snapshot(f: File, stamp: File): Snapshot? {
        val file = attributes(f) ?: return null
        val s = attributes(stamp)
        return Snapshot(f.path, file.size(), file.lastModifiedTime().toMillis(),
            s?.size() ?: 0, s?.lastModifiedTime()?.toMillis() ?: 0, s != null)
    }

    private fun attributes(f: File): BasicFileAttributes? = try {
        Files.readAttributes(f.toPath(), BasicFileAttributes::class.java)
    } catch (e: IOException) {
        null // absent or unreadable: neither is the pinned file
    }
}
