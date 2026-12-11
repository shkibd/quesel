package org.quesel.core.mt

import java.text.Normalizer

/**
 * Hand-written reader for a SentencePiece `ModelProto` plus the unigram Viterbi encoder used by
 * Opus-MT. Only the parts needed for inference are interpreted; unknown protobuf fields are
 * skipped according to their wire type.
 */
class SentencePiece private constructor(
    private val pieces: Array<Piece>,
    private val normalizer: NormalizerSpec,
    private val unkId: Int,
) {

    private class NormalizerSpec(
        val addDummyPrefix: Boolean,
        val removeExtraWhitespaces: Boolean,
        val escapeWhitespaces: Boolean,
    )

    private val normalTrie: PieceTrie
    private val userDefinedTrie: PieceTrie
    private val minScore: Float
    private val unkScore: Float
    private val unkText: String

    init {
        require(pieces.isNotEmpty()) { "SentencePiece model has no pieces" }
        var minimum = Float.POSITIVE_INFINITY
        for (index in pieces.indices) {
            val piece = pieces[index]
            if (piece.score < minimum) minimum = piece.score
        }
        minScore = if (minimum.isFinite()) minimum else 0f
        unkScore = minScore - UNK_PENALTY
        val resolvedUnk = if (unkId in pieces.indices) unkId else {
            pieces.indexOfFirst { it.type == TYPE_UNKNOWN }.takeIf { it >= 0 } ?: 0
        }
        unkText = pieces[resolvedUnk].text
        normalTrie = PieceTrie.build(pieces, TYPE_NORMAL)
        userDefinedTrie = PieceTrie.build(pieces, TYPE_USER_DEFINED)
    }

    /** Unigram segmentation; returns model piece strings (unknown runs collapse to `<unk>`). */
    fun encode(text: String): List<String> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return emptyList()

        val result = ArrayList<String>()
        var segmentStart = 0
        var index = 0
        while (index < normalized.length) {
            val userPiece = longestPrefix(userDefinedTrie, normalized, index)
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
            var node = 0
            var cursor = position
            var matched = false
            while (cursor < to) {
                node = normalTrie.child(node, text[cursor])
                if (node < 0) break
                cursor++
                val pieceIndex = normalTrie.pieceAt(node)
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
        // Each step moves at least one code unit back, so `length` slots always suffice; a
        // primitive array avoids boxing one Int per piece on every line.
        val reversed = IntArray(length)
        var count = 0
        while (end > 0) {
            reversed[count++] = chosenPiece[end]
            end = previous[end]
        }
        var lastWasUnknown = false
        for (k in count - 1 downTo 0) {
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

    private fun longestPrefix(trie: PieceTrie, text: String, start: Int): Int {
        var node = 0
        var cursor = start
        var found = -1
        while (cursor < text.length) {
            node = trie.child(node, text[cursor])
            if (node < 0) break
            cursor++
            val pieceIndex = trie.pieceAt(node)
            if (pieceIndex >= 0) found = pieceIndex
        }
        return found
    }

    private fun normalize(text: String): String {
        // NFKC is the identity on printable ASCII (the common OCR, chat and query input), so the
        // normaliser's copy is skipped there; every other string is normalised as before.
        var value = if (isPrintableAscii(text)) text else Normalizer.normalize(text, Normalizer.Form.NFKC)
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

    private fun isPrintableAscii(text: String): Boolean {
        for (index in text.indices) {
            val c = text[index]
            if (c < ' ' || c > '~') return false
        }
        return true
    }

    /**
     * Approximates the `nmt_nfkc` precompiled charsmap: SentencePiece maps its own whitespace
     * marker and zero-width spaces to an ordinary space before whitespace cleanup.
     */
    private fun mapSpecialCharacters(value: String): String {
        // Almost every input is free of these; the scan avoids a StringBuilder copy for it.
        if (value.indexOf('\u2581') < 0 && value.indexOf('\u200B') < 0 && value.indexOf('\uFEFF') < 0) return value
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

    companion object {
        private const val TYPE_NORMAL = 1
        private const val TYPE_UNKNOWN = 2
        private const val TYPE_USER_DEFINED = 4
        private const val UNK_PENALTY = 10f
        /** Protobuf messages in the wild nest a few levels; groups are not used by SentencePiece at all. */
        private const val MAX_GROUP_DEPTH = 64

        fun load(bytes: ByteArray): SentencePiece {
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
            return SentencePiece(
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
            val size = readLength()
            val start = pos
            pos += size
            return ProtoReader(data, start, start + size)
        }

        fun readString(): String {
            val size = readLength()
            val value = String(data, pos, size, Charsets.UTF_8)
            pos += size
            return value
        }

        /**
         * A length prefix is an unsigned 64-bit varint, but it must name a range inside this
         * message: narrowing it to Int first would turn a huge length into a small positive one
         * and let the reader walk into another field's bytes.
         */
        private fun readLength(): Int {
            val value = readVarint()
            if (value < 0 || value > Int.MAX_VALUE) throw IllegalArgumentException("truncated protobuf field")
            val length = value.toInt()
            if (length > end - pos) throw IllegalArgumentException("truncated protobuf field")
            return length
        }

        fun skip(wireType: Int, fieldNumber: Int) {
            skip(wireType, fieldNumber, 0)
        }

        private fun skip(wireType: Int, fieldNumber: Int, depth: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> advance(8)
                2 -> advance(readLength())
                3 -> {
                    // Groups nest without a size prefix; a malicious or corrupt file must not
                    // recurse until the stack overflows.
                    if (depth >= MAX_GROUP_DEPTH) throw IllegalArgumentException("protobuf groups nested too deeply")
                    while (true) {
                        val tag = readVarint().toInt()
                        if (tag and 7 == 4) {
                            if (tag ushr 3 != fieldNumber) {
                                throw IllegalArgumentException("mismatched protobuf end group")
                            }
                            return
                        }
                        skip(tag and 7, tag ushr 3, depth + 1)
                    }
                }
                4 -> throw IllegalArgumentException("unexpected protobuf end group")
                5 -> advance(4)
                else -> throw IllegalArgumentException("unknown protobuf wire type $wireType")
            }
        }

        private fun advance(count: Int) {
            if (count < 0 || count > end - pos) throw IllegalArgumentException("truncated protobuf field")
            pos += count
        }
    }
}
