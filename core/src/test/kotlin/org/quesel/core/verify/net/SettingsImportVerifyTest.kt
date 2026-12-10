package org.quesel.core.verify.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson
import org.quesel.core.settings.SettingType
import org.quesel.core.settings.SettingsSchema
import java.net.URL

/**
 * Independent verification of the settings-import checks added in this branch (review findings
 * 1.6, 1.3's settings side and 4.2). `SettingsFile.importValues` is app code and cannot be run in
 * this module, so both gates are copied here: the base one (`git show 0e8c998:...SettingsFile.kt`)
 * and the HEAD one, over the same values. The comparison is what matters: a file the base
 * accepted must still arrive with the same meaning unless the review asked for a restriction.
 */
class SettingsImportVerifyTest {
    // The XML-declared types this branch touches (SettingsFile.schema.types at HEAD).
    private val types = mapOf(
        "text_custom_url" to SettingType.STRING, "searx_url" to SettingType.STRING,
        "image_custom_url" to SettingType.STRING, "libre_url" to SettingType.STRING,
        "ai_url" to SettingType.STRING, "ai_model" to SettingType.STRING,
        "image_custom_field" to SettingType.STRING, "ai_endpoints" to SettingType.STRING,
        "web_block_urls" to SettingType.STRING, "theme_mode" to SettingType.STRING,
        "idle_unload" to SettingType.INT, "history_on" to SettingType.BOOLEAN,
    )
    private val allowed = mapOf("theme_mode" to setOf("system", "light", "dark"))
    private val ranges = mapOf("idle_unload" to 5..600)
    private val URL_KEYS = setOf("text_custom_url", "searx_url", "image_custom_url", "libre_url")

    // ---------------------------------------------------------------- copied base gate

    private fun urlTemplate(key: String, value: String) = if (key == "text_custom_url") value.replace("%s", "q") else value

    private fun baseImport(values: Map<String, Any>): Map<String, Any> =
        SettingsSchema.validate(values, types, allowed, ranges)
            .filter { (k, v) -> v !is String || k !in URL_KEYS || v.isBlank() || isAllowedUrl(urlTemplate(k, v)) }

    // ---------------------------------------------------------------- copied HEAD gate

    private fun checked(key: String, value: Any): Any? = when {
        value !is String -> value
        key in URL_KEYS -> value.takeIf { it.isBlank() || isAllowedUrl(urlTemplate(key, it)) }
        key == "ai_url" -> value.takeIf { it.isBlank() || isAllowedUrl(it) }
        key == "image_custom_field" -> value.takeIf(SettingsSchema::isSafeFormField)
        key == "ai_endpoints" -> filterAllowed(value)
        key == "web_block_urls" -> value.lineSequence().map { it.trim() }.filter {
            it.isEmpty() || it.startsWith("#") || it.startsWith("!") || isAllowedUrl(it)
        }.joinToString("\n")
        else -> value
    }

    private fun newImport(values: Map<String, Any>): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((k, v) in SettingsSchema.validate(values, types, allowed, ranges)) checked(k, v)?.let { out[k] = it }
        return out
    }

    /** `AiEndpoints.filterAllowed`, kept as the list of surviving ids (the app re-serializes JSON). */
    private fun filterAllowed(raw: String): String? = try {
        val arr = MiniJson.parse(raw) as? List<*> ?: return null
        "ids:" + arr.filterIsInstance<Map<*, *>>().filter {
            val id = it["id"] as? String ?: ""
            val url = it["url"] as? String ?: ""
            id.isNotBlank() && isAllowedUrl(url.trim())
        }.joinToString(",", transform = { (it["id"] as String) })
    } catch (e: IllegalArgumentException) {
        null
    }

    /** What the app keeps of a blocklist URL list (`Prefs.blocklistUrls`). */
    private fun blocklistUrls(raw: String) = raw.lineSequence().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }.distinct().toList()

    /** The endpoint ids a stored `ai_endpoints` string yields (`AiEndpoints.parse`). */
    private fun storedEndpointIds(raw: String): List<String> = try {
        (MiniJson.parse(raw) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull {
            val id = (it["id"] as? String)?.trim().orEmpty()
            val url = (it["url"] as? String)?.trim().orEmpty()
            id.takeIf { id.isNotEmpty() && url.isNotEmpty() }
        }
    } catch (e: IllegalArgumentException) {
        emptyList()
    }

    private fun isLocalHost(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
        val parts = h.split('.')
        if (parts.size != 4) return false
        val p = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && it == n.toString() } ?: return false }
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) ||
            (p[0] == 172 && p[1] in 16..31) || (p[0] == 100 && p[1] in 64..127)
    }

    private fun isAllowedUrl(url: String): Boolean = try {
        val u = URL(url)
        u.protocol == "https" || (u.protocol == "http" && isLocalHost(u.host))
    } catch (e: Exception) {
        false
    }

    // ---------------------------------------------------------------- parity

    @Test
    fun aBaseExportStillArrivesCompletelyAndWithTheSameMeaning() {
        val endpoints = """[{"id":"e1","name":"OpenAI","url":"https://api.openai.com/v1","model":"gpt-4o"},""" +
            """{"id":"e2","name":"LAN","url":"http://192.168.1.20:11434","model":"llama"}]"""
        val blocks = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts\n" +
            "# keep me\n\nhttp://192.168.1.50/hosts.txt\nhttps://small.oisd.nl/domainswild2"
        val values = mapOf(
            "text_custom_url" to "https://duckduckgo.com/?q=%s",
            "searx_url" to "https://searx.example.org",
            "image_custom_url" to "http://192.168.1.9:8080/upload",
            "libre_url" to "http://10.0.0.5:5000",
            "ai_url" to "https://api.example.com/v1",
            "ai_model" to "model",
            "image_custom_field" to "file[]",
            "ai_endpoints" to endpoints,
            "web_block_urls" to blocks,
            "theme_mode" to "dark", "idle_unload" to 60, "history_on" to true,
        )
        val base = baseImport(values)
        val now = newImport(values)

        // Every key is still there.
        assertEquals(base.keys, now.keys)
        assertEquals(listOf("e1", "e2"), storedEndpointIds(base["ai_endpoints"] as String))
        assertEquals("ids:e1,e2", now["ai_endpoints"])
        assertEquals(blocklistUrls(blocks), blocklistUrls(now["web_block_urls"] as String))
        assertEquals(now["web_block_urls"], base["web_block_urls"]) // the given lines had no stray spaces
        for (key in listOf("text_custom_url", "searx_url", "image_custom_url", "libre_url", "ai_url",
            "ai_model", "image_custom_field", "theme_mode", "idle_unload", "history_on")) {
            assertEquals("key $key changed", base[key], now[key])
        }
    }

    @Test
    fun lanPlainHttpAndTemplatesSurviveForEveryAddressForm() {
        // The review's own cases: %s templates and LAN http:// addresses (SearXNG, Ollama, Libre).
        for (url in listOf(
            "http://192.168.1.9:8080/search?q=%s", "http://10.1.2.3:8888/?q=%s", "http://172.20.0.9:8080/?q=%s",
            "http://127.0.0.1:8080/?q=%s", "https://search.example.org/?q=%s",
        )) {
            assertEquals(url, newImport(mapOf("text_custom_url" to url))["text_custom_url"])
        }
        for (url in listOf(
            "http://localhost:11434", "http://127.0.0.1:11434", "http://10.0.2.2:11434", "http://192.168.0.2:11434",
            "http://172.16.0.2:11434", "http://172.31.255.1:11434", "http://100.64.0.1:11434", "http://100.127.255.254:11434",
            "http://ollama.local:11434", "http://box.lan:11434", "https://api.example.com/v1",
        )) {
            assertEquals("LAN endpoint $url",
                "ids:e1", newImport(mapOf("ai_endpoints" to """[{"id":"e1","url":"$url","model":"m"}]"""))["ai_endpoints"])
        }
        for (url in listOf("http://192.168.1.50/hosts.txt", "http://10.0.0.5/hosts", "https://example.com/list")) {
            assertEquals(url, newImport(mapOf("web_block_urls" to url))["web_block_urls"])
        }
    }

    @Test
    fun fieldNamesRealUploadEndpointsUseAreStillAccepted() {
        for (name in listOf("image", "file", "file[]", "encoded_image", "imageFile", "image-file", "image.file",
            "file[0]", "files[]", "media[]", "data", "photo", "img", "upload", "a-b_c.d", "x".repeat(64))) {
            assertEquals("field $name must be kept", name, newImport(mapOf("image_custom_field" to name))["image_custom_field"])
        }
    }

    @Test
    fun onlyValuesTheReviewAskedToRestrictAreDropped() {
        // 1.3: a field name that can break the multipart header.
        for (bad in listOf("", "file name", "a\r\nX-Evil: 1", "a\"b", "a\\b", "a;b", "x".repeat(65))) {
            assertNull("unsafe field '$bad'", newImport(mapOf("image_custom_field" to bad))["image_custom_field"])
        }
        // 1.6: public plain HTTP endpoints and blocklist URLs; both are unrunnable under the
        // network rules the app applies before a request (still accepted by the base gate).
        val publicHttp = """[{"id":"e1","url":"http://api.example.com/v1","model":"m"}]"""
        assertNotNull("the base gate kept the string", baseImport(mapOf("ai_endpoints" to publicHttp))["ai_endpoints"])
        assertEquals("ids:", newImport(mapOf("ai_endpoints" to publicHttp))["ai_endpoints"])
        assertEquals("https://ok.example/list", newImport(mapOf(
            "web_block_urls" to "http://api.example.com/list\nhttps://ok.example/list"))["web_block_urls"])
    }

    @Test
    fun legacyAiUrlWithSurroundingSpacesKeepsItsMeaning() {
        // Net.isAllowedUrl's URL constructor trims, and AiEndpointMigration already trimmed, so a
        // padded legacy address still becomes the same endpoint in both gates.
        val padded = mapOf("ai_url" to "  https://api.example.com/v1  ", "ai_model" to "m")
        assertEquals("  https://api.example.com/v1  ", baseImport(padded)["ai_url"])
        assertEquals("  https://api.example.com/v1  ", newImport(padded)["ai_url"])
    }

    @Test
    fun malformedEndpointJsonIsNotAllowedToReplaceTheStoredList() {
        // The new gate drops the key (the stored list stays); the base gate wrote the malformed
        // string, which AiEndpoints.parse then reads as an empty list. Recorded, not a failure.
        assertNotNull(baseImport(mapOf("ai_endpoints" to "{not an array}"))["ai_endpoints"])
        assertNull(newImport(mapOf("ai_endpoints" to "{not an array}"))["ai_endpoints"])
    }

    @Test
    fun typeAndRangeChecksAreTheSameFunctionAsTheBase() {
        // SettingsSchema.validate is unchanged in this branch (diff: only isSafeFormField is new);
        // the refactor to PrefSchema moved where allowed/ranges are built, not what they contain.
        assertTrue(SettingsSchema.validate(mapOf("theme_mode" to "purple"), types, allowed, ranges).isEmpty())
        assertTrue(SettingsSchema.validate(mapOf("idle_unload" to 601), types, allowed, ranges).isEmpty())
        assertTrue(SettingsSchema.validate(mapOf("history_on" to 1), types, allowed, ranges).isEmpty())
        assertEquals("dark", SettingsSchema.validate(mapOf("theme_mode" to "dark"), types, allowed, ranges)["theme_mode"])
        assertEquals("file[]", SettingsSchema.validate(mapOf("image_custom_field" to "file[]"), types, allowed, ranges)["image_custom_field"])
    }
}
