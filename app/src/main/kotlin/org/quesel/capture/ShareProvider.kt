package org.quesel.capture

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.quesel.App

/**
 * Serves the image being shared straight from RAM through a pipe: nothing is written to disk.
 * The bytes are dropped 2 minutes after sharing or on the next share.
 */
class ShareProvider : ContentProvider() {
    companion object {
        const val AUTHORITY_SUFFIX = ".share"
        /** The current share: its file name and bytes, swapped together. An older URI gets nothing. */
        @Volatile private var current: Pair<String, ByteArray>? = null
        private val drop = Runnable { current = null }

        fun offer(pkg: String, jpeg: ByteArray): Uri {
            val n = "selection-${java.util.UUID.randomUUID()}.jpg"
            current = n to jpeg
            App.main.removeCallbacks(drop); App.main.postDelayed(drop, 120_000)
            return Uri.parse("content://$pkg$AUTHORITY_SUFFIX/$n")
        }

        private fun current(uri: Uri): ByteArray? = current?.takeIf { it.first == uri.lastPathSegment }?.second
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val data = current(uri) ?: throw java.io.FileNotFoundException("expired")
        val (r, w) = ParcelFileDescriptor.createPipe()
        Thread {
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(w).use { it.write(data) } }
        }.start()
        return r
    }

    override fun query(uri: Uri, projection: Array<out String>?, sel: String?, args: Array<out String>?, sort: String?): Cursor {
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(uri.lastPathSegment ?: "selection.jpg", current(uri)?.size ?: 0))
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
