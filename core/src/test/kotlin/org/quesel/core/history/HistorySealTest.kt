package org.quesel.core.history

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistorySealTest {
    private val seal = HistorySeal(ByteArray(32) { it.toByte() })
    private val line = HistoryLog.encode(HistoryEntry(id = 1, time = 2, kind = HistoryKind.TEXT, text = "café \"q\"\n🎉"))

    @Test
    fun lineRoundTripsAndStaysOneLine() {
        val sealed = seal.sealLine(line)
        assertTrue(HistorySeal.isSealedLine(sealed))
        assertFalse('\n' in sealed || '\r' in sealed)
        assertFalse("no plaintext on disk", "caf" in sealed)
        assertEquals(line, seal.openLine(sealed))
    }

    @Test
    fun everySealUsesAFreshNonce() {
        assertNotEquals(seal.sealLine(line), seal.sealLine(line))
    }

    @Test
    fun wrongKeyTamperingAndPlainLinesGiveNull() {
        val sealed = seal.sealLine(line)
        assertNull(HistorySeal(ByteArray(32) { 7 }).openLine(sealed))
        val i = HistorySeal.LINE_PREFIX.length + 20 // inside the ciphertext
        val changed = sealed.substring(0, i) + (if (sealed[i] == 'A') 'B' else 'A') + sealed.substring(i + 1)
        assertNull(seal.openLine(changed))
        assertNull(seal.openLine(sealed.dropLast(4)))
        assertNull(seal.openLine(HistorySeal.LINE_PREFIX + "not base64 !!"))
        assertNull(seal.openLine(HistorySeal.LINE_PREFIX))
        assertNull("a plain line is not opened", seal.openLine(line))
        assertFalse(HistorySeal.isSealedLine(line))
    }

    @Test
    fun laterFormatsCountAsSealedButForeign() {
        assertTrue(HistorySeal.isSealedLine("q2:abc"))
        assertTrue(HistorySeal.isForeignLine("q2:abc"))
        assertTrue(HistorySeal.isForeignLine("q10:abc"))
        assertFalse(HistorySeal.isForeignLine(seal.sealLine(line)))
        assertNull(seal.openLine("q2:" + seal.sealLine(line).removePrefix(HistorySeal.LINE_PREFIX)))
        for (notSealed in listOf("q:", "qx:1", "q2", "{\"q1:\":1}", "", "Q1:abc")) assertFalse(notSealed, HistorySeal.isSealedLine(notSealed))
    }

    @Test
    fun fileRoundTripsAndIsBoundToItsName() {
        val jpeg = ByteArray(1000) { (it * 31).toByte() }
        val sealed = seal.sealFile("5.jpg", jpeg)
        assertTrue(HistorySeal.isSealedFile(sealed))
        assertArrayEquals(jpeg, seal.openFile("5.jpg", sealed))
        assertNull("moved to another entry", seal.openFile("6.jpg", sealed))
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertNull(seal.openFile("5.jpg", sealed))
        assertFalse(HistorySeal.isSealedFile(jpeg))
        assertNull(seal.openFile("5.jpg", jpeg))
        assertNull(seal.openFile("5.jpg", seal.sealFile("5.jpg", ByteArray(0)).copyOf(HistorySeal.FILE_MAGIC_SIZE)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun keyMustBe256Bits() { HistorySeal(ByteArray(16)) }
}
