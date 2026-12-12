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
    private val hasUserPieces: Boolean
    private val minScore: Float
    private val unkScore: Float
    private val unkText: String

    init {
        require(pieces.isNotEmpty()) { "SentencePiece model has no pieces" }
        var minimum = Float.POSITIVE_INFINITY
        var userPieces = false
        for (index in pieces.indices) {
            val piece = pieces[index]
            if (piece.score < minimum) minimum = piece.score
            if (piece.type == TYPE_USER_DEFINED) userPieces = true
        }
        minScore = if (minimum.isFinite()) minimum else 0f
        unkScore = minScore - UNK_PENALTY
        val resolvedUnk = if (unkId in pieces.indices) unkId else {
            pieces.indexOfFirst { it.type == TYPE_UNKNOWN }.takeIf { it >= 0 } ?: 0
        }
        unkText = pieces[resolvedUnk].text
        normalTrie = PieceTrie.build(pieces, TYPE_NORMAL)
        userDefinedTrie = PieceTrie.build(pieces, TYPE_USER_DEFINED)
        hasUserPieces = userPieces
    }

    /** Unigram segmentation; returns model piece strings (unknown runs collapse to `<unk>`). */
    fun encode(text: String): List<String> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return emptyList()

        val result = ArrayList<String>()
        val scratch = SentencePieceScratch()
        if (!hasUserPieces) {
            // No user-defined piece can split the text, so one segment covers the whole input.
            encodeSegment(normalized, 0, normalized.length, result, scratch)
            return result
        }
        var segmentStart = 0
        var index = 0
        while (index < normalized.length) {
            val userPiece = longestPrefix(userDefinedTrie, normalized, index)
            if (userPiece >= 0) {
                if (index > segmentStart) {
                    encodeSegment(normalized, segmentStart, index, result, scratch)
                }
                result.add(pieces[userPiece].text)
                index += pieces[userPiece].text.length
                segmentStart = index
            } else {
                index += Character.charCount(normalized.codePointAt(index))
            }
        }
        if (segmentStart < normalized.length) {
            encodeSegment(normalized, segmentStart, normalized.length, result, scratch)
        }
        return result
    }

    private fun encodeSegment(text: String, from: Int, to: Int, out: MutableList<String>, scratch: SentencePieceScratch) {
        val length = to - from
        if (length == 0) return
        // Arrays are reused across the segments of this call; best is the only one with a
        // reachable/unreachable state, so reset() clears just that.
        scratch.reset(length)
        val best = scratch.best
        val previous = scratch.previous
        val chosenPiece = scratch.chosenPiece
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
        // A segment can be unreachable when a truncated surrogate ends it; the old freshly
        // allocated previous/chosenPiece pairs (0, -1) then made the backtrack emit one <unk>.
        if (best[length] == Float.NEGATIVE_INFINITY) {
            previous[length] = 0
            chosenPiece[length] = -1
        }
        // Each step moves at least one code unit back, so `length` slots always suffice; a
        // primitive array avoids boxing one Int per piece on every line.
        val reversed = scratch.reversed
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

    /**
     * One pass over the NFKC text: maps the special characters, collapses whitespace (when the
     * model asks for it), adds the dummy prefix and escapes spaces. The four old passes produced
     * the same string; keeping them apart copied the line once per pass.
     */
    internal fun normalize(text: String): String {
        // NFKC is the identity on printable ASCII (the common OCR, chat and query input), so the
        // normaliser's copy is skipped there; every other string is normalised as before.
        val source = if (isPrintableAscii(text)) text else Normalizer.normalize(text, Normalizer.Form.NFKC)
        if (source.isEmpty()) return ""
        val out = StringBuilder(source.length + 2)
        var pendingSpace = false
        var emitted = false
        var index = 0
        while (index < source.length) {
            val raw = source.codePointAt(index)
            index += Character.charCount(raw)
            val codePoint = when (raw) {
                // SentencePiece maps its own whitespace marker and zero-width spaces to an
                // ordinary space before whitespace cleanup.
                0x2581, 0x200B, 0xFEFF -> ' '.code
                else -> raw
            }
            if (normalizer.removeExtraWhitespaces &&
                (codePoint == ' '.code || Character.isWhitespace(codePoint))
            ) {
                if (emitted) pendingSpace = true
                continue
            }
            if (pendingSpace) {
                out.append(if (normalizer.escapeWhitespaces) '\u2581' else ' ')
                pendingSpace = false
            }
            if (!emitted) {
                emitted = true
                // The old code looked at the first character of the collapsed value: a leading
                // ordinary space meant no prefix, anything else got one.
                if (normalizer.addDummyPrefix && codePoint != ' '.code) {
                    out.append(if (normalizer.escapeWhitespaces) '\u2581' else ' ')
                }
            }
            if (normalizer.escapeWhitespaces && codePoint == ' '.code) out.append('\u2581')
            else out.appendCodePoint(codePoint)
        }
        return out.toString()
    }

    private fun isPrintableAscii(text: String): Boolean {
        for (index in text.indices) {
            val c = text[index]
            if (c < ' ' || c > '~') return false
        }
        return true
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
