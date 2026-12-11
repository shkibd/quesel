package org.quesel.core.text

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeTextTest {
    @Test
    fun ordinaryPayloadsHaveNoControlCharacters() {
        for (p in listOf(
            "", "https://example.com/a?b=c", "tel:+15551234", "smsto:123:hi",
            "WIFI:S:net;T:WPA;P:pass;;", "BEGIN:VCARD",
        )) assertFalse(p, CodeText.hasControlCharacters(p))
    }

    @Test
    fun lineBreaksNulAndOtherControlCharactersAreRejected() {
        for (p in listOf(
            "https://example.com\r\nX-Evil: 1", "a\nb", "a\rb", "a\u0000b", "a\tb", "a\u007fb",
            "\nhttps://example.com",
        )) assertTrue(p, CodeText.hasControlCharacters(p))
    }
}
