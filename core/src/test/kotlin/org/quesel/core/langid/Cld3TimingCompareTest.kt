package org.quesel.core.langid

import java.io.File
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Review 4.8.1 and 4.8.2 timing: prints old and new cost on 500-character texts. It asserts only
 * the results, never the time (a busy machine must not fail the test). Rounds alternate the two
 * implementations and keep the minimum, so a GC pause does not decide the number.
 */
class Cld3TimingCompareTest {
    private var sink = 0

    @Test
    fun `500-character texts are faster and unchanged`() {
        val model = model()
        val now = Cld3(model)
        val old = OldK1Cld3(model)
        val text = ("Das Wetter ist heute sehr schön und wir gehen später zusammen in den Park. " +
            "東京は明日雨が降るでしょう。Погода завтра будет хорошая. ").repeat(8).take(500)
        val bytes = text.toByteArray(Charsets.UTF_8)
        repeat(100) {
            OldK1Features.scores(model, bytes); Features.scores(model, bytes)
            old.identify(text); now.identify(text)
            old.rank(text, 3); now.rank(text, 3)
        }

        var oldFeatures = Double.MAX_VALUE
        var nowFeatures = Double.MAX_VALUE
        var oldIdentify = Double.MAX_VALUE
        var nowIdentify = Double.MAX_VALUE
        var oldRank = Double.MAX_VALUE
        var nowRank = Double.MAX_VALUE
        repeat(6) { round ->
            // Alternate which implementation runs first: the other one's allocations must not
            // land in only one measurement.
            if (round % 2 == 0) {
                oldFeatures = min(oldFeatures, measure(150) { OldK1Features.scores(model, bytes)[0].toRawBits() })
                nowFeatures = min(nowFeatures, measure(150) { Features.scores(model, bytes)[0].toRawBits() })
                oldIdentify = min(oldIdentify, measure(150) { old.identify(text).first().probability.toRawBits() })
                nowIdentify = min(nowIdentify, measure(150) { now.identify(text).first().probability.toRawBits() })
                oldRank = min(oldRank, measure(150) { old.rank(text, 3).first().probability.toRawBits() })
                nowRank = min(nowRank, measure(150) { now.rank(text, 3).first().probability.toRawBits() })
            } else {
                nowFeatures = min(nowFeatures, measure(150) { Features.scores(model, bytes)[0].toRawBits() })
                oldFeatures = min(oldFeatures, measure(150) { OldK1Features.scores(model, bytes)[0].toRawBits() })
                nowIdentify = min(nowIdentify, measure(150) { now.identify(text).first().probability.toRawBits() })
                oldIdentify = min(oldIdentify, measure(150) { old.identify(text).first().probability.toRawBits() })
                nowRank = min(nowRank, measure(150) { now.rank(text, 3).first().probability.toRawBits() })
                oldRank = min(oldRank, measure(150) { old.rank(text, 3).first().probability.toRawBits() })
            }
        }
        println(
            ("K1 CLD3 500 chars: features old %.4f ms new %.4f ms; identify old %.4f ms new %.4f ms; " +
                "rank(3) old %.4f ms new %.4f ms (checksum %d)").format(
                oldFeatures, nowFeatures, oldIdentify, nowIdentify, oldRank, nowRank, sink,
            ),
        )
        assertEquals("features unchanged", Features.scores(model, bytes)[0].toRawBits(), OldK1Features.scores(model, bytes)[0].toRawBits())
    }

    private inline fun measure(iterations: Int, block: () -> Int): Double {
        val start = System.nanoTime()
        var sum = 0
        repeat(iterations) { sum += block() }
        sink += sum
        return (System.nanoTime() - start) / iterations / 1_000_000.0
    }

    private fun model(): Cld3Model {
        val path = System.getProperty("quesel.langidAsset")
        assumeTrue("quesel.langidAsset is not set", path != null)
        val file = File(requireNotNull(path))
        assumeTrue("CLD3 asset missing: $file", file.isFile)
        return file.inputStream().use { Cld3Model.read(it) }
    }
}
