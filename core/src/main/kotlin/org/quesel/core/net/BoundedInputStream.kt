package org.quesel.core.net

import java.io.InputStream

/**
 * Reads at most [limit] bytes from [input]. Once the limit is spent every read reports end of
 * stream, so a server cannot make a range fetch read past the compressed size the ZIP declares.
 */
class BoundedInputStream(private val input: InputStream, private val limit: Long) : InputStream() {
    private var left = limit

    override fun read(): Int {
        if (left <= 0) return -1
        val b = input.read()
        if (b >= 0) left--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (left <= 0) return -1
        val n = input.read(b, off, minOf(len.toLong(), left).toInt())
        if (n > 0) left -= n
        return n
    }

    override fun available(): Int = minOf(input.available().toLong(), left).toInt()

    override fun close() = input.close()
}
