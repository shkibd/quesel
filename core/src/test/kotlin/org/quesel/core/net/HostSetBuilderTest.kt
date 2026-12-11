package org.quesel.core.net

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.StringReader
import java.io.StringWriter
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/**
 * Review 3.3 follow-up: the compact builder must produce exactly the bytes the old
 * ByteArray-per-host `HostSet.of` produced, and the streaming output must rebuild the same set.
 */
class HostSetBuilderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val random = Random(20261211)
    private var files = 0

    /** The implementation `HostSet.of` replaced, kept verbatim as the reference. */
    private object OldHostSet {
        fun of(hosts: Iterable<String>): Pair<ByteArray, IntArray> {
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
            return data to starts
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

    /** The serialized form of the reference arrays, including the header and CRC32. */
    private fun serialized(data: ByteArray, starts: IntArray, stamp: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(0x48535431)
            out.writeInt(2)
            val stampBytes = stamp.toByteArray(Charsets.UTF_8)
            out.writeInt(stampBytes.size)
            out.write(stampBytes)
            val crc = CRC32()
            val offset = ByteArray(4)
            for (value in starts) {
                offset[0] = (value ushr 24).toByte()
                offset[1] = (value ushr 16).toByte()
                offset[2] = (value ushr 8).toByte()
                offset[3] = value.toByte()
                crc.update(offset)
            }
            crc.update(data)
            out.writeInt(crc.value.toInt())
            out.writeInt(starts.size - 1)
            out.writeInt(data.size)
            for (value in starts) out.writeInt(value)
            out.write(data)
        }
        return bytes.toByteArray()
    }

    private fun bytesOf(set: HostSet, stamp: String): ByteArray {
        val file = folder.newFile("set-${files++}.bin")
        set.write(file, stamp)
        return file.readBytes()
    }

    private fun assertSameAsOld(hosts: List<String>, label: String) {
        val (data, starts) = OldHostSet.of(hosts)
        val set = HostSet.of(hosts)
        assertArrayEquals(label, serialized(data, starts, "stamp"), bytesOf(set, "stamp"))
        assertEquals("$label size", starts.size - 1, set.size)
        assertEquals("$label contents", hosts.filter { it.isNotEmpty() }.toSet(), set.toSet())
    }

    /** The lookup [org.quesel.ui.Blocklist] did against its String set. */
    private fun oldBlocks(hosts: Set<String>, query: String): Boolean {
        var host = query.lowercase()
        while (true) {
            if (host in hosts) return true
            val dot = host.indexOf('.')
            if (dot < 0 || host.indexOf('.', dot + 1) < 0) return false
            host = host.substring(dot + 1)
        }
    }

    @Test
    fun builderMatchesTheOldOfOnFixedAndRandomHosts() {
        val fixed = listOf(
            "ads.example.com", "ads.example.co", "a.ads.example.com", "example.com",
            "b.example.com", "example.com.evil", "example.co", "xexample.com",
            "münchen.example", "straße.example", "日本.example", "xn--bcher-kva.example",
            "_dmarc.example.com", "a-b.example.com", "a_b.example.com", "𐐨.example",
            "trailing.example.", "UPPER.example", "z.example", "z.example", "",
        )
        assertSameAsOld(fixed, "fixed")
        repeat(4) { round ->
            assertSameAsOld(randomHosts(2000), "random $round")
        }
    }

    @Test
    fun builderBlocksExactlyLikeTheOldStringSet() {
        val hosts = randomHosts(1500)
        val set = HostSet.of(hosts)
        val reference = hosts.filter { it.isNotEmpty() }.toSet()
        val probes = ArrayList<String>()
        for (host in reference) {
            probes.add(host)
            probes.add(host.uppercase())
            probes.add("sub.$host")
            probes.add("deep.sub.$host")
            probes.add(host.substringAfter('.'))
            probes.add("$host.")
            probes.add(".$host")
            probes.add("not$host")
            probes.add("$host.evil")
        }
        repeat(2000) { probes.add(host()) }
        for (probe in probes) {
            assertEquals("probe '$probe'", oldBlocks(reference, probe), set.matches(probe.lowercase()))
        }
    }

    @Test
    fun writeHostsRoundTripsThroughTheStreamingParser() {
        val hosts = ArrayList<String>()
        repeat(500) {
            val host = validHost()
            hosts.add(host)
            if (it % 7 == 0) hosts.add(host)
        }
        val first = HostSet.of(hosts)
        val writer = StringWriter()
        first.writeHosts(writer)
        val text = writer.toString()
        val lines = text.split('\n').dropLast(1)
        assertEquals(first.size, lines.size)
        assertTrue(lines.none { it.isEmpty() })

        val seen = ArrayList<String>()
        first.forEachHost { seen.add(it) }
        assertEquals(lines, seen)

        val builder = HostSet.builder()
        BlocklistParser.parse(StringReader(text)) { builder.add(it) }
        val second = builder.build()
        assertEquals(first.size, second.size)
        assertEquals(first.toSet(), second.toSet())
        assertArrayEquals(bytesOf(first, "round"), bytesOf(second, "round"))
    }

    @Test
    fun unpairedSurrogatesEncodeLikeTheOldOf() {
        val hosts = listOf("a\uD800b.example", "\uDC00.example", "x\uD83D.example", "normal.example")
        val (data, starts) = OldHostSet.of(hosts)
        assertArrayEquals(serialized(data, starts, "s"), bytesOf(HostSet.of(hosts), "s"))
    }

    @Test
    fun threeHundredThousandHostsBuildInLogarithmicTime() {
        val builder = HostSet.builder()
        for (index in 0 until 300_000) {
            builder.add("ads$index.tracker${index % 1000}.example")
        }
        val start = System.nanoTime()
        val set = builder.build()
        val millis = (System.nanoTime() - start) / 1_000_000
        assertEquals(300_000, set.size)
        assertTrue(set.matches("deep.ads299999.tracker999.example"))
        assertFalse(set.matches("ads299999.tracker999.example.evil"))
        println("300k hosts: builder build=$millis ms")
        assertTrue("build took $millis ms", millis < 20_000)
    }

    private fun randomHosts(count: Int): List<String> {
        val hosts = ArrayList<String>(count + 20)
        repeat(count) {
            when (random.nextInt(12)) {
                0 -> hosts.add("")
                1 -> {
                    val host = host()
                    hosts.add(host)
                    hosts.add(host)
                }
                2 -> hosts.add(host().uppercase())
                3 -> hosts.add(host().substringAfter('.'))
                4 -> hosts.add(host() + ".")
                else -> hosts.add(host())
            }
        }
        hosts.addAll(
            listOf(
                "ads.example.com", "ads.example.co", "a.ads.example.com", "example.com",
                "b.example.com", "example.com.evil", "example.co", "xexample.com",
                "münchen.example", "straße.example", "日本.example", "xn--bcher-kva.example",
                "_dmarc.example.com", "a-b.example.com", "a_b.example.com", "𐐨.example",
            ),
        )
        return hosts
    }

    private fun label(): String {
        val length = 1 + random.nextInt(8)
        return buildString {
            repeat(length) { append("abcXYZ019_-éß日本語".random(random)) }
        }
    }

    /** A host the blocklist parser itself accepts, so writeHosts output parses back as-is. */
    private fun validHost(): String {
        val labels = (0 until 2 + random.nextInt(3)).map { label() }.toMutableList()
        if (labels.last().all { it.isDigit() }) labels[labels.size - 1] = "a${labels.last()}"
        return labels.joinToString(".").lowercase()
    }

    private fun host(): String {
        val labels = 2 + random.nextInt(3)
        return (0 until labels).joinToString(".") { label() }
    }
}
