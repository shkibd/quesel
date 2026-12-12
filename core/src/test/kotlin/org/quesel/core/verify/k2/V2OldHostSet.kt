package org.quesel.core.verify.k2

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.Writer

/**
 * An immutable set of normalized host names, stored reversed and sorted in one UTF-8 array
 * with an offset table so lookups allocate nothing: each suffix down to two labels is
 * binary-searched, keeping the "a host also blocks its subdomains" behaviour.
 */
class V2OldHostSet private constructor(
    private val data: ByteArray,
    private val starts: IntArray,
) {
    /** Number of hosts. */
    val size: Int get() = starts.size - 1

    /** True when [host] or one of its parent domains is stored; [host] must already be lowercase. */
    fun matches(host: CharSequence): Boolean {
        var start = 0
        // A parent's reversed name is a prefix of the child's, so it sorts before the child's
        // insertion point: each search can stop there instead of rescanning the whole set.
        var high = size - 1
        while (start < host.length) {
            val found = findReversed(host, start, host.length, high)
            if (found >= 0) return true
            high = -found - 2
            val dot = indexOfDot(host, start)
            if (dot < 0) return false
            val next = dot + 1
            if (indexOfDot(host, next) < 0) return false
            start = next
        }
        return false
    }

    /** Materializes the hosts; only settings and tests need the strings. */
    fun toSet(): Set<String> {
        val out = LinkedHashSet<String>(size)
        for (index in 0 until size) out.add(reverse(starts[index], starts[index + 1]))
        return out
    }

    /** Passes each host to [action] in the set's stored (reversed-name) order, one at a time. */
    fun forEachHost(action: (String) -> Unit) {
        for (index in 0 until size) action(reverse(starts[index], starts[index + 1]))
    }

    /** Writes one host per line in [forEachHost] order; [out] is not flushed or closed. */
    fun writeHosts(out: Writer) {
        forEachHost {
            out.write(it)
            out.write('\n'.code)
        }
    }

    /**
     * Writes the serialized form. [stamp] identifies the input lists: [read] returns null when
     * the lists changed, so a stale cache is rebuilt instead of applied.
     */
    fun write(file: File, stamp: String) {
        val stampBytes = stamp.toByteArray(Charsets.UTF_8)
        val checksum = checksum(starts, data)
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(stampBytes.size)
            out.write(stampBytes)
            out.writeInt(checksum)
            out.writeInt(size)
            out.writeInt(data.size)
            for (offset in starts) out.writeInt(offset)
            out.write(data)
        }
    }

    /** Bytes retained by the two arrays (used by the review's measurement test). */
    internal fun compactBytes(): Int = data.size + starts.size * Int.SIZE_BYTES

    /** Stored index for the reversed query, or `-(insertionPoint + 1)` when it is absent. */
    private fun findReversed(host: CharSequence, start: Int, end: Int, high: Int): Int {
        var low = 0
        var top = high
        while (low <= top) {
            val middle = (low + top) ushr 1
            val comparison = compare(starts[middle], starts[middle + 1], host, start, end)
            when {
                comparison < 0 -> low = middle + 1
                comparison > 0 -> top = middle - 1
                else -> return middle
            }
        }
        return -(low + 1)
    }

    /** Compares a stored reversed host with reverse([host] from [start] to [end]). */
    private fun compare(entryStart: Int, entryEnd: Int, host: CharSequence, start: Int, end: Int): Int {
        var e = entryStart
        var q = end
        while (e < entryEnd && q > start) {
            val first = data[e].toInt() and 0xFF
            if (first < 0x80) {
                // Both ASCII: a code unit below 0x80 cannot be half of a surrogate pair.
                val queryChar = host[q - 1].code
                if (queryChar < 0x80) {
                    if (first != queryChar) return if (first < queryChar) -1 else 1
                    e++
                    q--
                    continue
                }
            }
            val code: Int
            when {
                first < 0x80 -> { code = first; e++ }
                first and 0xE0 == 0xC0 && e + 1 < entryEnd -> {
                    code = ((first and 0x1F) shl 6) or (data[e + 1].toInt() and 0x3F)
                    e += 2
                }
                first and 0xF0 == 0xE0 && e + 2 < entryEnd -> {
                    code = ((first and 0x0F) shl 12) or
                        ((data[e + 1].toInt() and 0x3F) shl 6) or
                        (data[e + 2].toInt() and 0x3F)
                    e += 3
                }
                first and 0xF8 == 0xF0 && e + 3 < entryEnd -> {
                    code = ((first and 0x07) shl 18) or
                        ((data[e + 1].toInt() and 0x3F) shl 12) or
                        ((data[e + 2].toInt() and 0x3F) shl 6) or
                        (data[e + 3].toInt() and 0x3F)
                    e += 4
                }
                else -> { code = 0xFFFD; e++ }
            }
            val query = Character.codePointBefore(host, q)
            q -= Character.charCount(query)
            if (code != query) return if (code < query) -1 else 1
        }
        return when {
            e < entryEnd -> 1 // the query is a prefix of the entry, so the entry sorts after
            q > start -> -1 // the entry is a shorter prefix of the reversed query
            else -> 0
        }
    }

    private fun indexOfDot(host: CharSequence, from: Int): Int {
        var index = from
        while (index < host.length) {
            if (host[index] == '.') return index
            index++
        }
        return -1
    }

    private fun reverse(from: Int, to: Int): String {
        val reversed = String(data, from, to - from, Charsets.UTF_8)
        val out = StringBuilder(reversed.length)
        var index = reversed.length
        while (index > 0) {
            val codePoint = reversed.codePointBefore(index)
            index -= Character.charCount(codePoint)
            out.appendCodePoint(codePoint)
        }
        return out.toString()
    }

    /**
     * Accumulates hosts as reversed UTF-8 in one growable byte array and builds the set with one
     * permutation sort: no per-host ByteArray list, no boxed index list, so a large list costs a
     * small multiple of the final set instead of one object per host.
     */
    class Builder {
        private var data = ByteArray(INITIAL_BYTES)
        private var dataSize = 0
        private var starts = IntArray(INITIAL_ENTRIES + 1)
        private var count = 0

        /** Adds [host]; empty names are ignored and duplicates are dropped by [build]. */
        fun add(host: String) {
            if (host.isEmpty()) return
            ensureData(host.length * 3)
            val neededStarts = count + 2
            if (neededStarts > starts.size) starts = starts.copyOf(grownCapacity(starts.size, neededStarts.toLong()))
            appendReversed(host)
            count++
            starts[count] = dataSize
        }

        /** Sorts, drops duplicates and returns the compact immutable set. */
        fun build(): V2OldHostSet {
            if (count == 0) return V2OldHostSet(ByteArray(0), IntArray(1))
            val order = IntArray(count) { it }
            sort(order)
            var unique = 0
            var bytes = 0
            var previous = -1
            for (entry in order) {
                if (previous >= 0 && compare(previous, entry) == 0) continue
                unique++
                bytes += starts[entry + 1] - starts[entry]
                previous = entry
            }
            val out = ByteArray(bytes)
            val outStarts = IntArray(unique + 1)
            var at = 0
            var index = 0
            previous = -1
            for (entry in order) {
                if (previous >= 0 && compare(previous, entry) == 0) continue
                outStarts[index++] = at
                val length = starts[entry + 1] - starts[entry]
                System.arraycopy(data, starts[entry], out, at, length)
                at += length
                previous = entry
            }
            outStarts[unique] = at
            return V2OldHostSet(out, outStarts)
        }

        private fun appendReversed(host: String) {
            var index = host.length
            while (index > 0) {
                val codePoint = Character.codePointBefore(host, index)
                index -= Character.charCount(codePoint)
                appendCodePoint(codePoint)
            }
        }

        private fun appendCodePoint(codePoint: Int) {
            when {
                codePoint < 0x80 -> appendByte(codePoint)
                codePoint < 0x800 -> {
                    appendByte(0xC0 or (codePoint ushr 6))
                    appendByte(0x80 or (codePoint and 0x3F))
                }
                // A lone surrogate is stored as '?', one byte each; the parser never produces
                // such names. Well-formed names encode identically to the old of(); the old code
                // could accidentally join two adjacent lone surrogates into one valid pair.
                codePoint in 0xD800..0xDFFF -> appendByte('?'.code)
                codePoint < 0x10000 -> {
                    appendByte(0xE0 or (codePoint ushr 12))
                    appendByte(0x80 or ((codePoint ushr 6) and 0x3F))
                    appendByte(0x80 or (codePoint and 0x3F))
                }
                else -> {
                    appendByte(0xF0 or (codePoint ushr 18))
                    appendByte(0x80 or ((codePoint ushr 12) and 0x3F))
                    appendByte(0x80 or ((codePoint ushr 6) and 0x3F))
                    appendByte(0x80 or (codePoint and 0x3F))
                }
            }
        }

        private fun appendByte(value: Int) {
            data[dataSize++] = value.toByte()
        }

        /** Bottom-up merge sort of the entry permutation: O(n log n), no boxing. */
        private fun sort(order: IntArray) {
            if (order.size < 2) return
            var from = order
            var to = IntArray(order.size)
            var width = 1
            while (width < order.size) {
                var low = 0
                while (low < order.size) {
                    val middle = minOf(low + width, order.size)
                    val high = minOf(low + width + width, order.size)
                    merge(from, to, low, middle, high)
                    low = high
                }
                val swap = from
                from = to
                to = swap
                width = width shl 1
            }
            if (from !== order) System.arraycopy(from, 0, order, 0, order.size)
        }

        private fun merge(from: IntArray, to: IntArray, low: Int, middle: Int, high: Int) {
            var left = low
            var right = middle
            var out = low
            while (left < middle && right < high) {
                to[out++] = if (compare(from[left], from[right]) <= 0) from[left++] else from[right++]
            }
            while (left < middle) to[out++] = from[left++]
            while (right < high) to[out++] = from[right++]
        }

        /** Unsigned lexicographic comparison of two reversed-name slices. */
        private fun compare(a: Int, b: Int): Int {
            var left = starts[a]
            var right = starts[b]
            val leftEnd = starts[a + 1]
            val rightEnd = starts[b + 1]
            while (left < leftEnd && right < rightEnd) {
                val first = data[left].toInt() and 0xFF
                val second = data[right].toInt() and 0xFF
                if (first != second) return first - second
                left++
                right++
            }
            return (leftEnd - starts[a]) - (rightEnd - starts[b])
        }

        private fun ensureData(extra: Int) {
            // Long arithmetic: the sum and the 1.5x growth could otherwise wrap at multi-GB sizes.
            val needed = dataSize.toLong() + extra.toLong()
            if (needed > data.size) data = data.copyOf(grownCapacity(data.size, needed))
        }

        private companion object {
            const val INITIAL_BYTES = 1024
            const val INITIAL_ENTRIES = 256
        }
    }

    companion object {
        private const val MAGIC = 0x48535431
        private const val VERSION = 2
        /** The app's stamp is a few KB of file names at most; reject a corrupt header asking for more. */
        private const val MAX_STAMP = 1 shl 20

        /** CRC32 over the offset table and host bytes exactly as stored, so corruption anywhere is caught. */
        private fun checksum(starts: IntArray, data: ByteArray): Int {
            val crc = java.util.zip.CRC32()
            val bytes = ByteArray(4)
            for (offset in starts) {
                bytes[0] = (offset ushr 24).toByte()
                bytes[1] = (offset ushr 16).toByte()
                bytes[2] = (offset ushr 8).toByte()
                bytes[3] = offset.toByte()
                crc.update(bytes)
            }
            crc.update(data)
            return crc.value.toInt()
        }

        /** Builds the set from already normalized host names; duplicates and empty names are dropped. */
        fun of(hosts: Iterable<String>): V2OldHostSet {
            val builder = Builder()
            for (host in hosts) builder.add(host)
            return builder.build()
        }

        /** A builder for hosts arriving one at a time, e.g. from [BlocklistParser.parse]. */
        fun builder(): Builder = Builder()

        /** The next capacity for [needed] bytes/entries (1.5x growth), never wrapped negative. */
        internal fun grownCapacity(capacity: Int, needed: Long): Int {
            var result = capacity
            while (result.toLong() < needed) {
                val grown = result + (result shr 1)
                if (grown <= result) return needed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                result = grown
            }
            return result
        }

        /** Reads a cache written by [write]; null when it is missing, stale, corrupt or another version. */
        fun read(file: File, stamp: String): V2OldHostSet? {
            if (!file.isFile) return null
            return try {
                DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                    if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                    // A length-prefixed UTF-8 stamp has no 64 KB writeUTF limit; cap the read so a
                    // corrupt header cannot request a huge allocation.
                    val stampLength = input.readInt()
                    if (stampLength < 0 || stampLength > MAX_STAMP || stampLength.toLong() > file.length()) return null
                    val stampBytes = ByteArray(stampLength)
                    input.readFully(stampBytes)
                    if (String(stampBytes, Charsets.UTF_8) != stamp) return null
                    val checksum = input.readInt()
                    val count = input.readInt()
                    val length = input.readInt()
                    if (count < 0 || length < 0 || count > length || length.toLong() > file.length() ||
                        (count.toLong() + 1) * Int.SIZE_BYTES + length > file.length()) return null
                    val starts = IntArray(count + 1)
                    for (i in starts.indices) starts[i] = input.readInt()
                    if (starts[0] != 0 || starts[count] != length) return null
                    for (i in 1..count) if (starts[i] < starts[i - 1]) return null
                    val data = ByteArray(length)
                    input.readFully(data)
                    if (checksum(starts, data) != checksum) return null
                    V2OldHostSet(data, starts)
                }
            } catch (e: Exception) {
                // A cache from another version, a partial write or a corrupt file is expected to
                // fail here; the caller rebuilds it from the lists, so nothing is lost.
                null
            }
        }
    }
}
