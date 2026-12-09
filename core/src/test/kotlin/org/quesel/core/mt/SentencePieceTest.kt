package org.quesel.core.mt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.quesel.core.json.MiniJson
import java.io.File

class SentencePieceTest {

    private fun modelDir(): File = Fixtures.require("source.spm")

    private fun references(dir: File): List<Map<*, *>> {
        val file = File(dir, "reference.json")
        Assume.assumeTrue("missing $file", file.isFile)
        @Suppress("UNCHECKED_CAST")
        return MiniJson.parse(file.readText()) as List<Map<*, *>>
    }

    @Test
    fun encodeMatchesReferencePieces() {
        val dir = modelDir()
        val spm = SentencePiece.load(File(dir, "source.spm").readBytes())
        for (entry in references(dir)) {
            @Suppress("UNCHECKED_CAST")
            val expected = (entry["pieces"] as List<String>).dropLast(1)
            assertEquals("pieces for ${entry["src"]}", expected, spm.encode(entry["src"] as String))
        }
    }

    @Test
    fun collapsesUnknownCharacterRuns() {
        val dir = modelDir()
        val spm = SentencePiece.load(File(dir, "source.spm").readBytes())
        assertEquals(listOf("\u2581a", "<unk>", "b"), spm.encode("a\u0378\u0379b"))
        assertEquals(listOf("\u2581a", "\u2581b"), spm.encode("a  \u0009 b"))
        assertEquals(emptyList<String>(), spm.encode("   \n  "))
    }

    @Test
    fun normalizesUnicodeAndWhitespace() {
        val dir = modelDir()
        val spm = SentencePiece.load(File(dir, "source.spm").readBytes())
        assertEquals(spm.encode("Hallo Welt!"), spm.encode("  Hallo\tWelt!  "))
    }

    @Test
    fun rejectsByteFallbackModels() {
        // Hand-built ModelProto: one normal piece "a" and TrainerSpec.byte_fallback = 1.
        val piece = byteArrayOf(0x0A, 0x03, 0x0A, 0x01, 0x61)
        val trainerSpec = byteArrayOf(0x12, 0x03, 0x98.toByte(), 0x02, 0x01)
        val error = assertThrows(IllegalArgumentException::class.java) {
            SentencePiece.load(piece + trainerSpec)
        }
        assertTrue(error.message.orEmpty().contains("byte fallback"))
    }
}
