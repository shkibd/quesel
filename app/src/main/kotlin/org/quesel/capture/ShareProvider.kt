package org.quesel.capture

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.quesel.App

/** Serves the image being shared straight from RAM through a pipe: nothing is written to disk. */
class ShareProvider : ContentProvider() {
    companion object {
        const val AUTHORITY_SUFFIX = ".share"
        private val lock = Any()
        private const val LIFETIME_MS = 120_000L
        /** The current share: its file name, bytes and expiry (elapsed time). An older URI gets nothing. */
        private class Share(val name: String, val bytes: ByteArray, val until: Long)
        @Volatile private var current: Share? = null
        /** Pending expiry timer; captures only the id, never the Share, and is cancelled on replacement. */
        private var expiry: Runnable? = null
        private fun cancelExpiryLocked() { expiry?.let { App.main.removeCallbacks(it) }; expiry = null }
        fun offer(pkg: String, jpeg: ByteArray): Uri = synchronized(lock) {
            cancelExpiryLocked()
            val id = "selection-${java.util.UUID.randomUUID()}.jpg"
            current = Share(id, jpeg, android.os.SystemClock.elapsedRealtime() + LIFETIME_MS)
            // Frees this share's bytes; the deadline checked on each read also ends it, as a delay can run late.
            val timer = Runnable { synchronized(lock) { if (current?.name == id) { current = null; expiry = null } } }
            expiry = timer
            App.main.postDelayed(timer, LIFETIME_MS)
            Uri.parse("content://$pkg$AUTHORITY_SUFFIX/$id")
        }
        /** Drops [uri]'s bytes while it is the current offer: a failed or superseded share must not stay readable. */
        fun release(uri: Uri) = synchronized(lock) {
            if (current?.name == uri.lastPathSegment) { current = null; cancelExpiryLocked() }
        }
        /** Drops the current share and its timer (screen off, lock, memory trim). */
        fun clear() = synchronized(lock) { current = null; cancelExpiryLocked() }
        private fun current(uri: Uri): ByteArray? = current
            ?.takeIf { it.name == uri.lastPathSegment && android.os.SystemClock.elapsedRealtime() < it.until }?.bytes
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        // A shared image is read-only: a caller asking for write access gets an error, not a pipe.
        if (mode != "r") throw SecurityException("Read-only provider")
        val data = current(uri) ?: throw java.io.FileNotFoundException("expired")
        // The write has its own bounded pool and gives up after 30 s without progress.
        return SharePipe.open(data)
    }
    override fun query(uri: Uri, projection: Array<out String>?, sel: String?, args: Array<out String>?, sort: String?): Cursor {
        // A receiving app asks for the columns it needs; answer in its order, null for unknown ones.
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        // An expired or unknown URI has no metadata: an empty cursor, not an exception. query() has
        // no FileNotFoundException in its contract; openFile keeps throwing it for expiry.
        val data = current(uri) ?: return MatrixCursor(columns)
        val values = arrayOfNulls<Any>(columns.size)
        for (i in columns.indices) values[i] = when (val column = columns[i]) {
            OpenableColumns.DISPLAY_NAME -> uri.lastPathSegment ?: "selection.jpg"
            OpenableColumns.SIZE -> data.size.toLong()
            MediaStore.MediaColumns.MIME_TYPE -> "image/jpeg"
            else -> null
        }
        val c = MatrixCursor(columns)
        c.addRow(values)
        return c
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
