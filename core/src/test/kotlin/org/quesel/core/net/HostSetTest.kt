package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Review 5.3: the compact host set must block exactly what the old String set blocked. */
class HostSetTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val random = Random(20261209)

    private fun label(): String {
        val length = 1 + random.nextInt(8)
        return buildString { repeat(length) { append("abcXYZ019_-".random(random)) } }
    }

    private fun host(): String {
        val labels = 2 + random.nextInt(3)
        return (0 until labels).joinToString(".") { label() }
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
    fun matchesLikeTheOldStringSetLookup() {
        val hosts = HashSet<String>()
        repeat(3000) { hosts.add(host()) }
        val set = HostSet.of(hosts)
        assertEquals(hosts.size, set.size)
        val probes = ArrayList<String>()
        for (host in hosts) {
            probes.add(host)
            probes.add(host.uppercase())
            probes.add("sub.$host")
            probes.add("deep.sub.$host")
            probes.add(host.substringAfter('.'))
            probes.add("$host.")
            probes.add(".${host}")
            probes.add("unrelated.example")
        }
        repeat(2000) { probes.add(host()) }
        for (probe in probes) {
            assertEquals("old/new disagree for '$probe'", oldBlocks(hosts, probe), set.matches(probe.lowercase()))
        }
    }

    @Test
    fun parserOutputBlocksLikeTheOldParserAndSet() {
        val text = """
            # hosts
            0.0.0.0 ads.example.com
            0.0.0.0 tracker.example.org # tail
            plain.example.net
            ||adblock.example.com^
            ||broken.example.com
            @@||exception.example.com^
            example.com##.banner
            0.0.0.0 localhost
            0.0.0.0 1.2.3.4
            _dmarc.example.com
            xn--bcher-kva.example
        """.trimIndent()
        val set = BlocklistParser.parse(text)
        val compact = HostSet.of(set)
        assertEquals(set.size, compact.size)
        for (query in listOf(
            "ads.example.com", "x.ads.example.com", "a.b.ads.example.com", "notads.example.com",
            "tracker.example.org", "example.org", "plain.example.net", "www.plain.example.net",
            "adblock.example.com", "broken.example.com", "exception.example.com", "localhost",
            "1.2.3.4", "_dmarc.example.com", "sub._dmarc.example.com", "xn--bcher-kva.example",
            "example.com", "com", "", "ads.example.com.", ".ads.example.com",
        )) {
            assertEquals("query '$query'", oldBlocks(set, query), compact.matches(query.lowercase()))
        }
    }

    @Test
    fun serializedFormRoundTripsAndRejectsStaleOrTruncatedCaches() {
        val hosts = HashSet<String>()
        repeat(500) { hosts.add(host()) }
        val set = HostSet.of(hosts)
        val file = folder.newFile("hosts.bin")
        set.write(file, "lists-v1")
        val loaded = HostSet.read(file, "lists-v1")
        assertTrue(loaded != null)
        assertEquals(set.size, loaded?.size)
        assertEquals(set.toSet(), loaded?.toSet())
        for (host in hosts) assertTrue(loaded?.matches(host) == true)
        assertNull("a changed list set must rebuild the cache", HostSet.read(file, "lists-v2"))
        val bytes = file.readBytes()
        file.writeBytes(bytes.copyOf(bytes.size - 7))
        assertNull("a truncated cache must be ignored", HostSet.read(file, "lists-v1"))
    }

    @Test
    fun twoHundredThousandHostsCompileAndLoad() {
        val text = StringBuilder(200_000 * 30)
        for (index in 0 until 200_000) text.append("0.0.0.0 ads").append(index).append(".tracker").append(index % 1000).append(".example\n")
        val raw = text.toString()
        val beforeSet = usedHeap()
        val parseStart = System.nanoTime()
        val parsed = BlocklistParser.parse(raw)
        val parseNanos = System.nanoTime() - parseStart
        val setHeap = usedHeap() - beforeSet
        assertEquals(200_000, parsed.size)

        val compileStart = System.nanoTime()
        val set = HostSet.of(parsed)
        val compileNanos = System.nanoTime() - compileStart
        assertEquals(200_000, set.size)
        assertTrue(set.matches("ads123.tracker123.example"))
        assertTrue(set.matches("deep.ads123.tracker123.example"))
        assertFalse(set.matches("notads123.tracker123.example"))

        val file = folder.newFile("large.bin")
        set.write(file, "large")
        val readStart = System.nanoTime()
        val loaded = HostSet.read(file, "large")
        val readNanos = System.nanoTime() - readStart
        assertTrue(loaded != null)
        assertEquals(200_000, loaded?.size)
        assertTrue(loaded?.matches("a.b.ads199999.tracker999.example") == true)

        // Measured on this desktop; quoted in the review report. The HashSet heap number is a GC
        // estimate (good to a few hundred KiB); the compact size is exact.
        println(
            "200k hosts: parse=${parseNanos / 1_000_000} ms setHeap=${setHeap / 1024} KiB " +
                "compile=${compileNanos / 1_000_000} ms compact=${set.compactBytes() / 1024} KiB " +
                "read=${readNanos / 1_000_000} ms file=${file.length() / 1024} KiB",
        )
    }

    private fun usedHeap(): Long {
        repeat(3) {
            System.gc()
            Thread.sleep(20)
        }
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    @Test
    fun longStampRoundTripsWithoutTheWriteUtfLimit() {
        val set = HostSet.of(listOf("ads.example.com"))
        val file = folder.newFile("long-stamp.bin")
        val stamp = "url:".repeat(20_000) + "end"
        set.write(file, stamp)
        val loaded = HostSet.read(file, stamp)
        assertTrue(loaded != null)
        assertEquals(1, loaded?.size)
        assertNull("a changed long stamp must rebuild", HostSet.read(file, stamp + "x"))
    }

    @Test
    fun duplicateNamesCollapse() {
        val set = HostSet.of(listOf("ads.example.com", "ads.example.com", "tracker.example.com"))
        assertEquals(2, set.size)
        assertEquals(setOf("ads.example.com", "tracker.example.com"), set.toSet())
    }

    @Test
    fun unicodePunycodeAndParentLookupsMatchTheOldStringSet() {
        val hosts = linkedSetOf(
            "bücher.example", "例え.テスト", "xn--bcher-kva.example", "münchen.de", "😀.example",
            "a😀b.example", "мир.example", "straße.de", "b.example", "a.b.example",
            "c.a.b.example", "z.example", "m.example",
        )
        val set = HostSet.of(hosts)
        assertEquals(hosts.size, set.size)
        val probes = ArrayList<String>()
        for (host in hosts) {
            probes.add(host)
            probes.add(host.uppercase())
            probes.add("sub.$host")
            probes.add("deep.sub.$host")
            probes.add("q.z.$host")
            var parent = host
            while (true) {
                val dot = parent.indexOf('.')
                if (dot < 0) break
                parent = parent.substring(dot + 1)
                probes.add(parent)
            }
        }
        probes.addAll(listOf("BÜCHER.EXAMPLE", "bücher.example.", ".bücher.example", "xn--bcher-kva.example", "例え.テスト", "not.テスト"))
        for (probe in probes) {
            assertEquals("old/new disagree for '$probe'", oldBlocks(hosts, probe), set.matches(probe.lowercase()))
        }
    }

    @Test
    fun capacityGrowthNeverWraps() {
        assertEquals(1024, HostSet.grownCapacity(1024, 1024L))
        assertEquals(1536, HostSet.grownCapacity(1024, 1025L))
        assertEquals(Int.MAX_VALUE, HostSet.grownCapacity(Int.MAX_VALUE - 10, Int.MAX_VALUE.toLong() + 1))
        assertEquals(1 shl 30, HostSet.grownCapacity(1 shl 30, (1 shl 30).toLong()))
    }

    @Test
    fun readRejectsAHeaderThatClaimsMoreBytesThanTheFileHas() {
        val set = HostSet.of((0 until 300).map { "host$it.example.com" })
        val file = folder.newFile("oversized-header.bin")
        set.write(file, "s")
        // count at 4+4+4+1+4, length right after it; both claim the whole file, which cannot
        // also hold the offset table the old checks would allocate from.
        val bytes = file.readBytes()
        val countOffset = 4 + 4 + 4 + 1 + 4
        java.nio.ByteBuffer.wrap(bytes)
            .putInt(countOffset, bytes.size)
            .putInt(countOffset + 4, bytes.size)
        file.writeBytes(bytes)
        assertNull(HostSet.read(file, "s"))
    }
}
