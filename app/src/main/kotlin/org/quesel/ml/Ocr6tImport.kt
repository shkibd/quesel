package org.quesel.ml

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Sha256
import org.quesel.core.ocr6t.Ocr6tFileCheck
import org.quesel.core.ocr6t.Ocr6tManifest
import org.quesel.core.ocr6t.Ocr6tManifestEntry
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

    @Synchronized
    private fun importNow(source: File) {
        requireWorker("Ocr6tImport")
        val manifestSource = File(source, Ocr6tManifest.MANIFEST)
        if (!manifestSource.isFile) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T import rejected: no MANIFEST.tsv")
            return
        }
        val manifest = runSafely { manifestSource.readBytes() }.getOrNull()
        val entries = manifest?.let { runSafely { Ocr6tManifest.parse(it.decodeToString()) }.getOrNull() }
        if (manifest == null || entries == null) {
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
            val result = stageVerified(entry, src, dest) { part ->
                ModelStamps.forget(dest)
                replaceModelFile(part, dest)
                ModelStamps.stamp(dest, entry.sha256)
            }
            when (result) {
                Ocr6tFileCheck.OK -> installed++
                Ocr6tFileCheck.MISSING -> { missing++; removeInstalled(dest) }
                Ocr6tFileCheck.SIZE -> { sizeErrors++; removeInstalled(dest) }
                Ocr6tFileCheck.SHA -> { hashErrors++; removeInstalled(dest) }
                Ocr6tFileCheck.UNREADABLE -> { hashErrors++; removeInstalled(dest) }
            }
        }
        // Copy the manifest last: it lists every file the ready check will look for.
        val manifestDest = File(target, Ocr6tManifest.MANIFEST)
        val manifestPart = File.createTempFile("manifest-", ".part", target)
        try {
            manifestPart.writeBytes(manifest)
            replaceModelFile(manifestPart, manifestDest)
        } finally {
            manifestPart.delete()
        }
        Ocr6tOcr.onModelsChanged()
        LocalOcr.invalidate()
        if (BuildConfig.DEBUG) {
            Log.i("Quesel", "OCR6T import: $installed installed, ${missing + sizeErrors + hashErrors + unsafe} rejected " +
                "(missing=$missing size=$sizeErrors sha=$hashErrors unsafe=$unsafe)")
        }
    }

    /** Verify the bytes being installed. The external source may change while a drop is copied. */
    internal fun stageVerified(entry: Ocr6tManifestEntry, src: File, dest: File, publish: (File) -> Unit): Ocr6tFileCheck {
        if (!src.isFile) return Ocr6tFileCheck.MISSING
        if (src.length() != entry.size) return Ocr6tFileCheck.SIZE
        val folder = requireNotNull(dest.parentFile)
        folder.mkdirs()
        val part = File.createTempFile("ocr6t-", ".part", folder)
        try {
            val input = try { src.inputStream() } catch (e: IOException) { return Ocr6tFileCheck.UNREADABLE }
            input.use { from -> part.outputStream().use { to -> from.copyTo(to) } }
            val result = Ocr6tManifest.verify(entry, part, Sha256::of)
            if (result == Ocr6tFileCheck.OK) publish(part)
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
