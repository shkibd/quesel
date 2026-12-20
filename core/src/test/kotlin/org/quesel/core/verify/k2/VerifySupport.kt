package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.ArgbImage
import java.io.File
import javax.imageio.ImageIO

/** Shared helpers for the K2 hot-path differential tests; no production code is touched. */
internal object V2Support {
    val fixturesRoot: File = File(System.getProperty("quesel.fixtures") ?: "core/fixtures")

    fun fixture(relative: String): File = File(fixturesRoot, relative)

    /** Assumes every named fixture exists: a partial fixture tree skips, never fails. */
    fun assumeFixtures(vararg relatives: String) {
        val missing = relatives.filterNot { fixture(it).isFile }
        assumeTrue("missing fixtures: ${missing.joinToString()}", missing.isEmpty())
    }

    fun loadImage(relative: String): ArgbImage {
        val file = fixture(relative)
        assumeTrue("missing fixture $relative", file.isFile)
        val buffered = ImageIO.read(file) ?: error("cannot decode image $relative")
        val width = buffered.width
        val height = buffered.height
        val pixels = IntArray(width * height)
        buffered.getRGB(0, 0, width, height, pixels, 0, width)
        return ArgbImage(width, height, pixels)
    }

    fun assertFloatBits(expected: Float, actual: Float, message: String) {
        // NaN payloads are not stable across JIT tiers even for one function body; every other
        // value is compared as raw bits so -0.0, infinities and rounding are all exact.
        if (expected.isNaN() && actual.isNaN()) return
        assertEquals(message, expected.toRawBits(), actual.toRawBits())
    }

    fun assertDoubleBits(expected: Double, actual: Double, message: String) {
        if (expected.isNaN() && actual.isNaN()) return
        assertEquals(message, expected.toRawBits(), actual.toRawBits())
    }

    fun assertFloatArrayBits(expected: FloatArray, actual: FloatArray, message: String) {
        assertEquals("$message: size", expected.size, actual.size)
        for (i in expected.indices) assertFloatBits(expected[i], actual[i], "$message[$i]")
    }

    fun assertDoubleArrayBits(expected: DoubleArray, actual: DoubleArray, message: String) {
        assertEquals("$message: size", expected.size, actual.size)
        for (i in expected.indices) assertDoubleBits(expected[i], actual[i], "$message[$i]")
    }

    fun assertQuadBits(expected: Quad, actual: Quad, message: String) {
        assertFloatArrayBits(expected.xs, actual.xs, "$message: xs")
        assertFloatArrayBits(expected.ys, actual.ys, "$message: ys")
    }

    fun assertQuadListBits(expected: List<Quad>, actual: List<Quad>, message: String) {
        assertEquals("$message: quad count", expected.size, actual.size)
        for (i in expected.indices) assertQuadBits(expected[i], actual[i], "$message: quad $i")
    }

    sealed class Outcome {
        class Value(val value: Any?) : Outcome()
        class Failure(val type: String, val message: String?) : Outcome()
    }

    fun outcome(block: () -> Any?): Outcome =
        try {
            Outcome.Value(block())
        } catch (skip: AssumptionViolatedException) {
            // A missing model skips the comparison even if the generator loads it lazily.
            throw skip
        } catch (t: Throwable) {
            Outcome.Failure(t.javaClass.name, t.message)
        }

    /** Both must succeed or both must fail with the same exception class and message. */
    fun assertSameOutcome(old: () -> Any?, new: () -> Any?, label: String): Outcome.Value {
        val before = outcome(old)
        val after = outcome(new)
        assertSameOutcome(before, after, label)
        return before as? Outcome.Value
            ?: throw AssertionError("$label: old code failed unexpectedly")
    }

    fun assertSameOutcome(before: Outcome, after: Outcome, label: String) {
        when (before) {
            is Outcome.Failure -> {
                assertTrue(
                    "$label: old threw ${before.type}: ${before.message}; new returned ${describe(after)}",
                    after is Outcome.Failure,
                )
                val failure = after as Outcome.Failure
                assertEquals("$label: exception class", before.type, failure.type)
                assertEquals("$label: exception message", before.message, failure.message)
            }
            is Outcome.Value -> {
                assertTrue(
                    "$label: old returned ${describe(before)}; new threw ${describe(after)}",
                    after is Outcome.Value,
                )
            }
        }
    }

    fun describe(outcome: Outcome): String = when (outcome) {
        is Outcome.Failure -> "threw ${outcome.type}: ${outcome.message}"
        is Outcome.Value -> "returned ${outcome.value}"
    }

    fun checkNotNull(value: Any?, message: String): Any {
        assertNotNull(message, value)
        return value ?: error(message)
    }
}
