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
    fun edgeExcludedTakesOnlyAndroidPackageNames() {
        // The stored list is what the service compares a foreground package to; a token that
        // cannot be a package name names no app, so the whole value is refused.
        assertEquals("com.example.one,com.example.two", kept("edge_excluded", "com.example.one,com.example.two"))
        assertEquals("com.example.one com.example.two", kept("edge_excluded", "com.example.one com.example.two"))
        assertEquals("com.example.one\ncom.example.two", kept("edge_excluded", "com.example.one\ncom.example.two"))
        assertEquals("com.example.one,,com.example.two", kept("edge_excluded", "com.example.one,,com.example.two"))
        assertEquals("", kept("edge_excluded", ""))
        assertEquals("com.Example_2.app", kept("edge_excluded", "com.Example_2.app"))
        for (bad in listOf(
            "com", // a package name has at least two segments
            ".com.example",
            "com..example",
            "com.1example", // a segment starts with a letter
            "com.exa-mple",
            "com.example/app",
            "com.example;com.other",
        )) assertNull("$bad must be rejected", kept("edge_excluded", bad))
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
        val checked = SettingsImport.lines(raw, allowed) ?: error("well under the caps")
        assertEquals("https://list.example/hosts\n# comment\n\nhttp://192.168.1.50/hosts", checked.value)
        assertTrue(checked.dropped)
        val clean = SettingsImport.lines("https://a\n\n! comment", allowed) ?: error("well under the caps")
        assertFalse(clean.dropped)
    }

    @Test
    fun customSearchTemplateNeedsOnePlaceholderAfterTheAuthority() {
        for (ok in listOf(
            "https://example.com/search?q=%s",
            "https://example.com/%s",
            "https://example.com/#%s",
            "http://192.168.1.9:8080/search?q=%s",
        )) assertTrue("$ok must be accepted", SettingsImport.isCustomSearchTemplate(ok))

        for (bad in listOf(
            "https://%s.example.com/",
            "https://example.com/?q=%s&r=%s",
            "https://example.com/search",
            "https://user%s@example.com/",
            "https://example.com:%s/",
            "%s",
            "",
        )) assertFalse("$bad must be rejected", SettingsImport.isCustomSearchTemplate(bad))
    }

    @Test
    fun textCustomUrlImportRejectsTemplatesThatMoveThePlaceholder() {
        assertEquals("https://example.com/search?q=%s", kept("text_custom_url", "https://example.com/search?q=%s"))
        assertEquals("https://example.com/%s", kept("text_custom_url", "https://example.com/%s"))
        assertEquals("", kept("text_custom_url", ""))
        assertNull(kept("text_custom_url", "https://%s.example.com/"))
        assertNull(kept("text_custom_url", "https://example.com/?q=%s&r=%s"))
        assertNull(kept("text_custom_url", "https://example.com/search"))
        assertNull(kept("text_custom_url", "https://user%s@example.com/"))
    }

    @Test
    fun blocklistValuesOverTheCapsAreSkippedWhole() {
        val url = "https://list.example/hosts"
        val atLines = (1..200).joinToString("\n") { url }
        assertEquals(atLines, kept("web_block_urls", atLines))
        assertNull(kept("web_block_urls", (1..201).joinToString("\n") { url }))

        val prefix = "https://a.example/"
        val atChars = prefix + "x".repeat(64 * 1024 - prefix.length)
        assertEquals(atChars, kept("web_block_urls", atChars))
        assertNull(kept("web_block_urls", atChars + "x"))

        val hosts = (1..20_000).joinToString("\n") { "host$it.example" }
        assertEquals("extra host rules are kept verbatim under the cap", hosts, kept("web_block_extra", hosts))
        assertNull(kept("web_block_extra", (1..20_001).joinToString("\n") { "host$it.example" }))
        val extraChars = "h".repeat(512 * 1024)
        assertEquals(extraChars, kept("web_block_extra", extraChars))
        assertNull("the character cap applies to extras too", kept("web_block_extra", extraChars + "h"))
    }

    @Test
    fun afterSelectIsDroppedOnlyWhenTheSensitiveLegacyPairIsApplied() {
        assertFalse(SettingsImport.dropsStoredAfterSelect(ImportPass.PREVIEW, false, true))
        assertFalse(SettingsImport.dropsStoredAfterSelect(ImportPass.PREVIEW, true, false))
        assertFalse(SettingsImport.dropsStoredAfterSelect(ImportPass.APPLY_SAFE, false, true))
        assertFalse(SettingsImport.dropsStoredAfterSelect(ImportPass.APPLY_SAFE, true, true))
        assertFalse(SettingsImport.dropsStoredAfterSelect(ImportPass.APPLY_ALL, true, true))
        assertFalse(SettingsImport.dropsStoredAfterSelect(ImportPass.APPLY_ALL, false, false))
        assertTrue(SettingsImport.dropsStoredAfterSelect(ImportPass.APPLY_ALL, false, true))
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
                "api_keys_bound_v1" to true,
                "unknown_key" to "x",
            ),
            types, mapOf("theme_mode" to setOf("dark", "light")), mapOf("idle_unload" to 5..600), allowed,
        )
        assertEquals(mapOf("theme_mode" to "dark", "web_block_urls" to "https://list.example"), checked.values)
        assertEquals(setOf("searx_url", "idle_unload", "image_custom_field", "web_block_urls", "unknown_key"),
            checked.skipped.toSet())
        assertFalse("a secret is not imported by design, not skipped as invalid", "secret_deepl_key" in checked.skipped)
        // The key migration's state belongs to the install that wrote it: a file must not mark
        // another install's keys as already bound.
        assertFalse("api_keys_bound_v1" in checked.values || "api_keys_bound_v1" in checked.skipped)
        assertTrue(SettingsSchema.isLocalOnly("api_keys_pending_libre_key"))
    }
}
