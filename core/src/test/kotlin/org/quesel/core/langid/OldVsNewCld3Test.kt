package org.quesel.core.langid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.json.MiniJson
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/**
 * Differential check of review 4.3a-d: ranking by raw scores, the single softmax pass, `1/sum`
 * for the maximum, the single-buffer span squeeze and the limit==1 fast path must keep the old
 * order and probabilities. The reference is [OldCld3], the old implementation copied verbatim.
 */
class OldVsNewCld3Test {

    private fun model(): Cld3Model {
        val path = System.getProperty("quesel.langidAsset")
        assumeTrue("quesel.langidAsset is not set", path != null)
        val file = File(requireNotNull(path))
        assumeTrue("CLD3 asset missing: $file", file.isFile)
        return file.inputStream().use { Cld3Model.read(it) }
    }

    private fun assertSameRanking(old: OldCld3, now: Cld3, text: String, topN: Int) {
        val before = old.rank(text, topN)
        val after = now.rank(text, topN)
        assertEquals("$topN rankings for '$text'", before.map { it.language }, after.map { it.language })
        for (index in before.indices) {
            val a = before[index]
            val b = after[index]
            assertTrue(
                "$topN rank[$index] probability for '$text': ${a.probability} != ${b.probability}",
                abs(a.probability.toDouble() - b.probability.toDouble()) <= 1e-4,
            )
            assertEquals("$topN rank[$index] reliable for '$text'", a.reliable, b.reliable)
        }
    }

    @Test
    fun rankMatchesTheOldCodeOnTheReferenceTexts() {
        val model = model()
        val old = OldCld3(model)
        val now = Cld3(model)
        val fixture = requireNotNull(javaClass.getResource("/langid/cld3-reference.jsonl"))
        var texts = 0
        fixture.openStream().bufferedReader(Charsets.UTF_8).forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            @Suppress("UNCHECKED_CAST")
            val row = MiniJson.parse(line) as Map<String, Any?>
            val text = row["text"] as String
            texts++
            for (topN in intArrayOf(1, 3, 32)) assertSameRanking(old, now, text, topN)
        }
        assertTrue("the reference fixture is empty", texts > 1000)
        println("CLD3 old/new ranking: $texts reference texts identical")
    }

    @Test
    fun identifyStillMatchesTheOldCode() {
        val model = model()
        val old = OldCld3(model)
        val now = Cld3(model)
        val fixture = requireNotNull(javaClass.getResource("/langid/cld3-reference.jsonl"))
        fixture.openStream().bufferedReader(Charsets.UTF_8).forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            @Suppress("UNCHECKED_CAST")
            val row = MiniJson.parse(line) as Map<String, Any?>
            val text = row["text"] as String
            assertEquals("identify '$text'", old.identify(text, 3), now.identify(text, 3))
        }
    }

    @Test
    fun rankMatchesTheOldCodeOnEdgeAndLongTexts() {
        val model = model()
        val old = OldCld3(model)
        val now = Cld3(model)
        val texts = ArrayList<String>()
        texts.add("")
        texts.add(" ")
        texts.add("\t\n\r  ")
        texts.add("a")
        texts.add("12345")
        texts.add("\uD83D\uDE00\uD83D\uDE00")
        texts.add("a\u0301\u0301\u0301")
        texts.add("Hallo Welt! Das ist ein Test.")
        // Alternating scripts make the span squeeze open one span per letter: the combined
        // buffer must still hold every byte the old ByteArrayOutputStream received.
        texts.add("aб".repeat(400))
        texts.add("a中bカcع".repeat(300))
        // Above MAX_INPUT: the same first 10 KB must reach the features.
        texts.add("Übersetzung. ".repeat(1000))
        val random = Random(20261211)
        val alphabet = "abc ABC 123 \t\n.,!?éüß中бカع\uD83D\uDE00\u2581\u200B\uFEFF"
        repeat(150) {
            val text = buildString { repeat(random.nextInt(120)) { append(alphabet.random(random)) } }
            texts.add(text)
        }
        for (text in texts) {
            for (topN in intArrayOf(1, 3, 32)) assertSameRanking(old, now, text, topN)
        }
    }

    @Test
    fun nonsenseTopNKeepsTheOldAnswers() {
        val model = model()
        val old = OldCld3(model)
        val now = Cld3(model)
        val text = "Das ist ein Test."
        for (topN in intArrayOf(0, -1, 107, 200)) {
            assertEquals("rank($topN)", old.rank(text, topN), now.rank(text, topN))
            assertEquals("identify($topN)", old.identify(text, topN), now.identify(text, topN))
        }
    }
}
