package org.quesel.core.mt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.CancellationException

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

    /** Ids the model never emits (its banned ids and the pad id), in range. */
    private val badWordIds: IntArray = buildList {
        for (id in config.badWordIds) if (id >= 0 && id < vocab.size) add(id)
        if (config.padId >= 0 && config.padId < vocab.size) add(config.padId)
    }.toIntArray()

    /**
     * One logits row per generator, copied in bulk and scanned as primitives. The cached
     * translator is shared by concurrent translations, so [logitsLock] guards the row itself
     * instead of serialising the whole decode step.
     */
    private val logitsRow = FloatArray(vocab.size)
    private val logitsLock = Any()

    private val noBans = IntArray(0)

    /**
     * Greedy decode with KV cache. [cancelled] is checked before the encode and before every
     * token; a superseded overlay stops instead of finishing the text. The default reads
     * [MarianCancellation], which lets the app carry the predicate through the translator's
     * sentence loop without a parameter there.
     */
    fun generate(inputIds: LongArray, maxNewTokens: Int = 256,
                 cancelled: () -> Boolean = { MarianCancellation.requested() }): IntArray {
        require(inputIds.isNotEmpty()) { "inputIds must not be empty" }
        if (cancelled()) throw CancellationException("translation cancelled")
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
                        if (cancelled()) throw CancellationException("translation cancelled")
                        val result = state.step(current)
                        val logits = result.get(model.decoderLogitsName).get() as OnnxTensor
                        val next = nextToken(logits, generated)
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

        // Reused every step: ORT reads a run's inputs only while it runs, so these arrays and the
        // feeds map can be refilled instead of allocated once per token.
        private val tokenValues = LongArray(1)
        private val tokenBuffer = LongBuffer.wrap(tokenValues)
        private val tokenShape = longArrayOf(1, 1)
        private val useCacheValues = BooleanArray(1)
        private val feeds = HashMap<String, OnnxTensor>(model.pastInputNames.size + 5)

        fun step(token: Int): OrtSession.Result {
            check(!closed) { "generation state is closed" }
            tokenValues[0] = token.toLong()
            tokenBuffer.clear()
            useCacheValues[0] = useCache
            val result = OnnxTensor.createTensor(env, tokenBuffer, tokenShape).use { tokenTensor ->
                OnnxTensor.createTensor(env, useCacheValues).use { useCacheTensor ->
                    feeds.clear()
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
            feeds.clear()
        }
    }

    /** Copies the last vocab-sized logits row and picks the next id under the current bans. */
    private fun nextToken(logits: OnnxTensor, generated: List<Int>): Int {
        val buffer = logits.floatBuffer
        val total = buffer.remaining()
        if (total < vocab.size) throw IllegalStateException("unexpected logits shape")
        buffer.position(total - vocab.size)
        synchronized(logitsLock) {
            buffer.get(logitsRow)
            return greedyArgMax(logitsRow, bannedNext(generated), badWordIds)
        }
    }

    /** Tokens that would complete a trigram already present in [generated]. */
    private fun bannedNext(generated: List<Int>): IntArray {
        val n = generated.size
        if (n < 2) return noBans
        val a = generated[n - 2]; val b = generated[n - 1]
        var out: IntArray? = null
        var count = 0
        for (i in 0 until n - 2) if (generated[i] == a && generated[i + 1] == b) {
            if (out == null) out = IntArray(n - 2)
            out[count++] = generated[i + 2]
        }
        return if (out == null) noBans else out.copyOf(count)
    }
}

/**
 * Highest-logit id under the bans, matching the pre-3.2 scan exactly: banned and bad-word ids
 * count as [Float.NEGATIVE_INFINITY], and a tie keeps the lowest id because only a strictly
 * higher score wins. [logits] is overwritten with the banned scores. An empty row is rejected:
 * a real vocabulary is never empty, so the old loop's id-0 fallback for it meant nothing.
 */
internal fun greedyArgMax(logits: FloatArray, banned: IntArray, badWordIds: IntArray): Int {
    require(logits.isNotEmpty()) { "logits must not be empty" }
    for (id in badWordIds) logits[id] = Float.NEGATIVE_INFINITY
    for (id in banned) logits[id] = Float.NEGATIVE_INFINITY
    var bestId = 0
    var bestScore = Float.NEGATIVE_INFINITY
    for (id in logits.indices) {
        val score = logits[id]
        if (score > bestScore) {
            bestScore = score
            bestId = id
        }
    }
    return bestId
}

/**
 * Carries a cancellation predicate to the decode loop when the caller cannot pass it down: the
 * app's Marian route goes through [MarianTranslator], whose sentence loop has no such parameter,
 * so [MarianGenerator] reads the predicate of the calling thread. [scope] restores the previous
 * predicate; outside a scope nothing is cancelled, which keeps every existing caller unchanged.
 */
object MarianCancellation {
    private val current = ThreadLocal<(() -> Boolean)?>()

    fun <T> scope(cancelled: () -> Boolean, block: () -> T): T {
        val previous = current.get()
        current.set(cancelled)
        try {
            return block()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }

    internal fun requested(): Boolean = current.get()?.invoke() ?: false
}
