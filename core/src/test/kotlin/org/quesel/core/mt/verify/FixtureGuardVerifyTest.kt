package org.quesel.core.mt.verify

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.quesel.core.mt.Fixtures
import java.io.File

/** Independent check of review finding 16: a partially fetched fixture tree must skip, not fail. */
class FixtureGuardVerifyTest {

    @Test
    fun missingFileRaisesAnAssumptionNotAFailure() {
        val missing = "definitely-missing-${System.nanoTime()}.onnx"
        val error = assertThrows(AssumptionViolatedException::class.java) {
            Fixtures.require(missing)
        }
        assertTrue("message '${error.message}' should name $missing", error.message.orEmpty().contains(missing))
    }

    @Test
    fun presentFilePassesTheGuard() {
        Assume.assumeTrue("fixtures not fetched", File(Fixtures.dir(), "config.json").isFile)
        val dir = Fixtures.require("config.json")
        assertTrue(File(dir, "config.json").isFile)
    }
}
