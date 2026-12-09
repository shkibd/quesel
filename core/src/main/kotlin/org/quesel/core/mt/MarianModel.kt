package org.quesel.core.mt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.quesel.core.json.MiniJson
import java.nio.FloatBuffer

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

/**
 * Decoder hyper-parameters needed for greedy generation. [layers] is optional; when present it
 * must match the decoder session's layer count.
 */
class MarianConfig(
    val decoderStartId: Int,
    val eosId: Int,
    val padId: Int,
    val layers: Int?,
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

            fun numberOrNull(vararg keys: String): Int? {
                val raw = value(*keys) ?: return null
                return when (raw) {
                    is Number -> raw.toInt()
                    is String -> raw.toIntOrNull()
                        ?: throw IllegalArgumentException("config key '${keys.first()}' is not a number")
                    else -> throw IllegalArgumentException("config key '${keys.first()}' is not a number")
                }
            }

            fun requiredInt(vararg keys: String): Int =
                numberOrNull(*keys)
                    ?: throw IllegalArgumentException("config key '${keys.first()}' is required")

            val padId = requiredInt("pad_token_id")
            val badWords = ArrayList<Int>()
            collectBadWords(value("bad_words_ids"), badWords)
            badWords.add(padId)

            return MarianConfig(
                decoderStartId = requiredInt("decoder_start_token_id"),
                eosId = requiredInt("eos_token_id"),
                padId = padId,
                layers = numberOrNull("decoder_layers", "num_hidden_layers"),
                heads = requiredInt("decoder_attention_heads"),
                dModel = requiredInt("d_model"),
                maxLength = numberOrNull("max_length") ?: 512,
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
 * Input/output names, past shapes and layer count of the split Marian encoder and merged
 * decoder. Resolving the graph names once here turns an export change into an early error.
 */
internal class MarianModel(
    encoder: OrtSession,
    decoder: OrtSession,
    val config: MarianConfig,
) {
    val encoderInputIdsName: String
    val encoderMaskName: String
    val encoderOutputName: String
    val decoderInputIdsName: String
    val decoderMaskName: String
    val decoderHiddenName: String
    val decoderUseCacheName: String
    val decoderLogitsName: String
    val pastInputNames: List<String>
    val encoderPastNames: List<String>
    val decoderPastNames: List<String>
    private val headDim: Int

    init {
        encoderInputIdsName = findName(encoder.inputNames, "input_ids")
        encoderMaskName = findName(encoder.inputNames, "attention_mask")
        encoderOutputName = encoder.outputNames.firstOrNull { it == "last_hidden_state" }
            ?: encoder.outputNames.firstOrNull()
            ?: throw IllegalArgumentException("encoder has no outputs")

        val decoderInputs = decoder.inputNames
        decoderInputIdsName = findName(decoderInputs, "input_ids")
        decoderMaskName = findName(decoderInputs, "encoder_attention_mask")
        decoderHiddenName = findName(decoderInputs, "encoder_hidden_states")
        decoderUseCacheName = findName(decoderInputs, "use_cache_branch")
        pastInputNames = decoderInputs.filter { it.startsWith(PAST_PREFIX) }
        encoderPastNames = pastInputNames.filter {
            it.endsWith(".encoder.key") || it.endsWith(".encoder.value")
        }
        // Every other past is refed from the previous result every step. Partition the names so
        // no past input (also a non-standard one from another export) is dropped after step 1.
        val encoderNames = encoderPastNames.toHashSet()
        decoderPastNames = pastInputNames.filter { it !in encoderNames }
        val layerCount = pastInputNames.count { it.endsWith(".decoder.key") }
        require(layerCount > 0) { "decoder has no past_key_values inputs" }
        require(config.layers == null || config.layers == layerCount) {
            "config decoder_layers=${config.layers} does not match the decoder's $layerCount layers"
        }
        require(config.heads > 0 && config.dModel % config.heads == 0) {
            "invalid d_model/heads in config: ${config.dModel}/${config.heads}"
        }
        headDim = config.dModel / config.heads
        decoderLogitsName = decoder.outputNames.firstOrNull { it == "logits" }
            ?: throw IllegalArgumentException("decoder has no logits output")
    }

    /** Empty key/value inputs for the first decoder step (sequence length 0). */
    fun emptyPast(env: OrtEnvironment): HashMap<String, OnnxTensor> {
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

    fun presentName(pastName: String): String =
        PRESENT_PREFIX + pastName.removePrefix(PAST_PREFIX)

    companion object {
        private const val PAST_PREFIX = "past_key_values."
        private const val PRESENT_PREFIX = "present."

        private fun findName(names: Set<String>, wanted: String): String =
            names.firstOrNull { it == wanted }
                ?: names.firstOrNull { it.endsWith(".$wanted") }
                ?: throw IllegalArgumentException("session input '$wanted' not found")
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
