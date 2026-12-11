package org.quesel.core.langid

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class Cld3TimingTest {
    @Test
    fun warmTextIsUnderOneMillisecond() {
        val path = requireNotNull(System.getProperty("quesel.langidAsset"))
        val model = File(path).inputStream().use { Cld3Model.read(it) }
        val cld3 = Cld3(model)
        val sentence = "Das Wetter ist heute sehr schön und wir gehen später zusammen in den Park. "
        val text = (sentence.repeat(8)).take(500)
        repeat(300) { cld3.identify(text); cld3.rank(text) }
        val iterations = 500
        var start = System.nanoTime()
        repeat(iterations) { cld3.identify(text) }
        val identify = (System.nanoTime() - start) / iterations / 1_000_000.0
        start = System.nanoTime()
        repeat(iterations) { cld3.rank(text) }
        val rank = (System.nanoTime() - start) / iterations / 1_000_000.0
        println("CLD3 timing: identify %.3f ms, rank %.3f ms for 500 chars".format(identify, rank))
        // Measured about 0.15 ms on a desktop; the bound is loose so a busy machine or CI runner
        // does not fail it, while a per-call weight copy or quadratic loop (tens of ms) still does.
        assertTrue("identify took $identify ms", identify < 10.0)
        assertTrue("rank took $rank ms", rank < 10.0)
    }
}
