package org.quesel.core.verify.lens

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ui.SelectionModel

/**
 * The extraction contract: `SelectionAreas.remove` (app module) removes the area first and then
 * calls `SelectionModel.activeAfterRemove(active, index, areas.size)`, so the third argument is
 * the number of areas **after** the removal. The old `SelectionAreas.remove` (b4ba453) did:
 *
 *     val a = areas.removeAt(index)
 *     active = when {
 *         areas.isEmpty() -> -1
 *         index < active -> active - 1
 *         index == active -> active.coerceAtMost(areas.lastIndex)
 *         else -> active
 *     }
 *
 * That is the behaviour these tests compare against.
 */
class SelectionModelVerifyTest {
    private fun baseActiveAfterRemove(active: Int, removed: Int, sizeAfter: Int): Int = when {
        sizeAfter <= 0 -> -1
        removed < active -> active - 1
        removed == active -> active.coerceAtMost(sizeAfter - 1)
        else -> active
    }

    @Test fun `removing one of two areas leaves the remaining area active`() {
        // SelectionAreas [A, B], active A, remove A: B remains and must become active.
        assertEquals(0, SelectionModel.activeAfterRemove(active = 0, removed = 0, size = 1))
    }

    @Test fun `removing the active middle area selects the following area`() {
        // [A, B, C, D], active C (2), remove C: D moves to index 2 and must stay selected.
        assertEquals(2, SelectionModel.activeAfterRemove(active = 2, removed = 2, size = 3))
    }

    @Test fun `active index matches the old SelectionAreas rule for every small case`() {
        for (before in 1..4) for (active in 0 until before) for (removed in 0 until before) {
            val expected = baseActiveAfterRemove(active, removed, before - 1)
            val actual = SelectionModel.activeAfterRemove(active, removed, before - 1)
            assertEquals("before=$before active=$active removed=$removed", expected, actual)
        }
    }
}
