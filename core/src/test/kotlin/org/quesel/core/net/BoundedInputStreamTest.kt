package org.quesel.core.net

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The raw-stream bound of a ZIP range fetch. */
class BoundedInputStreamTest {
    @Test
    fun readsAtMostTheLimit() {
        val input = BoundedInputStream(ByteArrayInputStream("abcdef".toByteArray()), 4)
        assertEquals("abcd", input.readBytes().toString(Charsets.UTF_8))
    }

    @Test
    fun singleByteReadsStopAtTheLimit() {
        val input = BoundedInputStream(ByteArrayInputStream("ab".toByteArray()), 2)
        assertEquals('a'.code, input.read())
        assertEquals('b'.code, input.read())
        assertEquals(-1, input.read())
        assertEquals(-1, input.read())
    }

    @Test
    fun aZeroLimitIsEndOfStream() {
        val input = BoundedInputStream(ByteArrayInputStream("abc".toByteArray()), 0)
        assertEquals(-1, input.read())
        assertEquals(0, input.read(ByteArray(4), 0, 0))
        assertEquals(-1, input.read(ByteArray(4), 0, 4))
    }

    @Test
    fun aBoundedBulkReadDoesNotOverrunTheLimit() {
        val input = BoundedInputStream(ByteArrayInputStream("abcdef".toByteArray()), 2)
        val buf = ByteArray(5)
        assertEquals(2, input.read(buf, 1, 4))
        assertEquals('b'.code.toByte(), buf[2])
        assertEquals(-1, input.read(buf, 0, 5))
    }

    @Test
    fun availableIsBoundedAndCloseReachesTheSource() {
        var closed = false
        val source = object : InputStream() {
            override fun read(): Int = -1
            override fun close() { closed = true }
        }
        val input = BoundedInputStream(source, 3)
        assertEquals(0, input.available())
        input.close()
        assertTrue(closed)
    }

    @Test
    fun aShortSourceEndsEarly() {
        val input = BoundedInputStream(ByteArrayInputStream("ab".toByteArray()), 10)
        val buf = ByteArray(4)
        assertEquals(2, input.read(buf, 0, 4))
        assertFalse(input.read(buf, 0, 4) > 0)
    }
}
