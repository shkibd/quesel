package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsImportTest {
    /** The app's rule, simplified: HTTPS everywhere, plain HTTP only on a LAN address. */
    private val allowed: (String) -> Boolean = { url ->
        url.startsWith("https://") || url.startsWith("http://192.168.") || url.startsWith("http://10.")
    }

    private fun kept(key: String, value: String) = SettingsImport.check(key, value, allowed)?.value

    @Test
    fun urlKeysUseTheSameRuleAsTheNetworkCode() {
        assertEquals("https://searx.example.org", kept("searx_url", "https://searx.example.org"))
        assertEquals("", kept("searx_url", ""))
        assertEquals("http://192.168.1.9:8080/search?q=%s", kept("text_custom_url", "http://192.168.1.9:8080/search?q=%s"))
        assertNull(kept("searx_url", "http://example.com"))
        assertNull(kept("text_custom_url", "http://example.com/?q=%s"))
        assertNull(kept("libre_url", "ftp://example.com"))
    }

    @Test
    fun legacyAiUrlAndTheFieldNameAreChecked() {
        assertEquals("https://api.example.com/v1", kept("ai_url", "https://api.example.com/v1"))
        assertNull(kept("ai_url", "http://api.example.com/v1"))
        assertEquals("file[]", kept("image_custom_field", "file[]"))
        assertNull(kept("image_custom_field", "file name"))
        assertNull(kept("image_custom_field", "a\"b"))
    }

    @Test
    fun endpointEntriesKeepTheAllowedAddressesAndCountTheDroppedOnes() {
        val json = """[{"id":"e1","url":"https://api.example.com/v1","model":"a"},""" +
            """{"id":"e2","url":"http://192.168.1.20:11434","model":"b"},""" +
            """{"id":"e3","url":"http://public.example.com/v1","model":"c"},""" +
            """{"id":"","url":"https://no-id.example.com"},"x"]"""
        val checked = SettingsImport.endpoints(json, allowed)
        assertEquals(listOf("e1", "e2"), (checked?.value as List<*>).map { (it as Map<*, *>)["id"] })
        assertTrue(checked.dropped)
    }

    @Test
    fun anArrayWithNoUsableEndpointBecomesAnEmptyList() {
        val checked = SettingsImport.endpoints("""[{"id":"e1","url":"http://public.example.com"}]""", allowed)
        assertEquals(emptyList<Any>(), checked?.value)
        assertTrue(checked?.dropped == true)
        val empty = SettingsImport.endpoints("[]", allowed) ?: error("an empty array is still an array")
        assertEquals(emptyList<Any>(), empty.value)
        assertFalse(empty.dropped)
    }

    @Test
    fun malformedEndpointJsonIsNotAnArray() {
        assertNull(SettingsImport.endpoints("{not an array}", allowed))
        assertNull(SettingsImport.endpoints("""{"id":"e1"}""", allowed))
        assertNull(SettingsImport.endpoints("not json", allowed))
    }

    @Test
    fun endpointIdsMustHaveTheGeneratedForm() {
        val json = """[{"id":"e-1_A","url":"https://api.example.com/v1"},""" +
            """{"id":"has space","url":"https://api.example.com/v1"},""" +
            """{"id":"has/slash","url":"https://api.example.com/v1"},""" +
            """{"id":"${"x".repeat(65)}","url":"https://api.example.com/v1"},""" +
            """{"id":42,"url":"https://api.example.com/v1"}]"""
        val checked = SettingsImport.endpoints(json, allowed)
        assertEquals(listOf("e-1_A"), (checked?.value as List<*>).map { (it as Map<*, *>)["id"] })
        assertTrue(checked?.dropped == true)
    }

    @Test
    fun endpointsAreCappedAt32AndLaterDuplicateIdsDropped() {
        val entries = (0 until 40).joinToString(",") { """{"id":"e$it","url":"https://api.example.com/v1"}""" }
        val capped = SettingsImport.endpoints("[$entries]", allowed) ?: error("a JSON array is an array")
        assertEquals(32, (capped.value as List<*>).size)
        assertEquals("e31", ((capped.value as List<*>).last() as Map<*, *>)["id"])
        assertTrue(capped.dropped)

        val duplicates = SettingsImport.endpoints(
            """[{"id":"a","url":"https://first.example"},{"id":"a","url":"https://later.example"},""" +
                """{"id":"b","url":"https://third.example"}]""", allowed) ?: error("a JSON array is an array")
        assertEquals(listOf("a", "b"), (duplicates.value as List<*>).map { (it as Map<*, *>)["id"] })
        assertEquals("https://first.example", ((duplicates.value as List<*>).first() as Map<*, *>)["url"])
        assertTrue(duplicates.dropped)
    }

    @Test
    fun endpointFieldsAreBoundedAndOnlyTheKnownOnesSurvive() {
        val long = "n".repeat(201)
        val kept = SettingsImport.endpoints(
            """[{"id":"ok","url":"https://api.example.com/v1","name":"Endpoint","model":"gpt",""" +
                """"kind":"openai","extra":"x"}]""", allowed) ?: error("a JSON array is an array")
        assertEquals(
            mapOf("id" to "ok", "url" to "https://api.example.com/v1", "name" to "Endpoint", "model" to "gpt"),
            (kept.value as List<*>).single())
        assertTrue("unknown fields are dropped, so the key is listed as trimmed", kept.dropped)

        val bad = listOf(
            """{"id":"e1","url":"https://api.example.com/v1","name":"$long"}""",
            """{"id":"e2","url":"https://api.example.com/v1","model":"$long"}""",
            """{"id":"e3","url":"https://${"u".repeat(2041)}"}""", // 2049 characters
            """{"id":"e4","url":"https://api.example.com/v1","model":42}""",
            """{"id":"e5","url":"https://api.example.com/v1","name":42}""",
        )
        for (entry in bad) {
            assertEquals("$entry must be dropped whole", emptyList<Any>(),
                SettingsImport.endpoints("[$entry]", allowed)?.value)
        }
    }

    @Test
    fun endpointUrlIsBoundedAt2048CharactersAfterTrimming() {
        // A base URL with a long path is legitimate; the bound only stops a file bloating the prefs.
        val url2048 = "https://" + "u".repeat(2040)
        assertEquals(2048, url2048.length)
        val kept = SettingsImport.endpoints(
            """[{"id":"a","url":"  $url2048  "}]""", allowed) ?: error("a JSON array is an array")
        assertFalse(kept.dropped)
        assertEquals(url2048, ((kept.value as List<*>).single() as Map<*, *>)["url"])

        val url2049 = url2048 + "u"
        val dropped = SettingsImport.endpoints("""[{"id":"a","url":"$url2049"}]""", allowed)
        assertTrue(dropped?.dropped == true)
        assertEquals(emptyList<Any>(), dropped?.value)
    }

    @Test
    fun blocklistLinesKeepCommentsAndBlanksAndDropBadUrls() {
        val raw = "https://list.example/hosts\nhttp://public.example/list\n# comment\n\nhttp://192.168.1.50/hosts"
        val checked = SettingsImport.lines(raw, allowed)
        assertEquals("https://list.example/hosts\n# comment\n\nhttp://192.168.1.50/hosts", checked.value)
        assertTrue(checked.dropped)
        val clean = SettingsImport.lines("https://a\n\n! comment", allowed)
        assertFalse(clean.dropped)
    }

    @Test
    fun importedListsEveryKeyThatWasDroppedOrTrimmed() {
        val types = mapOf(
            "searx_url" to SettingType.STRING, "idle_unload" to SettingType.INT,
            "theme_mode" to SettingType.STRING, "image_custom_field" to SettingType.STRING,
            "web_block_urls" to SettingType.STRING, "secret_deepl_key" to SettingType.STRING,
        )
        val checked = SettingsImport.imported(
            mapOf(
                "searx_url" to "http://public.example.com",
                "idle_unload" to 1,
                "theme_mode" to "dark",
                "image_custom_field" to "bad field",
                "web_block_urls" to "https://list.example\nhttp://public.example/list",
                "secret_deepl_key" to "sk-planted",
                "unknown_key" to "x",
            ),
            types, mapOf("theme_mode" to setOf("dark", "light")), mapOf("idle_unload" to 5..600), allowed,
        )
        assertEquals(mapOf("theme_mode" to "dark", "web_block_urls" to "https://list.example"), checked.values)
        assertEquals(setOf("searx_url", "idle_unload", "image_custom_field", "web_block_urls", "unknown_key"),
            checked.skipped.toSet())
        assertFalse("a secret is not imported by design, not skipped as invalid", "secret_deepl_key" in checked.skipped)
    }
}
