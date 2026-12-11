package org.quesel.core.zip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The range-download ZIP parsing: a real archive, then the truncated and hostile shapes. */
class ZipIndexTest {
    private val name = "jni/arm64-v8a/libonnxruntime.so"
    private val payload = ByteArray(4096) { (it * 31 + 7).toByte() }
    private val comment = "built by the AAR packager"

    private fun archive(comment: String = this.comment): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.setComment(comment)
            z.putNextEntry(ZipEntry(name))
            z.write(payload)
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun tail(archive: ByteArray) =
        archive.copyOfRange(maxOf(0, archive.size - ZipIndex.MAX_END_RECORD), archive.size)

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

    @Test
    fun aRealArchiveYieldsItsDirectoryEntryAndPayload() {
        val bytes = archive()
        val dir = ZipIndex.directory(tail(bytes), bytes.size.toLong())
        assertTrue("end record not found", dir != null)
        checkNotNull(dir)
        assertEquals("directory ends at the end record",
            bytes.size.toLong(), dir.offset + dir.size + 22 + comment.toByteArray().size)
        assertTrue(dir.offset + dir.size <= bytes.size)

        val cd = bytes.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
        val entry = ZipIndex.entry(cd, name)
        checkNotNull(entry)
        assertEquals(name, entry.name)
        assertEquals("entry method", 8, entry.method)

        val local = bytes.copyOfRange(entry.localHeaderOffset.toInt(), entry.localHeaderOffset.toInt() + 30)
        val data = ZipIndex.dataOffset(local, entry, bytes.size.toLong())
        checkNotNull(data)
        val compressed = bytes.copyOfRange(data.toInt(), (data + entry.compressedSize).toInt())
        // ZIP deflate is raw, without the zlib wrapper a default Inflater expects.
        val inflated = InflaterInputStream(ByteArrayInputStream(compressed), java.util.zip.Inflater(true)).use { it.readBytes() }
        assertArrayEquals("entry payload", payload, inflated)
    }

    @Test
    fun aNonAsciiEntryNameMatchesItsUtf8Bytes() {
        // A ZIP name is measured in UTF-8 bytes; comparing it with Kotlin's char count misses it.
        val name = "jni/arm64-v8a/日本語-либ.so"
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry(name))
            z.write(payload)
            z.closeEntry()
        }
        val bytes = out.toByteArray()
        val dir = checkNotNull(ZipIndex.directory(tail(bytes), bytes.size.toLong()))
        val cd = bytes.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
        assertEquals(name, ZipIndex.entry(cd, name)?.name)
        assertNull("a different name is not there", ZipIndex.entry(cd, name + "x"))
    }

    @Test
    fun anArchiveWithoutAnEndRecordHasNoDirectory() {
        assertNull(ZipIndex.directory(ByteArray(100), 100))
        assertNull("a tail shorter than the record", ZipIndex.directory(ByteArray(21), 21))
        assertNull("all zero bytes", ZipIndex.directory(ByteArray(65_557), 65_557))
    }

    @Test
    fun anEndRecordThatPointsOutsideTheArchiveIsRejected() {
        val record = endRecord(directorySize = 100, directoryOffset = 0)
        assertNull(ZipIndex.directory(record, 22))
        assertNull(ZipIndex.directory(endRecord(10, 1000), 1005))
        // Exactly reaching the end of the archive is fine; the caller's own caps still apply.
        assertEquals(46L, ZipIndex.directory(endRecord(46, 54), 100)?.size)
    }

    @Test
    fun aRecordLikeSignatureInsideTheCommentDoesNotWin() {
        // A full 22-byte record plus one extra byte: its comment length no longer reaches the
        // end of the archive, so it is not the end record.
        val fake = endRecord(directorySize = 46, directoryOffset = 0) + byteArrayOf(7)
        val real = endRecord(directorySize = 46, directoryOffset = 99, comment = fake)
        val dir = ZipIndex.directory(real, 1000)
        assertEquals("the real record, not the one in the comment", 99L, dir?.offset)
    }

    @Test
    fun aTruncatedCentralDirectoryEntryIsRejected() {
        val bytes = archive()
        val dir = checkNotNull(ZipIndex.directory(tail(bytes), bytes.size.toLong()))
        val cd = bytes.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
        val cutMidName = cd.copyOf(46 + name.length / 2)
        assertNull(ZipIndex.entry(cutMidName, name))
        assertNull("junk is not walked", ZipIndex.entry(ByteArray(100), name))
        assertNull("another name is not there", ZipIndex.entry(cd, "jni/x86_64/libonnxruntime.so"))
    }

    @Test
    fun aTruncatedOrForeignLocalHeaderIsRejected() {
        val bytes = archive()
        val dir = checkNotNull(ZipIndex.directory(tail(bytes), bytes.size.toLong()))
        val cd = bytes.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())
        val entry = checkNotNull(ZipIndex.entry(cd, name))
        val local = bytes.copyOfRange(entry.localHeaderOffset.toInt(), entry.localHeaderOffset.toInt() + 30)

        assertNull("29 bytes is too short", ZipIndex.dataOffset(local.copyOf(29), entry, bytes.size.toLong()))
        val wrongMagic = local.copyOf().also { it[0] = 0 }
        assertNull("wrong signature", ZipIndex.dataOffset(wrongMagic, entry, bytes.size.toLong()))
        val data = checkNotNull(ZipIndex.dataOffset(local, entry, bytes.size.toLong()))
        assertNull("payload past the end", ZipIndex.dataOffset(local, entry, data))
        assertNull("one byte missing", ZipIndex.dataOffset(local, entry, data + entry.compressedSize - 1))
    }
}
