package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 1.11 (LocalMt half): the app's link regex must not backtrack on OCR noise. `LocalMt` lives in
 * the app module, which has no test source set, so this reads the pattern from the source and
 * runs it; a checkout without the app module skips like the other app-side verification tests.
 */
class LinkRegexVerifyTest {

    private fun repoRoot(): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            val f = d ?: return null
            if (File(f, "app/src/main/kotlin/org/quesel/ml/LocalMt.kt").isFile) return f
            d = f.parentFile
        }
        return null
    }

    /** The whole-line pattern of `LocalMt.link`, read from the declaration. */
    private fun linkPattern(): Regex {
        val root = repoRoot()
        assumeTrue("app module not found next to the core module", root != null)
        val source = File(checkNotNull(root), "app/src/main/kotlin/org/quesel/ml/LocalMt.kt").readText()
        val line = source.lineSequence().firstOrNull { it.contains("val link = Regex(\"\"\"") }
        assertTrue("LocalMt.link declaration not found; update this test with it", line != null)
        val declaration = checkNotNull(line)
        val start = declaration.indexOf("\"\"\"") + 3
        val end = declaration.indexOf("\"\"\"", start)
        assertTrue("malformed link regex literal in LocalMt", end > start)
        return Regex(declaration.substring(start, end))
    }

    @Test
    fun matchesNormalTextLikeTheOldPattern() {
        val new = linkPattern()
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
            assertEquals("link match for '$text'", old.matches(text), new.matches(text))
        }
        assertTrue(new.matches("https://example.com/path"))
        assertTrue(new.matches("example.com:8080/path"))
        assertTrue(new.matches("user@example.com"))
        assertFalse(new.matches("Hallo Welt"))
    }

    @Test
    fun tenKilobytesOfDashesAndDotsCompleteQuickly() {
        val line = "-.-.-".repeat(2000)
        assertEquals("the run must be 10 kB", 10_000, line.length)
        assertLinear(line)
    }

    @Test
    fun tenKilobytesWithLettersCompleteQuickly() {
        // A letter makes LocalMt.asIs ask the regex; pure punctuation short-circuits before it.
        assertLinear("a.-".repeat(3_333) + "a")
    }

    private fun assertLinear(line: String) {
        val new = linkPattern()
        val started = System.nanoTime()
        val matched = new.matches(line)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertFalse(matched)
        assertTrue("the link regex took $elapsedMs ms on ${line.length} characters", elapsedMs < 2_000)
    }
}
