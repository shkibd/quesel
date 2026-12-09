package org.quesel.core.mt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.quesel.core.json.MiniJson
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Piece <-> id mapping of a Hugging Face `vocab.json`. */
class MarianVocab(
    val pieceToId: Map<String, Int>,
    val unkId: Int,
    val eosId: Int,
    val padId: Int,
) {
    private val idToPiece: Array<String?>

    init {
        val maxId = pieceToId.values.maxOrNull() ?: 0
        idToPiece = arrayOfNulls(maxId + 1)
        for ((piece, id) in pieceToId) {
            if (id >= 0) idToPiece[id] = piece
        }
    }

    val size: Int get() = idToPiece.size

    fun idOf(piece: String): Int = pieceToId[piece] ?: unkId

    fun pieceOf(id: Int): String {
        if (id in idToPiece.indices) {
            idToPiece[id]?.let { return it }
        }
        return idToPiece.getOrNull(unkId) ?: "<unk>"
    }

    companion object {
        fun parse(vocabJson: String, unk: String = "<unk>", eos: String = "</s>", pad: String = "<pad>"): MarianVocab {
            val root = MiniJson.parse(vocabJson) as? Map<*, *>
                ?: throw IllegalArgumentException("vocab.json must be a JSON object")
            val pieces = HashMap<String, Int>(root.size * 2)
            for ((key, value) in root) {
                if (key !is String) continue
                pieces[key] = numberAsInt(value)
            }
            val unkId = pieces[unk] ?: throw IllegalArgumentException("missing token $unk")
            val eosId = pieces[eos] ?: throw IllegalArgumentException("missing token $eos")
            val padId = pieces[pad] ?: unkId
            return MarianVocab(pieces, unkId, eosId, padId)
        }
    }
}

/** Decoder hyper-parameters needed for greedy generation. */
class MarianConfig(
    val decoderStartId: Int,
    val eosId: Int,
    val padId: Int,
    val layers: Int,
    val heads: Int,
    val dModel: Int,
    val maxLength: Int,
    val badWordIds: IntArray,
) {
    companion object {
        fun parse(configJson: String, generationConfigJson: String?): MarianConfig {
            val config = MiniJson.parse(configJson) as? Map<*, *>
                ?: throw IllegalArgumentException("config.json must be a JSON object")
            val generation = generationConfigJson
                ?.let { MiniJson.parse(it) as? Map<*, *> }
                ?: emptyMap<Any?, Any?>()

            fun value(vararg keys: String): Any? {
                for (key in keys) {
                    generation[key]?.let { return it }
                    config[key]?.let { return it }
                }
                return null
            }

            fun intValue(default: Int, vararg keys: String): Int {
                val raw = value(*keys) ?: return default
                return numberAsInt(raw)
            }

            val badWords = ArrayList<Int>()
            collectBadWords(value("bad_words_ids"), badWords)
            badWords.add(intValue(-1, "pad_token_id"))

            return MarianConfig(
                decoderStartId = intValue(0, "decoder_start_token_id"),
                eosId = intValue(0, "eos_token_id"),
                padId = intValue(0, "pad_token_id"),
                layers = intValue(0, "decoder_layers", "num_hidden_layers"),
                heads = intValue(0, "decoder_attention_heads"),
                dModel = intValue(0, "d_model"),
                maxLength = intValue(512, "max_length"),
                badWordIds = badWords.filter { it >= 0 }.distinct().toIntArray(),
            )
        }

        private fun collectBadWords(raw: Any?, out: MutableList<Int>) {
            when (raw) {
                is List<*> -> for (item in raw) collectBadWords(item, out)
                is Number -> out.add(numberAsInt(raw))
                is String -> raw.toIntOrNull()?.let { out.add(it) }
            }
        }
    }
}

/**
 * Greedy Opus-MT translation over the split ONNX encoder and merged decoder exported by
 * `transformers` (`decoder_model_merged`, `use_cache_branch`).
 */
class MarianTranslator(
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val sourceSpm: SentencePiece,
    private val vocab: MarianVocab,
    private val config: MarianConfig,
) {
    private val encoderInputIdsName: String
    private val encoderMaskName: String
    private val encoderOutputName: String
    private val decoderInputIdsName: String
    private val decoderMaskName: String
    private val decoderHiddenName: String
    private val decoderUseCacheName: String
    private val decoderLogitsName: String
    private val pastInputNames: List<String>
    private val layerCount: Int

    private val badWordMask: BooleanArray by lazy {
        BooleanArray(vocab.size).also { mask ->
            for (id in config.badWordIds) {
                if (id in mask.indices) mask[id] = true
            }
            if (config.padId in mask.indices) mask[config.padId] = true
        }
    }

    init {
        val encoderInputs = encoder.inputNames
        encoderInputIdsName = findName(encoderInputs, "input_ids")
        encoderMaskName = findName(encoderInputs, "attention_mask")
        encoderOutputName = encoder.outputNames.firstOrNull { it == "last_hidden_state" }
            ?: encoder.outputNames.first()

        val decoderInputs = decoder.inputNames
        decoderInputIdsName = findName(decoderInputs, "input_ids")
        decoderMaskName = findName(decoderInputs, "encoder_attention_mask")
        decoderHiddenName = findName(decoderInputs, "encoder_hidden_states")
        decoderUseCacheName = findName(decoderInputs, "use_cache_branch")
        pastInputNames = decoderInputs.filter { it.startsWith(PAST_PREFIX) }
        layerCount = pastInputNames.count { it.endsWith(".decoder.key") }
        require(layerCount > 0) { "decoder has no past_key_values inputs" }
        decoderLogitsName = decoder.outputNames.firstOrNull { it == "logits" }
            ?: throw IllegalArgumentException("decoder has no logits output")
    }

    /** Source text -> ids: optional target-language token, SentencePiece pieces, then EOS. */
    fun encode(text: String, targetLangToken: String? = null): LongArray {
        val pieces = sourceSpm.encode(text)
        val prefix = if (targetLangToken != null) 1 else 0
        val ids = LongArray(prefix + pieces.size + 1)
        var index = 0
        if (targetLangToken != null) {
            ids[index++] = vocab.idOf(targetLangToken).toLong()
        }
        for (piece in pieces) {
            ids[index++] = vocab.idOf(piece).toLong()
        }
        ids[index] = vocab.eosId.toLong()
        return ids
    }

    /** Greedy decode with KV cache, matching tools/mt_reference.py. */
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
                    encoderInputIdsName to sourceIds,
                    encoderMaskName to mask,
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
                val hidden = encoded.get(encoderOutputName).get() as OnnxTensor
                var past = createEmptyPast(env)
                var useCache = false
                var current = config.decoderStartId
                val generated = ArrayList<Int>()
                // Hallucination guards: an output far longer than the input is a runaway loop, and a
                // repeated trigram is the usual start of one (HF no_repeat_ngram_size = 3).
                val limit = minOf(maxNewTokens, config.maxLength, 2 * inputIds.size + 8)

                try {
                    while (generated.size < limit) {
                        // Each tensor is closed from the moment it exists, also when a later step throws.
                        val result = OnnxTensor.createTensor(
                            env,
                            LongBuffer.wrap(longArrayOf(current.toLong())),
                            longArrayOf(1, 1),
                        ).use { tokenTensor ->
                            OnnxTensor.createTensor(env, booleanArrayOf(useCache)).use { useCacheTensor ->
                                val feeds = HashMap<String, OnnxTensor>(past.size + 5)
                                feeds[decoderInputIdsName] = tokenTensor
                                feeds[decoderMaskName] = mask
                                feeds[decoderHiddenName] = hidden
                                feeds[decoderUseCacheName] = useCacheTensor
                                feeds.putAll(past)
                                decoder.run(feeds)
                            }
                        }

                        try {
                            val logits = result.get(decoderLogitsName).get() as OnnxTensor
                            val next = argMax(logits, bannedNext(generated))
                            if (next == config.eosId) break
                            generated.add(next)
                            if (generated.size >= limit) break

                            val nextPast = HashMap<String, OnnxTensor>(past.size)
                            val retained = HashSet<String>()
                            val created = ArrayList<OnnxTensor>()
                            try {
                                for ((name, old) in past) {
                                    val keepEncoder = useCache &&
                                        (name.endsWith(".encoder.key") || name.endsWith(".encoder.value"))
                                    if (keepEncoder) {
                                        nextPast[name] = old
                                        retained.add(name)
                                    } else {
                                        val present = result.get(presentName(name)).get() as OnnxTensor
                                        val copy = copyTensor(env, present)
                                        nextPast[name] = copy
                                        created.add(copy)
                                    }
                                }
                            } catch (t: Throwable) {
                                for (tensor in created) tensor.close()
                                throw t
                            }
                            for (name in past.keys) {
                                if (name !in retained) past[name]?.close()
                            }
                            past = nextPast
                            useCache = true
                            current = next
                        } finally {
                            result.close()
                        }
                    }
                } finally {
                    for (tensor in past.values) tensor.close()
                }

                return generated.toIntArray()
            }
        } finally {
            mask.close()
        }
    }

    /** ids -> text like `tokenizer.decode(skip_special_tokens=True)`. */
    fun decode(ids: IntArray): String {
        val sb = StringBuilder(ids.size * 4)
        for (id in ids) {
            if (id == vocab.unkId || id == vocab.eosId || id == vocab.padId) continue
            sb.append(vocab.pieceOf(id))
        }
        return sb.toString().replace('\u2581', ' ').trim()
    }

    /** Split into sentences, translate, and join with single spaces or preserved newlines. */
    fun translate(text: String, targetLangToken: String? = null): String {
        if (text.isBlank()) return ""
        val segments = splitSentences(text)
        if (segments.isEmpty()) return ""

        val sb = StringBuilder()
        for ((index, segment) in segments.withIndex()) {
            if (index > 0) {
                val separator = segments[index - 1].separator
                sb.append(if (separator.contains('\n') || separator.contains('\r')) "\n" else " ")
            }
            sb.append(translateChunk(segment.text.trim(), targetLangToken))
        }
        return sb.toString()
    }

    private fun translateChunk(text: String, targetLangToken: String?): String {
        if (text.isEmpty()) return ""
        val pieces = sourceSpm.encode(text)
        if (pieces.isEmpty()) return ""
        if (pieces.size <= MAX_CHUNK_TOKENS) {
            return decode(generate(encode(text, targetLangToken)))
        }

        val translations = ArrayList<String>()
        var offset = 0
        while (offset < pieces.size) {
            val end = minOf(offset + MAX_CHUNK_TOKENS, pieces.size)
            val chunk = pieces.subList(offset, end).joinToString("")
                .replace('\u2581', ' ')
                .trim()
            if (chunk.isNotEmpty()) {
                translations.add(decode(generate(encode(chunk, targetLangToken))))
            }
            offset = end
        }
        return translations.joinToString(" ")
    }

    private fun createEmptyPast(env: OrtEnvironment): HashMap<String, OnnxTensor> {
        val headDim = if (config.heads > 0) config.dModel / config.heads else 0
        require(headDim > 0) { "invalid d_model/heads in config" }
        val shape = longArrayOf(1, config.heads.toLong(), 0, headDim.toLong())
        val result = HashMap<String, OnnxTensor>(pastInputNames.size)
        try {
            for (name in pastInputNames) {
                result[name] = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)
            }
        } catch (t: Throwable) {
            for (tensor in result.values) tensor.close()
            throw t
        }
        return result
    }

    private fun copyTensor(env: OrtEnvironment, tensor: OnnxTensor): OnnxTensor {
        val info = tensor.info
        val source = tensor.floatBuffer
        val data = FloatArray(source.remaining())
        source.get(data)
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(data), info.shape)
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

    private fun presentName(pastName: String): String =
        PRESENT_PREFIX + pastName.removePrefix(PAST_PREFIX)

    private data class Segment(val text: String, val separator: String)

    private fun splitSentences(text: String): List<Segment> {
        val result = ArrayList<Segment>()
        var start = 0
        for (match in BOUNDARY.findAll(text)) {
            val part = text.substring(start, match.range.first)
            if (part.isNotBlank()) {
                result.add(Segment(part, match.value))
            }
            start = match.range.last + 1
        }
        if (start < text.length) {
            val tail = text.substring(start)
            if (tail.isNotBlank()) result.add(Segment(tail, " "))
        }
        return result
    }

    private fun findName(names: Set<String>, wanted: String): String =
        names.firstOrNull { it == wanted }
            ?: names.firstOrNull { it.endsWith(".$wanted") }
            ?: throw IllegalArgumentException("session input '$wanted' not found")

    companion object {
        private const val PAST_PREFIX = "past_key_values."
        private const val PRESENT_PREFIX = "present."
        private const val MAX_CHUNK_TOKENS = 400

        /** Sentence and line boundaries; compiled once, not once per translated line. */
        private val BOUNDARY = Regex("(?<=[.!?])\\s+|\\r\\n|\\r|\\n")
    }
}

private fun numberAsInt(value: Any?): Int = when (value) {
    is Int -> value
    is Long -> value.toInt()
    is Double -> value.toInt()
    is Float -> value.toInt()
    is Number -> value.toInt()
    is String -> value.toIntOrNull() ?: 0
    else -> 0
}
