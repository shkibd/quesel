package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiEndpointMigrationTest {
    @Test
    fun aCompleteLegacyEndpointUsesTheModelAsItsName() {
        assertEquals(
            LegacyAiEndpoint("gpt-4o", "https://example.test/v1", "gpt-4o"),
            AiEndpointMigration.legacy("https://example.test/v1/", " gpt-4o ", emptyList()),
        )
    }

    @Test
    fun aLegacyEndpointWithoutAModelIsNotUsable() {
        assertNull(AiEndpointMigration.legacy("https://example.test/v1", "", emptyList()))
        assertNull(AiEndpointMigration.legacy("https://example.test/v1", null, emptyList()))
    }

    @Test
    fun aLegacyEndpointWithoutAUrlIsNotUsable() {
        assertNull(AiEndpointMigration.legacy("", "gpt-4o", emptyList()))
        assertNull(AiEndpointMigration.legacy(null, "gpt-4o", emptyList()))
    }

    @Test
    fun anAlreadyStoredUrlIsNotAddedAgain() {
        assertNull(AiEndpointMigration.legacy("https://example.test/v1", "gpt-4o",
            listOf("https://example.test/v1/")))
        assertEquals(
            LegacyAiEndpoint("gpt-4o", "https://example.test/v1", "gpt-4o"),
            AiEndpointMigration.legacy("https://example.test/v1", "gpt-4o", listOf("https://other.test/v1")),
        )
    }
}
