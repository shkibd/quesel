package org.quesel.core.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistorySegmentsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log(size: Int = 3) = HistorySegments(File(tmp.root, "log"), size)
    private fun HistorySegments.all() = read().map { it.seq to it.lines }

    @Test
    fun appendsFillASegmentThenStartTheNext() {
        val log = log()
        val seqs = (1..7).map { log.append("line $it") }
        assertEquals(listOf(1L, 1, 1, 2, 2, 2, 3), seqs)
        assertEquals(listOf(1L to listOf("line 1", "line 2", "line 3"), 2L to listOf("line 4", "line 5", "line 6"), 3L to listOf("line 7")), log.all())
    }

    @Test
    fun replacingOneSegmentLeavesTheOthers() {
        val log = log()
        (1..5).forEach { log.append("line $it") }
        log.replace(1, listOf("line 2", "line 3"))
        assertEquals(listOf(1L to listOf("line 2", "line 3"), 2L to listOf("line 4", "line 5")), log.all())
        log.replace(1, emptyList())
        assertEquals(listOf(2L to listOf("line 4", "line 5")), log.all())
        // The newest segment still takes the next line until it is full.
        assertEquals(2L, log.append("line 6"))
        assertEquals(3L, log.append("line 7"))
    }

    @Test
    fun replaceAllNumbersAfterTheOldSegmentsAndRemovesThem() {
        val log = log()
        (1..4).forEach { log.append("old $it") }
        log.replaceAll(listOf("a", "b", "c", "d"))
        assertEquals(listOf(3L to listOf("a", "b", "c"), 4L to listOf("d")), log.all())
    }

    @Test
    fun aLineCutOffByACrashDoesNotSwallowTheNext() {
        val log = log()
        log.append("whole")
        File(tmp.root, "log/1.jsonl").appendText("cut-off")
        log.append("next")
        assertEquals(listOf("whole", "cut-off", "next"), log.read().single().lines)
    }

    @Test
    fun leftoverTemporaryFilesAreNotSegments() {
        val log = log()
        log.append("x")
        File(tmp.root, "log/2.jsonl.tmp").writeText("half\n")
        File(tmp.root, "log/notes.txt").writeText("y\n")
        assertEquals(listOf(1L to listOf("x")), log.all())
        assertTrue(log.wipe())
        assertEquals(emptyList<Pair<Long, List<String>>>(), log.all())
    }

    @Test
    fun noFolderIsAnEmptyHistory() {
        assertEquals(emptyList<Pair<Long, List<String>>>(), log().all())
        assertTrue(log().wipe())
    }

    @Test
    fun aFolderThatCannotBeListedIsAnErrorNotAnEmptyHistory() {
        // A file where the folder should be: an empty read would let a prune rewrite the history
        // from nothing and sweep its thumbnails.
        File(tmp.root, "log").writeText("not a folder")
        val failed = try { log().read(); false } catch (_: java.io.IOException) { true }
        assertTrue("read must fail", failed)
        assertEquals(false, log().wipe())
    }

    @Test
    fun onlySegmentsThatLoseAnEntryAreRewritten() {
        val layout = mapOf(1L to listOf(10L, 11L, 12L), 2L to listOf(13L, 14L), 3L to listOf(15L))
        // At the cap the oldest entry goes: one segment is rewritten, the rest stay.
        assertEquals(mapOf(1L to listOf(11L, 12L)), HistorySegments.rewrites(layout, setOf(11L, 12L, 13L, 14L, 15L, 16L)))
        assertEquals(mapOf(2L to emptyList<Long>()), HistorySegments.rewrites(layout, setOf(10L, 11L, 12L, 15L)))
        assertEquals(emptyMap<Long, List<Long>>(), HistorySegments.rewrites(layout, layout.values.flatten().toSet()))
    }
}
