package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of [SettingsImport.endpoints] against its specification: it filters the
 * `ai_endpoints` array of a settings backup file.
 *
 * Fixtures are raw JSON fragments, so the tests encode the file format instead of a helper that
 * could share a bug with the implementation.
 */
class VerifyEndpointsImportTest {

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

    // ---- non-array and unparsable input -------------------------------------------------------

    @Test
    fun textThatIsNotJsonIsNull() {
        assertNull(import(""))
        assertNull(import("not json"))
        assertNull(import("{"))
        assertNull(import("["))
        assertNull(import("[{\"id\":\"a\","))
    }

    @Test
    fun jsonThatIsNotAnArrayIsNull() {
        assertNull(import("42"))
        assertNull(import("-1"))
        assertNull(import("1.5"))
        assertNull(import("true"))
        assertNull(import("false"))
        assertNull(import("null"))
        assertNull(import(str("text")))
        assertNull(import(obj("id" to str("a"))))
    }

    // ---- empty and valid input ---------------------------------------------------------------

    @Test
    fun emptyArrayKeepsNothingAndDropsNothing() {
        val result = import("[]")
        assertEquals(false, result?.dropped)
        assertTrue(entries(result).isEmpty())
    }

    @Test
    fun completeEntryIsKeptWithExactlyItsFourKeys() {
        val raw = array(
            obj(
                "id" to str("abc_9-X"),
                "url" to str("https://api.example/v1"),
                "name" to str("My endpoint"),
                "model" to str("model-1"),
            ),
        )
        val result = import(raw)
        assertEquals(false, result?.dropped)
        val entry = entries(result).single()
        assertEquals(setOf("id", "url", "name", "model"), entry.keys)
        assertEquals("abc_9-X", entry["id"])
        assertEquals("https://api.example/v1", entry["url"])
        assertEquals("My endpoint", entry["name"])
        assertEquals("model-1", entry["model"])
    }

    @Test
    fun keptEntriesStayInFileOrder() {
        val raw = array(
            obj("id" to str("b"), "url" to str("https://b.example")),
            obj("id" to str("a"), "url" to str("https://a.example")),
            obj("id" to str("c"), "url" to str("https://c.example")),
        )
        val result = import(raw)
        assertEquals(false, result?.dropped)
        assertEquals(listOf("b", "a", "c"), entries(result).map { it["id"] })
    }

    // ---- id ----------------------------------------------------------------------------------

    @Test
    fun eachSingleAllowedIdCharacterAndMixedIdAreKept() {
        for (id in listOf("a", "Z", "0", "_", "-", "A-z_09")) {
            val result = import(array(obj("id" to str(id), "url" to str("https://x.example"))))
            assertEquals("id '$id' should be kept", false, result?.dropped)
            assertEquals(id, entries(result).single()["id"])
        }
    }

    @Test
    fun idOfSixtyFourCharactersIsKeptAndSixtyFiveIsDropped() {
        val id64 = "aZ0_-".repeat(13).take(64)
        assertEquals(64, id64.length)
        val kept = import(array(obj("id" to str(id64), "url" to str("https://x.example"))))
        assertEquals(false, kept?.dropped)
        assertEquals(id64, entries(kept).single()["id"])

        val id65 = "aZ0_-".repeat(13).take(65)
        assertEquals(65, id65.length)
        val dropped = import(array(obj("id" to str(id65), "url" to str("https://x.example"))))
        assertEquals(true, dropped?.dropped)
        assertTrue(entries(dropped).isEmpty())
    }

    @Test
    fun idsOutsideTheAllowedAlphabetDropTheEntry() {
        for (id in listOf("", " a", "a ", "a b", "é", "a.b", "a/b", "a:b", "a@b", "a+b", "a#b", "a,b", "a%20", "aéb")) {
            val result = import(array(obj("id" to str(id), "url" to str("https://x.example"))))
            assertEquals("id '$id' should be dropped", true, result?.dropped)
            assertTrue("id '$id' should keep nothing", entries(result).isEmpty())
        }
    }

    @Test
    fun missingOrNonStringIdDropsTheEntry() {
        for (rawId in listOf("42", "-1", "1.5", "true", "null", "{\"x\":1}", "[1]")) {
            val result = import(array(obj("id" to rawId, "url" to str("https://x.example"))))
            assertEquals("id $rawId should be dropped", true, result?.dropped)
            assertTrue(entries(result).isEmpty())
        }
        val missing = import(array(obj("url" to str("https://x.example"))))
        assertEquals(true, missing?.dropped)
        assertTrue(entries(missing).isEmpty())
    }

    @Test
    fun laterDuplicateIdIsDroppedAndTheFirstEntryStays() {
        val raw = array(
            obj("id" to str("dup"), "url" to str("https://first.example"), "name" to str("first")),
            obj("id" to str("dup"), "url" to str("https://second.example"), "name" to str("second")),
        )
        val result = import(raw)
        assertEquals(true, result?.dropped)
        val entry = entries(result).single()
        assertEquals("dup", entry["id"])
        assertEquals("https://first.example", entry["url"])
        assertEquals("first", entry["name"])
    }

    @Test
    fun duplicateOfAnEntryThatWasNotKeptIsItselfKept() {
        // The first entry fails the URL rule, so its id was never kept; the second is not a duplicate of a kept id.
        val raw = array(
            obj("id" to str("dup"), "url" to str("http://rejected.example")),
            obj("id" to str("dup"), "url" to str("https://accepted.example")),
        )
        val result = import(raw) { it.startsWith("https://") }
        assertEquals(true, result?.dropped)
        assertEquals("https://accepted.example", entries(result).single()["url"])
    }

    // ---- url ---------------------------------------------------------------------------------

    @Test
    fun urlIsTrimmedBeforeThePredicateAndInTheKeptEntry() {
        val seen = ArrayList<String>()
        val result = import(array(obj("id" to str("a"), "url" to str("  https://api.example/v1  ")))) { url ->
            seen += url
            url == "https://api.example/v1"
        }
        assertEquals(false, result?.dropped)
        assertEquals("https://api.example/v1", entries(result).single()["url"])
        assertTrue("predicate was not called", seen.isNotEmpty())
        for (url in seen) assertEquals("https://api.example/v1", url)
    }

    @Test
    fun whitespaceOnlyUrlIsTrimmedToEmptyBeforeThePredicate() {
        val seen = ArrayList<String>()
        val result = import(array(obj("id" to str("a"), "url" to str("   ")))) { url ->
            seen += url
            url == "https://x.example"
        }
        assertEquals(true, result?.dropped)
        assertTrue(entries(result).isEmpty())
        assertTrue("predicate was not called", seen.isNotEmpty())
        for (url in seen) assertEquals("", url)
    }

    @Test
    fun urlAtTheLengthLimitIsKeptAndOneOverIsDropped() {
        val url2048 = "https://" + "a".repeat(2040)
        assertEquals(2048, url2048.length)
        val kept = import(array(obj("id" to str("a"), "url" to str(url2048))))
        assertEquals(false, kept?.dropped)
        assertEquals(url2048, entries(kept).single()["url"])

        val url2049 = url2048 + "a"
        assertEquals(2049, url2049.length)
        val dropped = import(array(obj("id" to str("a"), "url" to str(url2049))))
        assertEquals(true, dropped?.dropped)
        assertTrue(entries(dropped).isEmpty())
    }

    @Test
    fun urlLengthLimitAppliesToTheTrimmedUrl() {
        val url2048 = "https://" + "a".repeat(2040)
        val result = import(array(obj("id" to str("a"), "url" to str("   $url2048   "))))
        assertEquals(false, result?.dropped)
        assertEquals(url2048, entries(result).single()["url"])
    }

    @Test
    fun urlRejectedByThePredicateDropsTheEntry() {
        val result = import(array(obj("id" to str("a"), "url" to str("http://plain.example")))) {
            it.startsWith("https://")
        }
        assertEquals(true, result?.dropped)
        assertTrue(entries(result).isEmpty())
    }

    @Test
    fun missingOrNonStringUrlDropsTheEntry() {
        val raws = listOf(
            obj("id" to str("a")),
            obj("id" to str("a"), "url" to "42"),
            obj("id" to str("a"), "url" to "null"),
            obj("id" to str("a"), "url" to "false"),
            obj("id" to str("a"), "url" to "{\"u\":1}"),
            obj("id" to str("a"), "url" to "[1]"),
        )
        for (raw in raws) {
            val result = import(array(raw))
            assertEquals("entry $raw should be dropped", true, result?.dropped)
            assertTrue(entries(result).isEmpty())
        }
    }

    // ---- name and model ----------------------------------------------------------------------

    @Test
    fun nameAtTheLengthLimitIsKeptAndOneOverIsDropped() {
        val name200 = "n".repeat(200)
        val kept = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "name" to str(name200))))
        assertEquals(false, kept?.dropped)
        assertEquals(name200, entries(kept).single()["name"])

        val name201 = "n".repeat(201)
        val dropped = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "name" to str(name201))))
        assertEquals(true, dropped?.dropped)
        assertTrue(entries(dropped).isEmpty())
    }

    @Test
    fun modelAtTheLengthLimitIsKeptAndOneOverIsDropped() {
        val model200 = "m".repeat(200)
        val kept = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "model" to str(model200))))
        assertEquals(false, kept?.dropped)
        assertEquals(model200, entries(kept).single()["model"])

        val model201 = "m".repeat(201)
        val dropped = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "model" to str(model201))))
        assertEquals(true, dropped?.dropped)
        assertTrue(entries(dropped).isEmpty())
    }

    @Test
    fun missingNameAndModelStayAbsent() {
        val result = import(array(obj("id" to str("a"), "url" to str("https://x.example"))))
        assertEquals(false, result?.dropped)
        val entry = entries(result).single()
        assertEquals(setOf("id", "url"), entry.keys)
        assertEquals(false, entry.containsKey("name"))
        assertEquals(false, entry.containsKey("model"))
    }

    @Test
    fun presentNameAndModelAreTrimmedWithoutMarkingTheValueDropped() {
        val raw = array(
            obj(
                "id" to str("a"),
                "url" to str("https://x.example"),
                "name" to str("  Name  "),
                "model" to str("  model-1  "),
            ),
            obj("id" to str("b"), "url" to str("https://y.example"), "name" to str("  Only name  ")),
            obj("id" to str("c"), "url" to str("https://z.example"), "model" to str("  only-model  ")),
        )
        val result = import(raw)
        assertEquals(false, result?.dropped)
        val list = entries(result)
        assertEquals(3, list.size)
        assertEquals("Name", list[0]["name"])
        assertEquals("model-1", list[0]["model"])
        assertEquals(setOf("id", "url", "name"), list[1].keys)
        assertEquals("Only name", list[1]["name"])
        assertEquals(setOf("id", "url", "model"), list[2].keys)
        assertEquals("only-model", list[2]["model"])
    }

    @Test
    fun nonStringNameDropsTheEntryAndANullNameIsAbsent() {
        for (rawName in listOf("42", "true", "{\"x\":1}", "[1]")) {
            val result = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "name" to rawName)))
            assertEquals(
                "name $rawName should be dropped, observed dropped=${result?.dropped} value=${result?.value}",
                true,
                result?.dropped,
            )
            assertTrue(entries(result).isEmpty())
        }
        // A JSON null is an absent optional field, not malformed data: the entry stays usable.
        val nullName = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "name" to "null")))
        assertEquals(false, nullName?.dropped)
        val entry = entries(nullName).single()
        assertEquals(setOf("id", "url"), entry.keys)
        assertEquals(false, entry.containsKey("name"))
    }

    @Test
    fun nonStringModelDropsTheEntryAndANullModelIsAbsent() {
        for (rawModel in listOf("42", "true", "{\"x\":1}", "[1]")) {
            val result = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "model" to rawModel)))
            assertEquals(
                "model $rawModel should be dropped, observed dropped=${result?.dropped} value=${result?.value}",
                true,
                result?.dropped,
            )
            assertTrue(entries(result).isEmpty())
        }
        // A JSON null is an absent optional field, not malformed data: the entry stays usable.
        val nullModel = import(array(obj("id" to str("a"), "url" to str("https://x.example"), "model" to "null")))
        assertEquals(false, nullModel?.dropped)
        val entry = entries(nullModel).single()
        assertEquals(setOf("id", "url"), entry.keys)
        assertEquals(false, entry.containsKey("model"))
    }

    // ---- keys the filter must remove ---------------------------------------------------------

    @Test
    fun extraKeysAreRemovedAndMarkTheValueDropped() {
        val raw = array(
            obj(
                "id" to str("a"),
                "url" to str("https://x.example"),
                "api_key" to str("secret"),
                "name" to str("n"),
                "extra" to "42",
            ),
        )
        val result = import(raw)
        assertEquals(true, result?.dropped)
        val entry = entries(result).single()
        assertEquals(setOf("id", "url", "name"), entry.keys)
        assertEquals("n", entry["name"])
    }
}
