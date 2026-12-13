package org.quesel.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.11: the link rule must not backtrack on OCR noise, and still matches what the old pattern did. */
class UntranslatableTest {

    @Test
    fun matchesNormalTextLikeTheOldPattern() {
        val old = Regex("""\s*(https?://\S+|www\.\S+|\S+@\S+\.\S+|[\w-]+(\.[\w-]+)+(:\d+)?/\S*|[\w-]+(\.[\w-]+)+:\d+)\s*""")
        val corpus = listOf(
            "https://example.com/path?q=1#a",
            "http://example.com",
            "www.example.com",
            "user@example.com",
            "example.com",
            "example.com:8080",
            "example.com:8080/path",
            "sub.domain.co.uk/path",
            " https://example.com ",
            "Hallo Welt",
            "Das ist ein Satz.",
            "12.5 MB",
            "1.2.3.4",
            "-.-.-.-",
            "a-b.c-d",
            "foo-bar.example/path",
            "E-Mail: user@example.com",
            "example.com.",
            "http://",
            "a.b",
        )
        for (text in corpus) {
            assertEquals("link match for '$text'", old.matches(text), Untranslatable.isLink(text))
        }
        assertTrue(Untranslatable.isLink("https://example.com/path"))
        assertTrue(Untranslatable.isLink("example.com:8080/path"))
        assertTrue(Untranslatable.isLink("user@example.com"))
        assertFalse(Untranslatable.isLink("Hallo Welt"))
    }

    @Test
    fun tenKilobytesOfDashesAndDotsCompleteQuickly() {
        val line = "-.-.-".repeat(2000)
        assertEquals("the run must be 10 kB", 10_000, line.length)
        assertLinear(line)
    }

    @Test
    fun tenKilobytesWithLettersCompleteQuickly() {
        // A letter makes keep() ask the regex; pure punctuation short-circuits before it.
        assertLinear("a.-".repeat(3_333) + "a")
    }

    @Test
    fun keepsNumbersSymbolsAndLinksButNotWords() {
        assertTrue(Untranslatable.keep("12.50 €"))
        assertTrue(Untranslatable.keep("--:--"))
        assertTrue(Untranslatable.keep("www.example.com"))
        assertFalse(Untranslatable.keep("Hallo Welt"))
        assertFalse(Untranslatable.keep("Preis: 12 €"))
    }

    private fun assertLinear(line: String) {
        val started = System.nanoTime()
        val matched = Untranslatable.isLink(line)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertFalse(matched)
        assertTrue("the link regex took $elapsedMs ms on ${line.length} characters", elapsedMs < 2_000)
    }
}
