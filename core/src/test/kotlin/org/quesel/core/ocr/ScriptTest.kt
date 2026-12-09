package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScriptTest {
    @Test
    fun everyStoredIdRoundTrips() {
        for (s in Script.entries) assertEquals(s, Script.of(s.id))
        assertEquals(listOf("latin", "cyrillic", "greek", "arabic", "devanagari", "thai", "korean", "cjk"),
            Script.entries.map { it.id })
    }

    @Test
    fun unknownAndEmptyIdsParseToNull() {
        assertNull(Script.of(null))
        assertNull(Script.of(""))
        assertNull(Script.of("Latin"))
        assertNull(Script.of("klingon"))
    }

    @Test
    fun knownDropsUnknownIdsAndKeepsTheRest() {
        assertEquals(setOf(Script.LATIN, Script.CYRILLIC), Script.known(listOf("latin", "klingon", "cyrillic")))
        assertEquals(emptySet<Script>(), Script.known(emptyList()))
        assertEquals(emptySet<Script>(), Script.known(null))
    }
}
