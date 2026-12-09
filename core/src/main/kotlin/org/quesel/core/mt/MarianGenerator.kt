package org.quesel.core.mt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Greedy decoder over the merged Marian decoder, matching `tools/mt_reference.py`: no beam
 * search, the pad id and repeated trigrams are banned, and the output is capped by both the
 * model config and twice the input length.
 */
internal class MarianGenerator(
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val vocab: MarianVocab,
    private val config: MarianConfig,
) {
    private val model = MarianModel(encoder, decoder, config)

    private val badWordMask: BooleanArray by lazy {
        BooleanArray(vocab.size).also { mask ->
            for (id in config.badWordIds) {
                if (id in mask.indices) mask[id] = true
            }
            if (config.padId in mask.indices) mask[config.padId] = true
        }
    }

    /** Greedy decode with KV cache. */
    fun generate(inputIds: LongArray, maxNewTokens: Int = 256): IntArray {
        require(inputIds.isNotEmpty()) { "inputIds must not be empty" }
        val env = OrtEnvironment.getEnvironment()
        val sequence = inputIds.size.toLong()
        val maskValues = LongArray(inputIds.size) { 1L }
        val mask = OnnxTensor.createTensor(env, LongBuffer.wrap(maskValues), longArrayOf(1, sequence))
        val sourceIds = try {
            OnnxTensor.createTensor(env, LongBuffer.wrap(inputIds), longArrayOf(1, sequence))
        } catch (t: Throwable) {
            mask.close()
            throw t
        }

        val encoderResult = try {
            encoder.run(
                mapOf(
                    model.encoderInputIdsName to sourceIds,
                    model.encoderMaskName to mask,
                )
            )
        } catch (t: Throwable) {
            mask.close()
            throw t
        } finally {
            sourceIds.close()
        }

        try {
            encoderResult.use { encoded ->
                val hidden = encoded.get(model.encoderOutputName).get() as OnnxTensor
                State(env, model, decoder, mask, hidden).use { state ->
                    var current = config.decoderStartId
                    val generated = ArrayList<Int>()
                    // Hallucination guards: an output far longer than the input is a runaway loop, and a
                    // repeated trigram is the usual start of one (HF no_repeat_ngram_size = 3).
                    val limit = minOf(maxNewTokens, config.maxLength, 2 * inputIds.size + 8)
                    while (generated.size < limit) {
                        val result = state.step(current)
                        val logits = result.get(model.decoderLogitsName).get() as OnnxTensor
                        val next = argMax(logits, bannedNext(generated))
                        if (next == config.eosId) break
                        generated.add(next)
                        current = next
                    }
                    return generated.toIntArray()
                }
            }
        } finally {
            mask.close()
        }
    }

    /**
     * One generation's decoder cache. The encoder past is copied once (fixed size); the decoder
     * past is the previous step's open result, fed back as tensor views until the next run
     * returns. That avoids copying the growing cache on every token.
     */
    private class State(
        private val env: OrtEnvironment,
        private val model: MarianModel,
        private val decoder: OrtSession,
        private val mask: OnnxTensor,
        private val hidden: OnnxTensor,
    ) : AutoCloseable {
        private val emptyPast = model.emptyPast(env)
        private val encoderPast = HashMap<String, OnnxTensor>(model.encoderPastNames.size)
        private var lastResult: OrtSession.Result? = null
        private var useCache = false
        private var closed = false

        fun step(token: Int): OrtSession.Result {
            check(!closed) { "generation state is closed" }
            val result = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(token.toLong())),
                longArrayOf(1, 1),
            ).use { tokenTensor ->
                OnnxTensor.createTensor(env, booleanArrayOf(useCache)).use { useCacheTensor ->
                    val feeds = HashMap<String, OnnxTensor>(model.pastInputNames.size + 5)
                    feeds[model.decoderInputIdsName] = tokenTensor
                    feeds[model.decoderMaskName] = mask
                    feeds[model.decoderHiddenName] = hidden
                    feeds[model.decoderUseCacheName] = useCacheTensor
                    addPast(feeds)
                    decoder.run(feeds)
                }
            }

            // The previous result was only an input to the run above.
            lastResult?.close()
            lastResult = result
            if (!useCache) {
                // Cross-attention keys and values are fixed after the first step; copy them once
                // so the first result can be closed once it is no longer the decoder cache.
                for (name in model.encoderPastNames) {
                    val present = result.get(model.presentName(name)).get() as OnnxTensor
                    encoderPast[name] = copyTensor(present)
                }
                useCache = true
                // The zero-length past is only needed for the first run.
                for (tensor in emptyPast.values) tensor.close()
                emptyPast.clear()
            }
            return result
        }

        private fun addPast(feeds: HashMap<String, OnnxTensor>) {
            if (!useCache) {
                feeds.putAll(emptyPast)
                return
            }
            feeds.putAll(encoderPast)
            val previous = checkNotNull(lastResult) { "decoder cache lost between steps" }
            for (name in model.decoderPastNames) {
                feeds[name] = previous.get(model.presentName(name)).get() as OnnxTensor
            }
        }

        private fun copyTensor(tensor: OnnxTensor): OnnxTensor {
            val info = tensor.info
            val source = tensor.floatBuffer
            val data = FloatArray(source.remaining())
            source.get(data)
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(data), info.shape)
        }

        override fun close() {
            if (closed) return
            closed = true
            lastResult?.close()
            lastResult = null
            for (tensor in encoderPast.values) tensor.close()
            encoderPast.clear()
            for (tensor in emptyPast.values) tensor.close()
            emptyPast.clear()
        }
    }

    /** Tokens that would complete a trigram already present in [generated]. */
    private fun bannedNext(generated: List<Int>): Set<Int> {
        val n = generated.size
        if (n < 2) return emptySet()
        val a = generated[n - 2]; val b = generated[n - 1]
        var out: HashSet<Int>? = null
        for (i in 0 until n - 2) if (generated[i] == a && generated[i + 1] == b) (out ?: HashSet<Int>().also { out = it }).add(generated[i + 2])
        return out ?: emptySet()
    }

    private fun argMax(logits: OnnxTensor, banned: Set<Int> = emptySet()): Int {
        val buffer = logits.floatBuffer
        val total = buffer.remaining()
        val vocabSize = vocab.size
        if (total < vocabSize) throw IllegalStateException("unexpected logits shape")
        val offset = total - vocabSize
        var bestId = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for (id in 0 until vocabSize) {
            if (badWordMask[id] || id in banned) continue
            val score = buffer.get(offset + id)
            if (score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }
}
