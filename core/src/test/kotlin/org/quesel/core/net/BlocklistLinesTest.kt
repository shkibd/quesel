package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.net.BlocklistLines.Entry

class BlocklistLinesTest {
    private val a = "https://a.example/hosts"
    private val b = "https://b.example/list.txt"

    @Test
    fun readsListsThatAreOnAndOff() {
        assertEquals(listOf(Entry(a, true), Entry(b, false)), BlocklistLines.entries("\n  $a \n# my lists\n#$b\n! note\n# see https://x.example for more"))
        assertEquals("on when one of two lines is", listOf(Entry(a, true)), BlocklistLines.entries("# $a\n$a"))
        assertEquals(emptyList<Entry>(), BlocklistLines.entries(""))
    }

    @Test
    fun switchingKeepsThePlaceAndTheComments() {
        val text = "# my lists\n$a\n$b"
        val off = BlocklistLines.switched(text, a, on = false)
        assertEquals("# my lists\n# $a\n$b", off)
        assertEquals(text, BlocklistLines.switched(off, a, on = true))
    }

    @Test
    fun aNewListGoesToTheEndOnce() {
        assertEquals(a, BlocklistLines.switched("", a, on = true))
        assertEquals("$a\n$b", BlocklistLines.switched(a, b, on = true))
        assertEquals("one line of two stays", b, BlocklistLines.switched("$b\n# $b", b, on = true))
    }

    @Test
    fun removesAListWhetherOnOrOff() {
        assertEquals("# note\n$b", BlocklistLines.without("# note\n$a\n$b\n# $a", a))
        assertEquals("", BlocklistLines.without(a, a))
    }
}
