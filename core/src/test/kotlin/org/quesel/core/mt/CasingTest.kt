package org.quesel.core.mt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CasingTest {
    @Test
    fun detectsShoutedText() {
        assertTrue(Casing.shouted("TUTAJ NIC NIE WYBUCHLO"))
        assertTrue(Casing.shouted("ŁÓDź"))
        assertTrue(Casing.shouted("КОГДА СКАЗАЛ, ЧТО ЛЯЖЕШЬ СПАТЬ"))
        assertFalse(Casing.shouted("Kocham picie wrzątku"))
        assertFalse(Casing.shouted("Принцесса Диана"))
        assertFalse(Casing.shouted("A"))
        assertFalse(Casing.shouted("12:30"))
        assertFalse(Casing.shouted("NASA wysłała sondę na Marsa"))
    }

    @Test
    fun sentenceCasesAndRestores() {
        assertEquals("Łódź", Casing.sentenceCase("ŁÓDź"))
        assertEquals("Есть! Так точно!", Casing.sentenceCase("ЕСТЬ! ТАК ТОЧНО!"))
        assertEquals("\"Kiedy mówisz, że... Pójdziesz spać", Casing.sentenceCase("\"KIEDY MÓWISZ, ŻE... PÓJDZIESZ SPAĆ"))
        val p = Casing.prepare("TU WYBUCHŁA BOMBA")
        assertEquals("Tu wybuchła bomba", p.text)
        assertEquals("THE BOMB WENT OFF HERE", p.restore("The bomb went off here"))
        val q = Casing.prepare("Tu wybuchła bomba")
        assertEquals("Tu wybuchła bomba", q.text)
        assertEquals("Here", q.restore("Here"))
    }
}
