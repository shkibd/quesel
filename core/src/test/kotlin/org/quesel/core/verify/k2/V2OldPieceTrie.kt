package org.quesel.core.verify.k2

/** One V2OldSentencePiece model piece; only what the unigram tokenizer reads. */
internal class V2OldPiece(val text: String, val score: Float, val type: Int)

/**
 * A trie over character edges, all nodes in flat arrays: [firstEdge]/[edgeCount] delimit a
 * node's children in [edgeChars] (sorted by character) and [edgeChildren], and [pieceIndex] is
 * the piece that ends at a node or -1. A HashMap node per character cost hundreds of bytes
 * each; this is about twenty.
 */
internal class V2OldPieceTrie private constructor(
    private val firstEdge: IntArray,
    private val edgeCount: IntArray,
    private val edgeChars: CharArray,
    private val edgeChildren: IntArray,
    private val pieceIndex: IntArray,
) {
    /** The child of [node] for [ch], or -1. */
    fun child(node: Int, ch: Char): Int {
        var low = firstEdge[node]
        var high = low + edgeCount[node] - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val edge = edgeChars[middle]
            when {
                edge < ch -> low = middle + 1
                edge > ch -> high = middle - 1
                else -> return edgeChildren[middle]
            }
        }
        return -1
    }

    fun pieceAt(node: Int): Int = pieceIndex[node]

    companion object {
        /**
         * Builds the trie for [type] in one sorted pass. Pieces sorted by text share their
         * prefixes, so a node's children are created in character order and can be laid out in
         * one contiguous range.
         */
        fun build(pieces: Array<V2OldPiece>, type: Int): V2OldPieceTrie {
            val order = ArrayList<Int>()
            var characters = 0
            var longest = 0
            for (index in pieces.indices) {
                val piece = pieces[index]
                if (piece.type != type) continue
                order.add(index)
                characters += piece.text.length
                longest = maxOf(longest, piece.text.length)
            }
            order.sortWith { a, b ->
                val byText = pieces[a].text.compareTo(pieces[b].text)
                if (byText != 0) byText else a.compareTo(b)
            }
            val capacity = characters + 1
            val parent = IntArray(capacity) { -1 }
            val nodeChar = CharArray(capacity)
            val terminal = IntArray(capacity) { -1 }
            val path = IntArray(longest + 1)
            var nodes = 1
            var previous = ""
            for (index in order) {
                val text = pieces[index].text
                var common = 0
                val limit = minOf(previous.length, text.length)
                while (common < limit && previous[common] == text[common]) common++
                path[0] = 0
                var node = path[common]
                for (depth in common until text.length) {
                    val child = nodes++
                    parent[child] = node
                    nodeChar[child] = text[depth]
                    path[depth + 1] = child
                    node = child
                }
                // A duplicate text keeps the later piece, like the original insertion order.
                terminal[node] = index
                previous = text
            }
            val firstEdge = IntArray(nodes)
            val edgeCount = IntArray(nodes)
            for (node in 1 until nodes) edgeCount[parent[node]]++
            var offset = 0
            for (node in 0 until nodes) {
                firstEdge[node] = offset
                offset += edgeCount[node]
            }
            val cursor = firstEdge.copyOf()
            val edgeChars = CharArray(nodes - 1)
            val edgeChildren = IntArray(nodes - 1)
            for (child in 1 until nodes) {
                val slot = cursor[parent[child]]++
                edgeChars[slot] = nodeChar[child]
                edgeChildren[slot] = child
            }
            return V2OldPieceTrie(firstEdge, edgeCount, edgeChars, edgeChildren, terminal.copyOf(nodes))
        }
    }
}
