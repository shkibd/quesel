package org.quesel.ui.lens

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.OwnSearches
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.OwnSearch
import org.quesel.core.net.OwnSearchKind
import org.quesel.core.net.SearchPlan
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchHintTest {
    private lateinit var app: android.app.Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        Prefs.sp.edit().clear().commit()
    }

    @Test
    fun wholeScreenIsAWholeScreenRequestEvenWithNoAreas() {
        assertEquals(ImageSearchPayload.WholeScreen, ImageSearchRequest.WholeScreen.payload(emptyList()))
        assertEquals(ImageSearchPayload.WholeScreen, ImageSearchRequest.WholeScreen.payload(listOf(Rect(1, 1, 5, 5))))
        assertEquals(ImageSearchPayload.Regions(listOf(Rect(1, 1, 5, 5))),
            ImageSearchRequest.Region(Rect(1, 1, 5, 5)).payload(emptyList()))
    }

    @Test
    fun emptyEnabledAreaSetNeverFallsBackToTheWholeScreen() {
        assertNull(ImageSearchRequest.EnabledAreas.payload(emptyList()))
        val a = Rect(1, 1, 5, 5)
        val b = Rect(6, 6, 10, 10)
        assertEquals(ImageSearchPayload.Regions(listOf(a, b)), ImageSearchRequest.EnabledAreas.payload(listOf(a, b)))
    }

    @Test
    fun offlineHintSaysOfflineInsteadOfSending() {
        Prefs.put("offline", true)
        val plan = searchPlanNow(selection = true, selectionText = "a sign", words = "")
        assertEquals(SearchPlan.Blocked(image = false, offline = true), plan)
        assertEquals(app.getString(R.string.net_offline_on), searchHintText(app, plan))
    }

    @Test
    fun blockedTextPolicySaysDisabledInsteadOfSending() {
        Prefs.put("net_search", "off")
        val plan = searchPlanNow(selection = true, selectionText = "a sign", words = "")
        assertEquals(SearchPlan.Blocked(image = false, offline = false), plan)
        assertEquals(app.getString(R.string.ov_web_search_disabled), searchHintText(app, plan))
    }

    @Test
    fun blockedImagePolicyRoutesToTextWhenTextIsAllowed() {
        Prefs.put("net_image", "off")
        val plan = searchPlanNow(selection = true, selectionText = null, words = "orchid")
        assertEquals(SearchPlan.Text("duckduckgo", includesSelection = false, includesWords = true), plan)
        assertEquals(app.getString(R.string.ov_search_hint_text_words, "DuckDuckGo"), searchHintText(app, plan))
    }

    @Test
    fun aServiceThatIsNotSetUpSaysSoInTheHint() {
        for (engine in listOf("searxng", "custom", "own_1")) {
            Prefs.put("text_engine", engine)
            val plan = searchPlanNow(selection = true, selectionText = "a sign", words = "")
            assertEquals(SearchPlan.NotConfigured(image = false, provider = engine), plan)
            assertEquals(app.getString(R.string.ov_web_service_missing), searchHintText(app, plan))
        }
    }

    @Test
    fun anImageServiceThatIsNotSetUpSaysSoInTheHint() {
        Prefs.put("image_engine", "custom")
        val plan = searchPlanNow(selection = true, selectionText = null, words = "orchid")
        assertEquals(SearchPlan.NotConfigured(image = true, provider = "custom"), plan)
        assertEquals(app.getString(R.string.ov_image_service_missing), searchHintText(app, plan))
    }

    @Test
    fun aServiceOfTheUserIsNamedAsTheDestination() {
        OwnSearches.save(OwnSearch("own_1", OwnSearchKind.SEARXNG, "Home", "https://searx.example"))
        Prefs.put("text_engine", "own_1")
        val plan = searchPlanNow(selection = true, selectionText = "a sign", words = "")
        assertEquals(SearchPlan.Text("own_1", includesSelection = true, includesWords = false), plan)
        assertEquals(app.getString(R.string.ov_search_hint_text_selection, "Home"), searchHintText(app, plan))
    }
}
