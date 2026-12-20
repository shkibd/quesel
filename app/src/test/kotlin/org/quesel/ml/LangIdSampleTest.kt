package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Test

class LangIdSampleTest {
    @Test fun prefixMatchesJoiningEvenAtASpaceOrSurrogateBoundary() {
        for (n in 0..504) {
            val texts = listOf("skip", "", "a".repeat(n), "😊", "", "lang")
            val langs = listOf("en", null, "de", "de", "en", null)
            val expected = texts.filterIndexed { i, _ -> langs[i] != "en" }.joinToString(" ").take(500)
            assertEquals(expected, LangId.sample(texts, langs, "en"))
        }
    }
}
