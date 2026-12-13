package org.quesel.history

import org.quesel.core.history.HistorySeal
import org.quesel.core.io.replaceDurably
import java.io.File
import java.io.IOException

/**
 * The history's thumbnails, `thumbs/<id>.jpg`, one sealed JPEG each ([HistorySeal]). Plain ones
 * from before encryption are sealed by [sealAll]. Used by [SealedHistory] on [HistoryStore]'s
 * queue, except [read].
 */
internal class SealedThumbs(private val root: File) {
    val dir = File(root, "thumbs")
    /** Present once no plain thumbnail from before encryption is left; new ones are always sealed. */
    private val marker = File(root, "thumbs.sealed")

    /** Through a temporary file, so a crash cannot leave half a picture under the entry's name. */
    fun write(name: String, jpeg: ByteArray, seal: HistorySeal): Boolean = try {
        dir.mkdirs(); File(dir, name).replaceDurably(seal.sealFile(name, jpeg)); true
    } catch (_: IOException) { false }

    /**
     * The JPEG bytes of thumbnail [name], or null (missing, locked, changed on disk). Called from
     * outside the queue (the list's decoder): it only reads, and leaves a lost key to the queue.
     */
    fun read(name: String): ByteArray? {
        val bytes = try { File(dir, name).takeIf(File::isFile)?.readBytes() } catch (_: IOException) { null } ?: return null
        if (!HistorySeal.isSealedFile(bytes)) return bytes // from before encryption, sealed at the next read
        return (HistoryKey.get(create = false) as? HistoryKey.State.Ready)?.seal?.openFile(name, bytes)
    }

    /** Whether plain thumbnails may be left; the marker saves opening each file on every cold read. */
    fun needsSealing() = !marker.exists()

    /**
     * Seals plain thumbnails from before encryption, through a temporary file so a crash cannot
     * leave half of one. Only each file's first bytes are read to tell, so this is cheap when
     * everything is sealed already; a failure leaves the file plain for the next read.
     */
    fun sealAll(seal: HistorySeal) {
        var allSealed = true
        dir.listFiles()?.forEach { f ->
            // A temporary file a crash left behind is not a thumbnail: it goes, it is not sealed.
            if (f.name.endsWith(".tmp")) { f.delete(); return@forEach }
            try {
                if (isSealed(f)) return@forEach
                f.replaceDurably(seal.sealFile(f.name, f.readBytes()))
            } catch (_: IOException) { allSealed = false /* stays plain until the next read retries it */ }
        }
        if (allSealed) try { root.mkdirs(); marker.createNewFile() } catch (_: IOException) { /* scanned again next time */ }
    }

    /** The key is gone: a thumbnail it sealed, or one that cannot even be read, is of no use. */
    fun dropSealed() {
        dir.listFiles()?.forEach { f -> if (try { isSealed(f) } catch (_: IOException) { true }) f.delete() }
    }

    /** Deletes every thumbnail and the marker; true when no thumbnail is left (false when the folder cannot be listed). */
    fun wipe(): Boolean {
        val gone = if (!dir.exists()) true else dir.listFiles()?.map { it.delete() }?.all { it } ?: false
        marker.delete()
        return gone
    }

    private fun isSealed(f: File): Boolean {
        val head = ByteArray(HistorySeal.FILE_MAGIC_SIZE)
        val n = f.inputStream().use { it.read(head) }
        return n == head.size && HistorySeal.isSealedFile(head)
    }
}
