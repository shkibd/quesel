package org.quesel.core.mt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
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
     * Greedy decode with KV cache. [cancelled] is checked before the encode and before every
     * token; a superseded overlay stops instead of finishing the text. The default reads
     * [MarianCancellation], which lets the app carry the predicate through the translator's
     * sentence loop without a parameter there.
     */
    fun generate(inputIds: LongArray, maxNewTokens: Int = 256,
                 cancelled: () -> Boolean = { MarianCancellation.requested() }): IntArray {
        require(inputIds.isNotEmpty()) { "inputIds must not be empty" }
        require(vocab.size > 0) { "logits must not be empty" }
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
                    // Hallucination guards: an output far longer than the input is a runaway loop, and a
                    // repeated trigram is the usual start of one (HF no_repeat_ngram_size = 3).
                    val limit = minOf(maxNewTokens, config.maxLength, 2 * inputIds.size + 8).coerceAtLeast(0)
                    val generated = IntArray(limit)
                    // The banned-trigram ids for one step; the largest possible run is limit - 2.
                    val banned = IntArray((limit - 2).coerceAtLeast(0))
                    // Per-call scratch: the cached translator is shared by concurrent
                    // translations, so neither array may live on the generator.
                    val logitsChunk = FloatArray(minOf(vocab.size, LOGITS_CHUNK))
                    val banBits = LongArray((vocab.size + 63) ushr 6)
                    var count = 0
                    while (count < limit) {
                        if (cancelled()) throw CancellationException("translation cancelled")
                        val result = state.step(current)
                        val logits = result.get(model.decoderLogitsName).get() as OnnxTensor
                        val bannedCount = bannedNext(generated, count, banned)
                        val next = nextToken(logits, banned, bannedCount, logitsChunk, banBits)
                        if (next == config.eosId) break
                        generated[count++] = next
                        current = next
                    }
                    return generated.copyOf(count)
                }
            }
        } finally {
            mask.close()
        }
    }

    /**
     * One generation's decoder cache. The step-0 result (which holds the fixed encoder
     * cross-attention keys and values plus the one-token decoder past) is kept open until the
     * generation ends and its tensors are fed to every later step, so the encoder past is not
     * copied through the heap. The decoder past is the previous step's open result, fed back as
     * tensor views until the next run returns.
     */
    private class State(
        private val env: OrtEnvironment,
        private val model: MarianModel,
        private val decoder: OrtSession,
        private val mask: OnnxTensor,
        private val hidden: OnnxTensor,
    ) : AutoCloseable {
        private val emptyPast = model.emptyPast(env)
        private var firstResult: OrtSession.Result? = null
        private var lastResult: OrtSession.Result? = null
        private var useCache = false
        private var closed = false

        // Reused every step: ORT reads a run's inputs only while it runs, so the direct token
        // buffer, its tensor, the constant use_cache tensor and the feeds map are made once.
        private val tokenShape = longArrayOf(1, 1)
        private val tokenBuffer = java.nio.ByteBuffer.allocateDirect(Long.SIZE_BYTES)
            .order(java.nio.ByteOrder.nativeOrder()).asLongBuffer()
        private val tokenTensor = OnnxTensor.createTensor(env, tokenBuffer, tokenShape)
        private var cacheTensor: OnnxTensor? = null
        private val feeds = HashMap<String, OnnxTensor>(model.pastInputNames.size + 5)

        fun step(token: Int): OrtSession.Result {
            check(!closed) { "generation state is closed" }
            tokenBuffer.put(0, token.toLong())
            // use_cache is false only for the first run; afterwards one true tensor is reused.
            val useCacheTensor = if (useCache) {
                cacheTensor ?: OnnxTensor.createTensor(env, booleanArrayOf(true)).also { cacheTensor = it }
            } else {
                OnnxTensor.createTensor(env, booleanArrayOf(false))
            }
            val result = try {
                feeds.clear()
                feeds[model.decoderInputIdsName] = tokenTensor
                feeds[model.decoderMaskName] = mask
                feeds[model.decoderHiddenName] = hidden
                feeds[model.decoderUseCacheName] = useCacheTensor
                addPast(feeds)
                decoder.run(feeds)
            } finally {
                if (!useCache) useCacheTensor.close()
            }

            if (!useCache) {
                // Step 0: keep its result as the encoder past; it is closed with the generation.
                firstResult = result
                useCache = true
                // The zero-length past is only needed for the first run.
                for (tensor in emptyPast.values) tensor.close()
                emptyPast.clear()
            } else {
                // The previous result was only an input to the run above.
                lastResult?.close()
                lastResult = result
            }
            return result
        }

        private fun addPast(feeds: HashMap<String, OnnxTensor>) {
            if (!useCache) {
                feeds.putAll(emptyPast)
                return
            }
            val first = checkNotNull(firstResult) { "decoder cache lost between steps" }
            for (name in model.encoderPastNames) {
                feeds[name] = first.get(model.presentName(name)).get() as OnnxTensor
            }
            // Step 1 has no separate previous result yet: its decoder past lives in the step-0
            // result too.
            val previous = lastResult ?: first
            for (name in model.decoderPastNames) {
                feeds[name] = previous.get(model.presentName(name)).get() as OnnxTensor
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            lastResult?.close()
            lastResult = null
            firstResult?.close()
            firstResult = null
            for (tensor in emptyPast.values) tensor.close()
            emptyPast.clear()
            feeds.clear()
            cacheTensor?.close()
            cacheTensor = null
            tokenTensor.close()
        }
    }

    /**
     * Picks the next id from the last vocab-sized part of [logits], matching [greedyArgMax]
     * exactly. The row is read in 16 KB chunks instead of being copied into a shared array, so
     * concurrent translations need no lock; a ban needs a second pass only when it hides the
     * highest score.
     */
    private fun nextToken(
        logits: OnnxTensor,
        banned: IntArray,
        bannedCount: Int,
        chunk: FloatArray,
        banBits: LongArray,
    ): Int {
        val buffer = logits.floatBuffer
        val total = buffer.remaining()
        if (total < vocab.size) throw IllegalStateException("unexpected logits shape")
        val base = total - vocab.size
        var bestId = 0
        var bestScore = Float.NEGATIVE_INFINITY
        var offset = 0
        while (offset < vocab.size) {
            val count = minOf(chunk.size, vocab.size - offset)
            buffer.position(base + offset)
            buffer.get(chunk, 0, count)
            for (i in 0 until count) {
                val score = chunk[i]
                if (score > bestScore) {
                    bestScore = score
                    bestId = offset + i
                }
            }
            offset += count
        }
        if (!isBanned(bestId, banned, bannedCount)) return bestId
        // The highest score is banned: rescan under a bit set of every banned id, which is the
        // same as greedyArgMax setting those scores to -infinity.
        java.util.Arrays.fill(banBits, 0L)
        for (id in badWordIds) banBits[id ushr 6] = banBits[id ushr 6] or (1L shl id)
        for (i in 0 until bannedCount) {
            val id = banned[i]
            banBits[id ushr 6] = banBits[id ushr 6] or (1L shl id)
        }
        bestId = 0
        bestScore = Float.NEGATIVE_INFINITY
        offset = 0
        while (offset < vocab.size) {
            val count = minOf(chunk.size, vocab.size - offset)
            buffer.position(base + offset)
            buffer.get(chunk, 0, count)
            for (i in 0 until count) {
                val id = offset + i
                if ((banBits[id ushr 6] ushr id) and 1L != 0L) continue
                val score = chunk[i]
                if (score > bestScore) {
                    bestScore = score
                    bestId = id
                }
            }
            offset += count
        }
        return bestId
    }

    private fun isBanned(id: Int, banned: IntArray, bannedCount: Int): Boolean {
        for (i in 0 until bannedCount) if (banned[i] == id) return true
        for (bad in badWordIds) if (bad == id) return true
        return false
    }

    /**
     * Writes into [out] the ids that would complete a trigram already present in the first
     * [count] ids of [generated], and returns how many were written. The scratch array is reused
     * on every step, so a long generation does not allocate one per token.
     */
    private fun bannedNext(generated: IntArray, count: Int, out: IntArray): Int {
        if (count < 2) return 0
        val a = generated[count - 2]; val b = generated[count - 1]
        var banned = 0
        for (i in 0 until count - 2) if (generated[i] == a && generated[i + 1] == b) {
            out[banned++] = generated[i + 2]
        }
        return banned
    }

    /** Floats read per bulk get: 16 KB stays in L1 while the row is never copied whole. */
    private companion object {
        const val LOGITS_CHUNK = 4096
    }
}

/**
 * Highest-logit id under the bans, matching the pre-3.2 scan exactly: banned and bad-word ids
 * count as [Float.NEGATIVE_INFINITY], and a tie keeps the lowest id because only a strictly
 * higher score wins. [logits] is overwritten with the banned scores. An empty row is rejected:
 * a real vocabulary is never empty, so the old loop's id-0 fallback for it meant nothing.
 */
internal fun greedyArgMax(logits: FloatArray, banned: IntArray, badWordIds: IntArray): Int =
    greedyArgMax(logits, banned, banned.size, badWordIds)

/** [greedyArgMax] over the first [bannedCount] entries of [banned]. */
internal fun greedyArgMax(logits: FloatArray, banned: IntArray, bannedCount: Int, badWordIds: IntArray): Int {
    require(logits.isNotEmpty()) { "logits must not be empty" }
    for (id in badWordIds) logits[id] = Float.NEGATIVE_INFINITY
    for (i in 0 until bannedCount) logits[banned[i]] = Float.NEGATIVE_INFINITY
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
