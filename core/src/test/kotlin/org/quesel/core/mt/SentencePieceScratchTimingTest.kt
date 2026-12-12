package org.quesel.core.mt

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.verify.core.BaseSentencePiece

/**
 * 4.9.2: the per-call Viterbi scratch must return the same pieces as the old four-arrays-per-
 * segment encoder ([BaseSentencePiece], the old implementation kept in the test tree), and is
 * timed against it. The old copy also uses the older hash-map trie, so the timing is an upper
 * bound for the scratch change alone.
 */
class SentencePieceScratchTimingTest {
    private val texts = listOf(
        "Hallo Welt!",
        "Das ist ein Test.",
        "Ich möchte heute Abend ins Kino gehen, aber es regnet.",
        "Die Größe der Datei beträgt 12,5 MB und der Download dauert ungefähr drei Minuten.",
        "Straße, Übermut, Ärger – „Anführungszeichen“ und 1.234,56 €.",
        "Klicken Sie auf „Einstellungen“, um die Netzwerkregeln zu ändern.",
        "   Mehrere   Leerzeichen   zwischen   Wörtern   ",
        "E-Mail: info@example.de, Tel. +49 30 1234567",
        "a",
        "Zahlen 12345 und Zeichen .!,",
        "émoji \uD83D\uDE00 und 中文",
        "x".repeat(300),
    )

    @Test
    fun fixtureVocabularyEncodesLikeTheOldImplementationAndIsTimed() {
        val dir = Fixtures.require("source.spm")
        val bytes = File(dir, "source.spm").readBytes()
        val old = BaseSentencePiece.load(bytes)
        val now = SentencePiece.load(bytes)
        for (text in texts) assertEquals("pieces for '$text'", old.encode(text), now.encode(text))

        repeat(20) {
            for (text in texts) {
                old.encode(text)
                now.encode(text)
            }
        }
        fun time(oldRun: Boolean): Long {
            var best = Long.MAX_VALUE
            repeat(5) {
                val start = System.nanoTime()
                repeat(200) {
                    for (text in texts) if (oldRun) old.encode(text) else now.encode(text)
                }
                best = minOf(best, System.nanoTime() - start)
            }
            return best
        }
        val oldNanos = time(true)
        val newNanos = time(false)
        println(
            "SentencePiece ${texts.size} lines x200: old=${oldNanos / 1_000_000.0} ms " +
                "new=${newNanos / 1_000_000.0} ms (old trie included; not asserted)",
        )
        assertTrue("the fixture must produce pieces", now.encode(texts[0]).isNotEmpty())
    }

    @Test
    fun targetVocabularyAlsoMatches() {
        val dir = Fixtures.require("target.spm")
        val bytes = File(dir, "target.spm").readBytes()
        assumeTrue("target.spm is missing", bytes.isNotEmpty())
        val old = BaseSentencePiece.load(bytes)
        val now = SentencePiece.load(bytes)
        for (text in texts) assertEquals("pieces for '$text'", old.encode(text), now.encode(text))
    }
}
