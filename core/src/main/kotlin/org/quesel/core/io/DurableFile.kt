package org.quesel.core.io

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Replaces this file with [bytes] so that a crash or a power cut leaves either the old contents or
 * the new ones, never an empty or cut-off file: they are written to `<name>.tmp` next to it,
 * flushed to the storage, then renamed over it (a rename replaces the file in one step), and the
 * directory is flushed too: on ext4 and f2fs the rename itself survives a power cut only once its
 * directory is. Throws [IOException]; the temporary file is removed when anything fails.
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
    absoluteFile.parentFile?.syncDirectory()
}

/**
 * Flushes this directory's entries (a rename into it) to the storage. False where the file system
 * refuses to sync a directory: the new contents are in place already, only the power-cut
 * guarantee for the rename is weaker there, so that is not an error for the caller.
 */
fun File.syncDirectory(): Boolean = try {
    FileChannel.open(toPath(), StandardOpenOption.READ).use { it.force(true) }
    true
} catch (_: IOException) {
    false // expected on file systems that cannot open or sync a directory
}
