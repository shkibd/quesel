package org.quesel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.TextEngine
import org.quesel.core.net.Translator
import org.quesel.core.ui.IconDrawing
import org.quesel.core.ui.ProviderIcon
import org.quesel.ui.lens.ResultKind
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProviderIconsTest {
    @Before
    fun setUp() { Prefs.sp.edit().clear().commit() }

    @Test
    fun onlyTheServicesWithoutALogoGetALetter() {
        val all = TextEngine.entries.map { Triple(ResultKind.TEXT, it.id, it.label) } +
            ImageProvider.entries.map { Triple(ResultKind.IMAGE, it.id, it.label) } +
            Translator.entries.map { Triple(ResultKind.TRANSLATE, it.id, it.label) } +
            listOf("duckai", "brave").map { Triple(ResultKind.CHAT, it, it) }
        val letters = all.filter { (kind, id, name) -> ProviderIcons.usual(kind, id, name) == ProviderIcon.Letter }.map { it.second }
        assertEquals(listOf("yandex", "tineye"), letters)
    }

    @Test
    fun oneIdHasTheLogoOfTheServiceItStandsForInEachRow() {
        fun of(kind: ResultKind) = ProviderIcons.usual(kind, "google", "Google")
        assertEquals(ProviderIcon.Drawing(IconDrawing.GOOGLE), of(ResultKind.TEXT))
        assertEquals(ProviderIcon.Drawing(IconDrawing.GOOGLE_LENS), of(ResultKind.IMAGE))
        assertEquals(ProviderIcon.Drawing(IconDrawing.GOOGLE_CLOUD), of(ResultKind.TRANSLATE))
    }

    @Test
    fun endpointsGoByTheirNames() {
        assertEquals(ProviderIcon.Drawing(IconDrawing.OLLAMA), ProviderIcons.usual(ResultKind.CHAT, "ai:1", "Ollama at home"))
        assertEquals(ProviderIcon.Letter, ProviderIcons.usual(ResultKind.CHAT, "ai:google", "AMR"))
    }

    @Test
    fun aChoiceIsForOneRowAndCanBeTakenBack() {
        ProviderIcons.choose(ResultKind.TEXT, "google", ProviderIcon.Letter)
        assertEquals(ProviderIcon.Letter, ProviderIcons.chosen(ResultKind.TEXT, "google"))
        assertNull(ProviderIcons.chosen(ResultKind.IMAGE, "google"))
        ProviderIcons.choose(ResultKind.TEXT, "google", null)
        assertNull(ProviderIcons.chosen(ResultKind.TEXT, "google"))
        assertFalse(Prefs.sp.contains("provider_icons"))
    }

    @Test
    fun everyIconCanBeDrawnAndHasAName() {
        val app = RuntimeEnvironment.getApplication()
        app.setTheme(org.quesel.R.style.Theme_Quesel)
        for (d in IconDrawing.entries) {
            assertNotNull(d.id, ProviderIcons.drawn(app, ProviderIcon.Drawing(d), ""))
            assertEquals(1, IconDrawing.entries.count { ProviderIcons.label(app, it) == ProviderIcons.label(app, d) })
        }
        assertNotNull(ProviderIcons.drawn(app, ProviderIcon.Letter, ""))
    }
}
