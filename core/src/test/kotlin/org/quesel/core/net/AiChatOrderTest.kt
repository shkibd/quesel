package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class AiChatOrderTest {
    private val endpoints = listOf("first", "second")
    private val known = listOf("duckai", "brave", "ai:first", "ai:second")

    @Test
    fun theDefaultOrderIsDuckAiAskBraveThenTheEndpoints() {
        assertEquals(known, AiChatOrder.resolve(null, endpoints))
        assertEquals(known, AiChatOrder.resolve("", endpoints))
    }

    @Test
    fun theSavedOrderIsKeptAndANewEndpointIsAppended() {
        assertEquals(
            listOf("ai:second", "brave", "duckai", "ai:first", "ai:third"),
            AiChatOrder.resolve("ai:second,brave", endpoints + "third"),
        )
    }

    @Test
    fun aDeletedEndpointAndAnUnknownProviderAreDropped() {
        assertEquals(
            listOf("brave", "duckai", "ai:first", "ai:second"),
            AiChatOrder.resolve("brave,ai:gone,removed", endpoints),
        )
    }

    @Test
    fun anOlderChatSiteSetGoesFirst() {
        assertEquals(
            listOf("brave", "duckai", "ai:first", "ai:second"),
            AiChatOrder.resolve(null, endpoints, legacy = "brave"),
        )
        // A newer saved order wins over the old setting.
        assertEquals(
            listOf("ai:first", "duckai", "brave", "ai:second"),
            AiChatOrder.resolve("ai:first", endpoints, legacy = "brave"),
        )
    }

    @Test
    fun theFirstEndpointSkipsTheWebChatSites() {
        assertEquals("second", AiChatOrder.firstEndpoint(listOf("duckai", "brave", "ai:second", "ai:first")))
        assertEquals(null, AiChatOrder.firstEndpoint(listOf("duckai", "brave")))
        assertEquals(null, AiChatOrder.firstEndpoint(emptyList()))
    }

    @Test
    fun endpointIdsRoundTrip() {
        assertEquals("ai:abc", AiChatOrder.endpointId("abc"))
        assertEquals("abc", AiChatOrder.endpoint("ai:abc"))
        assertEquals(null, AiChatOrder.endpoint("duckai"))
        assertEquals(null, AiChatOrder.endpoint("ai:"))
        assertEquals(known, AiChatOrder.resolve(AiChatOrder.store(known), endpoints))
    }
}
