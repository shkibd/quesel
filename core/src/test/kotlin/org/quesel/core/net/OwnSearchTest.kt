package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnSearchTest {
    private val https = { url: String -> url.startsWith("https://") }
    private fun parse(raw: String) = checkNotNull(OwnSearch.parse(raw, https))

    @Test
    fun aListIsReadWithItsDefaults() {
        val (list, dropped) = parse("""[{"id":"own_1","kind":"searxng","name":"Home","url":"https://a.example","in_app":true},
            {"id":"custom","kind":"website","url":"https://www.b.example:8443/?q=%s"},
            {"id":"custom","kind":"upload","name":"","url":"https://c.example/up","field":"file"}]""")
        assertFalse(dropped)
        assertEquals(listOf(
            OwnSearch("own_1", OwnSearchKind.SEARXNG, "Home", "https://a.example", inApp = true),
            OwnSearch("custom", OwnSearchKind.WEBSITE, "b.example", "https://www.b.example:8443/?q=%s"),
            OwnSearch("custom", OwnSearchKind.UPLOAD, "c.example", "https://c.example/up", field = "file"),
        ), list)
    }

    @Test
    fun entriesThatCannotWorkAreLeftOut() {
        for (bad in listOf(
            """{"kind":"searxng","url":"https://a.example"}""", // no id
            """{"id":"google","kind":"searxng","url":"https://a.example"}""", // would stand in for a built-in one
            """{"id":"own_a,b","kind":"searxng","url":"https://a.example"}""", // would break the order
            """{"id":"own_1","kind":"other","url":"https://a.example"}""",
            """{"id":"own_1","kind":"searxng","url":"http://a.example"}""",
            """{"id":"own_1","kind":"website","url":"https://a.example/"}""", // nowhere to put the words
            """{"id":"own_1","kind":"website","url":"https://%s.example/"}""", // the words would choose the server
            """7""",
        )) {
            val (list, dropped) = parse("""[$bad,{"id":"own_2","kind":"searxng","url":"https://b.example"}]""")
            assertTrue(bad, dropped)
            assertEquals(bad, listOf("own_2"), list.map { it.id })
        }
    }

    @Test
    fun anIdIsKeptOnceInEachList() {
        val (list, dropped) = parse("""[{"id":"own_1","kind":"searxng","url":"https://a.example"},{"id":"own_1","kind":"searxng","url":"https://b.example"}]""")
        assertTrue(dropped)
        assertEquals(listOf("https://a.example"), list.map { it.url })
    }

    @Test
    fun anUnsafeFormFieldFallsBackAndUnknownFieldsAreNamed() {
        val (list, dropped) = parse("""[{"id":"own_1","kind":"upload","url":"https://a.example","field":"a\"b","extra":1}]""")
        assertTrue(dropped)
        assertEquals("image", list.single().field)
    }

    @Test
    fun whatIsNoListIsRefused() {
        for (raw in listOf("", "{}", "nonsense")) assertNull(raw, OwnSearch.parse(raw, https))
    }

    @Test
    fun aServiceWithoutANameIsCalledByItsHost() {
        assertEquals("example.org", OwnSearch.nameFor("https://www.example.org/search?q=%s"))
        assertEquals("example.org", OwnSearch.nameFor("https://user@example.org:8080?q=%s"))
    }
}
