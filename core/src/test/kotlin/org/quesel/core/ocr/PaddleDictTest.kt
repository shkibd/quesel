package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PaddleDictTest {
    @Test
    fun readsLatinDictionaryFromFixture() {
        val file = Fixtures.file("ocr/rec_latin.yml")
        assumeTrue("rec_latin.yml fixture is missing", file.isFile)
        val dict = PaddleDict.parseYaml(file.readText())
        assertEquals("PyYAML yields 836 entries for this fixture file", 836, dict.size)
        assertEquals("0", dict[0])
        assertTrue("dictionary must contain ż", dict.contains("ż"))
        assertTrue("dictionary must contain ł", dict.contains("ł"))
        assertTrue("dictionary must contain ß", dict.contains("ß"))
    }

    @Test
    fun readsPpocrKeysTxtWithoutBlankAndTrailingSpace() {
        val text = "\n!\nA\n\u00e9\n \n"
        assertEquals(listOf("!", "A", "\u00e9"), PaddleDict.parseTxt(text))
        // The real v6 files have no final newline; the last line is still the space class.
        assertEquals(listOf("!", "A"), PaddleDict.parseTxt("\n!\nA\n "))
        // CRLF files from Windows tools.
        assertEquals(listOf("a", "b"), PaddleDict.parseTxt("\r\na\r\nb\r\n \r\n"))
    }

    @Test
    fun supportsPlainSingleAndDoubleQuotedScalars() {
        val yaml = """
            Global:
              model_name: test
            PostProcess:
              name: CTCLabelDecode
              character_dict:
              - a
              - '0'
              - ''''
              - "\\"
              - "\u00e9"
              - 'x y'
              - "#"
              - ':'
              - ""
              other_key: value
        """.trimIndent()
        assertEquals(
            listOf("a", "0", "'", "\\", "é", "x y", "#", ":", ""),
            PaddleDict.parseYaml(yaml),
        )
    }

    @Test
    fun stopsWhenTheListEnds() {
        val yaml = """
            PostProcess:
              character_dict:
                - one
                - 'two'
              unrelated:
                - three
        """.trimIndent()
        assertEquals(listOf("one", "two"), PaddleDict.parseYaml(yaml))
    }
}
