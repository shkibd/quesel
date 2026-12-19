package org.quesel.core.ocr6t

import java.io.File
import java.io.IOException

/** One line of an ocr6t model drop's MANIFEST.tsv: size and SHA-256 in bytes, relative path. */
class Ocr6tManifestEntry(val size: Long, val sha256: String, val path: String)

/** Outcome of checking one model file against its manifest entry. */
enum class Ocr6tFileCheck { OK, MISSING, SIZE, SHA, UNREADABLE }

/**
 * MANIFEST.tsv parsing, path safety and install-state rules for the ocr6t model folder. Pure
 * except for an injected hash function, so the app uses its one SHA-256 helper and the host
 * tests can drive the checks without a model tree.
 */
object Ocr6tManifest {
    /** Manifest file name inside the model root. */
    const val MANIFEST = "MANIFEST.tsv"

    /** Parses `<size>\t<sha256>\t<relative path>` lines; rejects malformed or unsafe entries. */
    fun parse(text: String): List<Ocr6tManifestEntry> {
        val out = ArrayList<Ocr6tManifestEntry>()
        val seen = HashSet<String>()
        for ((index, raw) in text.lineSequence().withIndex()) {
            if (raw.isBlank()) continue
            val parts = raw.split('\t')
            require(parts.size == 3) { "MANIFEST line ${index + 1}: expected 3 tab-separated fields" }
            val size = parts[0].trim().toLongOrNull()
            require(size != null && size >= 0) { "MANIFEST line ${index + 1}: bad size" }
            val sha = parts[1].trim().lowercase()
            require(sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' }) {
                "MANIFEST line ${index + 1}: bad SHA-256"
            }
            val path = parts[2]
            require(safePath(path)) { "MANIFEST line ${index + 1}: unsafe path" }
            require(seen.add(path)) { "MANIFEST line ${index + 1}: duplicate path $path" }
            out.add(Ocr6tManifestEntry(size, sha, path))
        }
        return out
    }

    /** [path] is a plain relative POSIX path with no empty, dot or parent segments. */
    fun safePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) return false
        return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    /** The file [path] names under [root], or null when the path is unsafe or escapes [root]. */
    fun resolve(root: File, path: String): File? {
        if (!safePath(path)) return null
        val canonicalRoot = try {
            root.canonicalFile
        } catch (e: IOException) {
            return null // root unavailable or unresolvable: treat as invalid
        }
        val candidate = File(root, path.replace('/', File.separatorChar))
        val canonical = try {
            candidate.canonicalFile
        } catch (e: IOException) {
            return null // an unreadable path cannot be installed
        }
        val prefix = canonicalRoot.path + File.separator
        return if (canonical.path == canonicalRoot.path || canonical.path.startsWith(prefix)) candidate else null
    }

    /** The download URL for [path] under [baseUrl], rejecting unsafe manifest paths. */
    fun downloadUrl(baseUrl: String, path: String): String {
        require(safePath(path)) { "unsafe manifest path: $path" }
        val base = baseUrl.trimEnd('/')
        require(base.isNotEmpty()) { "empty download base URL" }
        return "$base/$path"
    }

    /**
     * Manifest entries in download order: profiles first, then the files of [requiredDirs],
     * then everything else, preserving manifest order within each group so the engine is
     * usable early if the download is cancelled.
     */
    fun downloadOrder(entries: List<Ocr6tManifestEntry>, requiredDirs: List<String>): List<Ocr6tManifestEntry> {
        val profiles = ArrayList<Ocr6tManifestEntry>()
        val required = ArrayList<Ocr6tManifestEntry>()
        val rest = ArrayList<Ocr6tManifestEntry>()
        for (entry in entries) {
            when {
                entry.path.startsWith("profiles/") -> profiles.add(entry)
                requiredDirs.any { entry.path.startsWith("models/$it/") } -> required.add(entry)
                else -> rest.add(entry)
            }
        }
        return profiles + required + rest
    }

    /**
     * Relative paths from [existing] under the model root that a manifest does not account
     * for: old-drop files, their stamps and their parts. The manifest, the listed files and
     * their `.sha256` stamps and `.part` resumes are kept.
     */
    fun stalePaths(existing: Collection<String>, entries: List<Ocr6tManifestEntry>): List<String> {
        val keep = HashSet<String>()
        keep.add(MANIFEST)
        keep.add("$MANIFEST.part")
        keep.add("$MANIFEST.sha256")
        for (entry in entries) {
            keep.add(entry.path)
            keep.add(entry.path + ".part")
            keep.add(entry.path + ".sha256")
        }
        return existing.filter { it !in keep }
    }

    /** Checks a file's presence, size and SHA-256 against [entry]; [sha256Of] is the host/app's hash. */
    fun verify(entry: Ocr6tManifestEntry, file: File, sha256Of: (File) -> String): Ocr6tFileCheck {
        if (!file.isFile) return Ocr6tFileCheck.MISSING
        if (file.length() != entry.size) return Ocr6tFileCheck.SIZE
        val got = try {
            sha256Of(file)
        } catch (e: Exception) {
            return Ocr6tFileCheck.UNREADABLE // a read failure is a failed verification, never a crash
        }
        return if (got.equals(entry.sha256, ignoreCase = true)) Ocr6tFileCheck.OK else Ocr6tFileCheck.SHA
    }

    /**
     * Required model directories (and the current profile file) that are absent or not installed
     * according to [current]. Optional readers are never listed here: they are reported by a run.
     */
    fun missing(
        root: File,
        entries: List<Ocr6tManifestEntry>,
        profilePath: String,
        requiredDirs: List<String>,
        current: (File, String) -> Boolean,
    ): List<String> {
        val out = ArrayList<String>()
        for (dir in requiredDirs) {
            val prefix = "models/$dir/"
            val files = entries.filter { it.path.startsWith(prefix) }
            val installed = files.isNotEmpty() && files.all { entry ->
                val f = resolve(root, entry.path)
                f != null && current(f, entry.sha256)
            }
            if (!installed) out.add(dir)
        }
        val profile = entries.firstOrNull { it.path == profilePath }
        val profileFile = profile?.let { resolve(root, it.path) }
        if (profile == null || profileFile == null || !current(profileFile, profile.sha256)) out.add(profilePath)
        return out
    }
}
