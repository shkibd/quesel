package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationPacksTest {
    private fun pack(id: String, from: String, to: String, engine: String? = null) =
        Pack(id, "mt", id, emptyList(), null, from, to, engine)

    private val packs = listOf(
        pack("preferred", "de", "en", "bergamot"), pack("opus", "de", "en"),
        pack("to-fr", "en", "fr"), pack("direct", "de", "fr"),
        pack("hans", "zh", "en"), pack("hant", "zh-Hant", "en"),
        pack("mt-mul-en", "*", "en"),
        Pack("other", "ocr-rec", "", emptyList(), null, "ru", "fr"),
    )
    private val installed = mutableSetOf<String>()
    private var native = true
    private val routes = TranslationPacks(packs, installed::contains) { native }

    @Test fun installationAndEngineChangesDoNotNeedARebuiltIndex() {
        assertNull(routes.route("de", "fr"))
        installed.addAll(listOf("preferred", "opus", "to-fr"))
        assertEquals(listOf("preferred", "to-fr"), routes.route("de", "fr"))
        native = false
        assertEquals(listOf("opus", "to-fr"), routes.route("de", "fr"))
        installed.add("direct")
        assertEquals(listOf("direct"), routes.route("de", "fr"))
        installed.removeAll(listOf("direct", "opus"))
        assertNull(routes.route("de", "fr"))
        native = true
        assertEquals(listOf("preferred"), routes.route("de", "en"))
    }

    @Test fun traditionalPrefersItsOwnPackAndCanUseSimplified() {
        installed.addAll(listOf("hans", "to-fr", "mt-mul-en"))
        assertEquals(listOf("hans", "to-fr"), routes.route("zh-Hant", "fr"))
        installed.add("hant")
        assertEquals(listOf("hant"), routes.route("zh-Hant", "en"))
        assertEquals(listOf("hans"), routes.route("zh", "en"))
    }

    @Test fun wildcardIsOnlyAFirstLegAndNeverAnIdentifiedSource() {
        installed.addAll(listOf("mt-mul-en", "to-fr", "other"))
        assertEquals(listOf("mt-mul-en"), routes.route(null, "en"))
        assertEquals(listOf("mt-mul-en", "to-fr"), routes.route("ru", "fr"))
        assertEquals(listOf("to-fr"), routes.route("en", "fr"))
        assertNull(routes.route("en", "en"))
        assertNull(routes.route("en", "ru"))
        assertEquals(setOf("en"), routes.sources("fr"))
        installed.addAll(listOf("opus", "preferred"))
        assertEquals(setOf("de", "en"), routes.sources("fr"))
    }

    @Test fun downloadsPreferDirectThenOnlyMissingPivotLegs() {
        assertEquals(listOf("direct"), routes.suggest("de", "fr"))
        assertEquals(listOf("mt-mul-en", "to-fr"), routes.suggest(null, "fr"))
        installed.add("to-fr")
        assertEquals(listOf("hant"), routes.suggest("zh-Hant", "fr"))
        native = false
        assertEquals(listOf("opus"), routes.suggest("de", "en"))
    }

    @Test fun theModelForManyLanguagesIsTheOtherChoice() {
        assertEquals(listOf("mt-mul-en"), routes.suggestMany("de", "en"))
        assertEquals(listOf("mt-mul-en", "to-fr"), routes.suggestMany("de", "fr"))
        assertEquals("no way on to Russian", emptyList<String>(), routes.suggestMany("de", "ru"))
        assertEquals("it is the only way already", emptyList<String>(), routes.suggestMany("cy", "en"))
        assertEquals(emptyList<String>(), routes.suggestMany("en", "fr"))
        assertEquals(emptyList<String>(), routes.suggestMany(null, "en"))
    }

    @Test fun aLanguageItDoesNotKnowIsLeftAlone() {
        assertEquals(emptyList<String>(), routes.suggestMany("ko", "en"))
        installed.add("mt-mul-en")
        assertNull(routes.route("ko", "en"))
        assertEquals(listOf("mt-mul-en"), routes.route("de", "en"))
    }

    @Test fun directRouteDoesNotCheckUnrelatedFiles() {
        val checks = mutableListOf<String>()
        val index = TranslationPacks(packs, { checks.add(it) }) { true }
        assertEquals(listOf("direct"), index.route("de", "fr"))
        assertEquals(listOf("direct"), checks)
    }
}
