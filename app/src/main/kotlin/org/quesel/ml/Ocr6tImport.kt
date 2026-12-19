package org.quesel.ml

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Sha256
import org.quesel.core.ocr6t.Ocr6tFileCheck
import org.quesel.core.ocr6t.Ocr6tManifest
import org.quesel.runSafely

/**
 * Debug/bench-only sideload of an ocr6t model drop: `ocr6t_import=<dir inside external files>`
 * copies models/, profiles/ and MANIFEST.tsv from that folder into the app's model root on the
 * IO pool, verifying every manifest file's size and SHA-256 through [Sha256] and stamping each
 * installed file the way [ModelStamps] does. A file that does not verify is removed from the
 * model root instead of being installed; the manifest is still copied so the next ready check
 * reports it as missing. Release builds have no import path.
 */
object Ocr6tImport {
    fun run(context: Context, path: String) {
        if (!BuildConfig.TEST_HOOKS) return
        val dir = HookFiles.dir(context, path, "OCR6T import") ?: return
        App.io.execute {
            val ok = runSafely { importNow(dir) }
            ok.onFailure {
                if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T import failed: ${it.message}")
            }
        }
    }

    private fun importNow(source: File) {
        requireWorker("Ocr6tImport")
        val manifestSource = File(source, "MANIFEST.tsv")
        if (!manifestSource.isFile) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T import rejected: no MANIFEST.tsv")
            return
        }
        val entries = runSafely { Ocr6tManifest.parse(manifestSource.readText()) }.getOrNull()
        if (entries == null) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T import rejected: bad MANIFEST.tsv")
            return
        }
        val target = Ocr6tOcr.modelRoot
        if (!target.mkdirs() && !target.isDirectory) throw IOException("could not create the ocr6t model folder")

        var installed = 0
        var missing = 0
        var sizeErrors = 0
        var hashErrors = 0
        var unsafe = 0
        for (entry in entries) {
            val src = Ocr6tManifest.resolve(source, entry.path)
            val dest = Ocr6tManifest.resolve(target, entry.path)
            if (src == null || dest == null) {
                unsafe++
                if (dest != null) removeInstalled(dest)
                continue
            }
            when (Ocr6tManifest.verify(entry, src, { f -> Sha256.of(f) })) {
                Ocr6tFileCheck.OK -> {
                    dest.parentFile?.mkdirs()
                    val part = File(dest.path + ".part")
                    src.copyTo(part, overwrite = true)
                    if (dest.exists()) {
                        dest.setWritable(true)
                        if (!dest.delete()) throw IOException("could not replace ${entry.path}")
                    }
                    moveReplacing(part, dest)
                    ModelStamps.stamp(dest, entry.sha256)
                    installed++
                }
                Ocr6tFileCheck.MISSING -> { missing++; removeInstalled(dest) }
                Ocr6tFileCheck.SIZE -> { sizeErrors++; removeInstalled(dest) }
                Ocr6tFileCheck.SHA -> { hashErrors++; removeInstalled(dest) }
                Ocr6tFileCheck.UNREADABLE -> { hashErrors++; removeInstalled(dest) }
            }
        }
        // Copy the manifest last: it lists every file the ready check will look for.
        val manifestDest = File(target, "MANIFEST.tsv")
        val manifestPart = File(target, "MANIFEST.tsv.part")
        manifestSource.copyTo(manifestPart, overwrite = true)
        moveReplacing(manifestPart, manifestDest)
        Ocr6tOcr.onModelsChanged()
        LocalOcr.invalidate()
        if (BuildConfig.DEBUG) {
            Log.i("Quesel", "OCR6T import: $installed installed, ${missing + sizeErrors + hashErrors + unsafe} rejected " +
                "(missing=$missing size=$sizeErrors sha=$hashErrors unsafe=$unsafe)")
        }
    }

    /** A rejected file is not installed: drop any previous copy and its stamp too. */
    private fun removeInstalled(dest: File) {
        ModelStamps.forget(dest)
        if (dest.exists()) {
            dest.setWritable(true)
            dest.delete()
        }
        val stamp = File(dest.path + ".sha256")
        if (stamp.exists()) stamp.delete()
        File(dest.path + ".part").delete()
    }

    private fun moveReplacing(part: File, dest: File) {
        if (dest.exists()) dest.setWritable(true)
        try {
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            // Files.move can fail on some Android storage; a plain copy in the same directory
            // finishes the job.
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
    }

    private fun requireWorker(where: String) {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            "$where must run off the main thread"
        }
    }
}
