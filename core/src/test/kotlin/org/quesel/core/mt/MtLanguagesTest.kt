package org.quesel.core.mt

import org.junit.Assert.assertEquals
import org.junit.Test

class MtLanguagesTest {
    private val packs = listOf(
        MtLanguages.Pack("de", "en"),
        MtLanguages.Pack("en", "de"),
        MtLanguages.Pack("en", "zh-Hant"),
        MtLanguages.Pack("*", "en"),
        MtLanguages.Pack(null, null),
    )

    @Test
    fun sourcesAreTheUnionPlusEnglishWithoutAny() {
        assertEquals(listOf("de", "en"), MtLanguages.sources(packs))
    }

    @Test
    fun targetsAreTheUnionPlusEnglish() {
        assertEquals(listOf("de", "en", "zh-Hant"), MtLanguages.targets(packs))
    }

    @Test
    fun labelShowsDetectionAsAuto() {
        assertEquals("Auto → EN", MtLanguages.pairLabel(null, "en"))
        assertEquals("DE → EN", MtLanguages.pairLabel("de", "en"))
        assertEquals("ZH-HANT → EN", MtLanguages.pairLabel("zh-Hant", "en"))
    }
}
