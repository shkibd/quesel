package org.quesel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.core.net.OwnSearch
import org.quesel.core.net.OwnSearchKind
import org.quesel.core.settings.OcrEngine
import org.quesel.net.SearchList
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchListTest {
    @Before
    fun setUp() { Prefs.sp.edit().clear().commit() }

    private val home = OwnSearch("own_1", OwnSearchKind.SEARXNG, "Home", "https://a.example", inApp = true)

    private fun offered(list: SearchList) = list.offered().map { it.first }

    @Test
    fun aFreshInstallOffersTheUsualServices() {
        assertEquals(listOf("duckduckgo", "google", "bing", "startpage", "brave"), offered(SearchList.WEB))
        assertEquals(listOf("google", "bing", "yandex", "tineye"), offered(SearchList.IMAGE))
    }

    @Test
    fun theSingleAddressesOfOlderVersionsBecomeServices() {
        Prefs.put("searx_url", "https://searx.example/")
        Prefs.put("text_custom_url", "https://www.mojeek.example/search?q=%s")
        Prefs.put("image_custom_url", "https://pictures.example/up")
        Prefs.put("image_custom_field", "file")
        Prefs.put("text_engine", "custom")
        Prefs.migrate()
        assertEquals(OwnSearch("searxng", OwnSearchKind.SEARXNG, "SearXNG", "https://searx.example"), SearchList.WEB.own("searxng"))
        assertEquals("mojeek.example", SearchList.WEB.name("custom"))
        assertEquals("file", SearchList.IMAGE.own("custom")?.field)
        assertEquals("custom", SearchList.WEB.chosen)
        assertTrue(listOf("searx_url", "text_custom_url", "image_custom_url", "image_custom_field", "text_in_app").none(Prefs.sp::contains))
        assertEquals(listOf("duckduckgo", "google", "bing", "startpage", "brave", "searxng", "custom"), offered(SearchList.WEB))
    }

    @Test
    fun resultsInTheAppStayWithSearxng() {
        Prefs.put("searx_url", "https://searx.example")
        Prefs.put("text_in_app", true)
        Prefs.put("text_engine", "google")
        Prefs.migrate()
        assertEquals("searxng", SearchList.WEB.chosen)
        assertEquals(true, SearchList.WEB.own("searxng")?.inApp)
    }

    @Test
    fun anOlderSettingsFileKeepsServicesAddedSince() {
        OwnSearches.save(home)
        Prefs.put("text_custom_url", "https://b.example/%s")
        Prefs.migrate()
        assertEquals(listOf("own_1", "custom"), OwnSearches.all.map { it.id })
    }

    @Test
    fun severalServicesOfAKindStandBesideEachOther() {
        OwnSearches.save(home)
        OwnSearches.save(home.copy(id = "own_2", name = "Work", url = "https://b.example"))
        OwnSearches.save(home.copy(name = "Attic"))
        assertEquals(listOf("Attic", "Work"), SearchList.WEB.offered().takeLast(2).map { it.second })
        assertEquals(listOf("https://a.example", "https://b.example"), OwnSearches.addresses)
        assertNull(SearchList.IMAGE.own("own_1"))
    }

    @Test
    fun aServiceCanBeSwitchedOffButTheChosenOneStays() {
        SearchList.WEB.offer("google", false)
        SearchList.WEB.offer("ecosia", true)
        assertEquals(listOf("duckduckgo", "bing", "startpage", "brave", "ecosia"), offered(SearchList.WEB))
        SearchList.WEB.choose("google")
        assertTrue(SearchList.WEB.isOffered("google"))
        SearchList.WEB.choose("bing")
        assertTrue("a service that was the default stays offered", SearchList.WEB.isOffered("google"))
        assertTrue("one picked from elsewhere is shown too", "qwant" in SearchList.WEB.offered("qwant").map { it.first })
    }

    @Test
    fun removingTheChosenServicePutsAnotherInItsPlace() {
        OwnSearches.save(home)
        SearchList.WEB.choose("own_1")
        SearchList.WEB.remove(home)
        assertEquals("duckduckgo", SearchList.WEB.chosen)
        assertFalse("own_1" in SearchList.WEB.order)
    }

    @Test
    fun newInstallsStartWithQueselOcrAndOlderOnesKeepWhatTheyHad() {
        // Said, not found out: the app's own start still writes its counters in the background here.
        Prefs.migrate(fresh = true)
        Prefs.put("haptics", false)
        Prefs.migrate()
        assertEquals(OcrEngine.QUESEL_OCR, Prefs.ocrEngine)
        Prefs.sp.edit().clear().putBoolean("haptics", false).commit()
        Prefs.migrate()
        assertEquals(OcrEngine.CLASSIC, Prefs.ocrEngine)
    }
}
