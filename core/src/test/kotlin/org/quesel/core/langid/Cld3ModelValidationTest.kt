package org.quesel.core.langid

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A truncated or structurally garbled CLD3 asset must be refused by [Cld3Model.read] with an
 * exception that names the model, not crash later in [Features] with an index error.
 */
class Cld3ModelValidationTest {

    /** The shipped asset, when this test can reach it (the core build passes the path). */
    private fun asset(): ByteArray {
        val path = System.getProperty("quesel.langidAsset")
        assumeTrue("quesel.langidAsset is not set", path != null)
        val file = File(requireNotNull(path))
        assumeTrue("CLD3 asset missing: $file", file.isFile)
        return file.readBytes()
    }

    private fun assertModelError(bytes: ByteArray) {
        val error = assertThrows(IOException::class.java) { Cld3Model.read(ByteArrayInputStream(bytes)) }
        assertTrue("unclear message: ${error.message}", error.message.orEmpty().contains("CLD3"))
    }

    @Test
    fun readsTheRealAsset() {
        val model = Cld3Model.read(ByteArrayInputStream(asset()))
        assertTrue("asset has no languages", model.languageCount > 0)
    }

    @Test
    fun truncatedAssetIsRefused() {
        val bytes = asset()
        assertModelError(bytes.copyOf(bytes.size / 2))
    }

    @Test
    fun trailingBytesAreRefused() {
        assertModelError(asset() + byteArrayOf(0))
    }

    @Test
    fun embeddingThatOverflowsTheFeatureVectorIsRefused() {
        val bytes = asset()
        val offsetAt = embeddingConcatOffset(bytes, 0)
        // Embedding 0 is 16 values wide and starts at 0; 65 would end past the 80-value vector.
        writeU32(bytes, offsetAt, 65)
        val error = assertThrows(IOException::class.java) { Cld3Model.read(ByteArrayInputStream(bytes)) }
        assertTrue("unclear message: ${error.message}", error.message.orEmpty().contains("feature vector"))
    }

    // The header walk needs only the fields in front of the one that is patched.

    private class Cursor(private val data: ByteArray) {
        var position = 0
        fun u16(): Int {
            val value = (data[position].toInt() and 0xFF) or ((data[position + 1].toInt() and 0xFF) shl 8)
            position += 2
            return value
        }
        fun u32(): Int = u16() or (u16() shl 16)
    }

    /** The byte position of embedding [index]'s concat-offset field in a well-formed asset. */
    private fun embeddingConcatOffset(data: ByteArray, index: Int): Int {
        val c = Cursor(data)
        c.u32() // magic
        c.u32() // version
        repeat(c.u32()) { val size = c.u16(); c.position += size } // language strings
        val count = c.u32()
        for (i in 0 until count) {
            val rows = c.u32()
            val cols = c.u32()
            c.u32() // feature spaces
            c.u32() // dim
            c.u32() // domain size
            val offsetAt = c.position
            c.u32() // concat offset
            c.u32() // quantization
            val scales = c.u32()
            c.position += rows * cols
            c.position += scales * 2
            if (i == index) return offsetAt
        }
        error("embedding $index not found")
    }

    private fun writeU32(data: ByteArray, at: Int, value: Int) {
        data[at] = (value and 0xFF).toByte()
        data[at + 1] = ((value ushr 8) and 0xFF).toByte()
        data[at + 2] = ((value ushr 16) and 0xFF).toByte()
        data[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
