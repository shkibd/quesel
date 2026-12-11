package org.quesel.core.mt

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.10: a cancelled translation must stop the decode loop instead of burning tokens for a
 * screen the user has already replaced.
 */
class MarianCancellationTest {

    private object Model {
        private var encoder: OrtSession? = null
        private var decoder: OrtSession? = null
        private var translator: MarianTranslator? = null

        fun translator(): MarianTranslator {
            translator?.let { return it }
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
            return MarianTranslator(
                encoderSession,
                decoderSession,
                SentencePiece.load(File(dir, "source.spm").readBytes()),
                MarianVocab.parse(File(dir, "vocab.json").readText()),
                MarianConfig.parse(
                    File(dir, "config.json").readText(),
                    File(dir, "generation_config.json").takeIf { it.isFile }?.readText(),
                ),
            ).also { translator = it }
        }

        fun close() {
            translator = null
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
    fun cancelledBeforeTheFirstTokenRunsNothing() {
        val translator = Model.translator()
        val ids = translator.encode("Das ist ein Test.")
        assertThrows(CancellationException::class.java) {
            MarianCancellation.scope({ true }) { translator.generate(ids, 128) }
        }
    }

    @Test
    fun cancellationStopsTheDecodeLoopAndLeavesTheNextRunIntact() {
        val translator = Model.translator()
        val ids = translator.encode("Hallo Welt!")
        val expected = translator.generate(ids, 8)
        assumeTrue("the fixture sentence must generate at least two tokens", expected.size >= 2)
        val checks = AtomicInteger()
        assertThrows(CancellationException::class.java) {
            // The first check is before the encode, then one per token: throw on the third.
            MarianCancellation.scope({ checks.incrementAndGet() >= 3 }) { translator.generate(ids, 8) }
        }
        assertEquals("the loop must stop at the check that sees the cancel", 3, checks.get())
        assertArrayEquals("a cancelled run must not affect the next one", expected, translator.generate(ids, 8))
    }
}
