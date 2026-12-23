package org.quesel.ml

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Sha256
import org.quesel.core.queselocr.QueselOcrFileCheck
import org.quesel.core.queselocr.QueselOcrManifest
import org.quesel.core.queselocr.QueselOcrManifestEntry
import org.quesel.runSafely

/**
 * Debug/bench-only sideload of a Quesel OCR model drop: `quesel_ocr_import=<dir inside external files>`
 * copies models/, profiles/ and MANIFEST.tsv from that folder into the app's model root on the
 * IO pool, verifying every manifest file's size and SHA-256 through [Sha256] and stamping each
 * installed file the way [ModelStamps] does. A file that does not verify is removed from the
 * model root instead of being installed; the manifest is still copied so the next ready check
 * reports it as missing. Release builds have no import path.
 */
object QueselOcrImport {
    fun run(context: Context, path: String) {
        if (!BuildConfig.TEST_HOOKS) return
        val dir = HookFiles.dir(context, path, "Quesel OCR import") ?: return
        App.io.execute {
            val ok = runSafely { importNow(dir) }
            ok.onFailure {
                if (BuildConfig.DEBUG) Log.w("Quesel", "Quesel OCR import failed: ${it.message}")
            }
        }
    }

    @Synchronized
    private fun importNow(source: File) {
        requireWorker("QueselOcrImport")
        val manifestSource = File(source, QueselOcrManifest.MANIFEST)
        if (!manifestSource.isFile) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "Quesel OCR import rejected: no MANIFEST.tsv")
            return
        }
        val manifest = runSafely { manifestSource.readBytes() }.getOrNull()
        val entries = manifest?.let { runSafely { QueselOcrManifest.parse(it.decodeToString()) }.getOrNull() }
        if (manifest == null || entries == null) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "Quesel OCR import rejected: bad MANIFEST.tsv")
            return
        }
        val target = QueselOcr.modelRoot
        if (!target.mkdirs() && !target.isDirectory) throw IOException("could not create the Quesel OCR model folder")

        var installed = 0
        var missing = 0
        var sizeErrors = 0
        var hashErrors = 0
        var unsafe = 0
        for (entry in entries) {
            val src = QueselOcrManifest.resolve(source, entry.path)
            val dest = QueselOcrManifest.resolve(target, entry.path)
            if (src == null || dest == null) {
                unsafe++
                if (dest != null) removeInstalled(dest)
                continue
            }
            val result = stageVerified(entry, src, dest) { part ->
                ModelStamps.forget(dest)
                replaceModelFile(part, dest)
                ModelStamps.stamp(dest, entry.sha256)
            }
            when (result) {
                QueselOcrFileCheck.OK -> installed++
                QueselOcrFileCheck.MISSING -> { missing++; removeInstalled(dest) }
                QueselOcrFileCheck.SIZE -> { sizeErrors++; removeInstalled(dest) }
                QueselOcrFileCheck.SHA -> { hashErrors++; removeInstalled(dest) }
                QueselOcrFileCheck.UNREADABLE -> { hashErrors++; removeInstalled(dest) }
            }
        }
        // Copy the manifest last: it lists every file the ready check will look for.
        val manifestDest = File(target, QueselOcrManifest.MANIFEST)
        val manifestPart = File.createTempFile("manifest-", ".part", target)
        try {
            manifestPart.writeBytes(manifest)
            replaceModelFile(manifestPart, manifestDest)
        } finally {
            manifestPart.delete()
        }
        QueselOcr.onModelsChanged()
        LocalOcr.invalidate()
        if (BuildConfig.DEBUG) {
            Log.i("Quesel", "Quesel OCR import: $installed installed, ${missing + sizeErrors + hashErrors + unsafe} rejected " +
                "(missing=$missing size=$sizeErrors sha=$hashErrors unsafe=$unsafe)")
        }
    }

    /** Verify the bytes being installed. The external source may change while a drop is copied. */
    internal fun stageVerified(entry: QueselOcrManifestEntry, src: File, dest: File, publish: (File) -> Unit): QueselOcrFileCheck {
        if (!src.isFile) return QueselOcrFileCheck.MISSING
        if (src.length() != entry.size) return QueselOcrFileCheck.SIZE
        val folder = requireNotNull(dest.parentFile)
        folder.mkdirs()
        val part = File.createTempFile("quesel-ocr-", ".part", folder)
        try {
            val input = try { src.inputStream() } catch (e: IOException) { return QueselOcrFileCheck.UNREADABLE }
            input.use { from -> part.outputStream().use { to -> from.copyTo(to) } }
            val result = QueselOcrManifest.verify(entry, part, Sha256::of)
            if (result == QueselOcrFileCheck.OK) publish(part)
            return result
        } finally {
            part.delete()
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

    private fun requireWorker(where: String) {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            "$where must run off the main thread"
        }
    }
}
