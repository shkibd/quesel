package org.quesel.core.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.StringWriter
import kotlin.random.Random

/**
 * Verifies HostSet.of, HostSet.Builder and the new forEachHost/writeHosts/read against the
 * HostSet at HEAD~1, whose of()/write()/matches() are copied below verbatim (renamed).
 */
class VerifyHostBuilderTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** Verbatim copy of HostSet at HEAD~1 (read and toSet omitted, unused here), renamed. */
    private class OldHostSet private constructor(
        private val data: ByteArray,
        private val starts: IntArray,
    ) {
        val size: Int get() = starts.size - 1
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
                e < entryEnd -> 1
                q > start -> -1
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
        companion object {
            private const val MAGIC = 0x48535431
            private const val VERSION = 2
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
            fun of(hosts: Iterable<String>): OldHostSet {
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
                return OldHostSet(data, starts)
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

    private fun bytesOf(set: HostSet): ByteArray {
        val file = folder.newFile()
        set.write(file, STAMP)
        return file.readBytes()
    }

    private fun bytesOf(set: OldHostSet): ByteArray {
        val file = folder.newFile()
        set.write(file, STAMP)
        return file.readBytes()
    }

    private fun assertMatches(label: String, old: OldHostSet, new: HostSet, hosts: List<String>) {
        fun same(probe: CharSequence) {
            assertEquals("$label: matches '$probe'", old.matches(probe), new.matches(probe))
        }
        for (host in hosts) {
            if (host.isEmpty()) continue
            same(host)
            same("sub.$host")
            same("deep.sub.$host")
            same("$host.")
            same(".$host")
            var parent = host
            while (true) {
                val dot = parent.indexOf('.')
                if (dot < 0) break
                parent = parent.substring(dot + 1)
                same(parent)
            }
        }
        val random = Random(20261211)
        repeat(500) { same("miss${random.nextInt(1_000_000)}.example") }
    }

    private fun assertSame(label: String, hosts: List<String>) {
        val old = OldHostSet.of(hosts)
        val viaOf = HostSet.of(hosts)
        val builder = HostSet.builder()
        for (host in hosts) builder.add(host)
        val viaBuilder = builder.build()
        assertEquals("$label: size (of)", old.size, viaOf.size)
        assertEquals("$label: size (builder)", old.size, viaBuilder.size)
        assertArrayEquals("$label: write (of)", bytesOf(old), bytesOf(viaOf))
        assertArrayEquals("$label: write (builder)", bytesOf(old), bytesOf(viaBuilder))
        assertEquals("$label: toSet (of/builder)", viaOf.toSet(), viaBuilder.toSet())
        assertMatches(label, old, viaOf, hosts)
        assertMatches(label, old, viaBuilder, hosts)
    }

    private fun randomHosts(seed: Int, count: Int): List<String> {
        val random = Random(seed)
        val labels = listOf("ads", "track", "cdn", "example", "www", "api", "mail", "img", "static", "x", "y")
        val tlds = listOf("com", "net", "de", "jp", "io", "example")
        return List(count) {
            buildString {
                append(labels[random.nextInt(labels.size)])
                repeat(1 + random.nextInt(2)) { append('.').append(labels[random.nextInt(labels.size)]) }
                if (random.nextInt(20) == 0) append(random.nextInt(1000))
                append('.').append(tlds[random.nextInt(tlds.size)])
            }
        }
    }

    @Test
    fun builderAndOfMatchTheOldSet() {
        assertSame("empty", emptyList())
        assertSame("only empty", listOf("", "", ""))
        assertSame("one host", listOf("example.com"))
        assertSame("duplicates", listOf("example.com", "example.com", "a.example", "example.com", "a.example"))
        assertSame(
            "reversal prefixes",
            listOf("abc", "xabc", "abcx", "bc", "c", "abc.def", "def.abc", "www.example.com", "example.com", "com.example")
        )
        assertSame("case preserved", listOf("EXAMPLE.COM", "Example.Org", "example.com"))
        assertSame("non-ascii", listOf("bücher.example", "例え.jp", "münchen.de", "Ω.example", "мир.example", "straße.de"))
        assertSame("supplementary", listOf("😀.example", "𐍈.example.com", "a😀b.example", "😀😀.example"))
        assertSame("lone surrogates", listOf("\uD800.example", "\uDC00.example", "a\uD800b.example", "\uD800", "\uDC00", "\uD800.example", "?.example"))
        assertSame("seed 1", randomHosts(1, 2000))
        assertSame("seed 2", randomHosts(2, 5000))
        assertSame("seed 3", randomHosts(3, 5000))
        assertSame("seed 4 (200k)", randomHosts(4, 200_000))
    }

    /**
     * Chosen behaviour: an unpaired surrogate is stored as '?' per code point. The old code
     * reversed into a String first and could join an adjacent low+high lone pair into U+10000;
     * the parser never produces such names, so the builder keeps two '?' bytes.
     */
    @Test
    fun unpairedSurrogateStoresTwoQuestionMarks() {
        val lone = "\uDC00\uD800"
        val set = HostSet.of(listOf(lone))
        assertEquals("one entry", 1, set.size)
        assertEquals("stored as two question marks", setOf("??"), set.toSet())
        val bytes = bytesOf(set)
        assertArrayEquals("data bytes", byteArrayOf(0x3F, 0x3F), bytes.copyOfRange(bytes.size - 2, bytes.size))
    }

    /** The old encoding collided with the valid U+10000 pair; the chosen encoding keeps two entries. */
    @Test
    fun unpairedSurrogatePairStaysTwoEntries() {
        val hosts = listOf("\uDC00\uD800", "\uD800\uDC00")
        val set = HostSet.of(hosts)
        assertEquals("two entries", 2, set.size)
        assertEquals("one question-mark entry and one valid pair", setOf("??", "\uD800\uDC00"), set.toSet())
    }

    /** The lone pair is not the joined U+10000, so a query for that code point does not match it. */
    @Test
    fun unpairedSurrogateDoesNotMatchTheJoinedCodePoint() {
        val lone = "\uDC00\uD800"
        val query = "\uD800\uDC00"
        val set = HostSet.of(listOf(lone))
        assertFalse("a lone pair is not the joined code point", set.matches(query))
        assertTrue("the stored question marks match", set.matches("??"))
    }

    @Test
    fun builderReuseDoesNotCorruptBuiltSets() {
        val builder = HostSet.builder()
        builder.add("a.example")
        builder.add("b.example")
        val first = builder.build()
        val firstBytes = bytesOf(first)
        assertEquals(2, first.size)

        builder.add("c.example")
        builder.add("a.example")
        val second = builder.build()
        assertArrayEquals("first set unchanged", firstBytes, bytesOf(first))
        assertEquals("first size unchanged", 2, first.size)
        assertEquals("second set size", 3, second.size)
        assertArrayEquals(
            "second set bytes",
            bytesOf(OldHostSet.of(listOf("a.example", "b.example", "c.example"))),
            bytesOf(second)
        )

        val third = builder.build()
        assertArrayEquals("build twice", bytesOf(second), bytesOf(third))
        assertEquals("build twice size", second.size, third.size)
    }

    @Test
    fun forEachHostAndWriteHosts() {
        val hosts = listOf("example.com", "www.example.com", "bücher.example", "a.b", "b.a", "x.y.z")
        val set = HostSet.of(hosts)
        val seen = ArrayList<String>()
        set.forEachHost { seen.add(it) }
        assertEquals("every host once", set.size, seen.size)
        assertEquals("no duplicate emitted", seen.size, seen.toSet().size)
        assertEquals("same hosts", set.toSet(), seen.toSet())

        val writer = StringWriter()
        set.writeHosts(writer)
        val text = writer.toString()
        assertEquals("one line per host", set.size, text.count { it == '\n' })
        val reparsed = VerifyOldHostList.parse(text)
        assertEquals("written text parses back", set.toSet(), reparsed)
        assertArrayEquals("old parse and of rebuild the same bytes", bytesOf(OldHostSet.of(reparsed)), bytesOf(set))
    }

    @Test
    fun readAcceptsTheOldFormatAndRoundTrips() {
        val hosts = listOf("example.com", "www.example.com", "bücher.example", "😀.example", "a.b")
        val expected = HostSet.of(hosts)

        val oldFile = folder.newFile()
        OldHostSet.of(hosts).write(oldFile, STAMP)
        val fromOld = checkNotNull(HostSet.read(oldFile, STAMP))
        assertEquals("old file size", expected.size, fromOld.size)
        assertEquals("old file hosts", expected.toSet(), fromOld.toSet())
        assertArrayEquals("old file bytes", bytesOf(OldHostSet.of(hosts)), bytesOf(fromOld))
        assertNull("wrong stamp", HostSet.read(oldFile, "other-stamp"))

        val newFile = folder.newFile()
        expected.write(newFile, STAMP)
        val read = checkNotNull(HostSet.read(newFile, STAMP))
        assertEquals("new file size", expected.size, read.size)
        assertEquals("new file hosts", expected.toSet(), read.toSet())
        assertArrayEquals("new file bytes", bytesOf(expected), bytesOf(read))
    }

    private companion object {
        const val STAMP = "verify-hosts-stamp"
    }
}
