package org.quesel.core.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * An immutable, compact set of normalized host names. Entries are stored reversed label by
 * label ("com.example.ads" for "ads.example.com") and sorted in one flat UTF-8 byte array with
 * an offset table, so the strings do not live on the Java heap as individual objects. A lookup
 * allocates nothing and binary-searches each suffix that the old `h in set` loop tried (the host
 * and every parent domain down to two labels), which keeps the "a host also blocks its
 * subdomains" behaviour.
 */
class HostSet private constructor(
    private val data: ByteArray,
    private val starts: IntArray,
) {
    /** Number of hosts. */
    val size: Int get() = starts.size - 1

    /** True when [host] or one of its parent domains is stored; [host] must already be lowercase. */
    fun matches(host: CharSequence): Boolean {
        var start = 0
        while (start < host.length) {
            if (containsReversed(host, start, host.length)) return true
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

    private fun containsReversed(host: CharSequence, start: Int, end: Int): Boolean {
        var low = 0
        var high = size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val comparison = compare(starts[middle], starts[middle + 1], host, start, end)
            when {
                comparison < 0 -> low = middle + 1
                comparison > 0 -> high = middle - 1
                else -> return true
            }
        }
        return false
    }

    /** Compares a stored reversed host with reverse([host] from [start] to [end]). */
    private fun compare(entryStart: Int, entryEnd: Int, host: CharSequence, start: Int, end: Int): Int {
        var e = entryStart
        var q = end
        while (e < entryEnd && q > start) {
            val first = data[e].toInt() and 0xFF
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
        fun of(hosts: Iterable<String>): HostSet {
            val encoded = ArrayList<ByteArray>()
            for (host in hosts) {
                if (host.isEmpty()) continue
                encoded.add(reversedUtf8(host))
            }
            encoded.sortWith { a, b -> compareBytes(a, b) }
            var count = 0
            var bytes = 0
            var previous: ByteArray? = null
            for (entry in encoded) {
                if (previous != null && compareBytes(previous, entry) == 0) continue
                count++
                bytes += entry.size
                previous = entry
            }
            val starts = IntArray(count + 1)
            val data = ByteArray(bytes)
            var at = 0
            var index = 0
            previous = null
            for (entry in encoded) {
                if (previous != null && compareBytes(previous, entry) == 0) continue
                starts[index++] = at
                System.arraycopy(entry, 0, data, at, entry.size)
                at += entry.size
                previous = entry
            }
            starts[count] = bytes
            return HostSet(data, starts)
        }

        /** Reads a cache written by [write]; null when it is missing, stale, corrupt or another version. */
        fun read(file: File, stamp: String): HostSet? {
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
                    if (count < 0 || length < 0 || count > length || length.toLong() > file.length()) return null
                    val starts = IntArray(count + 1)
                    for (i in starts.indices) starts[i] = input.readInt()
                    if (starts[0] != 0 || starts[count] != length) return null
                    for (i in 1..count) if (starts[i] < starts[i - 1]) return null
                    val data = ByteArray(length)
                    input.readFully(data)
                    if (checksum(starts, data) != checksum) return null
                    HostSet(data, starts)
                }
            } catch (e: Exception) {
                // A cache from another version, a partial write or a corrupt file is expected to
                // fail here; the caller rebuilds it from the lists, so nothing is lost.
                null
            }
        }

        private fun reversedUtf8(host: String): ByteArray {
            val out = StringBuilder(host.length)
            var index = host.length
            while (index > 0) {
                val codePoint = host.codePointBefore(index)
                index -= Character.charCount(codePoint)
                out.appendCodePoint(codePoint)
            }
            return out.toString().toByteArray(Charsets.UTF_8)
        }

        private fun compareBytes(a: ByteArray, b: ByteArray): Int {
            val common = minOf(a.size, b.size)
            for (i in 0 until common) {
                val left = a[i].toInt() and 0xFF
                val right = b[i].toInt() and 0xFF
                if (left != right) return left - right
            }
            return a.size - b.size
        }
    }
}
