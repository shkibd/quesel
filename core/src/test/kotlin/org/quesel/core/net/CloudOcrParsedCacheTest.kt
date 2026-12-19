package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.TextLine

class CloudOcrParsedCacheTest {
    private class Raw(val value: String, val at: Long)

    private var now = 0L
    private var ttlMs = 30 * 60_000L
    private val raw = HashMap<String, Raw>()
    private val armed = ArrayList<Long>()
    private val cache = CloudOcrParsedCache(
        now = { now },
        rawDeadline = { key, value -> raw[key]?.takeIf { it.value === value }?.let { it.at + ttlMs } },
        arm = { armed += it },
    )

    private fun value(label: String) = String(label.toCharArray())
    private fun lines(label: String) = listOf(
        TextLine(label, Quad(floatArrayOf(0f, 1f, 1f, 0f), floatArrayOf(0f, 0f, 1f, 1f)), 1f, floatArrayOf(0.5f))
    )

    @Test
    fun firstInsertSchedulesOnlyAfterCommitFromTheRawDeadline() {
        now = 100_000L
        val json = value("A")
        val line = lines("A")
        raw["A"] = Raw(json, 10_000L)
        assertTrue(cache.putPending("A", json, line, cache.generation()))
        assertTrue("the raw answer is not committed yet", armed.isEmpty())
        assertTrue(cache.commit("A", json))
        assertEquals(listOf(10_000L + 30 * 60_000L), armed)
        assertSame(line.single(), cache.get("A", json)?.single())
    }

    @Test
    fun firstInsertWithoutAStoredRawAnswerDropsTheParse() {
        val json = value("A")
        assertTrue(cache.putPending("A", json, lines("A"), cache.generation()))
        assertFalse(cache.commit("A", json))
        assertTrue(armed.isEmpty())
        assertNull(cache.get("A", json))
        assertNull(cache.dropExpired())
    }

    @Test
    fun reparseAfterShorterRetentionUsesTheRawDeadline() {
        val a = value("A")
        val lineA = lines("A")
        raw["A"] = Raw(a, 0)
        val generation = cache.generation()
        cache.putPending("A", a, lineA, generation)
        cache.commit("A", a)
        assertEquals(30 * 60_000L, armed.last())

        now = 90_000L
        val b = value("B")
        raw["B"] = Raw(b, 90_000L)
        cache.putPending("B", b, lines("B"), generation)
        cache.commit("B", b)
        assertEquals(90_000L + 30 * 60_000L, armed.last())

        now = 120_000L
        ttlMs = 5 * 60_000L
        assertEquals(90_000L + 5 * 60_000L, cache.dropExpired())

        now = 150_000L
        assertNull(cache.get("A", a))
        assertTrue(cache.putReparsed("A", a, lineA, generation))
        // Raw A expires at 0 + 5 min, not at the reparse time + 5 min.
        assertEquals(5 * 60_000L, armed.last())
        assertSame(lineA.single(), cache.get("A", a)?.single())

        now = 299_999L
        assertEquals(5 * 60_000L, cache.dropExpired())
        assertSame(lineA.single(), cache.get("A", a)?.single())

        now = 5 * 60_000L
        raw.remove("A")
        assertNull(cache.dropExpired())
        assertNull(cache.get("A", a))
        assertNull(cache.dropExpired())
    }

    @Test
    fun shorterRetentionDropsAnExpiredParseImmediately() {
        val json = value("A")
        raw["A"] = Raw(json, 0)
        cache.putPending("A", json, lines("A"), cache.generation())
        cache.commit("A", json)
        now = 120_000L
        ttlMs = 60_000L
        assertNull(cache.dropExpired())
        assertNull(cache.get("A", json))
        assertEquals(1, armed.size)
    }

    @Test
    fun evictionDropsTheParse() {
        val json = value("A")
        raw["A"] = Raw(json, 0)
        cache.putPending("A", json, lines("A"), cache.generation())
        cache.commit("A", json)
        now = 10L
        raw.remove("A")
        assertNull(cache.dropExpired())
        assertNull(cache.get("A", json))
        assertNull(cache.dropExpired())
    }

    @Test
    fun aReplacedRawAnswerDropsTheOldParse() {
        val old = value("old")
        val fresh = value("new")
        val lineNew = lines("new")
        raw["A"] = Raw(old, 0)
        cache.putPending("A", old, lines("old"), cache.generation())
        cache.commit("A", old)
        now = 5L
        raw["A"] = Raw(fresh, 5L)
        assertNull(cache.get("A", old))
        assertTrue(cache.putReparsed("A", fresh, lineNew, cache.generation()))
        assertSame(lineNew.single(), cache.get("A", fresh)?.single())
        assertEquals(5L + 30 * 60_000L, armed.last())
    }

    @Test
    fun aNewParseReplacesTheSlot() {
        val a = value("A")
        val b = value("B")
        val lineB = lines("B")
        val generation = cache.generation()
        raw["A"] = Raw(a, 0)
        raw["B"] = Raw(b, 0)
        assertTrue(cache.putPending("A", a, lines("A"), generation))
        assertTrue(cache.putPending("B", b, lineB, generation))
        assertNull(cache.get("A", a))
        assertFalse(cache.commit("A", a))
        assertTrue(cache.commit("B", b))
        assertSame(lineB.single(), cache.get("B", b)?.single())
        assertEquals(30 * 60_000L, cache.dropExpired())
    }

    @Test
    fun clearDuringParseDropsPendingAndReparsedAnswers() {
        val json = value("A")
        raw["A"] = Raw(json, 0)
        val generation = cache.generation()
        assertTrue(cache.putPending("A", json, lines("A"), generation))
        cache.clear()
        assertNull(cache.get("A", json))
        assertNull(cache.dropExpired())
        assertFalse(cache.putPending("A", json, lines("A"), generation))
        assertFalse(cache.commit("A", json))
        assertFalse(cache.putReparsed("A", json, lines("A"), generation))
        val fresh = cache.generation()
        assertTrue(cache.putPending("A", json, lines("A"), fresh))
        assertTrue(cache.commit("A", json))
    }
}
