package org.quesel.core.io

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Replaces this file with [bytes] so that a crash or a power cut leaves either the old contents or
 * the new ones, never an empty or cut-off file: they are written to `<name>.tmp` next to it,
 * flushed to the storage, then renamed over it (a rename replaces the file in one step). Throws
 * [IOException]; the temporary file is removed when anything fails.
 */
fun File.replaceDurably(bytes: ByteArray) {
    val tmp = File(path + ".tmp")
    try {
        FileOutputStream(tmp).use { out -> out.write(bytes); out.fd.sync() }
        if (!tmp.renameTo(this)) throw IOException("cannot replace $name")
    } catch (e: IOException) {
        tmp.delete()
        throw e
    }
}
