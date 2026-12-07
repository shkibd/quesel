package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocklistPresetsTest {
    @Test
    fun migrationAddsStevenBlackOnlyWhenTheOldSwitchWasOn() {
        assertEquals(emptyList<String>(), BlocklistPresets.migrated(emptyList(), false))
        assertEquals(listOf(BlocklistPresets.STEVEN_BLACK_URL), BlocklistPresets.migrated(emptyList(), true))
        assertEquals(
            listOf("https://example.org/list.txt", BlocklistPresets.STEVEN_BLACK_URL),
            BlocklistPresets.migrated(listOf("https://example.org/list.txt"), true),
        )
    }

    @Test
    fun migrationDoesNotDuplicateAnExistingStevenBlackUrl() {
        val urls = listOf(BlocklistPresets.STEVEN_BLACK_URL)
        assertEquals(urls, BlocklistPresets.migrated(urls, true))
    }

    @Test
    fun presetsHaveNamesUrlsAndOneLineDescriptions() {
        assertEquals(4, BlocklistPresets.all.size)
        assertEquals(BlocklistPresets.all.size, BlocklistPresets.all.map { it.url }.distinct().size)
        assertTrue(BlocklistPresets.all.all { it.name.isNotBlank() && it.url.startsWith("https://") && '\n' !in it.description })
        assertTrue(BlocklistPresets.all.any { it.url == BlocklistPresets.STEVEN_BLACK_URL })
        assertTrue(BlocklistPresets.all.any { it.url == "https://small.oisd.nl/domainswild2" })
    }
}
