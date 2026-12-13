package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationRouteTest {
    private val ready = listOf("local", "google", "deepl")

    @Test
    fun aChipPickWinsOverTheSwitch() {
        val route = TranslationRoute()
        route.pick("deepl")
        assertEquals("deepl", route.engine(true, false, "google", ready))
        assertEquals("deepl", route.engine(true, true, "google", ready))
    }

    @Test
    fun aSourceSwitchDropsTheChipPick() {
        val route = TranslationRoute()
        route.pick("deepl")
        route.sourceSwitched()
        assertEquals("local", route.engine(true, false, "google", ready))
    }

    @Test
    fun aSourceSwitchToOnlineUsesThePreferredEngine() {
        val route = TranslationRoute()
        route.pick("local")
        route.sourceSwitched()
        assertEquals("google", route.engine(true, true, "google", ready))
    }

    @Test
    fun aPickAfterTheSwitchWinsAgain() {
        val route = TranslationRoute()
        route.sourceSwitched()
        route.pick("deepl")
        assertEquals("deepl", route.engine(true, false, "google", ready))
    }

    @Test
    fun theSwitchOnlineFallsBackToAPreferredEngineThatIsNotReady() {
        val route = TranslationRoute()
        assertEquals("google", route.engine(true, true, "deepl", listOf("local", "google")))
        assertEquals("local", route.engine(true, false, "deepl", listOf("local", "google")))
    }

    @Test
    fun aHiddenSwitchUsesTheSettingsChain() {
        assertNull(TranslationRoute().engine(false, true, "google", ready))
    }

    @Test
    fun onlineWithoutAReadyTranslatorHasNoEngine() {
        assertNull(TranslationRoute().engine(true, true, "google", listOf("local")))
    }

    @Test
    fun theSwitchWithoutAConfiguredPreferenceUsesTheFirstReadyOnlineEngine() {
        assertEquals("google", TranslationRoute.switch(true, true, null, ready))
        assertEquals("google", TranslationRoute.switch(true, true, "local", ready))
        assertEquals("google", TranslationRoute.switch(true, true, "missing", ready))
    }
}
