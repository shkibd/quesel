package org.quesel.ml

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Sha256
import org.quesel.core.ml.ModelState
import org.quesel.core.queselocr.QueselOcrArchive
import org.quesel.core.queselocr.QueselOcrManifest
import org.quesel.core.queselocr.QueselOcrManifestEntry
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.core.queselocr.QueselOcrRelease
import org.quesel.core.settings.OcrEngine
import org.quesel.runSafely

/**
 * Downloads the Quesel OCR model set as one job: the set itself and the parts the user wants
 * ([QueselOcrPart]). The app carries the list of the release's archives and their files ([release]),
 * so nothing the server sends decides what is stored: each archive with a file that is not
 * current is fetched, checked, and unpacked file by file against the list. The installed manifest
 * is written only after every file verified, so a cancelled or failed download never points the
 * engine at partial files, and what was there before keeps reading until then.
 *
 * A part has an id of its own, `quesel-ocr:korean`: asking for it adds it to the wanted ones and runs
 * the one job.
 */
internal object QueselOcrDownload {
    /** Holds the archive being fetched, inside the model root so that a delete takes it along. */
    private const val INCOMING = ".incoming"

    val release: QueselOcrRelease by lazy {
        QueselOcrRelease.parse(App.instance.assets.open("quesel-ocr-models.tsv").bufferedReader().use { it.readText() })
    }

    /**
     * Takes over the model folder of the test builds that called this engine ocr6t, so that only
     * the files this release changed are fetched. Its manifest goes first: the set counts as not
     * installed until the next download has completed it.
     */
    fun adoptOldFolder(modelsRoot: File) {
        takeOver(modelsRoot)
        val old = File(modelsRoot, OcrEngine.OLD_QUESEL_OCR)
        if (!old.isDirectory) return
        File(old, QueselOcrManifest.MANIFEST).let { it.setWritable(true); it.delete() }
        // With a new folder already there the rename fails, and [Models.prune] removes the old one.
        old.renameTo(File(modelsRoot, QueselOcr.MODEL_DIR))
    }

    /** The set came whole before it had parts: a phone that has it keeps all of them. */
    private fun takeOver(modelsRoot: File) {
        if (Prefs.ocrParts == null && listOf(QueselOcr.MODEL_DIR, OcrEngine.OLD_QUESEL_OCR).any { File(modelsRoot, it).isDirectory })
            want(QueselOcrPart.entries.toSet())
    }

    /** The parts for the phone's languages and for the scripts Classic was set to read, so that moving on from it loses none. */
    val suggested: Set<QueselOcrPart> get() = QueselOcrPart.suggested(phoneLanguages()) + QueselOcrPart.known(Prefs.ocrScriptSet.map { it.id })

    /** The parts to have: the user's choice, and before one was made what is [suggested]. */
    val wanted: Set<QueselOcrPart> get() = Prefs.ocrParts?.let(QueselOcrPart::known) ?: suggested

    /** Takes effect with the next download. */
    fun want(parts: Set<QueselOcrPart>) = Prefs.put("ocr_parts", parts.mapTo(HashSet()) { it.id })

    fun id(part: QueselOcrPart?): String = if (part == null) QueselOcr.MODEL_DIR else "${QueselOcr.MODEL_DIR}:${part.id}"

    /** The part [id] stands for, or null when it is another model or the set itself. */
    fun part(id: String): QueselOcrPart? =
        if (id.startsWith("${QueselOcr.MODEL_DIR}:")) QueselOcrPart.of(id.substringAfter(':')) else null

    @Volatile private var installedSize: Long? = null

    /** Total bytes of the installed set, or of the download while none is there. */
    fun size(): Long = installedSize ?: downloadSize()

    /** The bytes to download on a phone that has nothing yet: the set with the [parts]. */
    fun downloadSize(parts: Set<QueselOcrPart> = wanted): Long = release.archives(parts).sumOf { it.size }

    /** The model root is gone: the size shown is the download's again. */
    fun forgetSize() { installedSize = null }

    /** The parsed manifest of [root], or null when absent or malformed; updates [size]. */
    fun manifestEntries(root: File = QueselOcr.modelRoot): List<QueselOcrManifestEntry>? {
        val file = File(root, QueselOcrManifest.MANIFEST)
        val entries = if (file.isFile) runSafely { QueselOcrManifest.parse(file.readText()) }.getOrNull() else null
        installedSize = entries?.sumOf { it.size }?.takeIf { it > 0 }
        return entries
    }

    /** Whether the model root holds every file the installed manifest lists. */
    fun installed(): Boolean {
        val root = QueselOcr.modelRoot
        val entries = manifestEntries(root) ?: return false
        if (entries.isEmpty()) return false
        return entries.all { entry ->
            val f = QueselOcrManifest.resolve(root, entry.path) ?: return@all false
            ModelStamps.current(f, entry.sha256)
        }
    }

    /** Whether the files here are of another release than the one this app downloads. */
    fun outdated(): Boolean = ModelState.outdated(
        ModelUpdates.stamps(QueselOcr.modelRoot).filterKeys { !it.startsWith("$INCOMING/") },
        release.files.associate { it.path to it.sha256 })

    private fun missing(archives: List<QueselOcrArchive>, root: File = QueselOcr.modelRoot) =
        archives.filter { a -> a.files.any { !ModelStamps.current(target(root, it), it.sha256) } }

    /** The bytes a download would fetch now: archives whose files are all here are left out. */
    fun missingSize(parts: Set<QueselOcrPart> = wanted): Long = missing(release.archives(parts)).sumOf { it.size }

    /** The bytes still to fetch for [part] alone, or for the set without parts. */
    fun missingSize(part: QueselOcrPart?): Long = missing(release.archivesOf(part)).sumOf { it.size }

    /** Whether every file of [part] is here. */
    fun installed(part: QueselOcrPart): Boolean = missing(release.archivesOf(part)).isEmpty()

    fun installedParts(): Set<QueselOcrPart> = QueselOcrPart.entries.filterTo(LinkedHashSet(), ::installed)

    /** Downloads the model set for [job]'s registered Quesel OCR job; the caller has registered it. */
    fun download(job: ModelInstaller.Job) {
        val root = QueselOcr.modelRoot
        val incoming = File(root, INCOMING)
        if (!incoming.mkdirs() && !incoming.isDirectory) {
            throw IOException(App.instance.getString(R.string.set_quesel_ocr_folder_failed))
        }
        if (Prefs.ocrParts == null) want(wanted) // a later change of the phone's language is no wish to download
        removeStale(root, release.files)
        var done = 0L
        val fetched = HashSet<String>()
        while (true) {
            // Looked at anew each time: another part may be asked for while this one is coming in.
            val todo = missing(release.archives(wanted), root)
            val total = done + todo.sumOf { it.size }
            if (total > 0) Models.notifyChanged(job.id, done, total)
            val archive = todo.firstOrNull() ?: break
            val zip = File(incoming, archive.name)
            if (!fetched.add(archive.name)) throw IOException(App.instance.getString(R.string.set_quesel_ocr_bad_archive, archive.name))
            val file = ModelFile(archive.name, release.url(archive), archive.sha256, archive.size)
            ModelInstaller.fetchFile(job, file, zip) { n -> Models.notifyChanged(job.id, done + n, total) }
            unpack(archive, zip, root)
            ModelStamps.forget(zip)
            zip.delete()
            done += archive.size
        }
        incoming.deleteRecursively()
        // Publish the manifest last: it names every file the ready check looks for.
        val files = release.archives(wanted).flatMap { it.files }
        val manifest = File(root, QueselOcrManifest.MANIFEST + ".part")
        manifest.writeText(QueselOcrRelease.manifest(files))
        replaceModelFile(manifest, File(root, QueselOcrManifest.MANIFEST))
        removeStale(root, files) // the parts that are not wanted any more
        QueselOcr.onModelsChanged()
        LocalOcr.invalidate()
    }

    /** Stores the files of [archive] that are not current from its verified [zip], each checked against the list. */
    internal fun unpack(archive: QueselOcrArchive, zip: File, root: File) {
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
                    ?: throw IOException(App.instance.getString(R.string.set_quesel_ocr_bad_archive, archive.name))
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

    private fun target(root: File, file: QueselOcrManifestEntry): File = QueselOcrManifest.resolve(root, file.path)
        ?: throw IOException(App.instance.getString(R.string.set_quesel_ocr_bad_path, file.path))

    /** Removes files and empty directories an older model drop left that the new manifest does not list. */
    private fun removeStale(root: File, entries: List<QueselOcrManifestEntry>) {
        val existing = root.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }
            .filter { !it.startsWith("$INCOMING/") } // an archive to go on with
            .toList()
        val stale = QueselOcrManifest.stalePaths(existing, entries)
        if (stale.isEmpty()) return
        Runtime.unloadAll()
        for (rel in stale) {
            val file = QueselOcrManifest.resolve(root, rel) ?: continue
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
