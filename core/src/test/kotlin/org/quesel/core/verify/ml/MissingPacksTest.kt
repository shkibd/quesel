package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review finding 10: `missing()` must report every enabled script pack, but its result is also
 * the gate `LocalOcr.run` throws on. The old and the new `missing()` are copied here with a fake
 * catalogue to show what the gate does in each speed mode.
 */
class MissingPacksTest {
    private class P(val id: String, val kind: String, val script: String?)

    private val packs = listOf(
        P("ocr-det", "ocr-det", null),
        P("ocr-det-v6-tiny", "ocr-det-v6", null),
        P("ocr-latin", "ocr-rec", "latin"),
        P("ocr-cjk", "ocr-rec", "cjk"),
        P("ocr-cyrillic", "ocr-rec", "cyrillic"),
        P("ocr-greek", "ocr-rec", "greek"),
    )
    // ocr-rec-v6 packs have kind "ocr-rec-v6" in assets/models.json, so scriptPacks() skips them.

    private fun v6(speed: String) = when (speed) {
        "fast" -> "ocr-rec-v6-tiny"; "accurate" -> "ocr-rec-v6-small"; else -> null
    }
    private fun det(speed: String) = if (speed == "fast") "ocr-det-v6-tiny" else "ocr-det"
    private fun scripts(speed: String, enabled: Set<String>) = packs.filter { p ->
        p.kind == "ocr-rec" && p.script in enabled && (v6(speed) == null || (p.script != "latin" && p.script != "cjk"))
    }

    /** The base implementation (17d54e6 ml/Local.kt). */
    private fun oldMissing(speed: String, enabled: Set<String>, installed: (String) -> Boolean): List<String> = buildList {
        val d = det(speed); if (!installed(d)) add(d)
        val v = v6(speed)
        if (v != null) { if (!installed(v)) add(v) } else {
            val rec = scripts(speed, enabled)
            if (rec.none { installed(it.id) }) add(rec.firstOrNull()?.id ?: "ocr-latin")
        }
    }

    // ---- copied from app/src/main/kotlin/org/quesel/ml/LocalOcr.kt missing() ----
    private fun newMissing(speed: String, enabled: Set<String>, installed: (String) -> Boolean): List<String> = buildList {
        val d = det(speed); if (!installed(d)) add(d)
        val v = v6(speed)
        if (v != null && !installed(v)) add(v)
        val rec = scripts(speed, enabled)
        for (p in rec) if (!installed(p.id)) add(p.id)
        if (v == null && rec.isEmpty() && !installed("ocr-latin")) add("ocr-latin")
    }

    @Test
    fun balancedWithAnEnabledScriptThatIsNotInstalled() {
        val installed = setOf("ocr-det", "ocr-latin")
        // Old: Latin is installed, so nothing looks missing.
        assertEquals(emptyList<String>(), oldMissing("balanced", setOf("latin", "cyrillic")) { it in installed })
        // New: every enabled script is required, so run() now throws NeedsModelException.
        assertEquals(listOf("ocr-cyrillic"), newMissing("balanced", setOf("latin", "cyrillic")) { it in installed })
    }

    @Test
    fun fastModeNowAlsoRequiresTheEnabledV5Scripts() {
        val installed = setOf("ocr-det-v6-tiny", "ocr-rec-v6-tiny", "ocr-latin")
        assertEquals(emptyList<String>(), oldMissing("fast", setOf("latin", "cyrillic")) { it in installed })
        assertEquals(listOf("ocr-cyrillic"), newMissing("fast", setOf("latin", "cyrillic")) { it in installed })
    }

    @Test
    fun fastModeWithOnlyLatinEnabledNeedsJustTheV6Models() {
        val installed = setOf("ocr-det-v6-tiny", "ocr-rec-v6-tiny")
        assertEquals(emptyList<String>(), oldMissing("fast", setOf("latin")) { it in installed })
        assertEquals(emptyList<String>(), newMissing("fast", setOf("latin")) { it in installed })
    }

    @Test
    fun noScriptEnabledStillFallsBackToLatinInBalancedMode() {
        assertEquals(listOf("ocr-det", "ocr-latin"), oldMissing("balanced", emptySet()) { false })
        assertEquals(listOf("ocr-det", "ocr-latin"), newMissing("balanced", emptySet()) { false })
        assertEquals(emptyList<String>(), newMissing("balanced", emptySet()) { it == "ocr-det" || it == "ocr-latin" })
    }

    @Test
    fun allEnabledScriptsInstalledIsStillReady() {
        val installed = setOf("ocr-det", "ocr-latin", "ocr-cyrillic")
        assertEquals(emptyList<String>(), oldMissing("balanced", setOf("latin", "cyrillic")) { it in installed })
        assertEquals(emptyList<String>(), newMissing("balanced", setOf("latin", "cyrillic")) { it in installed })
    }

    @Test
    fun anEnabledCyrillicPackAloneSatisfiesBalancedInBoth() {
        val installed = setOf("ocr-det", "ocr-cyrillic")
        assertEquals(emptyList<String>(), oldMissing("balanced", setOf("cyrillic")) { it in installed })
        assertEquals(emptyList<String>(), newMissing("balanced", setOf("cyrillic")) { it in installed })
    }

    // ---- copied from app/src/main/kotlin/org/quesel/ml/LocalOcr.kt required() ----
    private fun required(speed: String, enabled: Set<String>, installed: (String) -> Boolean): List<String> = buildList {
        val d = det(speed); if (!installed(d)) add(d)
        val v = v6(speed)
        if (v != null) {
            if (!installed(v)) add(v)
        } else {
            val rec = scripts(speed, enabled)
            if (rec.none { installed(it.id) } && !installed("ocr-latin")) add(rec.firstOrNull()?.id ?: "ocr-latin")
        }
    }

    @Test
    fun aSelectedMissingScriptDoesNotBlockTheInstalledScripts() {
        val installed = setOf("ocr-det", "ocr-latin")
        assertEquals(emptyList<String>(), required("balanced", setOf("latin", "cyrillic")) { it in installed })
    }

    @Test
    fun fastModeWithAMissingSelectedScriptStillRunsOnTheV6Models() {
        val installed = setOf("ocr-det-v6-tiny", "ocr-rec-v6-tiny")
        assertEquals(emptyList<String>(), required("fast", setOf("latin", "cyrillic")) { it in installed })
    }
}
