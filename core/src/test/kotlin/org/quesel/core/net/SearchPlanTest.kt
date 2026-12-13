package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchPlanTest {
    @Test
    fun aSelectionWithWordsSearchesTheImageWhenAllowed() {
        assertEquals(
            SearchPlan.Image("google", withWords = true),
            SearchPlan.resolve(selection = true, selectionText = null, words = "red cup", imageAllowed = true,
                imageProvider = "google", textProvider = "duckduckgo"),
        )
    }

    @Test
    fun anImageProviderWithoutWordsKeepsTheImageSearch() {
        assertEquals(
            SearchPlan.Image("tineye", withWords = false),
            SearchPlan.resolve(selection = true, selectionText = null, words = "red cup", imageAllowed = true,
                imageProvider = "tineye", textProvider = "duckduckgo"),
        )
    }

    @Test
    fun withoutImageSearchTheSelectionGoesToTheTextProvider() {
        assertEquals(
            SearchPlan.Text("bing", includesSelection = true, includesWords = true),
            SearchPlan.resolve(selection = true, selectionText = "a sign", words = "red cup", imageAllowed = false,
                imageProvider = "google", textProvider = "bing"),
        )
    }

    @Test
    fun wordsWithoutASelectionSearchTheTextProvider() {
        assertEquals(
            SearchPlan.Text("duckduckgo", includesSelection = false, includesWords = true),
            SearchPlan.resolve(selection = false, selectionText = null, words = "red cup", imageAllowed = true,
                imageProvider = "google", textProvider = "duckduckgo"),
        )
    }

    @Test
    fun aSelectionAloneSearchesItsText() {
        assertEquals(
            SearchPlan.Text("startpage", includesSelection = true, includesWords = false),
            SearchPlan.resolve(selection = true, selectionText = "a sign", words = "  ", imageAllowed = true,
                imageProvider = "google", textProvider = "startpage"),
        )
    }

    @Test
    fun nothingSelectedAndNothingTypedSendsNothing() {
        assertEquals(
            SearchPlan.None,
            SearchPlan.resolve(selection = false, selectionText = null, words = "", imageAllowed = true,
                imageProvider = "google", textProvider = "duckduckgo"),
        )
    }

    @Test
    fun aSelectionWithoutTextAndWithoutWordsSendsNothing() {
        assertEquals(
            SearchPlan.None,
            SearchPlan.resolve(selection = true, selectionText = " ", words = "", imageAllowed = true,
                imageProvider = "google", textProvider = "duckduckgo"),
        )
    }
}
