package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.mt.SentencePiece
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/**
 * [SentencePiece.encode] at 421d694 against the rewritten one on the real Opus-MT vocabularies,
 * hand-picked Unicode (including non-BMP, lone surrogates and the SPM markers) and seeded random
 * strings. Piece lists must be identical, in the same order.
 */
class VerifySentencePieceDifferentialTest {
    private fun compareEncode(old: V2OldSentencePiece, new: SentencePiece, text: String, label: String): Boolean {
        val before = V2Support.outcome { old.encode(text) }
        val after = V2Support.outcome { new.encode(text) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            @Suppress("UNCHECKED_CAST")
            val oldPieces = before.value as List<String>
            @Suppress("UNCHECKED_CAST")
            val newPieces = after.value as List<String>
            assertEquals(label, oldPieces, newPieces)
            return oldPieces.isNotEmpty()
        }
        return false
    }

    private fun label(text: String): String {
        val escaped = text.take(80).map { c ->
            if (c.code in 0x20..0x7e) c.toString() else "\\u%04x".format(c.code)
        }.joinToString("")
        return "encode(len=${text.length}, \"$escaped\")"
    }

    private fun loadBoth(relative: String): Pair<V2OldSentencePiece, SentencePiece> {
        V2Support.assumeFixtures(relative)
        val bytes = V2Support.fixture(relative).readBytes()
        val old = V2OldSentencePiece.load(bytes)
        val new = SentencePiece.load(bytes)
        return old to new
    }

    @Test
    fun handPickedStrings() {
        val (old, new) = loadBoth("mt-de-en/source.spm")
        val strings = listOf(
            "",
            " ",
            "   ",
            "\t",
            "\n",
            " \t\r\n ",
            "\u2581",
            "\u200B",
            "\uFEFF",
            "Hallo Welt!",
            "Straße, Übermut, Ärger – „Anführungszeichen“",
            "Ich möchte heute Abend ins Kino gehen.",
            "例え",
            "日本語のテキスト",
            "😀",
            "😀😀😀",
            "𝕊𝕥𝕣𝕚𝕟𝕘",
            "\uD800",
            "\uDC00",
            "\uD800\uDC00",
            "\uD800\uD800",
            "a\uD800b",
            "e\u0301",
            "a\u0301\u0302\u0303",
            "a".repeat(5000),
            "例".repeat(3000),
            "😀".repeat(2000),
            "\u2581".repeat(100),
            "    leading and trailing    ",
            "\u0000\u0001\u0002",
            "\u007F",
            "\u0080",
            "\u00A0",
            "\u2028\u2029",
            "\uFB01", // fi ligature
            "\uFB02", // fl ligature
            "\u2460", // circled digit one
            "\u216B", // Roman numeral twelve
            "\u3231", // parenthesized ideograph stock
            "\uFF71", // half-width katakana a
            "\u3300", // square apaato
            "\u337F", // square corporation
            "\uFDFC", // rial sign
            "\u00AD", // soft hyphen
            "\u2000\u2001\u2002",
            "\u3000",
            "\u212B", // angstrom sign
            "\u2460\r\n\u2461",
            "\u337F\u682A\u5F0F\u4F1A\u793E",
        )
        for (text in strings) compareEncode(old, new, text, label(text))
    }

    @Test
    fun targetVocabularyStrings() {
        val (old, new) = loadBoth("mt-de-en/target.spm")
        val strings = listOf("", "Hello, world!", "The file size is 12.5 MB.", "😀 Straße", "例え", "a".repeat(2000))
        for (text in strings) compareEncode(old, new, text, label(text))
    }

    @Test
    fun fixtureVocabularyPieces() {
        val (old, new) = loadBoth("mt-de-en/source.spm")
        V2Support.assumeFixtures("mt-de-en/vocab.json", "mt-de-en/reference.json")
        val vocab = V2OldMiniJson.parse(V2Support.fixture("mt-de-en/vocab.json").readText())
        val keys = (vocab as Map<*, *>).keys.map { it as String }
        val random = Random(2026121218L)
        repeat(300) {
            val key = keys[random.nextInt(keys.size)]
            compareEncode(old, new, key, label(key))
        }
        val references = V2OldMiniJson.parse(V2Support.fixture("mt-de-en/reference.json").readText()) as List<*>
        for (entry in references) {
            val text = (entry as Map<*, *>)["src"] as String
            compareEncode(old, new, text, label(text))
        }
    }

    private val ascii = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 .,!?-_'\"()[]{}".toCharArray()
    private val accented = "äöüßéèêëàâçñąćęłńóśźżÄÖÜÉÀÂÇ".toCharArray()
    private val cjk = "例え日本語中文漢字テスト".toCharArray()

    private fun randomString(random: Random): String {
        val length = random.nextInt(60)
        val sb = StringBuilder(length + 4)
        repeat(length) {
            when (random.nextInt(14)) {
                0 -> sb.append(ascii[random.nextInt(ascii.size)])
                1 -> sb.append(accented[random.nextInt(accented.size)])
                2 -> sb.append(cjk[random.nextInt(cjk.size)])
                3 -> sb.appendCodePoint(0x1F600 + random.nextInt(20))
                4 -> sb.appendCodePoint(0x1D538 + random.nextInt(20))
                5 -> sb.appendCodePoint(0x0300 + random.nextInt(0x40))
                6 -> sb.append(random.nextInt(0x20).toChar())
                7 -> sb.append('\u2581')
                8 -> sb.append('\u200B')
                9 -> sb.append('\uFEFF')
                10 -> sb.append('\uD800')
                11 -> sb.append('\uDC00')
                12 -> sb.append('\u00A0')
                else -> sb.append(ascii[random.nextInt(ascii.size)])
            }
        }
        return sb.toString()
    }

    @Test
    fun seededRandomStringsMatchOld() {
        val (old, new) = loadBoth("mt-de-en/source.spm")
        val random = Random(2026121219L)
        var nonEmpty = 0
        repeat(10_000) { index ->
            val text = randomString(random)
            if (compareEncode(old, new, text, "random #$index ${label(text)}")) nonEmpty++
        }
        assertTrue("only $nonEmpty random strings produced pieces", nonEmpty > 5000)
    }

    @Test
    fun concurrentEncodeMatchesSequential() {
        val (old, new) = loadBoth("mt-de-en/source.spm")
        val texts = List(100) { index -> randomString(Random((777 + index).toLong())) }
        val expected = texts.map { old.encode(it) }
        val start = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        val threads = (0 until 8).map { threadIndex ->
            Thread {
                start.await()
                for (round in 0 until 20) {
                    if (failure.get() != null) return@Thread
                    for (index in texts.indices) {
                        val actual = new.encode(texts[index])
                        if (actual != expected[index]) {
                            failure.compareAndSet(null, "thread $threadIndex round $round text $index")
                            return@Thread
                        }
                    }
                }
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join(20_000L) }
        assertNull("concurrent encode mismatch: ${failure.get()}", failure.get())
        assertTrue("encode threads did not finish", threads.none { it.isAlive })
    }

    @Test
    fun byteFallbackModelIsRejectedTheSameWay() {
        // ModelProto.trainer_spec { byte_fallback: true } with no pieces.
        val bytes = byteArrayOf(0x12, 0x03, 0x98.toByte(), 0x02, 0x01)
        val before = V2Support.outcome { V2OldSentencePiece.load(bytes) }
        val after = V2Support.outcome { SentencePiece.load(bytes) }
        V2Support.assertSameOutcome(before, after, "load(byte_fallback)")
    }

    @Test
    fun emptyModelBytesFailTheSameWay() {
        val before = V2Support.outcome { V2OldSentencePiece.load(ByteArray(0)) }
        val after = V2Support.outcome { SentencePiece.load(ByteArray(0)) }
        V2Support.assertSameOutcome(before, after, "load(empty)")
    }

    @Test
    fun truncatedModelBytesSucceedOrFailTogether() {
        V2Support.assumeFixtures("mt-de-en/source.spm")
        val bytes = V2Support.fixture("mt-de-en/source.spm").readBytes()
        val lengths = listOf(0, 1, 2, 5, 10, 50, 100, 500, 1000, 5000, bytes.size / 4, bytes.size / 2, bytes.size - 1)
        for (length in lengths) {
            val prefix = bytes.copyOf(length)
            val before = V2Support.outcome { V2OldSentencePiece.load(prefix) }
            val after = V2Support.outcome { SentencePiece.load(prefix) }
            when (before) {
                is V2Support.Outcome.Failure -> {
                    assertEquals(
                        "truncated $length: old threw, new did not",
                        true,
                        after is V2Support.Outcome.Failure,
                    )
                }
                is V2Support.Outcome.Value -> {
                    assertEquals("truncated $length: old loaded, new threw", true, after is V2Support.Outcome.Value)
                    if (after is V2Support.Outcome.Value) {
                        val oldModel = before.value as V2OldSentencePiece
                        val newModel = after.value as SentencePiece
                        compareEncode(oldModel, newModel, "Hallo Welt 123", "truncated $length encode")
                    }
                }
            }
        }
    }
}
