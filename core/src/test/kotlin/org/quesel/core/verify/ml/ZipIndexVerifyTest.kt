package org.quesel.core.verify.ml

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.zip.ZipEntry as IndexEntry
import org.quesel.core.zip.ZipIndex

/**
 * Independent verification of the ZIP range parser moved to `core/zip` for review finding 2.9.
 * Builds real archives (deflated and stored entries, with a global comment and an entry comment)
 * and hostile ones: truncated, wrong signatures, offsets and sizes past the end, a directory
 * pointing outside the file, and zip64 markers. A valid archive must extract exactly as
 * `java.util.zip` does.
 */
class ZipIndexVerifyTest {
    private val deflatedName = "jni/arm64-v8a/libonnxruntime.so"
    private val storedName = "jni/x86_64/stored.bin"
    private val deflated = ByteArray(5000) { (it * 31 + 7).toByte() }
    private val stored = ByteArray(300) { (it * 17 + 3).toByte() }
    private val archiveComment = "built by the AAR packager"

    // ---- real archives ----

    private fun archive(): ByteArray = archiveWith(deflated)

    private fun archiveWith(deflatedBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.setComment(archiveComment)
            z.putNextEntry(ZipEntry(deflatedName))
            z.write(deflatedBytes)
            z.closeEntry()
            val e = ZipEntry(storedName).apply {
                method = ZipEntry.STORED
                size = stored.size.toLong()
                compressedSize = stored.size.toLong()
                crc = CRC32().apply { update(stored) }.value
                comment = "per-entry comment"
            }
            z.putNextEntry(e)
            z.write(stored)
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun tail(bytes: ByteArray) = bytes.copyOfRange(maxOf(0, bytes.size - ZipIndex.MAX_END_RECORD), bytes.size)

    private fun centralDirectory(bytes: ByteArray): ByteArray {
        val dir = checkNotNull(ZipIndex.directory(tail(bytes), bytes.size.toLong())) {
            "directory not found in a valid archive"
        }
        return bytes.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
    }

    private fun extract(bytes: ByteArray, entryName: String): Pair<Int, ByteArray> {
        val cd = centralDirectory(bytes)
        val e = checkNotNull(ZipIndex.entry(cd, entryName)) { "entry $entryName" }
        val local = bytes.copyOfRange(e.localHeaderOffset.toInt(), e.localHeaderOffset.toInt() + 30)
        val data = checkNotNull(ZipIndex.dataOffset(local, e, bytes.size.toLong())) { "data offset of $entryName" }
        val raw = bytes.copyOfRange(data.toInt(), (data + e.compressedSize).toInt())
        val payload = if (e.method == 8) {
            InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)).use { it.readBytes() }
        } else {
            raw
        }
        return e.method to payload
    }

    @Test
    fun aValidArchiveExtractsByteIdenticallyToJavaUtilZip() {
        val bytes = archive()
        val expected = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                expected[e.name] = z.readBytes()
            }
        }
        assertEquals(setOf(deflatedName, storedName), expected.keys)
        val (deflatedMethod, deflatedBytes) = extract(bytes, deflatedName)
        assertEquals("deflated entry method", 8, deflatedMethod)
        assertArrayEquals("deflated payload", expected.getValue(deflatedName), deflatedBytes)
        val (storedMethod, storedBytes) = extract(bytes, storedName)
        assertEquals("stored entry method", 0, storedMethod)
        assertArrayEquals("stored payload", expected.getValue(storedName), storedBytes)
    }

    @Test
    fun aLargeArchiveIsParsedFromItsLastWindow() {
        val r = Random(4)
        val big = ByteArray(120_000) { r.nextInt().toByte() }
        val bytes = archiveWith(big)
        assertTrue("archive must exceed the end-record window", bytes.size > ZipIndex.MAX_END_RECORD)
        val t = tail(bytes)
        assertEquals(ZipIndex.MAX_END_RECORD, t.size)
        val dir = checkNotNull(ZipIndex.directory(t, bytes.size.toLong())) { "end record in the last window" }
        val cd = bytes.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
        val e = checkNotNull(ZipIndex.entry(cd, deflatedName))
        val local = bytes.copyOfRange(e.localHeaderOffset.toInt(), e.localHeaderOffset.toInt() + 30)
        val data = checkNotNull(ZipIndex.dataOffset(local, e, bytes.size.toLong()))
        val raw = bytes.copyOfRange(data.toInt(), (data + e.compressedSize).toInt())
        val payload = InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)).use { it.readBytes() }
        assertArrayEquals("large payload", big, payload)
    }

    @Test
    fun theDirectoryEndsWhereTheEndRecordStarts() {
        val bytes = archive()
        val dir = checkNotNull(ZipIndex.directory(tail(bytes), bytes.size.toLong()))
        assertEquals(
            "directory + end record + comment covers the archive",
            bytes.size.toLong(), dir.offset + dir.size + 22 + archiveComment.toByteArray().size,
        )
        assertTrue(dir.offset + dir.size <= bytes.size)
    }

    @Test
    fun entriesAfterAnEntryWithACommentAreStillFound() {
        val bytes = archive()
        val e = ZipIndex.entry(centralDirectory(bytes), storedName)
        assertNotNull("walking over the first entry's name/extra/comment", e)
        assertEquals(storedName, checkNotNull(e).name)
    }

    @Test
    fun aNameMustMatchExactly() {
        val cd = centralDirectory(archive())
        assertNull(ZipIndex.entry(cd, "jni/arm64-v8a/libonnxruntime.so.bak"))
        assertNull(ZipIndex.entry(cd, "jni/arm64-v8a"))
        assertNull(ZipIndex.entry(cd, ""))
    }

    // ---- truncated and hostile shapes ----

    @Test
    fun truncatedArchivesNeverThrow() {
        val bytes = archive()
        for (cut in listOf(0, 1, 21, 22, 23, 30, 46, 60, bytes.size / 2, bytes.size - 1)) {
            val part = bytes.copyOf(cut)
            val tail = if (part.size > ZipIndex.MAX_END_RECORD) part.copyOfRange(part.size - ZipIndex.MAX_END_RECORD, part.size) else part
            // Any answer is fine except an exception; a real EOCD gives a directory that points
            // outside the truncated file, which the parser must reject.
            val dir = ZipIndex.directory(tail, part.size.toLong())
            if (dir != null) assertTrue(dir.offset + dir.size <= part.size)
        }
    }

    @Test
    fun anEndRecordWithNoDirectoryOrOneOutsideTheFileIsRejected() {
        assertNull("size zero", ZipIndex.directory(endRecord(0, 0), 1000))
        assertNull("directory past the end", ZipIndex.directory(endRecord(100, 950), 1000))
        assertNull("offset past the end", ZipIndex.directory(endRecord(10, 2000), 1000))
        assertNull("empty tail", ZipIndex.directory(ByteArray(0), 0))
        assertNull("one byte short of a record", ZipIndex.directory(ByteArray(21), 21))
        // Reaching exactly the end is accepted; the caller still has to parse it.
        assertEquals(46L, ZipIndex.directory(endRecord(46, 54), 100)?.size)
    }

    @Test
    fun aRecordSignatureThatDoesNotReachTheEndIsIgnored() {
        val fake = endRecord(46, 0) + byteArrayOf(7) // its comment length no longer reaches the end
        val real = endRecord(46, 99, fake)
        assertEquals(99L, ZipIndex.directory(real, 1000)?.offset)
        // A truncated record (no room for the 22 header bytes) is not found at all.
        assertNull(ZipIndex.directory(endRecord(46, 0).copyOf(20), 1000))
    }

    @Test
    fun wrongCentralDirectorySignaturesAreRejected() {
        val cd = centralDirectory(archive())
        val wrong = cd.copyOf().also { it[0] = 0 }
        assertNull("wrong signature", ZipIndex.entry(wrong, deflatedName))
        assertNull("junk is not walked", ZipIndex.entry(ByteArray(100), deflatedName))
        assertNull("short directory", ZipIndex.entry(cd.copyOf(45), deflatedName))
    }

    @Test
    fun aCentralDirectoryEntryThatEndsInsideItsOwnNameIsRejected() {
        // nameLen says 1000 but only 10 bytes follow.
        val cd = ByteArray(46 + 10)
        put32(cd, 0, 0x02014b50L)
        put16(cd, 28, 1000)
        assertNull(ZipIndex.entry(cd, deflatedName))
    }

    @Test
    fun aCentralDirectoryEntryWhoseExtraOrCommentRunsPastTheDirectoryIsRejected() {
        // First entry: 1-byte name, extra length 100 past the 57-byte directory. The parser must
        // stop here instead of walking to whatever bytes follow.
        val cd = ByteArray(46 + 1 + 10)
        put32(cd, 0, 0x02014b50L)
        put16(cd, 28, 1)
        put16(cd, 30, 100)
        "a".toByteArray().copyInto(cd, 46)
        assertNull(ZipIndex.entry(cd, "next"))
        // A matched entry's own extra/comment lengths are not needed to return it: the fields
        // read are all before the name, so an archive with a long comment still works.
        val matched = ByteArray(46 + 4)
        put32(matched, 0, 0x02014b50L)
        put16(matched, 28, 4)
        put16(matched, 30, 100)
        put16(matched, 32, 200)
        put32(matched, 20, 77)
        "next".toByteArray().copyInto(matched, 46)
        assertEquals(77L, ZipIndex.entry(matched, "next")?.compressedSize)
    }

    @Test
    fun localHeaderSignaturesSizesAndOffsetsAreChecked() {
        val bytes = archive()
        val e = checkNotNull(ZipIndex.entry(centralDirectory(bytes), deflatedName))
        val local = bytes.copyOfRange(e.localHeaderOffset.toInt(), e.localHeaderOffset.toInt() + 30)

        assertNull("29 bytes is too short", ZipIndex.dataOffset(local.copyOf(29), e, bytes.size.toLong()))
        val wrong = local.copyOf().also { it[0] = 0 }
        assertNull("wrong local signature", ZipIndex.dataOffset(wrong, e, bytes.size.toLong()))
        val data = checkNotNull(ZipIndex.dataOffset(local, e, bytes.size.toLong()))
        assertNull("payload one byte past the end", ZipIndex.dataOffset(local, e, data + e.compressedSize - 1))
        assertNull("local header past the end", ZipIndex.dataOffset(local, entryWith(e, localHeaderOffset = bytes.size.toLong() - 10), bytes.size.toLong()))
        // An entry whose compressed size is the zip64 sentinel can never fit a real AAR.
        assertNull("zip64 size marker", ZipIndex.dataOffset(local, entryWith(e, compressedSize = 0xffff_ffffL), bytes.size.toLong()))
        // Exactly fitting is valid.
        assertEquals(data, ZipIndex.dataOffset(local, e, data + e.compressedSize))
    }

    @Test
    fun aCentralDirectoryPointingOutsideTheFileIsRejected() {
        val bytes = archive()
        val dir = checkNotNull(ZipIndex.directory(tail(bytes), bytes.size.toLong()))
        // A record whose directory reaches past the file is rejected outright.
        assertNull(ZipIndex.directory(endRecord(dir.size, bytes.size.toLong()), bytes.size.toLong()))
        assertNull(ZipIndex.directory(endRecord(dir.size, bytes.size.toLong() + 1), bytes.size.toLong()))
        // A directory inside the file but whose first entry's local header is past it: the
        // entry parses (the parsing of the entry does not use the local offset) but the data
        // offset check rejects it.
        val e = checkNotNull(ZipIndex.entry(centralDirectory(bytes), deflatedName))
        assertNull(ZipIndex.dataOffset(ByteArray(30).also { put32(it, 0, 0x04034b50L) },
            entryWith(e, localHeaderOffset = bytes.size.toLong()), bytes.size.toLong()))
    }

    @Test
    fun zip64MarkersAreRejectedInsteadOfMisparsed() {
        // A zip64 end-of-central-directory record leaves 0xFFFFFFFF in the 32-bit fields; an AAR
        // is far smaller than 4 GiB, so the locator cannot be taken for a real directory.
        assertNull(ZipIndex.directory(endRecord(0xffff_ffffL, 0), 10_000_000))
        assertNull(ZipIndex.directory(endRecord(0xffff_ffffL, 0xffff_ffffL), 10_000_000))
        assertNull(ZipIndex.directory(endRecord(46, 0xffff_ffffL), 10_000_000))
        // The zip64 locator signature (PK\x06\x07) in the tail is not an end record.
        val locator = ByteArray(20)
        put32(locator, 0, 0x07064b50L)
        put32(locator, 8, 0xffff_ffffL)
        assertNull(ZipIndex.directory(locator, 20))
        // A zip64 central entry is rejected at the download layer by the pinned compressed size;
        // here the size/offset sentinels must at least never index past the file.
        val cd = ByteArray(46)
        put32(cd, 0, 0x02014b50L)
        put32(cd, 20, 0xffff_ffffL)
        put32(cd, 42, 0xffff_ffffL)
        val e = checkNotNull(ZipIndex.entry(cd, ""))
        assertEquals(0xffff_ffffL, e.compressedSize)
        assertNull(ZipIndex.dataOffset(ByteArray(30).also { put32(it, 0, 0x04034b50L) }, e, 10_000_000))
    }

    @Test
    fun localHeaderExtraLengthIsHonoured() {
        // A stored entry whose local header carries a 6-byte extra field.
        val name = "x.bin"
        val payload = byteArrayOf(1, 2, 3)
        val local = ByteArray(30 + name.length + 6 + payload.size)
        put32(local, 0, 0x04034b50L)
        put16(local, 26, name.length)
        put16(local, 28, 6)
        name.toByteArray().copyInto(local, 30)
        payload.copyInto(local, 30 + name.length + 6)
        val e = IndexEntry(name, 0, payload.size.toLong(), 0)
        assertEquals(30L + name.length + 6, ZipIndex.dataOffset(local, e, local.size.toLong()))
        assertNull("declared payload past the end", ZipIndex.dataOffset(local, entryWith(e, compressedSize = 4), local.size.toLong()))
    }

    @Test
    fun randomAndMutatedArchivesNeverThrow() {
        val r = Random(7)
        repeat(300) {
            val n = r.nextInt(200)
            val junk = ByteArray(n).also { r.nextBytes(it) }
            ZipIndex.directory(junk, n.toLong())
            ZipIndex.entry(junk, deflatedName)
            val entry = IndexEntry(deflatedName, 8, r.nextInt(10_000).toLong(), r.nextInt(10_000).toLong())
            ZipIndex.dataOffset(junk, entry, n.toLong())
        }
        // Mutate a valid archive: every parser call must stay inside the buffers.
        val base = archive()
        repeat(300) {
            val m = base.copyOf()
            repeat(1 + r.nextInt(4)) { m[r.nextInt(m.size)] = r.nextInt().toByte() }
            val dir = ZipIndex.directory(tail(m), m.size.toLong()) ?: return@repeat
            val cd = m.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
            val e = ZipIndex.entry(cd, deflatedName) ?: return@repeat
            val lhStart = e.localHeaderOffset.toInt().coerceIn(0, m.size - 1)
            val lh = m.copyOfRange(lhStart, minOf(m.size, lhStart + 30))
            ZipIndex.dataOffset(lh, e, m.size.toLong())
        }
    }

    @Test
    fun theEndRecordWindowIsTheZipMaximum() {
        assertEquals(65_557, ZipIndex.MAX_END_RECORD)
    }

    // ---- helpers ----

    private fun entryWith(e: IndexEntry, compressedSize: Long = e.compressedSize, localHeaderOffset: Long = e.localHeaderOffset) =
        IndexEntry(e.name, e.method, compressedSize, localHeaderOffset)

    private fun put16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xff).toByte()
        b[at + 1] = ((v ushr 8) and 0xff).toByte()
    }

    private fun put32(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 4) b[at + i] = ((v ushr (8 * i)) and 0xff).toByte()
    }

    private fun endRecord(directorySize: Long, directoryOffset: Long, comment: ByteArray = ByteArray(0)): ByteArray {
        val b = ByteArray(22 + comment.size)
        put32(b, 0, 0x06054b50L)
        put16(b, 8, 1)
        put16(b, 10, 1)
        put32(b, 12, directorySize)
        put32(b, 16, directoryOffset)
        put16(b, 20, comment.size)
        comment.copyInto(b, 22)
        return b
    }
}
