package org.quesel.ml

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.quesel.App
import org.quesel.R
import org.quesel.Sha256
import org.quesel.core.ocr6t.Ocr6tArchive
import org.quesel.core.ocr6t.Ocr6tManifest
import org.quesel.core.ocr6t.Ocr6tManifestEntry
import org.quesel.core.ocr6t.Ocr6tRelease
import org.quesel.runSafely

/**
 * Downloads the ocr6t model set as one job. The app carries the list of the release's archives
 * and their files ([release]), so nothing the server sends decides what is stored: each archive
 * with a file that is not current is fetched, checked, and unpacked file by file against the
 * list. The installed manifest is written only after every file verified, so a cancelled or
 * failed download never points the engine at partial files.
 */
internal object Ocr6tDownload {
    /** Holds the archive being fetched, inside the model root so that a delete takes it along. */
    private const val INCOMING = ".incoming"

    val release: Ocr6tRelease by lazy {
        Ocr6tRelease.parse(App.instance.assets.open("ocr6t-models.tsv").bufferedReader().use { it.readText() })
    }

    @Volatile private var installedSize: Long? = null

    /** Total bytes of the installed set, or of the download while none has been read. */
    fun cachedSize(): Long = installedSize ?: release.downloadSize

    /** The model root is gone or about to be replaced: the size shown is the download's again. */
    fun forgetSize() { installedSize = null }

    /** The parsed manifest of [root], or null when absent or malformed; updates [cachedSize]. */
    fun manifestEntries(root: File = Ocr6tOcr.modelRoot): List<Ocr6tManifestEntry>? {
        val file = File(root, Ocr6tManifest.MANIFEST)
        if (!file.isFile) return null
        val entries = runSafely { Ocr6tManifest.parse(file.readText()) }.getOrNull() ?: return null
        installedSize = entries.sumOf { it.size }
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
        val root = Ocr6tOcr.modelRoot
        val incoming = File(root, INCOMING)
        if (!incoming.mkdirs() && !incoming.isDirectory) {
            throw IOException(App.instance.getString(R.string.set_ocr6t_folder_failed))
        }
        val total = release.downloadSize
        forgetSize()
        Models.notifyChanged(job.id, 0L, total)
        removeStale(root, release.files)
        var base = 0L
        for (archive in release.archives) {
            if (archive.files.any { !ModelStamps.current(target(root, it), it.sha256) }) {
                val zip = File(incoming, archive.name)
                val file = ModelFile(archive.name, release.url(archive), archive.sha256, archive.size)
                ModelInstaller.fetchFile(job, file, zip) { n -> Models.notifyChanged(job.id, base + n, total) }
                unpack(archive, zip, root)
                ModelStamps.forget(zip)
                zip.delete()
            }
            base += archive.size
        }
        incoming.deleteRecursively()
        // Publish the manifest last: it names every file the ready check looks for.
        val manifest = File(root, Ocr6tManifest.MANIFEST + ".part")
        manifest.writeText(release.manifest())
        replaceModelFile(manifest, File(root, Ocr6tManifest.MANIFEST))
        Ocr6tOcr.onModelsChanged()
        LocalOcr.invalidate()
    }

    /** Stores the files of [archive] that are not current from its verified [zip], each checked against the list. */
    internal fun unpack(archive: Ocr6tArchive, zip: File, root: File) {
        ZipFile(zip).use { z ->
            for (file in archive.files) {
                val dest = target(root, file)
                if (ModelStamps.current(dest, file.sha256)) continue
                if (dest.exists()) {
                    // A file from an older release.
                    ModelStamps.forget(dest)
                    Runtime.unloadAll()
                    dest.setWritable(true)
                    dest.delete()
                }
                dest.parentFile?.mkdirs()
                val part = File(dest.path + ".part")
                val md = MessageDigest.getInstance("SHA-256")
                val entry = z.getEntry(archive.entryName(file))
                    ?: throw IOException(App.instance.getString(R.string.set_ocr6t_bad_archive, archive.name))
                z.getInputStream(entry).use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var left = file.size
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            left -= n
                            if (left < 0) break // longer than listed: the checksum below refuses it
                            out.write(buf, 0, n); md.update(buf, 0, n)
                        }
                    }
                }
                ModelInstaller.store(part, dest, file.sha256, Sha256.hex(md.digest()))
            }
        }
    }

    private fun target(root: File, file: Ocr6tManifestEntry): File = Ocr6tManifest.resolve(root, file.path)
        ?: throw IOException(App.instance.getString(R.string.set_ocr6t_bad_path, file.path))

    /** Removes files and empty directories an older model drop left that the new manifest does not list. */
    private fun removeStale(root: File, entries: List<Ocr6tManifestEntry>) {
        val existing = root.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }
            .filter { !it.startsWith("$INCOMING/") } // an archive to go on with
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
