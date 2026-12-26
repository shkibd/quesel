package org.quesel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.OwnSearches
import org.quesel.Prefs
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.OwnSearch
import org.quesel.core.net.OwnSearchKind
import org.quesel.core.net.TextEngine
import org.quesel.core.net.Translator
import org.quesel.core.ui.IconDrawing
import org.quesel.core.ui.ProviderIcon
import org.quesel.core.ui.ProviderLook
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
    fun aServerTheUserAddedHasTheLogoOfItsKindOrALetter() {
        OwnSearches.save(OwnSearch("own_1", OwnSearchKind.SEARXNG, "Home", "https://a.example"))
        OwnSearches.save(OwnSearch("own_2", OwnSearchKind.WEBSITE, "Books", "https://b.example/%s"))
        assertEquals(ProviderIcon.Drawing(IconDrawing.SEARXNG), ProviderIcons.usual(ResultKind.TEXT, "own_1", "Home"))
        assertEquals(ProviderIcon.Letter, ProviderIcons.usual(ResultKind.TEXT, "own_2", "Books"))
    }

    @Test
    fun aLookIsForOneProviderAndFollowsTheOthersWithoutOne() {
        assertEquals(ProviderLook.BOTH, ProviderLooks.of(ResultKind.TEXT, "google"))
        Prefs.put("provider_look", "icon")
        ProviderLooks.choose(ResultKind.TEXT, "google", ProviderLook.NAME)
        assertEquals(ProviderLook.NAME, ProviderLooks.of(ResultKind.TEXT, "google"))
        assertEquals(ProviderLook.ICON, ProviderLooks.of(ResultKind.IMAGE, "google"))
        ProviderLooks.choose(ResultKind.TEXT, "google", null)
        assertEquals(ProviderLook.ICON, ProviderLooks.of(ResultKind.TEXT, "google"))
        assertFalse(Prefs.sp.contains("provider_looks"))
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
