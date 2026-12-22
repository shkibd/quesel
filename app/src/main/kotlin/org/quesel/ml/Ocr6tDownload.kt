package org.quesel.ml

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.R
import org.quesel.Sha256
import org.quesel.core.net.Feature
import org.quesel.core.ocr6t.Ocr6tBridge
import org.quesel.core.ocr6t.Ocr6tManifest
import org.quesel.core.ocr6t.Ocr6tManifestEntry
import org.quesel.net.Net
import org.quesel.runSafely

/**
 * Downloads the ocr6t model set as one job: the pinned MANIFEST.tsv first, then every listed
 * file whose installed copy is not current. The manifest is published only after every file
 * verified, so a cancelled or failed download never points the engine at partial files. The
 * base URL (one fixed revision of the model host) and the manifest SHA-256 are build constants.
 */
internal object Ocr6tDownload {
    // A manifest is a few KB of text; this bounds a hostile or broken server that answers with endless HTML.
    private const val MANIFEST_LIMIT = 4L shl 20

    /** A download is offered only when this build configures a base URL. */
    val enabled: Boolean get() = BuildConfig.OCR6T_BASE_URL.isNotEmpty()

    @Volatile private var cachedSize = BuildConfig.OCR6T_SET_BYTES

    /** Total bytes of the installed set, or of the one this build downloads while none has been read. */
    fun cachedSize(): Long = cachedSize

    /** The model root is gone or about to be replaced: the size shown is the download's again. */
    fun forgetSize() { cachedSize = BuildConfig.OCR6T_SET_BYTES }

    /** The parsed manifest of [root], or null when absent or malformed; updates [cachedSize]. */
    fun manifestEntries(root: File = Ocr6tOcr.modelRoot): List<Ocr6tManifestEntry>? {
        val file = File(root, Ocr6tManifest.MANIFEST)
        if (!file.isFile) return null
        val entries = runSafely { Ocr6tManifest.parse(file.readText()) }.getOrNull() ?: return null
        cachedSize = entries.sumOf { it.size }
        return entries
    }

    /** Whether the model root holds every file the installed manifest lists. */
    fun installed(): Boolean {
        val root = Ocr6tOcr.modelRoot
        val entries = manifestEntries(root) ?: return false
        if (entries.isEmpty()) return false
        return entries.all { entry ->
            val f = Ocr6tManifest.resolve(root, entry.path) ?: return@all false
            ModelStamps.current(f, entry.sha256)
        }
    }

    /** Downloads the model set for [job]'s registered ocr6t job; the caller has registered it. */
    fun download(job: ModelInstaller.Job) {
        if (!enabled) throw IOException(App.instance.getString(R.string.set_ocr6t_no_download))
        val pinnedManifestSha = BuildConfig.OCR6T_MANIFEST_SHA256
        if (pinnedManifestSha.isEmpty()) {
            throw SecurityException(App.instance.getString(R.string.ml_checksum_mismatch, Ocr6tManifest.MANIFEST))
        }
        val root = Ocr6tOcr.modelRoot
        if (!root.mkdirs() && !root.isDirectory) {
            throw IOException(App.instance.getString(R.string.set_ocr6t_folder_failed))
        }
        val manifestPart = File(root, Ocr6tManifest.MANIFEST + ".part")
        val entries = try {
            val got = fetchManifest(job, manifestPart)
            if (!got.equals(pinnedManifestSha, ignoreCase = true)) {
                throw SecurityException(App.instance.getString(R.string.ml_checksum_mismatch, Ocr6tManifest.MANIFEST))
            }
            val parsed = try {
                Ocr6tManifest.parse(manifestPart.readText())
            } catch (e: IllegalArgumentException) {
                throw IOException(App.instance.getString(R.string.set_ocr6t_bad_manifest), e)
            }
            if (parsed.isEmpty()) throw IOException(App.instance.getString(R.string.set_ocr6t_bad_manifest))
            parsed
        } catch (e: Exception) {
            manifestPart.delete()
            throw e
        }
        val total = entries.sumOf { it.size }
        cachedSize = total
        if (total > 0) Models.notifyChanged(job.id, 0L, total)
        removeStale(root, entries)
        var base = 0L
        for (entry in Ocr6tManifest.downloadOrder(entries, Ocr6tBridge.REQUIRED_MODEL_DIRS)) {
            val dest = Ocr6tManifest.resolve(root, entry.path)
                ?: throw IOException(App.instance.getString(R.string.set_ocr6t_bad_path, entry.path))
            if (!ModelStamps.current(dest, entry.sha256)) {
                if (dest.exists()) {
                    // A file from an older manifest: replaced, not resumed.
                    ModelStamps.forget(dest)
                    Runtime.unloadAll()
                    dest.setWritable(true)
                    dest.delete()
                    File(dest.path + ".part").delete()
                }
                val file = ModelFile(
                    entry.path,
                    Ocr6tManifest.downloadUrl(BuildConfig.OCR6T_BASE_URL, entry.path),
                    entry.sha256,
                    entry.size,
                )
                ModelInstaller.fetchFile(job, file, dest) { n -> Models.notifyChanged(job.id, base + n, total) }
            }
            base += entry.size
        }
        // Publish the manifest last: it names every file the ready check looks for.
        replaceModelFile(manifestPart, File(root, Ocr6tManifest.MANIFEST))
        Ocr6tOcr.onModelsChanged()
        LocalOcr.invalidate()
    }

    /** Fetches MANIFEST.tsv into [part], following HTTPS redirects, and returns its SHA-256. */
    private fun fetchManifest(job: ModelInstaller.Job, part: File): String {
        val parent = part.parentFile ?: throw IOException(App.instance.getString(R.string.ml_no_parent_dir, part.path))
        parent.mkdirs()
        if (part.exists()) {
            part.setWritable(true)
            part.delete()
        }
        val md = MessageDigest.getInstance("SHA-256")
        var url = Ocr6tManifest.downloadUrl(BuildConfig.OCR6T_BASE_URL, Ocr6tManifest.MANIFEST)
        var stored = false
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, url)
            c.readTimeout = 60_000
            if (!ModelInstaller.register(job, c)) throw ModelInstaller.cancelledNow()
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    url = ModelInstaller.redirectTarget(url, c.getHeaderField("Location"))
                    continue
                }
                if (code != 200) {
                    throw IOException(App.instance.getString(R.string.ml_http_for_file, code, Ocr6tManifest.MANIFEST))
                }
                c.inputStream.use { input ->
                    FileOutputStream(part, false).use { out ->
                        try {
                            ModelInstaller.pump(
                                input, out, md, 0, MANIFEST_LIMIT, job.id, Ocr6tManifest.MANIFEST,
                                64 shl 10, countReceived = true, progress = {},
                            )
                        } catch (e: ModelInstaller.PinnedSizeException) {
                            part.delete()
                            throw e
                        }
                    }
                }
                stored = true
                break
            } finally {
                ModelInstaller.unregister(job, c)
                c.disconnect()
            }
        }
        if (!stored) throw IOException(App.instance.getString(R.string.ml_no_usable_response, Ocr6tManifest.MANIFEST))
        return Sha256.hex(md.digest())
    }

    /** Removes files and empty directories an older model drop left that the new manifest does not list. */
    private fun removeStale(root: File, entries: List<Ocr6tManifestEntry>) {
        val existing = root.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }
            .toList()
        val stale = Ocr6tManifest.stalePaths(existing, entries)
        if (stale.isEmpty()) return
        Runtime.unloadAll()
        for (rel in stale) {
            val file = Ocr6tManifest.resolve(root, rel) ?: continue
            ModelStamps.forget(file)
            file.setWritable(true)
            file.delete()
        }
        root.walkBottomUp().filter { it != root && it.isDirectory }.forEach { dir ->
            if (dir.listFiles()?.isEmpty() == true) dir.delete()
        }
    }
}

/** Replaces [dest] with the verified [part], falling back to a copy where Files.move cannot. */
internal fun replaceModelFile(part: File, dest: File) {
    if (dest.exists()) dest.setWritable(true)
    try {
        Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (e: IOException) {
        // Files.move can fail on some Android storage; a plain copy in the same directory finishes the job.
        part.copyTo(dest, overwrite = true)
        part.delete()
    }
}
