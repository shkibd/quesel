package org.quesel.core.net

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 4.3.1: packing offsets into one CRC32.update per call must be byte-identical to the old
 * update per offset, because the checksum is stored in the cache file.
 */
class HostSetChecksumTest {
    /** The old implementation, copied from 421d694 HostSet.checksum. */
    private fun oldChecksum(starts: IntArray, data: ByteArray): Int {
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

    private fun randomStarts(random: Random, count: Int): Pair<IntArray, ByteArray> {
        val starts = IntArray(count)
        for (i in 1 until count) starts[i] = starts[i - 1] + random.nextInt(41)
        val data = ByteArray(starts[count - 1])
        random.nextBytes(data)
        return starts to data
    }

    @Test
    fun matchesTheOldPerOffsetChecksum() {
        assertEquals(oldChecksum(intArrayOf(0), ByteArray(0)), HostSetChecksum.compute(intArrayOf(0), ByteArray(0)))
        assertEquals(oldChecksum(IntArray(0), ByteArray(0)), HostSetChecksum.compute(IntArray(0), ByteArray(0)))
        // Arbitrary offsets exercise every byte of the big-endian encoding, including sign bits.
        val random = Random(20261211)
        repeat(200) { round ->
            val count = 1 + random.nextInt(5) * 350 + random.nextInt(4)
            val starts = IntArray(count) { random.nextInt() }
            val data = ByteArray(random.nextInt(512))
            random.nextBytes(data)
            assertEquals(
                "round $round count=$count",
                oldChecksum(starts, data),
                HostSetChecksum.compute(starts, data),
            )
        }
        // The real shape: monotonic offsets over a larger host table, including exact batch edges.
        for (count in intArrayOf(1, 2, 1023, 1024, 1025, 2048, 20_001)) {
            val (starts, data) = randomStarts(random, count)
            assertEquals("hosts ${count - 1}", oldChecksum(starts, data), HostSetChecksum.compute(starts, data))
        }
    }

    @Test
    fun aWrittenCacheStillLoads() {
        val hosts = (0 until 3000).map { "ads$it.tracker${it % 97}.example" }
        val set = HostSet.of(hosts)
        val file = java.io.File.createTempFile("hostset-checksum", ".bin")
        try {
            set.write(file, "lists")
            val loaded = checkNotNull(HostSet.read(file, "lists")) { "the new checksum must match the stored one" }
            assertEquals(set.toSet(), loaded.toSet())
        } finally {
            file.delete()
        }
    }

    @Test
    fun batchTimingIsPrinted() {
        val random = Random(7)
        val (starts, data) = randomStarts(random, 200_001)
        repeat(3) {
            oldChecksum(starts, data)
            HostSetChecksum.compute(starts, data)
        }
        fun time(block: () -> Int): Long {
            var best = Long.MAX_VALUE
            repeat(5) {
                val start = System.nanoTime()
                repeat(10) { block() }
                best = minOf(best, System.nanoTime() - start)
            }
            return best / 10
        }
        val oldNanos = time { oldChecksum(starts, data) }
        val newNanos = time { HostSetChecksum.compute(starts, data) }
        println("HostSet checksum 200k hosts: old=${oldNanos / 1000}us new=${newNanos / 1000}us (not asserted)")
        assertEquals(oldChecksum(starts, data), HostSetChecksum.compute(starts, data))
    }
}
