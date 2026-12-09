package org.quesel.core.mt.verify

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson
import org.quesel.core.mt.Fixtures
import org.quesel.core.mt.MarianConfig
import org.quesel.core.mt.MarianGenerator
import org.quesel.core.mt.MarianTokenizer
import org.quesel.core.mt.MarianTranslator
import org.quesel.core.mt.MarianVocab
import org.quesel.core.mt.SentencePiece
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Independent check of the R2 Marian refactor: the new generator must return exactly the ids of
 * the old one (17d54e6) for first steps, cache steps, the max-length stop, long inputs and empty
 * input, and one translator must be safe to use from several threads.
 */
class OldVsNewMarianTest {

    private object Model {
        private var encoder: OrtSession? = null
        private var decoder: OrtSession? = null
        private var spm: SentencePiece? = null
        private var vocab: MarianVocab? = null
        private var config: MarianConfig? = null
        private var translator: MarianTranslator? = null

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
            try {
                encoder = env.createSession(File(dir, "encoder_model_quantized.onnx").absolutePath, options)
                decoder = env.createSession(File(dir, "decoder_model_merged_quantized.onnx").absolutePath, options)
            } finally {
                options.close()
            }
            spm = SentencePiece.load(File(dir, "source.spm").readBytes())
            vocab = MarianVocab.parse(File(dir, "vocab.json").readText())
            config = MarianConfig.parse(
                File(dir, "config.json").readText(),
                File(dir, "generation_config.json").takeIf { it.isFile }?.readText(),
            )
        }

        fun encoder(): OrtSession { load(); return checkNotNull(encoder) }
        fun decoder(): OrtSession { load(); return checkNotNull(decoder) }
        fun spm(): SentencePiece { load(); return checkNotNull(spm) }
        fun vocab(): MarianVocab { load(); return checkNotNull(vocab) }
        fun config(): MarianConfig { load(); return checkNotNull(config) }

        fun translator(): MarianTranslator {
            load()
            translator?.let { return it }
            return MarianTranslator(encoder(), decoder(), spm(), vocab(), config()).also { translator = it }
        }

        fun oldGenerator(cfg: MarianConfig = config()): OldMarianGenerator {
            load()
            return OldMarianGenerator(encoder(), decoder(), vocab(), cfg)
        }

        fun newGenerator(cfg: MarianConfig = config()): MarianGenerator {
            load()
            return MarianGenerator(encoder(), decoder(), vocab(), cfg)
        }

        fun oldTranslator(): OldMarianTranslator =
            OldMarianTranslator(spm(), vocab(), oldGenerator())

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
    fun generateMatchesOldOnReferenceInputs() {
        val translator = Model.translator()
        val old = Model.oldGenerator()
        val dir = Fixtures.require("reference.json")
        @Suppress("UNCHECKED_CAST")
        val references = MiniJson.parse(File(dir, "reference.json").readText()) as List<Map<*, *>>
        assertTrue("reference.json is empty", references.isNotEmpty())
        for (entry in references) {
            val src = entry["src"] as String
            val inputIds = (entry["input_ids"] as List<*>).map { (it as Number).toLong() }.toLongArray()
            val expected = (entry["output_ids"] as List<*>).map { (it as Number).toInt() }.toIntArray()
            assertArrayEquals("reference ids for $src", expected, translator.generate(inputIds, 128))
            assertArrayEquals("old vs new ids for $src", old.generate(inputIds, 128), translator.generate(inputIds, 128))
        }
    }

    @Test
    fun generateMatchesOldForEveryMaxLengthStop() {
        val translator = Model.translator()
        val old = Model.oldGenerator()
        val texts = listOf(
            "Hallo Welt!",
            "Das ist ein Test.",
            "Die Größe der Datei beträgt 12,5 MB und der Download dauert ungefähr drei Minuten.",
        )
        for (text in texts) {
            val ids = translator.encode(text)
            // 0 = no step at all; 1/2/3 = early stop before EOS; 100 = the 2*len+8 runaway cap.
            for (max in intArrayOf(0, 1, 2, 3, 100)) {
                assertArrayEquals(
                    "old vs new ids for '$text' with maxNewTokens=$max",
                    old.generate(ids, max),
                    translator.generate(ids, max),
                )
            }
        }
    }

    @Test
    fun generateMatchesOldWithConfigMaxLength() {
        val base = Model.config()
        val capped = MarianConfig(
            decoderStartId = base.decoderStartId,
            eosId = base.eosId,
            padId = base.padId,
            layers = base.layers,
            heads = base.heads,
            dModel = base.dModel,
            maxLength = 3,
            badWordIds = base.badWordIds,
        )
        val ids = Model.translator().encode("Ich möchte heute Abend ins Kino gehen, aber es regnet.")
        val old = Model.oldGenerator(capped).generate(ids, 128)
        val new = Model.newGenerator(capped).generate(ids, 128)
        assertArrayEquals("old vs new ids with config max_length=3", old, new)
        assertTrue("the config cap must stop generation, got ${old.size}", old.size <= 3)
    }

    @Test
    fun generateMatchesOldOnLongInput() {
        val translator = Model.translator()
        // One sentence with more than 400 pieces: exercises both encoder length and cache steps.
        val longText = "Hallo ".repeat(450)
        val ids = translator.encode(longText)
        assertTrue("expected >400 pieces, got ${ids.size}", ids.size > 400)
        val oldOut = Model.oldGenerator().generate(ids, 64)
        val newOut = translator.generate(ids, 64)
        assertArrayEquals("old vs new ids for a >400-piece input, 64 steps", oldOut, newOut)
        assertTrue("expected a long generation, got ${newOut.size}", newOut.size > 16)
    }

    @Test
    fun translateMatchesOldOnMoreThan400Pieces() {
        val base = Model.config()
        // A small max_length keeps both sides fast; the point is the 400-piece chunk boundary.
        val capped = MarianConfig(
            decoderStartId = base.decoderStartId,
            eosId = base.eosId,
            padId = base.padId,
            layers = base.layers,
            heads = base.heads,
            dModel = base.dModel,
            maxLength = 16,
            badWordIds = base.badWordIds,
        )
        val text = "Hallo ".repeat(450)
        assertTrue("expected >400 pieces", Model.translator().encode(text).size > 400)
        val old = OldMarianTranslator(Model.spm(), Model.vocab(), Model.oldGenerator(capped))
        val new = MarianTranslator(Model.encoder(), Model.decoder(), Model.spm(), Model.vocab(), capped)
        val oldText = old.translate(text)
        assertEquals("old vs new translation of a >400-piece text", oldText, new.translate(text))
        assertTrue("the long text should translate to something", oldText.isNotBlank())
    }

    @Test
    fun emptyAndBlankTextBehaveLikeOld() {
        val translator = Model.translator()
        val old = Model.oldTranslator()
        assertEquals(old.translate(""), translator.translate(""))
        assertEquals(old.translate(" \t\n "), translator.translate(" \t\n "))
        assertEquals(old.translate("\n\n"), translator.translate("\n\n"))
        assertThrows(IllegalArgumentException::class.java) { translator.generate(LongArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { Model.oldGenerator().generate(LongArray(0)) }
    }

    @Test
    fun translateMatchesOldOnParagraphAndTargetToken() {
        val translator = Model.translator()
        val old = Model.oldTranslator()
        val texts = listOf(
            "Hallo Welt!",
            "Hallo Welt!\nDas ist ein Test.\r\nIch möchte heute Abend ins Kino gehen.",
            "   Mehrere   Leerzeichen   zwischen   Wörtern   ",
        )
        for (text in texts) {
            assertEquals("translation of '$text'", old.translate(text), translator.translate(text))
            assertEquals("translation with target token of '$text'", old.translate(text, ">>eng<<"), translator.translate(text, ">>eng<<"))
        }
    }

    @Test
    fun tokenizerChunksAndSegmentsMatchOldCode() {
        val spm = Model.spm()
        val tokenizer = MarianTokenizer(spm, Model.vocab())
        val texts = listOf(
            "",
            "   \n  ",
            "Hallo Welt!",
            "Hallo ".repeat(400),
            "Hallo ".repeat(401),
            "Hallo ".repeat(450),
            "Das ist ein Test. Ich möchte heute Abend ins Kino gehen, aber es regnet.\n" + "Hallo ".repeat(420),
            "Kein Punkt am Ende",
            "A.B kein Leerzeichen. C. D! E? F\r\nG",
        )
        for (text in texts) {
            assertEquals("chunks for '${text.take(30)}'", OldTokenization.chunks(spm, text), tokenizer.chunks(text))
            assertEquals(
                "segments for '${text.take(30)}'",
                OldTokenization.splitSentences(text).map { it.text to it.separator },
                tokenizer.segments(text).map { it.text to it.separator },
            )
        }
    }

    @Test
    fun failedDecoderRunLeavesSharedGeneratorUsable() {
        // A decoder session that is closed after construction fails at the first run, after the
        // mask, source ids, encoder result and empty past exist: every one of them must be closed
        // once without masking the failure or corrupting the shared translator.
        val dir = Fixtures.require("decoder_model_merged_quantized.onnx")
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions()
        val decoder = try {
            env.createSession(File(dir, "decoder_model_merged_quantized.onnx").absolutePath, options)
        } finally {
            options.close()
        }
        val broken = MarianTranslator(
            Model.encoder(), decoder, Model.spm(), Model.vocab(), Model.config(),
        )
        decoder.close()
        assertThrows(Exception::class.java) {
            broken.generate(Model.translator().encode("Hallo Welt!"), 4)
        }
        // The shared sessions were not touched by the failed run.
        val expected = Model.translator().generate(Model.translator().encode("Hallo Welt!"), 8)
        assertArrayEquals(
            "shared translator after a failed run",
            expected,
            Model.translator().generate(Model.translator().encode("Hallo Welt!"), 8),
        )
    }

    @Test
    fun oneTranslatorFromSeveralThreadsMatchesSequentialResults() {
        val translator = Model.translator()
        val texts = listOf(
            "Hallo Welt!",
            "Das ist ein Test.",
            "Ich möchte heute Abend ins Kino gehen, aber es regnet.",
        )
        val expected = texts.map { translator.translate(it) }
        val expectedIds = texts.map { translator.generate(translator.encode(it), 6).toList() }

        val pool = Executors.newFixedThreadPool(4)
        try {
            val start = CountDownLatch(1)
            val translateFutures = ArrayList<java.util.concurrent.Future<String>>()
            val generateFutures = ArrayList<java.util.concurrent.Future<List<Int>>>()
            for (round in 0 until 3) {
                for (index in texts.indices) {
                    translateFutures.add(pool.submit<String> { start.await(); translator.translate(texts[index]) })
                    generateFutures.add(pool.submit<List<Int>> {
                        start.await()
                        translator.generate(translator.encode(texts[index]), 6).toList()
                    })
                }
            }
            start.countDown()
            translateFutures.forEachIndexed { i, future ->
                assertEquals("concurrent translate #$i", expected[i % texts.size], future.get(180, TimeUnit.SECONDS))
            }
            generateFutures.forEachIndexed { i, future ->
                assertEquals("concurrent generate #$i", expectedIds[i % texts.size], future.get(180, TimeUnit.SECONDS))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun repeatedGenerateIsStable() {
        val translator = Model.translator()
        val ids = translator.encode("Das ist ein Test.")
        val first = translator.generate(ids, 16)
        for (round in 0 until 3) {
            assertArrayEquals("repeat #$round", first, translator.generate(ids, 16))
        }
    }

    @Test
    fun tokenizerDecodeMatchesOld() {
        val translator = Model.translator()
        val old = Model.oldTranslator()
        val ids = translator.generate(translator.encode("Hallo Welt!"), 16)
        assertEquals(old.decode(ids), translator.decode(ids))
        assertEquals("", translator.decode(intArrayOf(Model.vocab().padId, Model.vocab().eosId, Model.vocab().unkId)))
    }
}
