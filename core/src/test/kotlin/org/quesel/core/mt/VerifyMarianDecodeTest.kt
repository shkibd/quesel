package org.quesel.core.mt

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Independent verification of the greedy argmax and the decode cancellation.
 *
 * The argmax reference is the old loop copied from the pre-change MarianGenerator.argMax:
 * banned ids are skipped, bad-word ids are skipped, a score wins only when it is strictly
 * greater than the best so far (so NaN and -infinity never win and a tie keeps the lowest id),
 * and the result starts at 0 so an all-banned/all-NaN/all--infinity row returns 0.
 */
class VerifyMarianDecodeTest {

    private fun referenceArgMax(row: FloatArray, banned: Set<Int>, badWordMask: BooleanArray): Int {
        var bestId = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for (id in row.indices) {
            if (badWordMask[id] || id in banned) continue
            val score = row[id]
            if (score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    private fun assertSameAsReference(row: FloatArray, banned: IntArray, badIds: IntArray, label: String) {
        val bannedSet = banned.toSet()
        val badMask = BooleanArray(row.size)
        for (id in badIds) badMask[id] = true
        val expected = referenceArgMax(row, bannedSet, badMask)
        val actual = greedyArgMax(row.copyOf(), banned, badIds)
        val detail = "$label: expected $expected, got $actual; banned=${banned.toList()}; bad=${badIds.toList()}; head=${row.take(8)}"
        assertEquals(detail, expected, actual)
        assertTrue("$label: id $actual outside 0..${row.size - 1}", actual in row.indices)
        val hasWinner = row.indices.any { id ->
            !badMask[id] && id !in bannedSet && row[id] > Float.NEGATIVE_INFINITY
        }
        if (hasWinner) {
            assertFalse("$label: chose banned id $actual", actual in bannedSet)
            assertFalse("$label: chose bad-word id $actual", badMask[actual])
        } else {
            // No allowed score beats -infinity (all banned, all NaN or all -infinity):
            // the documented fallback is 0, even when 0 itself is banned.
            assertEquals("$label: expected the fallback 0", 0, actual)
        }
    }

    // A small pool makes heavy ties; NaN and both infinities appear often.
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
    fun seededRandomRowsMatchTheOldLoop() {
        val random = Random(20261210L)
        for (vocab in intArrayOf(1, 2, 7, 1000, 58101)) {
            val rows = when (vocab) {
                1, 2, 7 -> 200
                1000 -> 80
                else -> 16
            }
            repeat(rows) { index ->
                val row = randomRow(random, vocab)
                val banned = randomIds(random, vocab, 24)
                val bad = randomIds(random, vocab, 24)
                assertSameAsReference(row, banned, bad, "vocab=$vocab row=$index")
            }
        }
    }

    @Test
    fun handPickedEdgeCasesMatchTheOldLoop() {
        // One id: it wins unless it is banned as a word or as a bad word.
        assertEquals(0, greedyArgMax(floatArrayOf(3f), IntArray(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(3f), intArrayOf(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(3f), IntArray(0), intArrayOf(0)))

        // Highest score wins; a tie keeps the lowest id.
        assertEquals(1, greedyArgMax(floatArrayOf(1f, 3f, 2f), IntArray(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(2f, 2f, 2f), IntArray(0), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(2f, 2f, 2f), intArrayOf(0), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(2f, 2f, 2f), IntArray(0), intArrayOf(0)))

        // Empty ban lists are the same as no bans.
        assertEquals(2, greedyArgMax(floatArrayOf(-1f, 0f, 4f), IntArray(0), IntArray(0)))

        // NaN never wins, even when it is the only non-negative-infinity value.
        assertEquals(1, greedyArgMax(floatArrayOf(Float.NaN, 1f, Float.NaN), IntArray(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(Float.NaN, Float.NaN, Float.NaN), IntArray(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY), IntArray(0), IntArray(0)))
        assertEquals(2, greedyArgMax(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, 3f), IntArray(0), intArrayOf(0)))

        // Infinities: +inf wins, ties keep the lowest id, allowed -inf never wins.
        assertEquals(1, greedyArgMax(floatArrayOf(1f, Float.POSITIVE_INFINITY, 2f), IntArray(0), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(1f, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY), IntArray(0), IntArray(0)))
        assertEquals(2, greedyArgMax(floatArrayOf(-Float.MAX_VALUE, Float.NEGATIVE_INFINITY, -1f), IntArray(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY), IntArray(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(Float.NEGATIVE_INFINITY), IntArray(0), IntArray(0)))

        // Scoring +0.0 and -0.0 are equal: the lowest allowed id wins.
        assertEquals(1, greedyArgMax(floatArrayOf(7f, -0.0f, 0.0f), intArrayOf(0), IntArray(0)))
        assertEquals(2, greedyArgMax(floatArrayOf(-0.0f, 0.0f, 1f), IntArray(0), IntArray(0)))

        // Banning the best score moves to the next allowed one.
        val row = floatArrayOf(1f, 5f, 3f, 5f)
        assertEquals(1, greedyArgMax(row.copyOf(), IntArray(0), IntArray(0)))
        assertEquals(3, greedyArgMax(row.copyOf(), intArrayOf(1), IntArray(0)))
        assertEquals(3, greedyArgMax(row.copyOf(), IntArray(0), intArrayOf(1)))
        assertEquals(2, greedyArgMax(row.copyOf(), intArrayOf(1, 3), IntArray(0)))
        assertEquals(0, greedyArgMax(row.copyOf(), intArrayOf(1, 2, 3), IntArray(0)))

        // Duplicates in either ban list are harmless.
        assertEquals(1, greedyArgMax(floatArrayOf(9f, 5f, 5f), intArrayOf(0, 0, 0), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(9f, 5f, 5f), IntArray(0), intArrayOf(0, 0, 0)))
        assertEquals(0, greedyArgMax(floatArrayOf(9f, 5f, 5f), intArrayOf(1, 1, 2, 2), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(9f, 5f, 5f), intArrayOf(0), intArrayOf(0)))

        // Every id banned, by either list, returns 0.
        assertEquals(0, greedyArgMax(floatArrayOf(1f, 2f, 3f), intArrayOf(0, 1, 2), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(1f, 2f, 3f), IntArray(0), intArrayOf(0, 1, 2)))
        assertEquals(0, greedyArgMax(floatArrayOf(1f, 2f, 3f), intArrayOf(0, 2), intArrayOf(1)))

        // 0 is returned even when id 0 itself is banned and nothing else wins.
        assertEquals(0, greedyArgMax(floatArrayOf(5f, Float.NEGATIVE_INFINITY, Float.NaN), intArrayOf(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(5f, Float.NaN, Float.NaN), IntArray(0), intArrayOf(0)))
    }

    @Test
    fun theVocabularyBoundariesAreIndexedCorrectly() {
        val wide = FloatArray(58101) { -1f }
        wide[58100] = 2f
        assertEquals(58100, greedyArgMax(wide.copyOf(), IntArray(0), IntArray(0)))
        assertEquals(58100, greedyArgMax(wide.copyOf(), IntArray(58100) { it }, IntArray(0)))

        wide[58100] = Float.NaN
        wide[58099] = 2f
        assertEquals(58099, greedyArgMax(wide.copyOf(), IntArray(0), IntArray(0)))
        assertEquals(58099, greedyArgMax(wide.copyOf(), IntArray(58099) { it }, IntArray(0)))
        assertEquals(0, greedyArgMax(wide.copyOf(), IntArray(58101) { it }, IntArray(0)))
        assertEquals(0, greedyArgMax(wide.copyOf(), IntArray(0), IntArray(58101) { it }))
    }

    @Test
    fun anEmptyRowIsRejected() {
        // A real vocabulary is never empty, so the old loop's id-0 fallback for an empty row
        // meant nothing; the implementation rejects that degenerate input explicitly.
        assertThrows(IllegalArgumentException::class.java) {
            greedyArgMax(FloatArray(0), IntArray(0), IntArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            greedyArgMax(FloatArray(0), intArrayOf(0), intArrayOf(0))
        }
    }

    // ---- cancellation ------------------------------------------------

    @Test
    fun requestedIsFalseOutsideAnyScope() {
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun requestedReturnsThePredicateValue() {
        assertTrue(MarianCancellation.scope({ true }) { MarianCancellation.requested() })
        assertFalse(MarianCancellation.scope({ false }) { MarianCancellation.requested() })
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun requestedReEvaluatesThePredicateOnEveryCall() {
        var evaluations = 0
        val answers = MarianCancellation.scope({ ++evaluations > 2 }) {
            Triple(
                MarianCancellation.requested(),
                MarianCancellation.requested(),
                MarianCancellation.requested(),
            )
        }
        assertFalse(answers.first)
        assertFalse(answers.second)
        assertTrue(answers.third)
        assertEquals(3, evaluations)
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun aNestedScopeSeesItsOwnPredicateAndRestoresTheOuterOne() {
        val outerTrue = MarianCancellation.scope({ true }) {
            listOf(
                MarianCancellation.requested(),
                MarianCancellation.scope({ false }) { MarianCancellation.requested() },
                MarianCancellation.requested(),
            )
        }
        assertEquals(listOf(true, false, true), outerTrue)

        val outerFalse = MarianCancellation.scope({ false }) {
            listOf(
                MarianCancellation.requested(),
                MarianCancellation.scope({ true }) { MarianCancellation.requested() },
                MarianCancellation.requested(),
            )
        }
        assertEquals(listOf(false, true, false), outerFalse)
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun aNestedScopeRestoresTheOuterPredicateAfterAThrow() {
        val boom = IllegalStateException("inner")
        var caught: Throwable? = null
        val outer = MarianCancellation.scope({ true }) {
            try {
                MarianCancellation.scope<Unit>({ false }) { throw boom }
            } catch (t: Throwable) {
                caught = t
            }
            MarianCancellation.requested()
        }
        assertSame(boom, caught)
        assertTrue(outer)
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun scopeReturnsTheBlockValue() {
        assertEquals(42, MarianCancellation.scope({ false }) { 42 })
        assertEquals("value", MarianCancellation.scope({ true }) { "value" })
    }

    @Test
    fun scopeRethrowsTheBlocksException() {
        val boom = IllegalArgumentException("boom")
        var caught: Throwable? = null
        try {
            MarianCancellation.scope<Unit>({ false }) { throw boom }
        } catch (t: Throwable) {
            caught = t
        }
        assertSame(boom, caught)
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun anotherThreadDoesNotSeeThisThreadsPredicate() {
        val seen = AtomicReference<Boolean?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            try {
                seen.set(MarianCancellation.requested())
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        MarianCancellation.scope({ true }) {
            assertTrue(MarianCancellation.requested())
            thread.start()
            thread.join(10_000)
        }
        assertFalse("the probe thread did not finish", thread.isAlive)
        assertNull("the probe thread threw ${failure.get()}", failure.get())
        assertEquals(false, seen.get())
    }
}

/** The fixture tests load the real de->en model once; they skip when the fixtures are absent. */
class VerifyMarianDecodeFixtureTest {

    companion object {
        @JvmStatic
        @AfterClass
        fun closeModel() = VerifyMarianModel.close()
    }

    @Test
    fun aTruePredicateMakesTranslateThrowCancellation() {
        val translator = VerifyMarianModel.translator()
        assertThrows(CancellationException::class.java) {
            MarianCancellation.scope({ true }) {
                translator.translate("Hallo Welt! Das ist ein Test.")
            }
        }
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun aFalsePredicateGivesTheSameTextAsNoScope() {
        val translator = VerifyMarianModel.translator()
        val plain = translator.translate("Hallo Welt! Das ist ein Test.")
        val scoped = MarianCancellation.scope({ false }) {
            translator.translate("Hallo Welt! Das ist ein Test.")
        }
        assertEquals(plain, scoped)
        assertEquals("Hello, world! It's a test.", scoped)
        assertFalse(MarianCancellation.requested())
    }

    @Test
    fun aPredicateThatTurnsTrueAfterAFewCallsStopsTheDecode() {
        val translator = VerifyMarianModel.translator()
        val calls = AtomicInteger()
        assertThrows(CancellationException::class.java) {
            MarianCancellation.scope({ calls.incrementAndGet() > 3 }) {
                translator.translate("Hallo Welt! Das ist ein Test.")
            }
        }
        assertTrue("the predicate was evaluated only ${calls.get()} times", calls.get() >= 4)
        assertFalse(MarianCancellation.requested())
    }
}

private object VerifyMarianModel {
    private var translator: MarianTranslator? = null
    private var encoder: OrtSession? = null
    private var decoder: OrtSession? = null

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

    fun close() {
        translator = null
        encoder?.close()
        decoder?.close()
        encoder = null
        decoder = null
    }
}
