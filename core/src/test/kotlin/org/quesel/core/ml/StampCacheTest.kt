package org.quesel.core.ml

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The (path, length, lastModified) snapshot cache behind ModelStamps. */
class StampCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cache = StampCache()

    private fun file(name: String = "model.onnx", sha: String = "abc"): Pair<File, File> {
        val f = File(tmp.root, name).apply { writeText("model") }
        val stamp = File(f.path + ".sha256").apply { writeText(sha) }
        return f to stamp
    }

    @Test
    fun aStableSnapshotIsRemembered() {
        val (f, stamp) = file()
        assertNull(cache.lookup(f, stamp, "abc"))
        assertTrue(cache.answer(f, stamp, "abc"))
        assertEquals(true, cache.lookup(f, stamp, "abc"))
        assertEquals(1, cache.size())
    }

    @Test
    fun aDifferentExpectedHashMisses() {
        val (f, stamp) = file()
        assertTrue(cache.answer(f, stamp, "abc"))
        assertNull(cache.lookup(f, stamp, "other"))
    }

    @Test
    fun aChangedFileMisses() {
        val (f, stamp) = file()
        assertTrue(cache.answer(f, stamp, "abc"))
        val old = f.lastModified()
        f.writeText("model-changed")
        f.setLastModified(old + 2000)
        assertNull(cache.lookup(f, stamp, "abc"))
    }

    @Test
    fun aChangedStampMissesAndTheNewAnswerWins() {
        val (f, stamp) = file()
        assertTrue(cache.answer(f, stamp, "abc"))
        val old = stamp.lastModified()
        stamp.writeText("def")
        stamp.setLastModified(old + 2000)
        assertNull(cache.lookup(f, stamp, "abc"))
        assertFalse(cache.answer(f, stamp, "abc"))
        assertEquals(false, cache.lookup(f, stamp, "abc"))
    }

    @Test
    fun invalidateForgetsOnePath() {
        val (f, stamp) = file()
        assertTrue(cache.answer(f, stamp, "abc"))
        cache.invalidate(f.path)
        assertNull(cache.lookup(f, stamp, "abc"))
        assertEquals(0, cache.size())
    }

    @Test
    fun oneEntryPerPath() {
        val (f, stamp) = file()
        assertTrue(cache.answer(f, stamp, "abc"))
        stamp.writeText("def")
        stamp.setLastModified(stamp.lastModified() + 2000)
        assertFalse(cache.answer(f, stamp, "abc"))
        assertEquals(1, cache.size())
    }

    @Test
    fun missingFileHasNoAnswer() {
        val f = File(tmp.root, "absent.onnx")
        val stamp = File(f.path + ".sha256")
        assertNull(cache.lookup(f, stamp, "abc"))
        assertFalse(cache.answer(f, stamp, "abc"))
        assertEquals(0, cache.size())
    }

    @Test
    fun anUnreadableStampIsNotAMatchAndIsNotCached() {
        val f = File(tmp.root, "model.onnx").apply { writeText("model") }
        val stamp = File(f.path + ".sha256").apply { mkdir() }
        assertTrue(stamp.isDirectory)
        assertFalse(cache.answer(f, stamp, "abc"))
        assertNull(cache.lookup(f, stamp, "abc"))
    }
}
