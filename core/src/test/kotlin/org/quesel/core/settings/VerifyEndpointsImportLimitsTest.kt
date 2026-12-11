package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of the [SettingsImport.endpoints] cap and of files mixing valid and invalid
 * entries. Split from [VerifyEndpointsImportTest] only to keep each new test file under the merge
 * gate's line limit; the cases are the verifier's own.
 */
class VerifyEndpointsImportLimitsTest {

    private fun str(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun obj(vararg fields: Pair<String, String>): String =
        fields.joinToString(",", "{", "}") { (key, raw) -> str(key) + ":" + raw }

    private fun array(vararg items: String): String = items.joinToString(",", "[", "]")

    private fun import(raw: String, isAllowedUrl: (String) -> Boolean = { true }): ImportedValue? =
        SettingsImport.endpoints(raw, isAllowedUrl)

    /** The kept entries; fails when the result or its value is not a list of maps. */
    private fun entries(result: ImportedValue?): List<Map<*, *>> {
        if (result == null) throw AssertionError("expected a value, got null")
        val value = result.value
        if (value !is List<*>) throw AssertionError("value is not a List: $value")
        return value.map { item ->
            if (item is Map<*, *>) item else throw AssertionError("entry is not a Map: $item")
        }
    }

    private fun validEntry(index: Int, id: String = "e$index"): String = obj(
        "id" to str(id),
        "url" to str("https://api.example/$index"),
        "name" to str("name $index"),
        "model" to str("model $index"),
    )

    // ---- entries that are not objects --------------------------------------------------------

    @Test
    fun nonObjectEntriesAreDropped() {
        for (item in listOf("42", "null", "true", str("text"), "[1,2]", "[\"a\"]")) {
            val result = import("[$item]")
            assertEquals("item $item should be dropped", true, result?.dropped)
            assertTrue(entries(result).isEmpty())
        }
    }

    // ---- the 32-entry cap --------------------------------------------------------------------

    @Test
    fun thirtyTwoEntriesAreAllKeptWithoutDropping() {
        val items = (0 until 32).map { validEntry(it) }
        val result = import(items.joinToString(",", "[", "]"))
        assertEquals(false, result?.dropped)
        val list = entries(result)
        assertEquals(32, list.size)
        assertEquals((0 until 32).map { "e$it" }, list.map { it["id"] })
    }

    @Test
    fun thirtyThreeEntriesKeepTheFirstThirtyTwoInFileOrder() {
        val items = (0 until 33).map { validEntry(it) }
        val result = import(items.joinToString(",", "[", "]"))
        assertEquals(true, result?.dropped)
        val list = entries(result)
        assertEquals(32, list.size)
        assertEquals((0 until 32).map { "e$it" }, list.map { it["id"] })
    }

    @Test
    fun theCapCountsValidEntriesNotFilePositions() {
        // One invalid entry first, then 32 valid ones: every valid entry fits.
        val items = ArrayList<String>()
        items += obj("id" to str("bad id"), "url" to str("https://x.example"))
        for (i in 0 until 32) items += validEntry(i)
        val result = import(items.joinToString(",", "[", "]"))
        assertEquals(true, result?.dropped)
        val list = entries(result)
        assertEquals(32, list.size)
        assertEquals("e31", list.last()["id"])
    }

    @Test
    fun onlyTheFirstThirtyTwoValidEntriesAreKeptWhenMoreFollow() {
        // 31 valid, one invalid, then two more valid: the 32nd valid entry is kept, the 33rd is not.
        val items = ArrayList<String>()
        for (i in 0 until 31) items += validEntry(i)
        items += obj("id" to str("bad id"), "url" to str("https://x.example"))
        items += validEntry(31)
        items += validEntry(32)
        val result = import(items.joinToString(",", "[", "]"))
        assertEquals(true, result?.dropped)
        val list = entries(result)
        assertEquals(32, list.size)
        assertEquals("e31", list[31]["id"])
        assertEquals(false, list.map { it["id"] }.contains("e32"))
    }

    @Test
    fun droppedDuplicatesDoNotUseUpTheCap() {
        // 32 file entries of which one is a duplicate, plus one more: the 32nd kept entry fits.
        val items = ArrayList<String>()
        items += validEntry(0)
        items += validEntry(1, id = "e0")
        for (i in 2 until 32) items += validEntry(i)
        items += validEntry(32)
        val result = import(items.joinToString(",", "[", "]"))
        assertEquals(true, result?.dropped)
        val list = entries(result)
        assertEquals(32, list.size)
        assertEquals("e32", list.last()["id"])
    }

    @Test
    fun thirtyTwoValidEntriesPlusOneInvalidKeepAllThirtyTwo() {
        val items = ArrayList<String>()
        for (i in 0 until 32) items += validEntry(i)
        items += obj("id" to str("bad id"), "url" to str("https://x.example"))
        val result = import(items.joinToString(",", "[", "]"))
        assertEquals(true, result?.dropped)
        assertEquals(32, entries(result).size)
    }

    // ---- mixed valid and invalid entries -----------------------------------------------------

    @Test
    fun anInvalidEntryBetweenValidOnesDropsOnlyItself() {
        val raw = array(
            validEntry(0),
            obj("id" to str("bad id"), "url" to str("https://x.example")),
            validEntry(2),
        )
        val result = import(raw)
        assertEquals(true, result?.dropped)
        assertEquals(listOf("e0", "e2"), entries(result).map { it["id"] })
    }
}
