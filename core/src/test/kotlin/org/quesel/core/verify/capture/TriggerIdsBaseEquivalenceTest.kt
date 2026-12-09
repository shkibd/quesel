package org.quesel.core.verify.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.capture.TriggerIds
import java.util.Random

/**
 * Verification of the `TriggerIds` extraction (commit d61066d): the `Triggers` preference-key
 * logic moved to `core` with `commit()` replaced by `apply()`. The persisted keys must stay the
 * same, so the base parsing/next-id/join and the base migration table are copied here from
 * `17d54e6:app/.../capture/Triggers.kt` and compared.
 */
class TriggerIdsBaseEquivalenceTest {
    // ---- base implementation, copied from 17d54e6 ----

    private fun baseIds(raw: String?): List<String> =
        (raw ?: "").split(',').filter { it.isNotBlank() }

    private fun baseNext(raw: String?): String =
        ((baseIds(raw).mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()

    private fun baseJoin(ids: List<String>): String = ids.joinToString(",")

    /** The nine `copy(old, new)` calls of the base `migrate()`, in the base order. */
    private val baseLegacy = listOf(
        "edge_enabled" to "enabled", "edge_width" to "length", "edge_height" to "thickness",
        "edge_offset" to "offset", "edge_hold" to "hold", "edge_visible" to "visible",
        "edge_passthrough" to "passthrough", "edge_haptic" to "haptic", "edge_open" to "open",
    )

    @Test
    fun parseMatchesTheBaseForRandomIdLists() {
        val rnd = Random(2024)
        val pieces = listOf("1", "2", "12", "", " ", "0", "-3", "x", "007", "3 ")
        repeat(3000) {
            val raw = (0 until rnd.nextInt(0, 8)).joinToString(",") { pieces[rnd.nextInt(pieces.size)] }
            assertEquals("parse(\"$raw\")", baseIds(raw), TriggerIds.parse(raw))
        }
        assertEquals(emptyList<String>(), TriggerIds.parse(null))
        assertEquals(emptyList<String>(), TriggerIds.parse(""))
        assertEquals(listOf("1", "2"), TriggerIds.parse("1,2"))
    }

    @Test
    fun nextMatchesTheBaseForRandomIdLists() {
        val rnd = Random(11)
        val pieces = listOf("1", "2", "12", "0", "-3", "x", "999", "", "100")
        repeat(3000) {
            val raw = (0 until rnd.nextInt(0, 8)).joinToString(",") { pieces[rnd.nextInt(pieces.size)] }
            assertEquals("next(\"$raw\")", baseNext(raw), TriggerIds.next(baseIds(raw)))
        }
        assertEquals("1", TriggerIds.next(emptyList()))
        assertEquals("1000", TriggerIds.next(listOf("999", "x")))
        // A removed id is not reused: the next id is above the highest, including gaps.
        assertEquals("4", TriggerIds.next(listOf("1", "3")))
    }

    @Test
    fun joinMatchesTheBase() {
        val rnd = Random(3)
        repeat(1000) {
            val ids = List(rnd.nextInt(0, 6)) { rnd.nextInt(0, 50).toString() }
            assertEquals(baseJoin(ids), TriggerIds.join(ids))
        }
        assertEquals("", TriggerIds.join(emptyList()))
    }

    @Test
    fun legacyMappingIsExactlyTheBaseMigrationTable() {
        assertEquals(baseLegacy, TriggerIds.legacy)
        assertEquals(9, TriggerIds.legacy.size)
        // Every new name is a real trigger setting, and the old keys are the ones removed later.
        assertTrue(TriggerIds.legacy.all { (old, new) -> old.startsWith("edge_") && !new.startsWith("edge_") })
    }
}
