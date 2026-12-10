package org.quesel.core.mt

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Review 3.6: the compact array trie must encode exactly like the HashMap trie it replaced.
 * A reference encoder in this test is the old node/child-map implementation, run on the same
 * synthetic model and random inputs.
 */
class SentencePieceTrieTest {

    private class PieceData(val text: String, val score: Float, val type: Int)

    /** The trie and unigram Viterbi of the old implementation, kept independent of production. */
    private class Reference(private val pieces: List<PieceData>, unkId: Int) {
        private class Node {
            val children = HashMap<Char, Node>()
            var pieceIndex = -1
        }

        private val root = Node()
        private val userRoot = Node()
        private val minScore: Float
        private val unkScore: Float
        private val unkText: String

        init {
            var minimum = Float.POSITIVE_INFINITY
            for ((index, piece) in pieces.withIndex()) {
                if (piece.score < minimum) minimum = piece.score
                when (piece.type) {
                    1 -> insert(root, piece.text, index)
                    4 -> insert(userRoot, piece.text, index)
                }
            }
            minScore = if (minimum.isFinite()) minimum else 0f
            unkScore = minScore - 10f
            val resolved = if (unkId in pieces.indices) unkId else pieces.indexOfFirst { it.type == 2 }.takeIf { it >= 0 } ?: 0
            unkText = pieces[resolved].text
        }

        private fun insert(root: Node, text: String, index: Int) {
            var node = root
            for (c in text) node = node.children.getOrPut(c) { Node() }
            node.pieceIndex = index
        }

        private fun longestPrefix(root: Node, text: String, start: Int): Int {
            var node: Node? = root
            var cursor = start
            var found = -1
            while (cursor < text.length) {
                node = node?.children?.get(text[cursor]) ?: break
                cursor++
                if (node.pieceIndex >= 0) found = node.pieceIndex
            }
            return found
        }

        fun encode(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val result = ArrayList<String>()
            var segmentStart = 0
            var index = 0
            while (index < text.length) {
                val userPiece = longestPrefix(userRoot, text, index)
                if (userPiece >= 0) {
                    if (index > segmentStart) encodeSegment(text, segmentStart, index, result)
                    result.add(pieces[userPiece].text)
                    index += pieces[userPiece].text.length
                    segmentStart = index
                } else {
                    index += Character.charCount(text.codePointAt(index))
                }
            }
            if (segmentStart < text.length) encodeSegment(text, segmentStart, text.length, result)
            return result
        }

        private fun encodeSegment(text: String, from: Int, to: Int, out: MutableList<String>) {
            val length = to - from
            if (length == 0) return
            val best = FloatArray(length + 1) { Float.NEGATIVE_INFINITY }
            val previous = IntArray(length + 1)
            val chosen = IntArray(length + 1) { -1 }
            best[0] = 0f
            for (offset in 0 until length) {
                val base = best[offset]
                if (base == Float.NEGATIVE_INFINITY) continue
                val position = from + offset
                var node: Node? = root
                var cursor = position
                var matched = false
                while (cursor < to) {
                    node = node?.children?.get(text[cursor]) ?: break
                    cursor++
                    val pieceIndex = node.pieceIndex
                    if (pieceIndex >= 0) {
                        matched = true
                        val target = cursor - from
                        val score = base + pieces[pieceIndex].score
                        if (score > best[target]) {
                            best[target] = score
                            previous[target] = offset
                            chosen[target] = pieceIndex
                        }
                    }
                }
                if (!matched) {
                    val target = offset + Character.charCount(text.codePointAt(position))
                    if (target > length) continue
                    val score = base + unkScore
                    if (score > best[target]) {
                        best[target] = score
                        previous[target] = offset
                        chosen[target] = -1
                    }
                }
            }
            var end = length
            val reversed = ArrayList<Int>()
            while (end > 0) {
                reversed.add(chosen[end])
                end = previous[end]
            }
            var lastWasUnknown = false
            for (k in reversed.indices.reversed()) {
                val pieceIndex = reversed[k]
                if (pieceIndex < 0) {
                    if (!lastWasUnknown) out.add(unkText)
                    lastWasUnknown = true
                } else {
                    out.add(pieces[pieceIndex].text)
                    lastWasUnknown = false
                }
            }
        }
    }

    private fun varint(value: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var v = value
        while (true) {
            val low = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) { out.write(low); return out.toByteArray() }
            out.write(low or 0x80)
        }
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    private fun fixed32(bits: Int) = byteArrayOf(
        bits.toByte(), (bits ushr 8).toByte(), (bits ushr 16).toByte(), (bits ushr 24).toByte(),
    )

    private fun bytes(vararg parts: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    /** ModelProto with the normalizer disabled, so the reference can encode the input as-is. */
    private fun model(pieces: List<PieceData>, unkId: Int): ByteArray {
        val messages = pieces.map { piece ->
            val text = piece.text.toByteArray()
            bytes(
                tag(1, 2), varint(text.size.toLong()), text,
                tag(2, 5), fixed32(piece.score.toRawBits()),
                tag(3, 0), varint(piece.type.toLong()),
            )
        }
        val trainer = bytes(tag(40, 0), varint(unkId.toLong()))
        val normalizer = bytes(tag(3, 0), varint(0), tag(4, 0), varint(0), tag(5, 0), varint(0))
        val fields = ArrayList<ByteArray>()
        for (message in messages) fields.add(bytes(tag(1, 2), varint(message.size.toLong()), message))
        fields.add(bytes(tag(2, 2), varint(trainer.size.toLong()), trainer))
        fields.add(bytes(tag(3, 2), varint(normalizer.size.toLong()), normalizer))
        return bytes(*fields.toTypedArray())
    }

    @Test
    fun compactTrieEncodesLikeTheHashMapTrie() {
        val random = Random(42)
        val pieces = ArrayList<PieceData>()
        pieces.add(PieceData("<unk>", 0f, 2))
        pieces.add(PieceData("a", -1f, 1))
        pieces.add(PieceData("ab", -2f, 1))
        pieces.add(PieceData("ab", -0.5f, 1)) // duplicate: the later piece wins
        pieces.add(PieceData("abc", -1.5f, 1))
        pieces.add(PieceData("b", -2.5f, 1))
        pieces.add(PieceData("bc", -1f, 1))
        pieces.add(PieceData("bc", -3f, 4)) // user-defined: segmented before the unigram run
        pieces.add(PieceData(" ", -4f, 1))
        pieces.add(PieceData("", -9f, 1))
        repeat(60) {
            val length = 1 + random.nextInt(4)
            val text = buildString { repeat(length) { append("abcde".random(random)) } }
            pieces.add(PieceData(text, -random.nextFloat() * 5f, 1))
        }
        val encoded = SentencePiece.load(model(pieces, unkId = 0))
        val reference = Reference(pieces, unkId = 0)
        var compared = 0
        repeat(2000) {
            val length = random.nextInt(24)
            val text = buildString {
                repeat(length) { append("abcde z\u00E9".random(random)) }
            }
            assertEquals("pieces for '$text'", reference.encode(text), encoded.encode(text))
            compared++
        }
        assertEquals(2000, compared)
    }
}
