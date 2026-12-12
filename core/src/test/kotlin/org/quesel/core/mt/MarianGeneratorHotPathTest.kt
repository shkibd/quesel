package org.quesel.core.mt

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson

/**
 * 4.9.1: the chunked logits scan, the reused token tensor and the constant use_cache tensor must
 * return exactly the token ids of 421d694's generator ([Old421MarianGenerator]) on the de-en
 * fixture, and are timed against it.
 */
class MarianGeneratorHotPathTest {
    private class Reference(val src: String, val inputIds: LongArray, val outputIds: IntArray)

    private object Model {
        private var encoder: OrtSession? = null
        private var decoder: OrtSession? = null
        private var vocab: MarianVocab? = null
        private var config: MarianConfig? = null
        private var oldGenerator: Old421MarianGenerator? = null
        private var newGenerator: MarianGenerator? = null
        private var references: List<Reference>? = null

        private fun load() {
            if (encoder != null) return
            val dir = Fixtures.require(
                "encoder_model_quantized.onnx",
                "decoder_model_merged_quantized.onnx",
                "source.spm",
                "vocab.json",
                "config.json",
            )
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            val encoderSession: OrtSession
            val decoderSession: OrtSession
            try {
                encoderSession = env.createSession(File(dir, "encoder_model_quantized.onnx").absolutePath, options)
                decoderSession = env.createSession(File(dir, "decoder_model_merged_quantized.onnx").absolutePath, options)
            } finally {
                options.close()
            }
            encoder = encoderSession
            decoder = decoderSession
            vocab = MarianVocab.parse(File(dir, "vocab.json").readText())
            config = MarianConfig.parse(
                File(dir, "config.json").readText(),
                File(dir, "generation_config.json").takeIf { it.isFile }?.readText(),
            )
            oldGenerator = Old421MarianGenerator(encoderSession, decoderSession, checkNotNull(vocab), checkNotNull(config))
            newGenerator = MarianGenerator(encoderSession, decoderSession, checkNotNull(vocab), checkNotNull(config))
        }

        fun old(): Old421MarianGenerator { load(); return checkNotNull(oldGenerator) }
        fun now(): MarianGenerator { load(); return checkNotNull(newGenerator) }

        fun references(): List<Reference> {
            load()
            references?.let { return it }
            val dir = Fixtures.require("reference.json")
            @Suppress("UNCHECKED_CAST")
            val raw = MiniJson.parse(File(dir, "reference.json").readText()) as List<Map<*, *>>
            val loaded = raw.map { entry ->
                Reference(
                    entry["src"] as String,
                    (entry["input_ids"] as List<*>).map { (it as Number).toLong() }.toLongArray(),
                    (entry["output_ids"] as List<*>).map { (it as Number).toInt() }.toIntArray(),
                )
            }
            references = loaded
            return loaded
        }

        fun close() {
            oldGenerator = null
            newGenerator = null
            encoder?.close()
            decoder?.close()
            encoder = null
            decoder = null
        }
    }

    companion object {
        @JvmStatic
        @AfterClass
        fun closeSessions() = Model.close()
    }

    @Test
    fun tokenIdsMatchTheOldGeneratorOnEveryReferenceSentence() {
        val references = Model.references()
        assertTrue("reference.json is empty", references.isNotEmpty())
        for (entry in references) {
            val old = Model.old().generate(entry.inputIds, 128)
            val now = Model.now().generate(entry.inputIds, 128)
            assertArrayEquals("old vs new ids for ${entry.src}", old, now)
            assertArrayEquals("reference ids for ${entry.src}", entry.outputIds, now)
        }
    }

    @Test
    fun decodeTimingIsPrinted() {
        val references = Model.references()
        val old = Model.old()
        val now = Model.now()
        repeat(2) {
            for (entry in references) {
                old.generate(entry.inputIds, 128)
                now.generate(entry.inputIds, 128)
            }
        }
        fun time(generator: (LongArray) -> IntArray): Pair<Long, Int> {
            val start = System.nanoTime()
            var tokens = 0
            for (entry in references) tokens += generator(entry.inputIds).size
            return (System.nanoTime() - start) to tokens
        }
        val (oldNanos, oldTokens) = time { old.generate(it, 128) }
        val (newNanos, newTokens) = time { now.generate(it, 128) }
        println(
            "MarianGenerator ${references.size} sentences: old=${oldNanos / 1_000_000.0} ms " +
                "(${oldNanos / 1_000_000.0 / oldTokens} ms/token), new=${newNanos / 1_000_000.0} ms " +
                "(${newNanos / 1_000_000.0 / newTokens} ms/token), $newTokens tokens (not asserted)",
        )
        for (entry in references) {
            assertArrayEquals("timing ids for ${entry.src}", old.generate(entry.inputIds, 128), now.generate(entry.inputIds, 128))
        }
    }
}
