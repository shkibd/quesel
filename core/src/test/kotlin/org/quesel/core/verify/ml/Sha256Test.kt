package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

/**
 * The app's new `org.quesel.Sha256` helper (Sha256.kt), copied verbatim into the test because
 * `core` cannot depend on the app module. It replaced four hand-written digests; a digest that
 * differs from the old `"%02x".format` output would make every download fail its pin.
 */
class Sha256Test {
    @get:Rule val tmp = TemporaryFolder()

    // ---- copied from app/src/main/kotlin/org/quesel/Sha256.kt ----
    private object Sha256 {
        private const val HEX = "0123456789abcdef"

        fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xff
                append(HEX[v ushr 4]); append(HEX[v and 0x0f])
            }
        }

        fun of(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun of(vararg parts: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            for (p in parts) md.update(p)
            return hex(md.digest())
        }

        fun of(input: java.io.InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            update(md, input)
            return hex(md.digest())
        }

        fun of(file: File): String = file.inputStream().use { of(it) }

        fun update(md: MessageDigest, input: java.io.InputStream): Long {
            val buf = ByteArray(1 shl 16)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) return total
                md.update(buf, 0, n)
                total += n
            }
        }
    }

    /** The implementation this helper replaced (a copy of the old NcnnLat/Models digest). */
    private fun oldDigest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun knownVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.of(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.of("abc".toByteArray()))
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.of("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".toByteArray()))
    }

    @Test
    fun hexIsLowercaseWithTwoDigitsPerByte() {
        // -1 and -128 are the sign-extension traps the old "%02x".format code had to handle.
        assertEquals("000fff80", Sha256.hex(byteArrayOf(0, 15, -1, -128)))
    }

    @Test
    fun hexMatchesTheOldFormatterForEveryByteValue() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(all.joinToString("") { "%02x".format(it) }, Sha256.hex(all))
        assertEquals(oldDigest(all), Sha256.of(all))
    }

    @Test
    fun varargPartsEqualTheConcatenatedDigest() {
        val a = ByteArray(700) { (it * 31).toByte() }
        val b = ByteArray(1) { 7 }
        val c = ByteArray(0)
        assertEquals(Sha256.of(a + b + c), Sha256.of(a, b, c))
        assertEquals(Sha256.of(a + b + c), Sha256.of(a + b, c))
    }

    @Test
    fun fileStreamAndByteArrayAgree() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val f = tmp.newFile("blob.bin").apply { writeBytes(bytes) }
        assertEquals(Sha256.of(bytes), Sha256.of(f))
        assertEquals(Sha256.of(bytes), Sha256.of(ByteArrayInputStream(bytes)))
    }

    @Test
    fun updateReportsTheBytesReadAndDoesNotCloseTheStream() {
        val bytes = ByteArray(1234) { it.toByte() }
        val input = ByteArrayInputStream(bytes)
        val md = MessageDigest.getInstance("SHA-256")
        assertEquals(bytes.size.toLong(), Sha256.update(md, input))
        assertEquals(Sha256.of(bytes), Sha256.hex(md.digest()))
        // The helper promises not to close the caller's stream: it can still be read.
        assertEquals(-1, input.read())
    }
}
