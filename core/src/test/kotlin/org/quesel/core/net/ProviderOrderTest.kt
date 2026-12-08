package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderOrderTest {
    private val known = listOf("google", "bing", "yandex", "tineye", "custom")

    @Test
    fun keepsTheStoredOrderAndAppendsMissingProviders() {
        assertEquals(
            listOf("yandex", "google", "bing", "tineye", "custom"),
            ProviderOrder.resolve("yandex,google", known),
        )
    }

    @Test
    fun aMissingOrBlankValueIsTheDefaultOrder() {
        assertEquals(known, ProviderOrder.resolve(null, known))
        assertEquals(known, ProviderOrder.resolve("", known))
        assertEquals(known, ProviderOrder.resolve("  ,  ", known))
    }

    @Test
    fun unknownNamesAreDroppedAndDuplicatesKeptOnce() {
        assertEquals(
            listOf("tineye", "bing", "google", "yandex", "custom"),
            ProviderOrder.resolve("tineye,bing,bing,removed,tineye,google", known),
        )
    }

    @Test
    fun aProviderNewToThisVersionIsAppended() {
        val withImages = known + "images"
        assertEquals(known + "images", ProviderOrder.resolve("google,bing,yandex,tineye,custom", withImages))
        assertEquals(
            listOf("google", "images", "bing", "yandex", "tineye", "custom"),
            ProviderOrder.resolve("google,images,bing,yandex,tineye,custom", withImages),
        )
    }

    @Test
    fun storedAndResolvedFormsRoundTrip() {
        val order = listOf("custom", "tineye", "yandex", "bing", "google")
        assertEquals(order, ProviderOrder.resolve(ProviderOrder.store(order), known))
    }

    @Test
    fun nextIsOnlyTheFollowingProviderAndDoesNotWrap() {
        assertEquals("bing", ProviderOrder.next(known, "google"))
        assertEquals("tineye", ProviderOrder.next(known, "yandex"))
        assertEquals(null, ProviderOrder.next(known, "custom"))
        assertEquals(null, ProviderOrder.next(known, "removed"))
        assertEquals(null, ProviderOrder.next(emptyList(), "google"))
    }
}
