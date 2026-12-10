package org.quesel.core.verify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.quesel.core.json.MiniJson
import org.quesel.core.mt.SentencePiece
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/**
 * Independent verification of the SentencePiece rewrite: the flat trie must encode exactly like
 * the HashMap trie at 0e8c998, and the protobuf reader must reject lengths that do not fit and
 * groups that nest too deeply instead of narrowing them or overflowing the stack.
 */
class SentencePieceVerifyTest {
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

    private fun concat(parts: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun concat(vararg parts: ByteArray): ByteArray = concat(parts.toList())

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
        pieces + listOf(
            bytesField(2, varintField(40, unkId)),
            bytesField(3, concat(varintField(3, 1), varintField(4, 1), varintField(5, 1))),
        ),
    )

    private fun vocabularyBytes(random: Random): Pair<ByteArray, List<String>> {
        val pieces = ArrayList<ByteArray>()
        val texts = ArrayList<String>()
        val alphabet = "abcdeĀé中\u2581"
        pieces.add(piece("<unk>", -10f, 2))
        texts.add("<unk>")
        repeat(20 + random.nextInt(40)) {
            var text = buildString {
                repeat(1 + random.nextInt(5)) { append(alphabet.random(random)) }
            }
            if (random.nextInt(5) == 0 && texts.size > 1) text = texts[1 + random.nextInt(texts.size - 1)]
            if (random.nextInt(8) == 0) text = ""
            val type = when (random.nextInt(10)) {
                0, 1 -> 4
                2 -> 3
                else -> 1
            }
            pieces.add(piece(text, -random.nextFloat() * 20f, type))
            texts.add(text)
        }
        return model(pieces, unkId = random.nextLong(0, 3)) to texts
    }

    @Test
    fun generatedVocabulariesEncodeExactlyLikeTheBase() {
        val random = Random(20261217)
        val inputAlphabet = "abcdeĀé中\u2581 \t\n\u0378\uD83D\uDE00"
        repeat(120) { round ->
            val (bytes, _) = vocabularyBytes(random)
            val base = BaseSentencePiece.load(bytes)
            val current = SentencePiece.load(bytes)
            repeat(40) {
                val text = buildString {
                    repeat(random.nextInt(24)) { append(inputAlphabet.random(random)) }
                }
                assertEquals("round $round text '${text.replace("\n", "\\n")}'", base.encode(text), current.encode(text))
            }
        }
    }

    @Test
    fun fixtureModelsEncodeExactlyLikeTheBase() {
        val dir = File(System.getProperty("quesel.fixtures") ?: "core/fixtures", "mt-de-en")
        for (name in listOf("source.spm", "target.spm")) {
            val file = File(dir, name)
            Assume.assumeTrue("missing $file", file.isFile)
            val bytes = file.readBytes()
            val base = BaseSentencePiece.load(bytes)
            val current = SentencePiece.load(bytes)
            val reference = File(dir, "reference.json")
            if (reference.isFile) {
                @Suppress("UNCHECKED_CAST")
                val entries = MiniJson.parse(reference.readText()) as List<Map<*, *>>
                for (entry in entries) {
                    val text = entry[if (name == "source.spm") "src" else "text"] as String
                    if (name == "source.spm") {
                        val expected = (entry["pieces"] as List<String>).dropLast(1)
                        assertEquals("pieces for '$text'", expected, current.encode(text))
                    }
                    assertEquals("base/new for '$text'", base.encode(text), current.encode(text))
                }
            }
            val samples = listOf(
                "Hallo Welt!", "Das ist ein Test.", "Ich möchte heute Abend ins Kino gehen.",
                "  tabs\tand  spaces  ", "Zahlen 12345 und Zeichen .!,", "中文字符与 émojis \uD83D\uDE00",
                "a\u0378\u0379b", "''", "\u05E9\u05DC\u05D5\u05DD", "\u0627\u0644\u0633\u0644\u0627\u0645",
            )
            for (sample in samples) {
                assertEquals("$name '$sample'", base.encode(sample), current.encode(sample))
            }
        }
    }

    @Test
    fun generatedModelProtobufsLoadExactlyLikeTheBase() {
        // The trie is also built by `load`; a model with duplicate, prefix and user-defined
        // pieces must produce the same piece list and the same encode result.
        val bytes = concat(
            piece("\u2581a", -1f, 1),
            piece("\u2581a", -0.5f, 1),
            piece("a", -2f, 1),
            piece("ab", -3f, 1),
            piece("\u2581ab", -0.1f, 1),
            piece("USER", -1f, 4),
            piece("US", -2f, 4),
            piece("\u2581", -4f, 1),
            piece("<unk>", -9f, 2),
            bytesField(2, varintField(40, 8)),
            bytesField(3, concat(varintField(3, 1), varintField(4, 1), varintField(5, 1))),
        )
        val base = BaseSentencePiece.load(bytes)
        val current = SentencePiece.load(bytes)
        for (text in listOf("a", "ab", "aab", "USER", "USERa", "USERS", "a b", " ▁ ", "", "  ")) {
            assertEquals("'$text'", base.encode(text), current.encode(text))
        }
    }

    @Test
    fun lengthsThatDoNotFitAreRejected() {
        val payload = piece("a", 0f, 1)
        for (length in listOf(1L shl 31, 1L shl 32, (1L shl 32) + 3, Long.MAX_VALUE, -1L)) {
            val hostile = concat(tag(1, 2), varint(length), payload)
            val error = assertThrows("length $length must be rejected", IllegalArgumentException::class.java) {
                SentencePiece.load(hostile)
            }
            assertTrue("length $length message '${error.message}'", error.message.orEmpty().isNotEmpty())
        }
        // The old reader narrowed 2^32 + 3 to 3 and read the following field's bytes as this
        // field's payload, silently accepting a corrupt model.
        val nested = bytesField(1, "a".toByteArray())
        val narrowed = concat(tag(1, 2), varint((1L shl 32) + nested.size.toLong()), nested)
        assertTrue("base accepted the narrowed length", BaseSentencePiece.load(narrowed).encode("a").isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) { SentencePiece.load(narrowed) }
    }

    @Test
    fun truncatedFieldsAreRejected() {
        val truncated = listOf(
            byteArrayOf(0x0A), // field 1, wire 2, missing length
            byteArrayOf(0x0A, 0x05.toByte(), 0x61), // string shorter than declared
            byteArrayOf(0x0A, 0x03, 0x0A, 0x02, 0x61), // nested string claims 2 bytes, only 1 inside
            byteArrayOf(0x0A, 0x02, 0x12, 0x05), // piece score wire 5, missing four bytes
            byteArrayOf(0x08), // varint field with no value
            byteArrayOf(0x0B), // group start with no end
            byteArrayOf(0x0C), // unexpected end group
            byteArrayOf(0x0A, 0x02, 0x0A, 0x80.toByte()), // string length varint continues past end
        )
        for ((index, bytes) in truncated.withIndex()) {
            assertThrows("truncated case $index", IllegalArgumentException::class.java) { SentencePiece.load(bytes) }
        }
    }

    @Test
    fun deepGroupsAreRejectedWithoutStackOverflow() {
        // 200k start-group tags followed by one end-group per level: the old reader recursed
        // once per level and overflowed the stack; the capped reader throws at depth 64.
        val starts = ByteArray(200_000) { 0x33 } // field 6, wire 3 (0x33 = (6 shl 3) or 3)
        val ends = ByteArray(200_000) { 0x34 } // field 6, wire 4
        val hostile = concat(piece("a", 0f, 1), starts, ends)
        val error = assertThrows(IllegalArgumentException::class.java) { SentencePiece.load(hostile) }
        assertTrue("message '${error.message}'", error.message.orEmpty().contains("nested too deeply"))
    }
}
