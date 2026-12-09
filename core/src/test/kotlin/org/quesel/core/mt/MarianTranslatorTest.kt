package org.quesel.core.mt

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson
import java.io.File

class MarianTranslatorTest {

    private class Reference(
        val src: String,
        val pieces: List<String>,
        val inputIds: LongArray,
        val outputIds: IntArray,
        val text: String,
    )

    private object Model {
        var encoder: OrtSession? = null
        var decoder: OrtSession? = null
        var translator: MarianTranslator? = null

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
            val spm = SentencePiece.load(File(dir, "source.spm").readBytes())
            val vocab = MarianVocab.parse(File(dir, "vocab.json").readText())
            val config = MarianConfig.parse(
                File(dir, "config.json").readText(),
                File(dir, "generation_config.json").takeIf { it.isFile }?.readText(),
            )
            encoder = encoderSession
            decoder = decoderSession
            return MarianTranslator(encoderSession, decoderSession, spm, vocab, config).also { translator = it }
        }

        fun references(): List<Reference> {
            val dir = Fixtures.require("reference.json")
            @Suppress("UNCHECKED_CAST")
            val raw = MiniJson.parse(File(dir, "reference.json").readText()) as List<Map<*, *>>
            return raw.map { entry ->
                Reference(
                    src = entry["src"] as String,
                    pieces = entry["pieces"] as List<String>,
                    inputIds = (entry["input_ids"] as List<*>).map { (it as Number).toLong() }.toLongArray(),
                    outputIds = (entry["output_ids"] as List<*>).map { (it as Number).toInt() }.toIntArray(),
                    text = entry["text"] as String,
                )
            }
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
        fun closeSessions() {
            Model.close()
        }
    }

    @Test
    fun parsesConfigAndVocab() {
        val dir = Fixtures.require("config.json", "vocab.json")
        val config = MarianConfig.parse(
            File(dir, "config.json").readText(),
            File(dir, "generation_config.json").takeIf { it.isFile }?.readText(),
        )
        assertEquals(58100, config.decoderStartId)
        assertEquals(0, config.eosId)
        assertEquals(58100, config.padId)
        assertEquals(6, config.layers ?: -1)
        assertEquals(8, config.heads)
        assertEquals(512, config.dModel)
        assertEquals(512, config.maxLength)
        assertArrayEquals(intArrayOf(58100), config.badWordIds)

        val vocab = MarianVocab.parse(File(dir, "vocab.json").readText())
        assertEquals(0, vocab.eosId)
        assertEquals(1, vocab.unkId)
        assertEquals(58100, vocab.padId)
        assertEquals(11918, vocab.idOf("\u2581Hallo"))
        assertEquals("\u2581Hallo", vocab.pieceOf(11918))
    }

    @Test
    fun encodeMatchesReferenceInputIds() {
        val translator = Model.translator()
        for (entry in Model.references()) {
            assertArrayEquals("input ids for ${entry.src}", entry.inputIds, translator.encode(entry.src))
        }
    }

    @Test
    fun generateMatchesReferenceOutputIds() {
        val translator = Model.translator()
        val timings = HashMap<String, Double>()
        for (entry in Model.references()) {
            val started = System.nanoTime()
            val output = translator.generate(entry.inputIds, maxNewTokens = 128)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            timings[entry.src] = elapsedMs
            assertArrayEquals("output ids for ${entry.src}", entry.outputIds, output)
            println(
                "%s: %.1f ms, %d tokens, %.2f ms/token".format(
                    entry.src, elapsedMs, output.size, elapsedMs / output.size,
                )
            )
        }
        val longest = Model.references().maxByOrNull { it.src.length } ?: return
        println("Longest reference sentence translated in %.1f ms: %s".format(timings[longest.src], longest.src))
    }

    @Test
    fun decodeMatchesReferenceText() {
        val translator = Model.translator()
        for (entry in Model.references()) {
            assertEquals("decoded text for ${entry.src}", entry.text, translator.decode(entry.outputIds))
        }
    }

    @Test
    fun translatesParagraphSentenceBySentence() {
        val translator = Model.translator()
        assertEquals(
            "Hello, world! It's a test.",
            translator.translate("Hallo Welt! Das ist ein Test."),
        )
        assertEquals(
            "Hello, world!\nIt's a test.",
            translator.translate("Hallo Welt!\nDas ist ein Test."),
        )
        assertEquals("", translator.translate("   \n "))

        val started = System.nanoTime()
        val ids = translator.encode("Hallo Welt!")
        val tokenizeMs = (System.nanoTime() - started) / 1_000_000.0
        assertTrue(ids.isNotEmpty())
        println("SentencePiece encode: %.3f ms".format(tokenizeMs))
    }
}
