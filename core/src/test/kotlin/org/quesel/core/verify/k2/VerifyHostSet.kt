package org.quesel.core.verify.k2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.quesel.core.net.HostSet
import java.io.File
import java.io.StringWriter
import java.util.Random

/**
 * [HostSet] at 421d694 against the rewritten one: serialized bytes must be identical, a file
 * written by one must be read by the other, and [HostSet.matches] must answer the same.
 */
class VerifyHostSetDifferentialTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeHosts(old: V2OldHostSet): String {
        val writer = StringWriter()
        old.writeHosts(writer)
        return writer.toString()
    }

    private fun newWriteHosts(new: HostSet): String {
        val writer = StringWriter()
        new.writeHosts(writer)
        return writer.toString()
    }

    private fun compareBuilt(old: V2OldHostSet, new: HostSet, label: String) {
        assertEquals("$label: size", old.size, new.size)
        assertEquals("$label: toSet order", old.toSet().toList(), new.toSet().toList())
        assertEquals("$label: writeHosts", writeHosts(old), newWriteHosts(new))
        assertEquals("$label: compactBytes", old.compactBytes(), new.compactBytes())
    }

    private fun compareMatches(old: V2OldHostSet, new: HostSet, queries: List<String>, label: String) {
        for (query in queries) {
            val expected = old.matches(query)
            val actual = new.matches(query)
            assertEquals("$label: matches(${query.replace("\u0000", "\\0")})", expected, actual)
        }
    }

    private fun roundTrip(hosts: List<String>, stamp: String, label: String, queries: List<String>) {
        val old = V2OldHostSet.of(hosts)
        val new = HostSet.of(hosts)
        compareBuilt(old, new, label)
        compareMatches(old, new, queries, label)
        val oldFile = tmp.newFile("old-$label.bin")
        val newFile = tmp.newFile("new-$label.bin")
        old.write(oldFile, stamp)
        new.write(newFile, stamp)
        val oldBytes = oldFile.readBytes()
        val newBytes = newFile.readBytes()
        assertArrayEquals("$label: serialized bytes", oldBytes, newBytes)

        val newReadsOld = HostSet.read(oldFile, stamp)
        assertNotNull("$label: new cannot read the old file", newReadsOld)
        compareBuilt(old, checkNotNull(newReadsOld), "$label: new reads old")
        val oldReadsNew = V2OldHostSet.read(newFile, stamp)
        assertNotNull("$label: old cannot read the new file", oldReadsNew)
        compareBuilt(checkNotNull(oldReadsNew), new, "$label: old reads new")
        compareMatches(checkNotNull(oldReadsNew), checkNotNull(newReadsOld), queries, "$label: cross-read")
    }

    private fun hostQueries(hosts: List<String>, random: Random): List<String> {
        val queries = ArrayList<String>()
        queries += ""
        queries += "example.com"
        for (host in hosts.take(6)) {
            queries += host
            queries += "sub.$host"
            queries += "$host.extra"
            queries += host.uppercase()
            queries += ".$host"
            val dot = host.indexOf('.')
            if (dot >= 0) queries += host.substring(dot + 1)
        }
        repeat(8) {
            val host = if (hosts.isEmpty()) "query.example" else "probe${random.nextInt(50)}.${hosts[random.nextInt(hosts.size)]}"
            queries += host
        }
        return queries
    }

    @Test
    fun handPickedHostSets() {
        val sets = listOf(
            emptyList(),
            listOf("example.com"),
            listOf("example.com", "a.example.com", "b.a.example.com", "other.org"),
            listOf("example.com", "example.com", "", "example.com"),
            listOf("bücher.de", "例え.jp", "😀.example", "xn--bcher-kva.de"),
            listOf("EXAMPLE.COM", "example.com.", ".example.com", "..", "", " ", "a..b"),
            listOf(String(charArrayOf('a', '.', '\uD800')), String(charArrayOf('a', '.', '\uDC00'))),
            listOf("a", "a.b", "a.b.c", "a.b.c.d", "b.c.d", "c.d", "d"),
            listOf("x".repeat(1000) + ".example"),
        )
        for ((index, hosts) in sets.withIndex()) {
            roundTrip(hosts, "stämp-$index ✓", "hand $index", hostQueries(hosts, Random(index.toLong())))
        }
    }

    @Test
    fun builderDropsEmptyAndDuplicateHostsTheSameWay() {
        val input = listOf("b.example", "", "a.example", "b.example", "c.example", "a.example")
        val oldBuilder = V2OldHostSet.builder()
        val newBuilder = HostSet.builder()
        for (host in input) {
            oldBuilder.add(host)
            newBuilder.add(host)
        }
        val old = oldBuilder.build()
        val new = newBuilder.build()
        compareBuilt(old, new, "builder")
        compareMatches(old, new, listOf("a.example", "b.example", "c.example", "z.example"), "builder")
    }

    private val labelChars = "abcdefghijklmnopqrstuvwxyz0123456789-".toCharArray()

    private fun randomLabel(random: Random): String {
        val length = 1 + random.nextInt(10)
        val sb = StringBuilder(length)
        repeat(length) { sb.append(labelChars[random.nextInt(labelChars.size)]) }
        return sb.toString()
    }

    private fun randomHost(random: Random): String {
        return when (random.nextInt(12)) {
            0 -> ""
            1 -> "bücher.${randomLabel(random)}"
            2 -> "例え.${randomLabel(random)}"
            3 -> "😀${randomLabel(random)}.example"
            4 -> String(charArrayOf(randomLabel(random)[0], '.', '\uD800'))
            5 -> "${randomLabel(random)}.${randomLabel(random)}."
            else -> {
                val labels = 1 + random.nextInt(4)
                (0 until labels).joinToString(".") { randomLabel(random) }
            }
        }
    }

    @Test
    fun seededRandomHostSetsMatchOld() {
        val random = Random(2026121215L)
        val stamps = listOf("", "stamp", "stämp ✓", "\u0000\u0001", "a".repeat(10_000))
        var nonEmpty = 0
        repeat(120) { index ->
            val hosts = List(random.nextInt(30)) { randomHost(random) }
            val queries = hostQueries(hosts, random)
            val stamp = stamps[index % stamps.size]
            roundTrip(hosts, stamp, "random $index", queries)
            if (hosts.isNotEmpty()) nonEmpty++
        }
        assertTrue("only $nonEmpty random sets had hosts", nonEmpty > 100)
    }

    @Test
    fun randomQueriesAgainstRandomSets() {
        val random = Random(2026121216L)
        repeat(100) { index ->
            val hosts = List(1 + random.nextInt(40)) { randomHost(random) }
            val old = V2OldHostSet.of(hosts)
            val new = HostSet.of(hosts)
            val queries = List(100) {
                when (random.nextInt(6)) {
                    0 -> randomHost(random)
                    1 -> randomHost(random).uppercase()
                    2 -> "sub.${hosts[random.nextInt(hosts.size)]}"
                    3 -> hosts[random.nextInt(hosts.size)].substringAfter('.', "")
                    4 -> String(charArrayOf(randomHost(random).firstOrNull() ?: 'a', '.', '\uDC00'))
                    else -> randomHost(random) + ".probe"
                }
            }
            compareMatches(old, new, queries, "random queries $index")
        }
    }

    @Test
    fun stampMismatchAndMissingFileReturnNull() {
        val oldFile = tmp.newFile("stamp-old.bin")
        val newFile = tmp.newFile("stamp-new.bin")
        val old = V2OldHostSet.of(listOf("a.example", "b.example"))
        val new = HostSet.of(listOf("a.example", "b.example"))
        old.write(oldFile, "right")
        new.write(newFile, "right")
        assertEquals(V2OldHostSet.read(oldFile, "wrong"), null)
        assertEquals(HostSet.read(newFile, "wrong"), null)
        assertEquals(V2OldHostSet.read(File(tmp.root, "missing.bin"), "right"), null)
        assertEquals(HostSet.read(File(tmp.root, "missing.bin"), "right"), null)

        val limit = 1 shl 20
        val atLimit = "s".repeat(limit)
        val largeOld = tmp.newFile("large-stamp-old.bin")
        val largeNew = tmp.newFile("large-stamp-new.bin")
        old.write(largeOld, atLimit)
        new.write(largeNew, atLimit)
        assertArrayEquals("stamp at the read limit", largeOld.readBytes(), largeNew.readBytes())
        assertNotNull(HostSet.read(largeOld, atLimit))
        assertNotNull(V2OldHostSet.read(largeNew, atLimit))
        val overLimit = "s".repeat(limit + 1)
        val overOld = tmp.newFile("over-stamp-old.bin")
        val overNew = tmp.newFile("over-stamp-new.bin")
        old.write(overOld, overLimit)
        new.write(overNew, overLimit)
        assertArrayEquals("stamp over the read limit", overOld.readBytes(), overNew.readBytes())
        assertEquals(null, HostSet.read(overOld, overLimit))
        assertEquals(null, V2OldHostSet.read(overNew, overLimit))
    }

    @Test
    fun corruptAndMutatedFilesBehaveTheSame() {
        val source = tmp.newFile("source.bin")
        V2OldHostSet.of(listOf("a.example", "b.example", "c.example", "bücher.de", "例え.jp"))
            .write(source, "stamp")
        val bytes = source.readBytes()
        val random = Random(2026121217L)
        for (index in 0 until 80) {
            val mutated = when (index % 4) {
                0 -> bytes.copyOf(random.nextInt(bytes.size))
                1 -> bytes.copyOf().also { it[random.nextInt(it.size)] = it[random.nextInt(it.size)].inc() }
                2 -> bytes + ByteArray(1 + random.nextInt(16)) { random.nextInt().toByte() }
                else -> {
                    val copy = bytes.copyOf()
                    repeat(1 + random.nextInt(4)) { copy[random.nextInt(copy.size)] = random.nextInt().toByte() }
                    copy
                }
            }
            val oldFile = tmp.newFile("mut-old-$index.bin").apply { writeBytes(mutated) }
            val newFile = tmp.newFile("mut-new-$index.bin").apply { writeBytes(mutated) }
            val oldRead = V2OldHostSet.read(oldFile, "stamp")
            val newRead = HostSet.read(newFile, "stamp")
            if (oldRead == null) {
                assertEquals("mutated $index: new read a corrupt file", null, newRead)
            } else {
                assertNotNull("mutated $index: new rejected a file old accepted", newRead)
                compareBuilt(oldRead, checkNotNull(newRead), "mutated $index")
            }
        }
    }
}
