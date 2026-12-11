package org.quesel.core.mt

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.verify.core.BaseSentencePiece
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import kotlin.random.Random

/**
 * The fast paths (skip NFKC for printable ASCII, pre-scan the special characters, backtrack with
 * an IntArray) must not change a single piece. The reference is the old implementation copied
 * into the test tree as [BaseSentencePiece]: always NFKC, a StringBuilder per call and an
 * ArrayList backtrack.
 */
class SentencePieceFastPathTest {
    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (true) {
            val low = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) {
                out.write(low)
                return out.toByteArray()
            }
            out.write(low or 0x80)
        }
    }

    private fun tag(field: Int, wire: Int): ByteArray = varint(((field shl 3) or wire).toLong())

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun bytesField(field: Int, payload: ByteArray): ByteArray =
        concat(tag(field, 2), varint(payload.size.toLong()), payload)

    private fun varintField(field: Int, value: Long): ByteArray = concat(tag(field, 0), varint(value))

    private fun fixed32Field(field: Int, value: Float): ByteArray {
        val bits = value.toRawBits()
        return concat(
            tag(field, 5),
            byteArrayOf(
                (bits and 0xFF).toByte(),
                ((bits ushr 8) and 0xFF).toByte(),
                ((bits ushr 16) and 0xFF).toByte(),
                ((bits ushr 24) and 0xFF).toByte(),
            ),
        )
    }

    private fun piece(text: String, score: Float, type: Int): ByteArray =
        bytesField(1, concat(bytesField(1, text.toByteArray()), fixed32Field(2, score), varintField(3, type.toLong())))

    private fun model(pieces: List<ByteArray>, unkId: Long): ByteArray = concat(
        *pieces.toTypedArray(),
        bytesField(2, varintField(40, unkId)),
        // add_dummy_prefix, remove_extra_whitespaces, escape_whitespaces all on: the fixture setup.
        bytesField(3, concat(varintField(3, 1), varintField(4, 1), varintField(5, 1))),
    )

    private fun asciiVocabulary(): ByteArray = model(
        listOf(
            piece("<unk>", -10f, 2),
            piece("\u2581", -4f, 1),
            piece("a", -1f, 1),
            piece("b", -1.5f, 1),
            piece("ab", -2f, 1),
            piece("abc", -2.5f, 1),
            piece("\u2581a", -0.5f, 1),
            piece("\u2581ab", -1f, 1),
            // A duplicate text keeps the later piece, like the old insertion order.
            piece("\u2581a", -0.75f, 1),
            piece("é", -1f, 1),
            piece("中", -1f, 1),
            piece("1", -3f, 1),
            piece("fi", -3f, 1),
            piece("A", -3f, 1),
            // A user-defined piece splits the segment before the trie runs.
            piece("USER", -1f, 4),
            piece("US", -2f, 4),
            piece("", -5f, 1),
        ),
        unkId = 0,
    )

    /** Edge strings around every branch of normalize() and the backtrack. */
    private fun edgeTexts(): List<String> = buildList {
        addAll(listOf(
            "", " ", "  ", "\t", "\n", "a", "ab", "abc", "aab", "abcd", "USER", "USERa", "USERS", "a b",
            "\u2581", "a\u2581b", "\u200B", "\uFEFF", "\u2581a\u200Bb\uFEFF", "a  b\t\tc\n\nd",
            // NFKC changes these; the ASCII fast path must not be taken for them.
            "e\u0301", "\uFB01", "\uFF21\uFF22\uFF23", "\u2460", "①", "ﬁn", "ＡＢＣ",
            "\u4E2D\u6587\u5B57\u7B26", "émoji \uD83D\uDE00", "\u05E9\u05DC\u05D5\u05DD", "\u0627\u0644\u0633\u0644\u0627\u0645",
            "x".repeat(64), "ab".repeat(200), " \t\n".repeat(50),
        ))
        // Every printable ASCII character, alone and in a pair: the NFKC-skip branch.
        for (code in 0x20..0x7E) {
            val c = code.toChar()
            add(c.toString())
            add("$c$c")
            add("\u2581$c")
        }
        add((0x20..0x7E).joinToString("") { it.toChar().toString() })
    }

    private fun randomText(random: Random): String {
        val alphabet = "ab \t\n\u2581\u200B\uFEFFé中Ａ①\u0301\u0000\u007F\u0080\uD83D\uDE00"
        return buildString { repeat(random.nextInt(40)) { append(alphabet.random(random)) } }
    }

    private fun assertSame(old: BaseSentencePiece, now: SentencePiece, text: String, label: String) {
        assertEquals("$label '${text.replace("\n", "\\n")}'", old.encode(text), now.encode(text))
    }

    @Test
    fun nfkcIsTheIdentityOnPrintableAscii() {
        for (code in 0x20..0x7E) {
            val s = code.toChar().toString()
            assertEquals("NFKC changed ASCII 0x${code.toString(16)}", s, Normalizer.normalize(s, Normalizer.Form.NFKC))
        }
        val printable = (0x20..0x7E).joinToString("") { it.toChar().toString() }
        assertEquals(printable, Normalizer.normalize(printable, Normalizer.Form.NFKC))
    }

    @Test
    fun edgeStringsEncodeExactlyLikeTheOldImplementation() {
        val bytes = asciiVocabulary()
        val old = BaseSentencePiece.load(bytes)
        val now = SentencePiece.load(bytes)
        for (text in edgeTexts()) assertSame(old, now, text, "edge")
        val random = Random(20261211)
        repeat(2000) { assertSame(old, now, randomText(random), "random") }
    }

    @Test
    fun fixtureVocabulariesEncodeExactlyLikeTheOldImplementation() {
        val dir = Fixtures.require("source.spm", "target.spm")
        val random = Random(7)
        for (name in listOf("source.spm", "target.spm")) {
            val bytes = File(dir, name).readBytes()
            val old = BaseSentencePiece.load(bytes)
            val now = SentencePiece.load(bytes)
            for (text in edgeTexts()) assertSame(old, now, text, name)
            repeat(300) { assertSame(old, now, randomText(random), name) }
            val samples = listOf(
                "Hallo Welt!", "Das ist ein Test.", "Ich möchte heute Abend ins Kino gehen.",
                "Zahlen 12345 und Zeichen .!,", "a\u0378\u0379b", "''", "\uD83D\uDE00 emoji",
            )
            for (text in samples) assertSame(old, now, text, name)
        }
    }
}
