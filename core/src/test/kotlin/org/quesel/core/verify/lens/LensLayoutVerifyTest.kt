package org.quesel.core.verify.lens

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.mt.MtLanguages
import org.quesel.core.ui.LensLayout
import org.quesel.core.ui.SheetEdge
import java.util.Locale

/**
 * Compares the geometry and labels extracted into [LensLayout] with the old LensActivity
 * (b4ba453) bodies: `panelTarget`, `barLanguageLabel`, `languageLabel` and the 340 dp constant.
 */
class LensLayoutVerifyTest {
    // ------------------------------------------------------------------ old LensActivity.kt (b4ba453)
    private fun basePanelTop(edge: SheetEdge, height: Int, ratio: Float, offset: Int, peek: Int): Int = when (edge) {
        SheetEdge.HIDDEN -> height
        SheetEdge.COLLAPSED -> height - peek
        SheetEdge.HALF -> (height * (1 - ratio)).toInt()
        SheetEdge.EXPANDED -> offset
    }

    private fun baseBarLanguageLabel(source: String?, target: String, narrow: Boolean): String =
        if (narrow) target.substringBefore('-').uppercase(Locale.ROOT) else MtLanguages.pairLabel(source, target)

    @Test fun `the compact threshold is the old 340 dp inclusive constant`() {
        assertEquals(true, LensLayout.narrow(320))
        assertEquals(true, LensLayout.narrow(340))
        assertEquals(false, LensLayout.narrow(341))
        assertEquals(340, LensLayout.NARROW_DP)
    }

    @Test fun `panel top matches the old settle positions`() {
        for (height in intArrayOf(0, 1, 24, 640, 1001, 2400, 3000)) {
            for (ratio in floatArrayOf(0.5f, 0.55f, 0.7f, 0.9f)) {
                for (offset in intArrayOf(0, 24, 120)) {
                    for (peek in intArrayOf(0, 140, 300)) {
                        for (edge in SheetEdge.entries) {
                            assertEquals("$edge height=$height ratio=$ratio offset=$offset peek=$peek",
                                basePanelTop(edge, height, ratio, offset, peek),
                                LensLayout.panelTop(edge, height, ratio, offset, peek))
                        }
                    }
                }
            }
        }
    }

    @Test fun `language labels match the old strings`() {
        val sources = listOf(null, "de", "en", "zh-Hans", "pt-BR")
        val targets = listOf("en", "en-US", "de-DE", "zh-Hans", "pt-BR")
        for (source in sources) for (target in targets) {
            assertEquals(MtLanguages.pairLabel(source, target), LensLayout.languageLabel(source, target))
            assertEquals("$source->$target full", MtLanguages.pairLabel(source, target),
                LensLayout.barLanguageLabel(source, target, narrow = false))
            assertEquals("$source->$target narrow", target.substringBefore('-').uppercase(Locale.ROOT),
                LensLayout.barLanguageLabel(source, target, narrow = true))
        }
    }
}
