package org.quesel.ml

import android.content.Context
import android.util.Log
import java.io.File
import org.quesel.BuildConfig
import org.quesel.runSafely

/**
 * Files for the debug/bench test hooks (OCR_DIR, the Quesel OCR probe and import, the A/B probe):
 * each hook reads and writes only inside the app's external files directory.
 */
internal object HookFiles {
    /**
     * The folder [path] names, canonical and strictly inside `getExternalFilesDir(null)`, or null
     * (logged under [tag] in debug builds). A relative path is taken inside that directory, not
     * under the process's working directory (`/`); `..` and symlinks that leave it are rejected.
     */
    fun dir(context: Context, path: String, tag: String): File? {
        val root = context.getExternalFilesDir(null)?.canonicalFile ?: run {
            // Right after an install the external files dir can be unavailable; start again.
            if (BuildConfig.DEBUG) Log.w("Quesel", "$tag rejected: external files dir unavailable, start the app again")
            return null
        }
        val dir = runSafely { File(path).let { if (it.isAbsolute) it else File(root, path) }.canonicalFile }.getOrNull()
        if (dir == null || !inside(root, dir)) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "$tag rejected: not inside ${root.path}")
            return null
        }
        return dir
    }

    /** Whether [file] resolves strictly inside [dir] (a canonical path). */
    fun inside(dir: File, file: File): Boolean =
        runSafely { file.canonicalFile.path.startsWith(dir.path + File.separator) }.getOrDefault(false)

    /** Peak resident set size of this process so far, in KiB; -1 when /proc is unreadable. */
    fun vmHwmKb(): Long = runSafely {
        File("/proc/self/status").useLines { lines -> lines.first { it.startsWith("VmHWM:") } }
            .substringAfter(":").trim().substringBefore(" ").toLong()
    }.getOrDefault(-1)
}
