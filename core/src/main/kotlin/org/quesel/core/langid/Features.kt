package org.quesel.core.langid

/** Feature extraction and the forward pass of CLD3's embedding network. */
internal object Features {
    private const val CONCAT_SIZE = 80
    /** Audit 2.1 called this a hang hazard; [TextSqueeze.select] caps the input near 705 bytes. */
    private const val COUNTER_CAPACITY = 4096

    fun scores(model: Cld3Model, text: ByteArray): FloatArray {
        val concat = FloatArray(CONCAT_SIZE)
        // The character segmentation and transformed buffer do not depend on the n-gram size:
        // build them once instead of once per embedding.
        val chars = Chars(text)
        val ngram = ByteArray(4 * 4 + 4)
        addNgrams(model, model.embeddings[0], concat, chars, ngram, size = 2, dimensions = 1000)
        addNgrams(model, model.embeddings[1], concat, chars, ngram, size = 4, dimensions = 5000)
        addRelevantScripts(model, model.embeddings[2], concat, text)
        addScript(model, model.embeddings[3], concat, text)
        addNgrams(model, model.embeddings[4], concat, chars, ngram, size = 3, dimensions = 5000)
        addNgrams(model, model.embeddings[5], concat, chars, ngram, size = 1, dimensions = 100)
        return forward(model, concat)
    }

    private fun forward(model: Cld3Model, concat: FloatArray): FloatArray {
        val hidden = FloatArray(model.hiddenCols)
        System.arraycopy(model.hiddenBias, 0, hidden, 0, hidden.size)
        for (input in 0 until model.hiddenRows) {
            val scale = concat[input]
            val row = input * model.hiddenCols
            for (out in hidden.indices) hidden[out] += model.hidden[row + out] * scale
        }
        val scores = FloatArray(model.softmaxCols)
        System.arraycopy(model.softmaxBias, 0, scores, 0, scores.size)
        for (input in 0 until model.softmaxRows) {
            val value = hidden[input]
            if (value > 0f) {
                val row = input * model.softmaxCols
                for (out in scores.indices) scores[out] += model.softmax[row + out] * value
            }
        }
        return scores
    }

    /**
     * The text's characters and its transformed form: a `^` before the text, `$ ^` for each
     * space, a `$` after it. Built once in [scores] for every n-gram size.
     */
    private class Chars(text: ByteArray) {
        val transformedStarts: IntArray
        val transformedLengths: IntArray
        val transformed: ByteArray
        /** Entries in [transformed], not characters in the source text. */
        val count: Int

        init {
            val starts = IntArray(text.size)
            val lengths = IntArray(text.size)
            var chars = 0
            var position = 0
            while (position < text.size) {
                val length = Scripts.oneCharLen(text[position].toInt() and 0xFF)
                if (position + length > text.size) break
                starts[chars] = position
                lengths[chars] = length
                chars++
                position += length
            }
            transformedStarts = IntArray(chars * 3 + 3)
            transformedLengths = IntArray(chars * 3 + 3)
            transformed = ByteArray(text.size * 3 + 8)
            var used = 0
            var added = 0
            fun addChar(source: ByteArray, start: Int, length: Int) {
                transformedStarts[added] = used
                transformedLengths[added] = length
                System.arraycopy(source, start, transformed, used, length)
                used += length
                added++
            }
            fun addByte(value: Byte) {
                transformedStarts[added] = used
                transformedLengths[added] = 1
                transformed[used++] = value
                added++
            }
            addByte('^'.code.toByte())
            for (index in 0 until chars) {
                if (lengths[index] == 1 && text[starts[index]] == ' '.code.toByte()) {
                    addByte('$'.code.toByte())
                    addByte(' '.code.toByte())
                    addByte('^'.code.toByte())
                } else {
                    addChar(text, starts[index], lengths[index])
                }
            }
            addByte('$'.code.toByte())
            count = added
        }
    }

    private fun addNgrams(
        model: Cld3Model,
        embedding: Cld3Model.Embedding,
        concat: FloatArray,
        chars: Chars,
        ngram: ByteArray,
        size: Int,
        dimensions: Int,
    ) {
        if (embedding.dim != embedding.cols) return
        val counter = Counter(COUNTER_CAPACITY)
        var total = 0
        for (start in 0..chars.count - size) {
            var length = 0
            var okay = true
            for (offset in 0 until size) {
                val index = start + offset
                if (chars.transformedLengths[index] == 1 && chars.transformed[chars.transformedStarts[index]] == ' '.code.toByte()) {
                    okay = false
                    break
                }
                val charStart = chars.transformedStarts[index]
                val charLength = chars.transformedLengths[index]
                System.arraycopy(chars.transformed, charStart, ngram, length, charLength)
                length += charLength
            }
            if (!okay) continue
            val id = ((hash32(ngram, length).toLong() and 0xFFFFFFFFL) % dimensions).toInt()
            counter.add(id)
            total++
        }
        if (total == 0) return
        val norm = total.toFloat()
        var slot = 0
        while (slot < counter.keys.size) {
            val key = counter.keys[slot]
            if (key != 0) {
                addFeature(concat, embedding, key - 1, counter.counts[slot] / norm)
            }
            slot++
        }
    }

    private fun addRelevantScripts(
        model: Cld3Model,
        embedding: Cld3Model.Embedding,
        concat: FloatArray,
        text: ByteArray,
    ) {
        val counts = IntArray(12)
        var total = 0
        var position = 0
        while (position < text.size) {
            val length = Scripts.oneCharLen(text[position].toInt() and 0xFF)
            if (position + length > text.size) break
            if (length == 1) {
                val value = text[position].toInt() and 0xFF
                if (value !in 'A'.code..'Z'.code && value !in 'a'.code..'z'.code) {
                    position++
                    continue
                }
            }
            val script = Scripts.coarseScript(text, position, length)
            if (script in counts.indices) counts[script]++
            total++
            position += length
        }
        if (total == 0) return
        for (script in counts.indices) {
            if (counts[script] > 0) {
                addFeature(concat, embedding, script, counts[script].toFloat() / total)
            }
        }
    }

    private fun addScript(
        model: Cld3Model,
        embedding: Cld3Model.Embedding,
        concat: FloatArray,
        text: ByteArray,
    ) {
        val scanner = ScriptScanner(text, 0, text.size)
        val span = ScriptScanner.Span()
        scanner.getOneScriptSpan(span)
        var script = span.ulscript
        if (script == Scripts.HANI) {
            var hangul = 0
            var other = 0
            var position = 0
            while (position < span.textBytes) {
                val codepoint = Scripts.decode(span.buffer, position, span.textBytes)
                if (codepoint < 0) {
                    position++
                    continue
                }
                position += Scripts.oneCharLen(span.buffer[position].toInt() and 0xFF)
                if (codepoint == 0x20) continue
                if (codepoint in 0x1100..0x11FF || codepoint in 0xA960..0xA97F ||
                    codepoint in 0xD7B0..0xD7FF || codepoint in 0x3130..0x318F ||
                    codepoint in 0xFFA0..0xFFDC || codepoint in 0xAC00..0xD7AF
                ) {
                    hangul++
                } else {
                    other++
                }
            }
            script = if (hangul > other) Scripts.NUM_ULSCRIPTS else Scripts.HANI
        }
        if (script in 0 until embedding.rows) addFeature(concat, embedding, script, 1f)
    }

    private fun addFeature(
        concat: FloatArray,
        embedding: Cld3Model.Embedding,
        id: Int,
        weight: Float,
    ) {
        if (id < 0 || id >= embedding.rows) return
        val scale = embedding.scales[id] * weight
        var source = id * embedding.cols
        var target = embedding.concatOffset
        while (source < (id + 1) * embedding.cols) {
            concat[target] += ((embedding.weights[source].toInt() and 0xFF) - 128) * scale
            source++
            target++
        }
    }

    private fun hash32(data: ByteArray, length: Int): Int {
        val m = 0x5bd1e995.toInt()
        var hash = 0xBEEF xor length
        var position = 0
        while (position + 4 <= length) {
            var value = (data[position].toInt() and 0xFF) or
                ((data[position + 1].toInt() and 0xFF) shl 8) or
                ((data[position + 2].toInt() and 0xFF) shl 16) or
                ((data[position + 3].toInt() and 0xFF) shl 24)
            value *= m
            value = value xor (value ushr 24)
            value *= m
            hash *= m
            hash = hash xor value
            position += 4
        }
        when (length - position) {
            3 -> {
                hash = hash xor ((data[position + 2].toInt() and 0xFF) shl 16)
                hash = hash xor ((data[position + 1].toInt() and 0xFF) shl 8)
                hash = hash xor (data[position].toInt() and 0xFF)
                hash *= m
            }
            2 -> {
                hash = hash xor ((data[position + 1].toInt() and 0xFF) shl 8)
                hash = hash xor (data[position].toInt() and 0xFF)
                hash *= m
            }
            1 -> {
                hash = hash xor (data[position].toInt() and 0xFF)
                hash *= m
            }
        }
        hash = hash xor (hash ushr 13)
        hash *= m
        hash = hash xor (hash ushr 15)
        return hash
    }

    private class Counter(private val capacity: Int) {
        val keys = IntArray(capacity)
        val counts = IntArray(capacity)

        fun add(id: Int) {
            var slot = (id * 0x9E3779B1.toInt()) and (capacity - 1)
            while (true) {
                val key = keys[slot]
                if (key == 0) {
                    keys[slot] = id + 1
                    counts[slot] = 1
                    return
                }
                if (key - 1 == id) {
                    counts[slot]++
                    return
                }
                slot = (slot + 1) and (capacity - 1)
            }
        }
    }
}
