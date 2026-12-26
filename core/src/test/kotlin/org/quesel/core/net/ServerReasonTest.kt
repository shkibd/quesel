package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerReasonTest {
    private fun of(s: String) = ServerReason.of(s.toByteArray())

    @Test
    fun readsTheMessageOfEveryKindOfService() {
        assertEquals("API key not valid.", of("""{"error":{"code":400,"message":"API key not valid.","status":"INVALID_ARGUMENT"}}"""))
        assertEquals("Quota", of("""[{"error":{"message":"Quota"}}]"""))
        assertEquals("Invalid API key", of("""{"error":"Invalid API key"}"""))
        assertEquals("Wrong endpoint", of("""{"message":"\nWrong endpoint\nmore"}"""))
    }

    @Test
    fun saysNothingWhereThereIsNoReason() {
        for (s in listOf("", "<html>Bad request</html>", "{}", "[]", "[1]", "42", """{"error":{"code":400}}""", """{"message":" "}""", "{\"error\":")) assertNull(s, of(s))
    }

    @Test
    fun aLongMessageIsCut() {
        assertEquals(200, checkNotNull(of("""{"message":"${"x".repeat(5000)}"}""")).length)
    }
}
