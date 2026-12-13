package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class TranslationGroupsTest {
    @Test
    fun thePageLanguageIsTheOnlyForcedSourceAndTargetBlocksAreLeftOut() {
        assertEquals(
            listOf(
                TranslationGroups.Group("pl", listOf(0, 3)),
                TranslationGroups.Group(null, listOf(1)),
            ),
            TranslationGroups.split(listOf("pl", "en", "de", "pl"), "pl", "de"),
        )
    }

    @Test
    fun twoDifferentForeignLanguagesAreOneDetectedLanguageRequest() {
        // The CLD3 guesses for the English control and the German caption are not forced: one
        // request with a null source lets the provider detect each text itself.
        assertEquals(
            listOf(
                TranslationGroups.Group("pl", listOf(0, 3, 4)),
                TranslationGroups.Group(null, listOf(1, 2)),
            ),
            TranslationGroups.split(listOf("pl", "en", "de", null, "pl"), "pl", "fr"),
        )
    }

    @Test
    fun textWithoutALanguageGoesWithThePageLanguage() {
        assertEquals(
            listOf(
                TranslationGroups.Group("pl", listOf(0, 2)),
                TranslationGroups.Group(null, listOf(1)),
            ),
            TranslationGroups.split(listOf(null, "en", null), "pl", "de"),
        )
    }

    @Test
    fun withoutAPageLanguageEverythingIsOneDetectedLanguageRequest() {
        assertEquals(
            listOf(TranslationGroups.Group(null, listOf(0, 1))),
            TranslationGroups.split(listOf(null, null), null, "de"),
        )
        assertEquals(
            listOf(TranslationGroups.Group(null, listOf(0, 1))),
            TranslationGroups.split(listOf("cs", "sk"), null, "de"),
        )
    }

    @Test
    fun anExplicitSourceIsOneRequestForEveryBlock() {
        assertEquals(
            listOf(TranslationGroups.Group("pl", listOf(0, 1, 2))),
            TranslationGroups.split(listOf("pl", "pl", "pl"), "pl", "de"),
        )
    }

    @Test
    fun aPageAlreadyInTheTargetNeedsNoRequest() {
        assertEquals(emptyList<TranslationGroups.Group>(), TranslationGroups.split(listOf("de", "de"), "de", "de"))
        assertEquals(emptyList<TranslationGroups.Group>(), TranslationGroups.split(emptyList(), null, "de"))
        assertEquals(emptyList<TranslationGroups.Group>(), TranslationGroups.split(listOf(null), "de", "de"))
    }

    @Test
    fun theGroupsKeepTheOrderOfTheirFirstBlock() {
        assertEquals(
            listOf(
                TranslationGroups.Group(null, listOf(0)),
                TranslationGroups.Group("pl", listOf(1, 2)),
            ),
            TranslationGroups.split(listOf("en", "pl", "pl"), "pl", "de"),
        )
    }

    @Test
    fun answersArePutBackAtTheirOriginalIndicesAndReportedOnce() {
        val texts = listOf("a", "b", "c")
        val langs = listOf("pl", "de", "pl")
        val groups = TranslationGroups.split(langs, "pl", "de")
        val reported = ArrayList<Pair<Int, String>>()
        val out = TranslationGroups.translate(texts, groups, { index, text -> reported += index to text }) { source, batch ->
            batch.map { "${source ?: "auto"}:$it" }
        }
        assertEquals(listOf("pl:a", "b", "pl:c"), out)
        // The German block is unchanged and is not reported: the overlay keeps its own text.
        assertEquals(listOf(0 to "pl:a", 2 to "pl:c"), reported)
    }

    @Test
    fun aFailedEngineLeavesTheNextOneEveryBlock() {
        val texts = listOf("a", "b", "c")
        val groups = TranslationGroups.split(listOf("pl", "en", "pl"), "pl", "de")
        var calls = 0
        try {
            TranslationGroups.translate(texts, groups) { _, batch ->
                calls++
                if (calls == 2) throw IOException("server down")
                batch.map { "partial:$it" }
            }
            fail("the partial engine must fail")
        } catch (expected: IOException) {
            assertEquals("server down", expected.message)
        }
        val out = TranslationGroups.translate(texts, groups) { _, batch -> batch.map { "next:$it" } }
        assertEquals(listOf("next:a", "next:b", "next:c"), out)
    }

    @Test
    fun aPartiallyTranslatedEngineIsReplacedByTheNextOne() {
        val texts = listOf("a", "b", "c")
        val groups = TranslationGroups.split(listOf("pl", "en", "pl"), "pl", "de")
        val out = TranslationFallback.first(listOf("one", "two"), { false }) { engine ->
            var calls = 0
            TranslationGroups.translate(texts, groups) { source, batch ->
                calls++
                if (engine == "one" && calls == 2) throw IOException("down")
                batch.map { "$engine/${source ?: "auto"}:$it" }
            }
        }
        assertEquals(listOf("two/pl:a", "two/auto:b", "two/pl:c"), out)
    }

    @Test
    fun cancellationStopsBeforeTheNextGroup() {
        val texts = listOf("a", "b")
        val groups = TranslationGroups.split(listOf("pl", "en"), "pl", "de")
        var cancelled = false
        val sent = ArrayList<String?>()
        try {
            TranslationGroups.translate(texts, groups) { source, batch ->
                if (cancelled) throw CancellationException("cancelled")
                sent += source
                if (sent.size == 1) cancelled = true
                batch
            }
            fail("the cancelled job must stop")
        } catch (expected: CancellationException) {
            assertEquals(listOf<String?>("pl"), sent)
        }
    }
}
