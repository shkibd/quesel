package org.quesel.core.verify.core

import java.text.Normalizer

/**
 * Hand-written reader for a BaseSentencePiece `ModelProto` plus the unigram Viterbi encoder used by
 * Opus-MT. Only the parts needed for inference are interpreted; unknown protobuf fields are
 * skipped according to their wire type.
 */
class BaseSentencePiece private constructor(
    private val pieces: Array<Piece>,
    private val normalizer: NormalizerSpec,
    private val unkId: Int,
) {

    private class Piece(val text: String, val score: Float, val type: Int)

    private class NormalizerSpec(
        val addDummyPrefix: Boolean,
        val removeExtraWhitespaces: Boolean,
        val escapeWhitespaces: Boolean,
    )

    private class TrieNode {
        var children: HashMap<Char, TrieNode>? = null
        var pieceIndex: Int = -1
    }

    private val normalRoot = TrieNode()
    private val userDefinedRoot = TrieNode()
    private val minScore: Float
    private val unkScore: Float
    private val unkText: String

    init {
        require(pieces.isNotEmpty()) { "BaseSentencePiece model has no pieces" }
        var minimum = Float.POSITIVE_INFINITY
        for (index in pieces.indices) {
            val piece = pieces[index]
            if (piece.score < minimum) minimum = piece.score
            when (piece.type) {
                TYPE_NORMAL -> insert(normalRoot, piece.text, index)
                TYPE_USER_DEFINED -> insert(userDefinedRoot, piece.text, index)
            }
        }
        minScore = if (minimum.isFinite()) minimum else 0f
        unkScore = minScore - UNK_PENALTY
        val resolvedUnk = if (unkId in pieces.indices) unkId else {
            pieces.indexOfFirst { it.type == TYPE_UNKNOWN }.takeIf { it >= 0 } ?: 0
        }
        unkText = pieces[resolvedUnk].text
    }

    /** Unigram segmentation; returns model piece strings (unknown runs collapse to `<unk>`). */
    fun encode(text: String): List<String> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return emptyList()

        val result = ArrayList<String>()
        var segmentStart = 0
        var index = 0
        while (index < normalized.length) {
            val userPiece = longestPrefix(userDefinedRoot, normalized, index)
            if (userPiece >= 0) {
                if (index > segmentStart) {
                    encodeSegment(normalized, segmentStart, index, result)
                }
                result.add(pieces[userPiece].text)
                index += pieces[userPiece].text.length
                segmentStart = index
            } else {
                index += Character.charCount(normalized.codePointAt(index))
            }
        }
        if (segmentStart < normalized.length) {
            encodeSegment(normalized, segmentStart, normalized.length, result)
        }
        return result
    }

    private fun encodeSegment(text: String, from: Int, to: Int, out: MutableList<String>) {
        val length = to - from
        if (length == 0) return
        val best = FloatArray(length + 1) { Float.NEGATIVE_INFINITY }
        val previous = IntArray(length + 1)
        val chosenPiece = IntArray(length + 1) { -1 }
        best[0] = 0f

        for (offset in 0 until length) {
            val base = best[offset]
            if (base == Float.NEGATIVE_INFINITY) continue
            val position = from + offset
            var node: TrieNode? = normalRoot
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
                        chosenPiece[target] = pieceIndex
                    }
                }
            }
            if (!matched) {
                val charCount = Character.charCount(text.codePointAt(position))
                val target = offset + charCount
                if (target > length) continue
                val score = base + unkScore
                if (score > best[target]) {
                    best[target] = score
                    previous[target] = offset
                    chosenPiece[target] = -1
                }
            }
        }

        var end = length
        val reversed = ArrayList<Int>()
        while (end > 0) {
            reversed.add(chosenPiece[end])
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

    private fun longestPrefix(root: TrieNode, text: String, start: Int): Int {
        var node: TrieNode? = root
        var cursor = start
        var found = -1
        while (cursor < text.length) {
            node = node?.children?.get(text[cursor]) ?: break
            cursor++
            if (node.pieceIndex >= 0) found = node.pieceIndex
        }
        return found
    }

    private fun normalize(text: String): String {
        var value = Normalizer.normalize(text, Normalizer.Form.NFKC)
        value = mapSpecialCharacters(value)
        if (normalizer.removeExtraWhitespaces) {
            value = collapseWhitespace(value)
        }
        if (value.isEmpty()) return ""
        if (normalizer.addDummyPrefix && value[0] != ' ') {
            value = " $value"
        }
        if (normalizer.escapeWhitespaces) {
            value = value.replace(' ', '\u2581')
        }
        return value
    }

    /**
     * Approximates the `nmt_nfkc` precompiled charsmap: BaseSentencePiece maps its own whitespace
     * marker and zero-width spaces to an ordinary space before whitespace cleanup.
     */
    private fun mapSpecialCharacters(value: String): String {
        var changed = false
        val sb = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            index += Character.charCount(codePoint)
            when (codePoint) {
                0x2581, 0x200B, 0xFEFF -> {
                    sb.append(' ')
                    changed = true
                }
                else -> sb.appendCodePoint(codePoint)
            }
        }
        return if (changed) sb.toString() else value
    }

    private fun collapseWhitespace(value: String): String {
        val sb = StringBuilder(value.length)
        var pendingSpace = false
        var started = false
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            index += Character.charCount(codePoint)
            if (codePoint == ' '.code || Character.isWhitespace(codePoint)) {
                if (started) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.appendCodePoint(codePoint)
                started = true
            }
        }
        return sb.toString()
    }

    private fun insert(root: TrieNode, text: String, pieceIndex: Int) {
        var node = root
        for (c in text) {
            var children = node.children
            if (children == null) {
                children = HashMap()
                node.children = children
            }
            node = children.getOrPut(c) { TrieNode() }
        }
        node.pieceIndex = pieceIndex
    }

    companion object {
        private const val TYPE_NORMAL = 1
        private const val TYPE_UNKNOWN = 2
        private const val TYPE_USER_DEFINED = 4
        private const val UNK_PENALTY = 10f

        fun load(bytes: ByteArray): BaseSentencePiece {
            val pieces = ArrayList<Piece>()
            var unkId = -1
            var byteFallback = false
            var addDummyPrefix = true
            var removeExtraWhitespaces = true
            var escapeWhitespaces = true

            val top = ProtoReader(bytes, 0, bytes.size)
            while (top.hasMore()) {
                val tag = top.readVarint().toInt()
                val field = tag ushr 3
                when (tag and 7) {
                    2 -> when (field) {
                        1 -> parsePiece(top.readMessage(), pieces)
                        2 -> {
                            val trainer = top.readMessage()
                            while (trainer.hasMore()) {
                                val trainerTag = trainer.readVarint().toInt()
                                when (trainerTag ushr 3) {
                                    40 -> if (trainerTag and 7 == 0) unkId = trainer.readVarint().toInt()
                                    35 -> if (trainerTag and 7 == 0) byteFallback = trainer.readVarint() != 0L
                                    else -> trainer.skip(trainerTag and 7, trainerTag ushr 3)
                                }
                            }
                        }
                        3 -> {
                            val spec = top.readMessage()
                            while (spec.hasMore()) {
                                val specTag = spec.readVarint().toInt()
                                when (specTag ushr 3) {
                                    3 -> if (specTag and 7 == 0) addDummyPrefix = spec.readVarint() != 0L
                                    4 -> if (specTag and 7 == 0) removeExtraWhitespaces = spec.readVarint() != 0L
                                    5 -> if (specTag and 7 == 0) escapeWhitespaces = spec.readVarint() != 0L
                                    else -> spec.skip(specTag and 7, specTag ushr 3)
                                }
                            }
                        }
                        else -> top.skip(2, field)
                    }
                    else -> top.skip(tag and 7, field)
                }
            }

            // The Opus-MT/Firefox models in use do not set byte_fallback; implement it if a model
            // needs it, but never silently mis-tokenize such a model with <unk>.
            require(!byteFallback) { "byte fallback models are not supported" }
            return BaseSentencePiece(
                pieces.toTypedArray(),
                NormalizerSpec(addDummyPrefix, removeExtraWhitespaces, escapeWhitespaces),
                unkId,
            )
        }

        private fun parsePiece(proto: ProtoReader, out: MutableList<Piece>) {
            var text = ""
            var score = 0f
            var type = TYPE_NORMAL
            while (proto.hasMore()) {
                val tag = proto.readVarint().toInt()
                when (tag ushr 3) {
                    1 -> if (tag and 7 == 2) text = proto.readString()
                    2 -> if (tag and 7 == 5) score = Float.fromBits(proto.readFixed32())
                    3 -> if (tag and 7 == 0) type = proto.readVarint().toInt()
                    else -> proto.skip(tag and 7, tag ushr 3)
                }
            }
            out.add(Piece(text, score, type))
        }
    }

    private class ProtoReader(private val data: ByteArray, private var pos: Int, private val end: Int) {
        fun hasMore(): Boolean = pos < end

        fun readVarint(): Long {
            var value = 0L
            var shift = 0
            while (pos < end) {
                val byte = data[pos++].toInt() and 0xFF
                value = value or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
                if (shift >= 64) throw IllegalArgumentException("protobuf varint overflow")
            }
            throw IllegalArgumentException("truncated protobuf varint")
        }

        fun readFixed32(): Int {
            if (pos + 4 > end) throw IllegalArgumentException("truncated protobuf fixed32")
            val value = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return value
        }

        fun readMessage(): ProtoReader {
            val size = readVarint().toInt()
            if (size < 0 || pos + size > end) throw IllegalArgumentException("truncated protobuf message")
            val start = pos
            pos += size
            return ProtoReader(data, start, start + size)
        }

        fun readString(): String {
            val size = readVarint().toInt()
            if (size < 0 || pos + size > end) throw IllegalArgumentException("truncated protobuf string")
            val value = String(data, pos, size, Charsets.UTF_8)
            pos += size
            return value
        }

        fun skip(wireType: Int, fieldNumber: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> advance(8)
                2 -> {
                    val size = readVarint().toInt()
                    if (size < 0) throw IllegalArgumentException("negative protobuf length")
                    advance(size)
                }
                3 -> {
                    while (true) {
                        val tag = readVarint().toInt()
                        if (tag and 7 == 4) {
                            if (tag ushr 3 != fieldNumber) {
                                throw IllegalArgumentException("mismatched protobuf end group")
                            }
                            return
                        }
                        skip(tag and 7, tag ushr 3)
                    }
                }
                4 -> throw IllegalArgumentException("unexpected protobuf end group")
                5 -> advance(4)
                else -> throw IllegalArgumentException("unknown protobuf wire type $wireType")
            }
        }

        private fun advance(count: Int) {
            if (count < 0 || pos + count > end) throw IllegalArgumentException("truncated protobuf field")
            pos += count
        }
    }
}
