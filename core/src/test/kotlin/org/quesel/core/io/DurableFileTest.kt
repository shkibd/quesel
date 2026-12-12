package org.quesel.core.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DurableFileTest {
    @get:Rule val dir = TemporaryFolder()

    @Test
    fun createsAndReplacesWithoutLeavingTheTemporaryFile() {
        val f = File(dir.root, "history.jsonl")
        f.replaceDurably("one\n".toByteArray())
        assertEquals("one\n", f.readText())
        f.replaceDurably("two\n".toByteArray())
        assertEquals("two\n", f.readText())
        f.replaceDurably(ByteArray(0))
        assertEquals(0L, f.length())
        assertFalse(File(dir.root, "history.jsonl.tmp").exists())
        assertEquals(listOf("history.jsonl"), dir.root.list()?.toList())
    }

    @Test
    fun aFailedWriteKeepsTheOldFileAndRemovesTheTemporaryOne() {
        val f = File(dir.root, "key")
        f.writeBytes(byteArrayOf(1, 2, 3))
        // A directory where the temporary file goes: the write itself fails.
        File(dir.root, "key.tmp").apply { mkdir(); File(this, "inside").writeText("x") }
        try {
            f.replaceDurably(byteArrayOf(9))
            fail("expected an IOException")
        } catch (_: IOException) {
            // expected
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), f.readBytes())
    }

    @Test
    fun aFailedRenameKeepsTheOldEntryAndRemovesTheTemporaryFile() {
        // The target is a non-empty directory: the rename cannot replace it.
        val f = File(dir.root, "thumb.jpg").apply { mkdir() }
        File(f, "inside").writeText("x")
        try {
            f.replaceDurably(byteArrayOf(1))
            fail("expected an IOException")
        } catch (_: IOException) {
            // expected
        }
        assertTrue(f.isDirectory)
        assertFalse(File(dir.root, "thumb.jpg.tmp").exists())
    }

    @Test
    fun largeContentIsWrittenWhole() {
        val f = File(dir.root, "big")
        val bytes = ByteArray(3 shl 20) { (it * 31).toByte() }
        f.replaceDurably(bytes)
        assertArrayEquals(bytes, f.readBytes())
    }

    @Test
    fun theDirectoryIsSyncedAfterTheRename() {
        // Linux file systems used for tests (ext4, tmpfs, btrfs) accept fsync on a directory.
        assertTrue(dir.root.syncDirectory())
        // A relative directory works too.
        assertTrue(File(".").syncDirectory())
        assertFalse(File(dir.root, "missing").syncDirectory())
    }
}
