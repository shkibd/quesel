package org.quesel.core.mt.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.mt.Fixtures
import org.quesel.core.mt.SentencePiece
import java.io.File

/** Independent check of review finding 9: the byte-fallback flag is rejected, not ignored. */
class SentencePieceVerifyTest {

    // ModelProto { pieces: [{ piece: "a" }] } + TrainerSpec { byte_fallback: flag }.
    private fun model(byteFallback: Int): ByteArray {
        val piece = byteArrayOf(0x0A, 0x03, 0x0A, 0x01, 0x61)
        val trainer = byteArrayOf(0x12, 0x03, 0x98.toByte(), 0x02, byteFallback.toByte())
        return piece + trainer
    }

    @Test
    fun rejectsByteFallbackModels() {
        val error = assertThrows(IllegalArgumentException::class.java) { SentencePiece.load(model(1)) }
        assertTrue("message '${error.message}' should say byte fallback", error.message.orEmpty().contains("byte fallback"))
    }

    @Test
    fun acceptsTheSameModelWithoutByteFallback() {
        val spm = SentencePiece.load(model(0))
        assertTrue("the minimal model should load and encode", spm.encode("a").isNotEmpty())
    }

    @Test
    fun shippedSourceSpmLoads() {
        val dir = Fixtures.require("source.spm")
        val spm = SentencePiece.load(File(dir, "source.spm").readBytes())
        assertEquals(listOf("\u2581Hallo", "\u2581Welt", "!"), spm.encode("Hallo Welt!"))
    }
}
