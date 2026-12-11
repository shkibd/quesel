package org.quesel.core.zip

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of the central-directory lookup. Real zips are built with
 * [ZipOutputStream] (which stores names as UTF-8) and the byte slices are fed the way a range
 * download of one entry would feed them.
 */
class VerifyZipIndexTest {
    private class Item(val name: String, val data: ByteArray)

    private fun storedZip(items: List<Item>, comment: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            if (comment.isNotEmpty()) zip.setComment(comment)
            for (item in items) {
                val crc = CRC32().apply { update(item.data) }
                val entry = java.util.zip.ZipEntry(item.name).apply {
                    method = java.util.zip.ZipEntry.STORED
                    size = item.data.size.toLong()
                    compressedSize = item.data.size.toLong()
                    this.crc = crc.value
                }
                zip.putNextEntry(entry)
                zip.write(item.data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun deflatedZip(items: List<Item>, comment: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            if (comment.isNotEmpty()) zip.setComment(comment)
            for (item in items) {
                zip.putNextEntry(java.util.zip.ZipEntry(item.name))
                zip.write(item.data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** The last [ZipIndex.MAX_END_RECORD] bytes, as the old caller fetched the end record. */
    private fun tail(archive: ByteArray): ByteArray {
        val from = maxOf(0, archive.size - ZipIndex.MAX_END_RECORD)
        return archive.copyOfRange(from, archive.size)
    }

    private fun directory(archive: ByteArray): ZipDirectory {
        val directory = ZipIndex.directory(tail(archive), archive.size.toLong())
        assertNotNull("end record of a ${archive.size}-byte archive", directory)
        return checkNotNull(directory)
    }

    /** The central directory exactly as [ZipIndex.directory] points at it. */
    private fun centralDirectory(archive: ByteArray): ByteArray {
        val directory = directory(archive)
        val from = directory.offset.toInt()
        val to = (directory.offset + directory.size).toInt()
        assertTrue("directory inside archive", from >= 0 && to <= archive.size && to >= from)
        return archive.copyOfRange(from, to)
    }

    /** A bounded slice from the local header, as a caller's ranged GET of the header would give. */
    private fun localHeader(archive: ByteArray, entry: ZipEntry): ByteArray {
        val from = entry.localHeaderOffset.toInt()
        assertTrue("local header offset inside archive", from >= 0 && from < archive.size)
        val to = minOf(archive.size, from + 4096)
        assertTrue("local header slice has the 30-byte header", to - from >= 30)
        return archive.copyOfRange(from, to)
    }

    private fun find(archive: ByteArray, name: String): ZipEntry? =
        ZipIndex.entry(centralDirectory(archive), name)

    private fun found(archive: ByteArray, name: String): ZipEntry {
        val entry = find(archive, name)
        assertNotNull("entry '$name' must be found", entry)
        return checkNotNull(entry)
    }

    private fun dataOffset(archive: ByteArray, entry: ZipEntry): Long {
        val offset = ZipIndex.dataOffset(localHeader(archive, entry), entry, archive.size.toLong())
        assertNotNull("data offset of '${entry.name}'", offset)
        return checkNotNull(offset)
    }

    private fun expectedDataOffset(archive: ByteArray, entry: ZipEntry): Long {
        val at = entry.localHeaderOffset.toInt()
        assertEquals("local header signature of '${entry.name}'", 0x04034b50L, le32(archive, at))
        val nameLength = le16(archive, at + 26)
        val extraLength = le16(archive, at + 28)
        return entry.localHeaderOffset + 30 + nameLength + extraLength
    }

    private fun payload(archive: ByteArray, entry: ZipEntry, offset: Long): ByteArray {
        val from = offset.toInt()
        val to = (offset + entry.compressedSize).toInt()
        assertTrue("payload range inside archive", from >= 0 && to <= archive.size && to >= from)
        return archive.copyOfRange(from, to)
    }

    private fun inflate(bytes: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buffer, 0, read)
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)

    private fun le32(b: ByteArray, at: Int): Long =
        (le16(b, at).toLong() or (le16(b, at + 2).toLong() shl 16)) and 0xffff_ffffL

    @Test
    fun findsStoredEntriesAndDataOffsetPointsAtTheirOwnPayload() {
        val items = listOf(
            Item("classes.dex", "dex-payload".toByteArray()),
            Item("jni/arm64-v8a/libfoo.so", ByteArray(300) { (it % 251).toByte() }),
            Item("assets/model.bin", "second-payload".toByteArray()),
            Item("res/raw/blob.dat", "third-payload".toByteArray()),
        )
        val archive = storedZip(items)
        val offsets = HashSet<Long>()
        for (item in items) {
            val entry = found(archive, item.name)
            assertEquals("method of '${item.name}'", java.util.zip.ZipEntry.STORED, entry.method)
            assertEquals("name of '${item.name}'", item.name, entry.name)
            assertEquals("compressed size of '${item.name}'", item.data.size.toLong(), entry.compressedSize)
            val offset = dataOffset(archive, entry)
            assertEquals("data offset of '${item.name}'", expectedDataOffset(archive, entry), offset)
            assertTrue("offsets are distinct", offsets.add(offset))
            assertArrayEquals("stored payload of '${item.name}'", item.data, payload(archive, entry, offset))
        }
        assertEquals(items.size, offsets.size)
        assertNull("absent name", find(archive, "assets/model.bin.bak"))
        assertNull("prefix", find(archive, "assets/model"))
        assertNull("case difference", find(archive, "classes.DEX"))
    }

    @Test
    fun findsDeflatedEntriesAndDataOffsetPointsAtTheirCompressedBytes() {
        val items = listOf(
            Item("first.bin", "aaaa bbbb cccc dddd eeee".toByteArray()),
            Item("dir/second.bin", ByteArray(2000) { (it * 7 % 256).toByte() }),
            Item("third.dat", "the third deflated payload".toByteArray()),
        )
        val archive = deflatedZip(items, comment = "a comment")
        for (item in items) {
            val entry = found(archive, item.name)
            assertEquals("method of '${item.name}'", 8, entry.method)
            val offset = dataOffset(archive, entry)
            assertEquals("data offset of '${item.name}'", expectedDataOffset(archive, entry), offset)
            assertArrayEquals("inflated payload of '${item.name}'", item.data, inflate(payload(archive, entry, offset)))
        }
    }

    @Test
    fun findsNamesWhoseUtf8LengthDiffersFromTheirStringLength() {
        val names = listOf(
            "jni/arm64-v8a/libé.so",
            "модель.bin",
            "😀.bin",
            "assets/データ/ファイル.dat",
            "ümlaut/größe.txt",
        )
        for (name in names) {
            assertTrue(
                "'$name' must differ in UTF-8 byte and String length",
                name.toByteArray(Charsets.UTF_8).size != name.length,
            )
        }
        val items = names.mapIndexed { index, name -> Item(name, "payload-$index".toByteArray()) }
        val archive = storedZip(items)
        for (item in items) {
            val entry = found(archive, item.name)
            assertEquals(item.name, entry.name)
            val offset = dataOffset(archive, entry)
            assertArrayEquals("payload of '${item.name}'", item.data, payload(archive, entry, offset))
        }
    }

    @Test
    fun doesNotMatchByCharacterOrByteCountAlone() {
        val stored = "libé.so"
        assertEquals(7, stored.length)
        assertEquals(8, stored.toByteArray(Charsets.UTF_8).size)
        val archive = storedZip(listOf(Item(stored, "only".toByteArray())))
        assertNotNull(find(archive, stored))
        // Eight characters and eight UTF-8 bytes: matches only the stored name's byte length.
        assertNull("same byte count, other characters", find(archive, "libxx.so"))
        // Seven characters: matches only the stored name's String length.
        assertNull("same character count, other bytes", find(archive, "libe.so"))
        // Another two-byte character name: same UTF-8 byte count, different bytes.
        assertNull("same byte count, other accent", find(archive, "libè.so"))

        val cyrillic = "модель.bin"
        assertEquals(10, cyrillic.length)
        assertEquals(16, cyrillic.toByteArray(Charsets.UTF_8).size)
        val archived = storedZip(listOf(Item(cyrillic, "cyrillic".toByteArray())))
        assertNotNull(find(archived, cyrillic))
        assertNull("sixteen ASCII characters", find(archived, "abcdefghijkl.bin"))
        assertNull("same character count", find(archived, "модель.bim"))
    }

    @Test
    fun doesNotMatchPrefixSuffixOrSubstring() {
        val items = listOf(
            Item("data/model.bin", "exact".toByteArray()),
            Item("data/model.bin.bak", "longer".toByteArray()),
            Item("model", "short".toByteArray()),
        )
        val archive = storedZip(items)
        val exact = found(archive, "data/model.bin")
        assertArrayEquals("payload of data/model.bin", "exact".toByteArray(), payload(archive, exact, dataOffset(archive, exact)))
        assertNull("prefix of an entry", find(archive, "data/model"))
        assertNull("prefix of a longer entry", find(archive, "data/model.bin."))
        assertNull("suffix appended", find(archive, "data/model.bin.bak.bak"))
        assertNull("directory prefix", find(archive, "data"))
        assertNull("suffix of an entry", find(archive, "model.bin"))
        val longer = found(archive, "data/model.bin.bak")
        assertArrayEquals("payload of data/model.bin.bak", "longer".toByteArray(), payload(archive, longer, dataOffset(archive, longer)))
    }

    @Test
    fun walksPastNonAsciiEntriesToFindEveryLaterEntry() {
        val items = listOf(
            Item("é.bin", "one".toByteArray()),
            Item("модель.bin", "two".toByteArray()),
            Item("😀.bin", "three".toByteArray()),
            Item("plain/ascii.bin", "four".toByteArray()),
            Item("ürsel.bin", "five".toByteArray()),
        )
        val archive = storedZip(items, comment = "x".repeat(300))
        for (item in items) {
            val entry = found(archive, item.name)
            assertArrayEquals("payload of '${item.name}'", item.data, payload(archive, entry, dataOffset(archive, entry)))
        }
        assertNull(find(archive, "plain/ascii"))
        assertNull(find(archive, "ürsel.bi"))
    }

    @Test
    fun doesNotNormalizeUnicodeNames() {
        val composed = "café.bin"
        val decomposed = "cafe\u0301.bin"
        assertTrue("the two forms differ", composed != decomposed)
        assertTrue(
            "the two forms have different UTF-8 bytes",
            composed.toByteArray(Charsets.UTF_8).size != decomposed.toByteArray(Charsets.UTF_8).size,
        )
        val archive = storedZip(listOf(Item(composed, "composed".toByteArray())))
        assertNotNull(find(archive, composed))
        assertNull("a decomposed name is a different byte sequence", find(archive, decomposed))
    }

    @Test
    fun walksOverEntryCommentsAndUsesTheLocalHeaderNameLength() {
        val firstData = "first payload".toByteArray()
        val secondData = "second payload".toByteArray()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val first = java.util.zip.ZipEntry("é/one.bin").apply {
                method = java.util.zip.ZipEntry.STORED
                size = firstData.size.toLong()
                compressedSize = firstData.size.toLong()
                crc = CRC32().apply { update(firstData) }.value
                comment = "an entry comment"
            }
            zip.putNextEntry(first)
            zip.write(firstData)
            zip.closeEntry()
            zip.putNextEntry(
                java.util.zip.ZipEntry("plain/two.bin").apply {
                    method = java.util.zip.ZipEntry.STORED
                    size = secondData.size.toLong()
                    compressedSize = secondData.size.toLong()
                    crc = CRC32().apply { update(secondData) }.value
                },
            )
            zip.write(secondData)
            zip.closeEntry()
        }
        val archive = out.toByteArray()
        for ((name, data) in listOf("é/one.bin" to firstData, "plain/two.bin" to secondData)) {
            val entry = found(archive, name)
            val at = entry.localHeaderOffset.toInt()
            assertEquals(
                "local name length of '$name'",
                name.toByteArray(Charsets.UTF_8).size,
                le16(archive, at + 26),
            )
            val offset = dataOffset(archive, entry)
            assertEquals("data offset of '$name'", expectedDataOffset(archive, entry), offset)
            assertArrayEquals("payload of '$name'", data, payload(archive, entry, offset))
        }
    }

    @Test
    fun returnsTheExactEntryWhenPrefixesAndNearMatchesComeFirst() {
        val items = listOf(
            Item("data/model.bin.bak", "the backup".toByteArray()),
            Item("data/model", "the bare name".toByteArray()),
            Item("libè.so", "with grave".toByteArray()),
            Item("libé.so", "with acute".toByteArray()),
            Item("data/model.bin", "the target".toByteArray()),
        )
        val archive = storedZip(items)
        val target = found(archive, "data/model.bin")
        assertArrayEquals(
            "the target payload",
            "the target".toByteArray(),
            payload(archive, target, dataOffset(archive, target)),
        )
        val acute = found(archive, "libé.so")
        assertArrayEquals(
            "the acute payload",
            "with acute".toByteArray(),
            payload(archive, acute, dataOffset(archive, acute)),
        )
        val grave = found(archive, "libè.so")
        assertArrayEquals(
            "the grave payload",
            "with grave".toByteArray(),
            payload(archive, grave, dataOffset(archive, grave)),
        )
        assertNull(find(archive, "data/model.bin.bak.bak"))
    }

    @Test
    fun usesTheDirectoryTheEndRecordPointsAt() {
        // Several entries and a long comment push the end record away from the archive end; the
        // lookup must start at the directory offset, not at a fixed position.
        val items = (0 until 40).map { Item("dir$it/file$it.bin", "content-$it".toByteArray()) }
        val archive = storedZip(items, comment = "comment ".repeat(400))
        val directory = directory(archive)
        assertTrue("directory has all entries", directory.size > 0)
        for (item in items) {
            val entry = found(archive, item.name)
            assertArrayEquals("payload of '${item.name}'", item.data, payload(archive, entry, dataOffset(archive, entry)))
        }
    }
}
