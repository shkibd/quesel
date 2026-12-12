package org.quesel.core.verify.k2

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.mt.MarianCancellation
import org.quesel.core.mt.MarianConfig
import org.quesel.core.mt.MarianGenerator
import org.quesel.core.mt.MarianVocab
import org.quesel.core.mt.greedyArgMax
import java.io.File
import java.util.Random
import java.util.concurrent.CancellationException

/**
 * [MarianGenerator] at 421d694 against the rewritten one on the real de->en model: identical
 * greedy token sequences, identical max-length/bad-word variants and identical cancellation
 * behaviour. The pure [greedyArgMax] is compared separately with 10,000 seeded rows.
 */
class VerifyMarianGeneratorDifferentialTest {
    private object Model {
        private var encoder: OrtSession? = null
        private var decoder: OrtSession? = null
        private var vocab: MarianVocab? = null
        private var config: MarianConfig? = null

        fun load() {
            if (encoder != null) return
            V2Support.assumeFixtures(
                "mt-de-en/encoder_model_quantized.onnx",
                "mt-de-en/decoder_model_merged_quantized.onnx",
                "mt-de-en/vocab.json",
                "mt-de-en/config.json",
            )
            val dir = V2Support.fixture("mt-de-en")
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            try {
                encoder = env.createSession(File(dir, "encoder_model_quantized.onnx").absolutePath, options)
                decoder = env.createSession(File(dir, "decoder_model_merged_quantized.onnx").absolutePath, options)
            } finally {
                options.close()
            }
            vocab = MarianVocab.parse(File(dir, "vocab.json").readText())
            config = MarianConfig.parse(
                File(dir, "config.json").readText(),
                File(dir, "generation_config.json").takeIf { it.isFile }?.readText(),
            )
        }

        fun encoder(): OrtSession { load(); return checkNotNull(encoder) }
        fun decoder(): OrtSession { load(); return checkNotNull(decoder) }
        fun vocab(): MarianVocab { load(); return checkNotNull(vocab) }
        fun config(): MarianConfig { load(); return checkNotNull(config) }

        fun oldGenerator(cfg: MarianConfig = config()): V2OldMarianGenerator =
            V2OldMarianGenerator(encoder(), decoder(), vocab(), cfg)

        fun newGenerator(cfg: MarianConfig = config()): MarianGenerator =
            MarianGenerator(encoder(), decoder(), vocab(), cfg)

        fun close() {
            encoder?.close()
            decoder?.close()
            encoder = null
            decoder = null
            vocab = null
            config = null
        }
    }

    companion object {
        @JvmStatic
        @AfterClass
        fun closeModel() = Model.close()
    }

    private fun referenceInputs(): List<LongArray> {
        V2Support.assumeFixtures("mt-de-en/reference.json")
        val parsed = V2OldMiniJson.parse(V2Support.fixture("mt-de-en/reference.json").readText()) as List<*>
        return parsed.map { entry ->
            val ids = (entry as Map<*, *>)["input_ids"] as List<*>
            ids.map { (it as Number).toLong() }.toLongArray()
        }
    }

    private fun assertSameGeneration(
        old: V2OldMarianGenerator,
        new: MarianGenerator,
        ids: LongArray,
        maxNewTokens: Int,
        label: String,
    ) {
        val before = V2Support.outcome { old.generate(ids, maxNewTokens) { false } }
        val after = V2Support.outcome { new.generate(ids, maxNewTokens) { false } }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            assertArrayEquals(label, before.value as IntArray, after.value as IntArray)
        }
    }

    @Test
    fun referenceInputsProduceTheSameIds() {
        val old = Model.oldGenerator()
        val new = Model.newGenerator()
        val inputs = referenceInputs()
        assertTrue("reference.json is empty", inputs.isNotEmpty())
        for ((index, ids) in inputs.withIndex()) assertSameGeneration(old, new, ids, 128, "reference $index")
    }

    @Test
    fun seededRandomInputsAndLengthsProduceTheSameIds() {
        val old = Model.oldGenerator()
        val new = Model.newGenerator()
        val random = Random(2026121220L)
        val vocabSize = Model.vocab().size
        val lengths = listOf(1, 2, 3, 5, 8, 13, 21)
        val caps = listOf(-1, 0, 1, 2, 3, 5, 9, 17, Int.MAX_VALUE)
        repeat(40) { index ->
            val length = lengths[random.nextInt(lengths.size)]
            val ids = LongArray(length) { random.nextInt(vocabSize).toLong() }
            val cap = caps[random.nextInt(caps.size)]
            assertSameGeneration(old, new, ids, cap, "random ids #$index length=$length cap=$cap")
        }
        val longIds = LongArray(100) { random.nextInt(vocabSize).toLong() }
        assertSameGeneration(old, new, longIds, 4, "long input")
    }

    private fun variant(
        base: MarianConfig,
        maxLength: Int = base.maxLength,
        eosId: Int = base.eosId,
        startId: Int = base.decoderStartId,
        badWordIds: IntArray = base.badWordIds,
    ): MarianConfig = MarianConfig(
        startId, eosId, base.padId, base.layers, base.heads, base.dModel, maxLength, badWordIds.copyOf(),
    )

    @Test
    fun maxLengthAndBadWordVariantsProduceTheSameIds() {
        val base = Model.config()
        val ids = referenceInputs()[0]
        val variants = listOf(
            "maxLength 0" to variant(base, maxLength = 0),
            "maxLength 1" to variant(base, maxLength = 1),
            "maxLength 2" to variant(base, maxLength = 2),
            "maxLength 7" to variant(base, maxLength = 7),
            "empty bad words" to variant(base, badWordIds = IntArray(0)),
            "bad words 0..10" to variant(base, badWordIds = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)),
            "bad words with duplicates" to variant(base, badWordIds = intArrayOf(0, 0, 1, 1, 2, 2)),
            "bad words out of range" to variant(base, badWordIds = intArrayOf(-5, 999_999, Model.vocab().size, Model.vocab().size + 10)),
            "eos 0" to variant(base, eosId = 0),
            "eos 2" to variant(base, eosId = 2),
            "start 0" to variant(base, startId = 0),
            "start 1" to variant(base, startId = 1),
        )
        for ((label, config) in variants) {
            val old = Model.oldGenerator(config)
            val new = Model.newGenerator(config)
            assertSameGeneration(old, new, ids, 16, label)
        }
    }

    @Test
    fun cancellationMatchesOld() {
        val ids = referenceInputs()[0]
        var oldCalls = 0
        var newCalls = 0
        val before = V2Support.outcome {
            Model.oldGenerator().generate(ids, 8) { oldCalls++; oldCalls > 2 }
        }
        val after = V2Support.outcome {
            Model.newGenerator().generate(ids, 8) { newCalls++; newCalls > 2 }
        }
        V2Support.assertSameOutcome(before, after, "cancelled after 2 calls")
        assertTrue("old generator did not cancel", before is V2Support.Outcome.Failure)
        assertEquals(CancellationException::class.java.name, (before as V2Support.Outcome.Failure).type)
        assertEquals("cancellation checks", oldCalls, newCalls)
        assertTrue("old generator did not check cancellation", oldCalls >= 3)
    }

    @Test
    fun theThreadLocalScopeStillReachesTheGenerator() {
        val ids = referenceInputs()[0]
        val oldIds = Model.oldGenerator().generate(ids, 8)
        val newIds = MarianCancellation.scope({ false }) { Model.newGenerator().generate(ids, 8) }
        assertArrayEquals("false scope", oldIds, newIds)
        val failure = V2Support.outcome {
            MarianCancellation.scope({ true }) { Model.newGenerator().generate(ids, 8) }
        }
        assertEquals(CancellationException::class.java.name, (failure as V2Support.Outcome.Failure).type)
    }

    @Test
    fun outOfRangeInputIdsFailTheSameWay() {
        val old = Model.oldGenerator()
        val new = Model.newGenerator()
        val vocabSize = Model.vocab().size
        val inputs = listOf(
            longArrayOf(vocabSize.toLong()),
            longArrayOf(0L, -1L),
            longArrayOf(vocabSize + 1000L),
        )
        for ((index, ids) in inputs.withIndex()) {
            val before = V2Support.outcome { old.generate(ids, 4) { false } }
            val after = V2Support.outcome { new.generate(ids, 4) { false } }
            V2Support.assertSameOutcome(before, after, "out-of-range ids $index")
            if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
                assertArrayEquals("out-of-range ids $index", before.value as IntArray, after.value as IntArray)
            }
        }
    }

    @Test
    fun emptyInputIsRejectedTheSameWay() {
        val old = Model.oldGenerator()
        val new = Model.newGenerator()
        val before = V2Support.outcome { old.generate(LongArray(0), 4) { false } }
        val after = V2Support.outcome { new.generate(LongArray(0), 4) { false } }
        V2Support.assertSameOutcome(before, after, "empty input")
    }

    private fun pickScore(random: Random): Float = when (random.nextInt(12)) {
        0 -> Float.NaN
        1 -> Float.POSITIVE_INFINITY
        2 -> Float.NEGATIVE_INFINITY
        3 -> 0.0f
        4 -> -0.0f
        5 -> 1.0f
        6 -> -1.0f
        7 -> Float.MAX_VALUE
        8 -> -Float.MAX_VALUE
        9 -> Float.MIN_VALUE
        10 -> random.nextFloat() * 20f - 10f
        else -> 0.5f
    }

    private fun randomRow(random: Random, vocab: Int): FloatArray {
        val poolSize = 1 + random.nextInt(4)
        val pool = FloatArray(poolSize) { pickScore(random) }
        return FloatArray(vocab) { pool[random.nextInt(poolSize)] }
    }

    private fun randomIds(random: Random, vocab: Int, max: Int): IntArray {
        val count = random.nextInt(minOf(vocab, max) + 1)
        return IntArray(count) { random.nextInt(vocab) }
    }

    @Test
    fun greedyArgMaxMatchesTheOldLoop() {
        val random = Random(2026121221L)
        for (vocab in intArrayOf(1, 2, 7, 1000)) {
            repeat(2500) { index ->
                val row = randomRow(random, vocab)
                val banned = randomIds(random, vocab, 24)
                val bad = randomIds(random, vocab, 24)
                val expected = v2OldGreedyArgMax(row.copyOf(), banned, bad)
                val actual = greedyArgMax(row.copyOf(), banned, bad)
                assertEquals("vocab=$vocab row=$index", expected, actual)
            }
        }
        assertEquals(0, greedyArgMax(floatArrayOf(3f), IntArray(0), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(2f, 2f, 2f), intArrayOf(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY), IntArray(0), IntArray(0)))
        assertEquals(2, greedyArgMax(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, 3f), IntArray(0), intArrayOf(0)))
    }
}
