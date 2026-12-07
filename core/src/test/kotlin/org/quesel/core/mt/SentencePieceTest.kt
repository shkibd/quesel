package org.quesel.core.mt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test
import org.quesel.core.json.MiniJson
import java.io.File

class SentencePieceTest {

    private fun modelDir(): File {
        val dir = File(System.getProperty("quesel.fixtures") ?: "core/fixtures", "mt-de-en")
        Assume.assumeTrue("missing fixtures in $dir", dir.isDirectory)
        return dir
    }

    private fun references(dir: File): List<Map<*, *>> {
        @Suppress("UNCHECKED_CAST")
        return MiniJson.parse(File(dir, "reference.json").readText()) as List<Map<*, *>>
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
}
