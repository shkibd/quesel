package org.quesel.core.queselocr

/** One archive of a model release: [size] and [sha256] of the zip, and the [files] to take from it, all under [folder]. */
class QueselOcrArchive(val name: String, val size: Long, val sha256: String, val folder: String, val files: List<QueselOcrManifestEntry>) {
    /** The name of [file] inside the zip. */
    fun entryName(file: QueselOcrManifestEntry): String = file.path.removePrefix("$folder/")
}

/**
 * The model release a build of the app downloads, as its asset `quesel-ocr-models.tsv` lists it
 * (written by tools/gen_quesel_ocr_models.py): the address, then each archive followed by its files.
 */
class QueselOcrRelease private constructor(val baseUrl: String, val archives: List<QueselOcrArchive>) {
    val files: List<QueselOcrManifestEntry> = archives.flatMap { it.files }

    /** The archives of the set itself and of [parts]. */
    fun archives(parts: Set<QueselOcrPart>): List<QueselOcrArchive> =
        archives.filter { a -> QueselOcrPart.entries.none { it.owns(a.folder) && it !in parts } }

    /** The archives of [part] alone, or of the set without its parts for null. */
    fun archivesOf(part: QueselOcrPart?): List<QueselOcrArchive> =
        archives.filter { a -> QueselOcrPart.entries.firstOrNull { it.owns(a.folder) } == part }

    fun url(archive: QueselOcrArchive): String = QueselOcrManifest.downloadUrl(baseUrl, archive.name)

    companion object {
        /** The text of the MANIFEST.tsv that describes the installed [files]. */
        fun manifest(files: List<QueselOcrManifestEntry>): String = files.joinToString("") { "${it.size}\t${it.sha256}\t${it.path}\n" }

        /** Rejects anything malformed, like [QueselOcrManifest.parse], which reads the file lines. */
        fun parse(text: String): QueselOcrRelease {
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
                val head = QueselOcrManifest.parse(zip.subList(1, 4).joinToString("\t")).single()
                val files = QueselOcrManifest.parse(lines.subList(at + 1, starts.getOrElse(i + 1) { lines.size }).joinToString("\n"))
                require(files.isNotEmpty() && files.all { it.path.startsWith("$folder/") }) { "${head.path}: files outside $folder" }
                QueselOcrArchive(head.path, head.size, head.sha256, folder, files)
            }
            val all = archives.flatMap { it.files }
            require(all.distinctBy { it.path }.size == all.size) { "a file is in two archives" }
            return QueselOcrRelease(base[1], archives)
        }
    }
}
