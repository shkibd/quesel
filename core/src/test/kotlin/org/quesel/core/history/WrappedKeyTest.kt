package org.quesel.core.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedKeyTest {
    private val nonce = ByteArray(12) { (it + 1).toByte() }
    private val wrapped = ByteArray(48) { (100 + it).toByte() }

    @Test
    fun anEncodedFileIsReadAfterItsHeader() {
        val file = WrappedKey.encode(nonce, wrapped)
        assertEquals(64, file.size)
        val layout = WrappedKey.layout(file)
        assertTrue(layout is WrappedKey.Layout.Readable)
        val at = (layout as WrappedKey.Layout.Readable).at
        assertEquals(nonce.toList(), file.copyOfRange(at, at + 12).toList())
        assertEquals(wrapped.toList(), file.copyOfRange(at + 12, file.size).toList())
    }

    @Test
    fun aFileFromBeforeTheHeaderIsReadFromItsStart() {
        val legacy = nonce + wrapped
        val layout = WrappedKey.layout(legacy)
        assertEquals(0, (layout as WrappedKey.Layout.Readable).at)
    }

    @Test
    fun aNewerVersionIsNotDamaged() {
        val newer = WrappedKey.encode(nonce, wrapped).also { it[3] = 2 }
        assertSame(WrappedKey.Layout.Newer, WrappedKey.layout(newer))
        assertSame(WrappedKey.Layout.Newer, WrappedKey.layout(newer.copyOf(80)))
        assertSame("unsigned version", WrappedKey.Layout.Newer, WrappedKey.layout(newer.copyOf().also { it[3] = 0x80.toByte() }))
    }

    @Test
    fun cutOffOrGarbledFilesAreDamaged() {
        val file = WrappedKey.encode(nonce, wrapped)
        for (n in listOf(0, 3, 11, 12, 59, 63)) assertSame("size $n", WrappedKey.Layout.Damaged, WrappedKey.layout(file.copyOf(n)))
        assertSame(WrappedKey.Layout.Damaged, WrappedKey.layout(file + 0))
        // Version 0 or a wrong letter is not a newer format.
        assertSame(WrappedKey.Layout.Damaged, WrappedKey.layout(file.copyOf().also { it[3] = 0 }))
        assertSame(WrappedKey.Layout.Damaged, WrappedKey.layout(file.copyOf().also { it[1] = 'X'.code.toByte() }))
    }

    @Test
    fun wrongSizesAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { WrappedKey.encode(ByteArray(16), wrapped) }
        assertThrows(IllegalArgumentException::class.java) { WrappedKey.encode(nonce, ByteArray(32)) }
    }
}
