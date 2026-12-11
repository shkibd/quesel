package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of the import rules, written from the task specification alone (not from the
 * implementation or the author's tests). Each test names one decision the import must get right.
 */
class VerifyImportChecksTest {

    private fun accept(key: String, value: Any, allowed: (String) -> Boolean = { true }): ImportedValue =
        checkNotNull(SettingsImport.check(key, value, allowed)) { "expected $key to accept: $value" }

    private fun blockLines(raw: String, allowed: (String) -> Boolean = { true }): ImportedValue =
        checkNotNull(SettingsImport.lines(raw, allowed)) { "expected raw within the caps, length=${raw.length}" }

    // 1. isCustomSearchTemplate: exactly one %s, scheme://authority present, %s after the authority.

    @Test
    fun templateAcceptsOnePlaceholderInPathQueryOrFragment() {
        val accepted = listOf(
            "https://example.com/search?q=%s",
            "https://example.com/%s",
            "https://example.com?q=%s",
            "https://example.com/#%s",
            "http://192.168.1.5:8888/search?q=%s",
            "https://example.com#%s", // fragment begins at the authority end
            "https://example.com?%s", // query begins at the authority end
            "https://example.com:8080/%s", // port, then the placeholder in the path
            "https://user:pass@example.com/path/%s?x=1#f", // user info is fine when %s is after the authority
            "https://example.com/a%sb", // %s inside a path segment
            "https://example.com/redirect?url=%s://elsewhere", // the scheme's :// comes first, %s is in the query
        )
        for (template in accepted) {
            assertTrue("expected a custom search template: $template", SettingsImport.isCustomSearchTemplate(template))
        }
    }

    @Test
    fun templateRejectsMissingOrMisplacedPlaceholder() {
        val rejected = listOf(
            "https://example.com/search?q=", // no %s
            "https://example.com/%s/%s", // two %s
            "https://example.com?q=%s&r=%s", // two %s, one of them after the authority
            "%s://example.com/", // %s is the scheme
            "https://user%s@example.com/", // %s in the user info
            "https://%s.example.com/", // %s in the host
            "https://example.com:%s/", // %s in the port
            "example.com/search?q=%s", // no ://
            "https:/example.com/%s", // not ://
            "https://example.com%s", // %s in the authority, no separator before it
            "",
            "%s",
        )
        for (template in rejected) {
            assertFalse("expected rejection: $template", SettingsImport.isCustomSearchTemplate(template))
        }
    }

    // 2. check(text_custom_url): blank passes, non-blank needs the template rule and the substituted URL rule.

    @Test
    fun customUrlStoresTheTemplateAndChecksTheSubstitutedAddress() {
        val template = "https://example.com/search?q=%s"
        val asked = ArrayList<String>()
        val result = accept("text_custom_url", template) { asked += it; it == "https://example.com/search?q=q" }
        assertEquals(template, result.value) // the %s template is stored, not the q-substituted address
        assertFalse(result.dropped)
        assertTrue("isAllowedUrl must see %s replaced by q", asked.contains("https://example.com/search?q=q"))
    }

    @Test
    fun customUrlRejectsNonTemplatesEvenWhenTheAddressIsAllowed() {
        val rejected = listOf(
            "https://example.com/search?q=x", // no %s
            "https://example.com/%s/%s", // two %s
            "https://%s.example.com/", // %s in the host
            "example.com/%s", // no ://
            "https://example.com%s", // no separator before %s
            "%s://example.com/", // %s in the scheme
        )
        for (value in rejected) {
            assertNull("expected rejection: $value", SettingsImport.check("text_custom_url", value) { true })
        }
    }

    @Test
    fun customUrlRejectsAllowedTemplateWhenTheSubstitutedAddressIsNotAllowed() {
        val template = "https://example.com/search?q=%s"
        assertNull(SettingsImport.check("text_custom_url", template) { false })
        // If the raw template (not the q-substituted address) were passed, this check would accept it.
        assertNull(SettingsImport.check("text_custom_url", template) { it != "https://example.com/search?q=q" })
    }

    @Test
    fun customUrlAcceptsBlankValuesUnchanged() {
        for (value in listOf("", "   ", "\n\t ")) {
            val result = accept("text_custom_url", value) { false }
            assertEquals(value, result.value)
            assertFalse(result.dropped)
        }
    }

    // 3. dropsStoredAfterSelect: only APPLY_ALL + no after_select in the file + legacy keys imported.

    @Test
    fun importPassHasExactlyTheThreePasses() {
        assertEquals(setOf("PREVIEW", "APPLY_SAFE", "APPLY_ALL"), ImportPass.values().map { it.name }.toSet())
    }

    @Test
    fun dropsStoredAfterSelectCoversAllTwelveCombinations() {
        for (pass in ImportPass.values()) {
            for (fileHasAfterSelect in listOf(false, true)) {
                for (legacyKeysImported in listOf(false, true)) {
                    val expected = pass == ImportPass.APPLY_ALL && !fileHasAfterSelect && legacyKeysImported
                    assertEquals(
                        "pass=$pass afterSelect=$fileHasAfterSelect legacy=$legacyKeysImported",
                        expected,
                        SettingsImport.dropsStoredAfterSelect(pass, fileHasAfterSelect, legacyKeysImported),
                    )
                }
            }
        }
    }

    // 4. Block lists: lines() for web_block_urls (200 lines / 65,536 chars) and check() for
    // web_block_extra (20,000 lines / 524,288 chars, value kept unchanged).

    @Test
    fun blockLinesKeepsBlanksCommentsAndAllowedTrimmedLinesInOrder() {
        val raw = " https://ok.example/path \n# comment\n # indented\n! adblock\n   \nhttps://bad.example\n"
        val asked = ArrayList<String>()
        val result = blockLines(raw) { line -> asked += line; line.startsWith("https://ok.example") }
        assertEquals("https://ok.example/path\n# comment\n# indented\n! adblock\n\n", result.value)
        assertTrue(result.dropped)
        assertTrue("allowed lines are checked trimmed", asked.contains("https://ok.example/path"))
        assertFalse("allowed lines are not checked with surrounding whitespace", asked.contains(" https://ok.example/path "))
    }

    @Test
    fun blockLinesDroppedIsTrueOnlyWhenALineIsRemoved() {
        val result = blockLines(" https://ok.example/path \n\n# c\n") { true }
        assertEquals("https://ok.example/path\n\n# c\n", result.value)
        assertFalse("trimming alone must not set dropped", result.dropped)
    }

    @Test
    fun blockLinesAcceptsEmptyInputAsOneBlankLine() {
        val result = blockLines("") { false }
        assertEquals("", result.value)
        assertFalse(result.dropped)
    }

    @Test
    fun blockLinesAcceptsTwoHundredLinesAndRejectsTwoHundredAndOne() {
        val atCap = (1..200).joinToString("\n") { "# line $it" }
        assertEquals(200, atCap.lineSequence().count())
        val result = blockLines(atCap) { false }
        assertEquals(atCap, result.value)
        assertFalse(result.dropped)

        val overCap = (1..201).joinToString("\n") { "# line $it" }
        assertEquals(201, overCap.lineSequence().count())
        assertNull("201 lines exceed the line cap", SettingsImport.lines(overCap) { true })
    }

    @Test
    fun blockLinesAccepts65536RawCharactersAndRejects65537() {
        val atCap = "#" + "a".repeat(65_535)
        assertEquals(65_536, atCap.length)
        val result = blockLines(atCap) { false }
        assertEquals(atCap, result.value)
        assertFalse(result.dropped)

        assertNull("65,537 chars exceed the character cap", SettingsImport.lines(atCap + "a") { true })
        // The cap is on the raw input, not on the trimmed/joined result.
        assertNull("raw whitespace counts", SettingsImport.lines(" ".repeat(65_537)) { true })
    }

    @Test
    fun blockLinesAcceptsExactlyBothCapsAtOnce() {
        val leading = "#" + "a".repeat(65_137) // 65,138 chars
        val raw = (listOf(leading) + List(199) { "#" }).joinToString("\n")
        assertEquals(200, raw.lineSequence().count())
        assertEquals(65_536, raw.length)
        val result = blockLines(raw) { false }
        assertEquals(raw, result.value)
        assertFalse(result.dropped)
    }

    @Test
    fun blockExtraAcceptsARealisticHostsFile() {
        val raw = (1..1_000).joinToString("\n") { "0.0.0.0 host$it.example" }
        assertEquals(1_000, raw.lineSequence().count())
        val result = accept("web_block_extra", raw) { false } // host rules are not URLs
        assertEquals(raw, result.value)
        assertFalse(result.dropped)
    }

    @Test
    fun blockExtraAcceptsExactly20000Lines() {
        val atCap = (1..20_000).joinToString("\n") { "h$it" }
        assertEquals(20_000, atCap.lineSequence().count())
        val result = accept("web_block_extra", atCap) { false }
        assertEquals(atCap, result.value)
        assertFalse(result.dropped)
    }

    @Test
    fun blockExtraAcceptsExactly524288Chars() {
        val atCap = "#" + "a".repeat(524_287)
        assertEquals(524_288, atCap.length)
        val result = accept("web_block_extra", atCap) { false }
        assertEquals(atCap, result.value)
        assertFalse(result.dropped)
    }

    @Test
    fun blockExtraRejectsOneOverEachCap() {
        val overLineCap = (1..20_001).joinToString("\n") { "0.0.0.0 h$it" }
        assertEquals(20_001, overLineCap.lineSequence().count())
        assertNull(SettingsImport.check("web_block_extra", overLineCap) { true })

        val overCharCap = "#" + "a".repeat(524_288)
        assertEquals(524_289, overCharCap.length)
        assertNull(SettingsImport.check("web_block_extra", overCharCap) { true })
    }

    @Test
    fun blockExtraAcceptsBlankValueUnchanged() {
        val result = accept("web_block_extra", "") { false }
        assertEquals("", result.value)
        assertFalse(result.dropped)
    }

    @Test
    fun checkRoutesWebBlockUrlsThroughTheCappedLineFilter() {
        val raw = "https://ok.example\nhttps://bad.example"
        val result = accept("web_block_urls", raw) { it == "https://ok.example" }
        assertEquals("https://ok.example", result.value)
        assertTrue(result.dropped)

        assertNull(
            "check(web_block_urls) must enforce the line cap",
            SettingsImport.check("web_block_urls", (1..201).joinToString("\n") { "# c" }) { true },
        )
    }

    // 5. SettingsSensitivity: exact safe keys, sensitive keys, and every unknown key.

    @Test
    fun sensitivityTreatsAppearanceAndOnDeviceKeysAsNonSensitive() {
        val safe = listOf("theme_mode", "capture_dim", "bubble_size", "ocr_scripts", "triggers", "trig_3_edge", "trig_12_hold")
        for (key in safe) assertFalse("expected non-sensitive: $key", SettingsSensitivity.isSensitive(key))
    }

    @Test
    fun sensitivityTreatsFieldsUnknownOrNetworkRelatedAsSensitive() {
        val sensitive = listOf(
            "trig_3_mode",
            "trig_3_unknownfield",
            "searx_url",
            "text_custom_url",
            "ai_endpoints",
            "after_select",
            "auto_image_search",
            "auto_ocr_selection",
            "web_block_urls",
            "theme_server_url", // invented, only looks like a theme key
            "capture_upload_url", // invented, only looks like a capture key
        )
        for (key in sensitive) assertTrue("expected sensitive: $key", SettingsSensitivity.isSensitive(key))
    }

    @Test
    fun sensitivityTreatsAnyUnknownKeyAsSensitive() {
        val unknown = listOf(
            "unknown_future_key",
            "banana",
            "ocr_script", // near miss of the safe ocr_scripts
            "theme_mode_extra", // near miss of the safe theme_mode
            "capture_dim_extra", // near miss of the safe capture_dim
            "trig_3", // prefix without a known field
        )
        for (key in unknown) assertTrue("expected an unknown key to be sensitive: $key", SettingsSensitivity.isSensitive(key))
    }
}
