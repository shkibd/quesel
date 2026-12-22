package org.quesel.core.ocr6t

/** One archive of a model release: [size] and [sha256] of the zip, and the [files] to take from it, all under [folder]. */
class Ocr6tArchive(val name: String, val size: Long, val sha256: String, val folder: String, val files: List<Ocr6tManifestEntry>) {
    /** The name of [file] inside the zip. */
    fun entryName(file: Ocr6tManifestEntry): String = file.path.removePrefix("$folder/")
}

/**
 * The model release a build of the app downloads, as its asset `ocr6t-models.tsv` lists it
 * (written by tools/gen_ocr6t_models.py): the address, then each archive followed by its files.
 */
class Ocr6tRelease private constructor(val baseUrl: String, val archives: List<Ocr6tArchive>) {
    val files: List<Ocr6tManifestEntry> = archives.flatMap { it.files }
    val downloadSize: Long = archives.sumOf { it.size }

    fun url(archive: Ocr6tArchive): String = Ocr6tManifest.downloadUrl(baseUrl, archive.name)

    /** The text of the MANIFEST.tsv that describes the installed files. */
    fun manifest(): String = files.joinToString("") { "${it.size}\t${it.sha256}\t${it.path}\n" }

    companion object {
        /** Rejects anything malformed, like [Ocr6tManifest.parse], which reads the file lines. */
        fun parse(text: String): Ocr6tRelease {
            val lines = text.lines().filter { it.isNotBlank() }
            val base = lines.firstOrNull().orEmpty().split('\t')
            require(base.size == 2 && base[0] == "release" && base[1].startsWith("https://")) { "no release address" }
            val starts = lines.indices.filter { lines[it].startsWith("zip\t") }
            require(starts.firstOrNull() == 1) { "files outside an archive" }
            val archives = starts.mapIndexed { i, at ->
                val zip = lines[at].split('\t')
                require(zip.size == 5) { "line ${at + 1}: expected 5 tab-separated fields" }
                val folder = zip[4]
                // The archive's own size, checksum and name follow the rules of a file line.
                val head = Ocr6tManifest.parse(zip.subList(1, 4).joinToString("\t")).single()
                val files = Ocr6tManifest.parse(lines.subList(at + 1, starts.getOrElse(i + 1) { lines.size }).joinToString("\n"))
                require(files.isNotEmpty() && files.all { it.path.startsWith("$folder/") }) { "${head.path}: files outside $folder" }
                Ocr6tArchive(head.path, head.size, head.sha256, folder, files)
            }
            val all = archives.flatMap { it.files }
            require(all.distinctBy { it.path }.size == all.size) { "a file is in two archives" }
            return Ocr6tRelease(base[1], archives)
        }
    }
}
