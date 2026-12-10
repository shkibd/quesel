package org.quesel.core.mt

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review 2.13: the SentencePiece protobuf reader must not narrow lengths or recurse unbounded. */
class SentencePieceProtoTest {

    private fun varint(value: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var v = value
        while (true) {
            val low = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) { out.write(low); return out.toByteArray() }
            out.write(low or 0x80)
        }
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    private fun bytes(vararg parts: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun piece(name: String): ByteArray {
        val text = name.toByteArray()
        val message = bytes(tag(1, 2), varint(text.size.toLong()), text)
        return bytes(tag(1, 2), varint(message.size.toLong()), message)
    }

    @Test
    fun rejectsMessageLengthThatNarrowsToAFittingInt() {
        // 2^32 + 3 bytes narrows to 3 with the old .toInt(), so the reader would take the next
        // three bytes (a nested Piece) as the message and silently accept a corrupt model.
        val nested = bytes(tag(1, 2), varint(1), "a".toByteArray())
        val hostile = bytes(tag(1, 2), varint((1L shl 32) + 3), nested)
        val error = assertThrows(IllegalArgumentException::class.java) { SentencePiece.load(hostile) }
        assertTrue("message '${error.message}'", error.message.orEmpty().contains("truncated"))
    }

    @Test
    fun rejectsStringLengthThatNarrowsToAFittingInt() {
        val inner = bytes(tag(1, 2), varint((1L shl 32) + 1), "a".toByteArray())
        val hostile = bytes(tag(1, 2), varint(inner.size.toLong()), inner)
        assertThrows(IllegalArgumentException::class.java) { SentencePiece.load(hostile) }
    }

    @Test
    fun skipsShallowGroupsButRejectsDeepNesting() {
        var shallow = piece("a")
        repeat(4) { shallow += tag(6, 3) }
        repeat(4) { shallow += tag(6, 4) }
        assertTrue(SentencePiece.load(shallow).encode("a").isNotEmpty())

        var deep = piece("a")
        repeat(200) { deep += tag(6, 3) }
        repeat(200) { deep += tag(6, 4) }
        val error = assertThrows(IllegalArgumentException::class.java) { SentencePiece.load(deep) }
        assertTrue("message '${error.message}'", error.message.orEmpty().contains("nested too deeply"))
    }
}
