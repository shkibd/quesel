package org.quesel.core.ml

/**
 * What an app update leaves on a phone, told from the stamps beside the model files: a stamp
 * holds the checksum the file was checked against when it was stored.
 */
object ModelState {
    /**
     * Whether a model's folder holds files of another version than the [pinned] one (file name to
     * checksum). [stamped] are the files there with their checksums. A download that was stopped
     * halfway has only files of this version, so it is no update.
     */
    fun outdated(stamped: Map<String, String>, pinned: Map<String, String>): Boolean =
        stamped.any { (name, sha) -> !pinned[name].equals(sha.trim(), ignoreCase = true) }

    /**
     * The [installed] models nothing uses: the text recognition packs [ocr] once another engine
     * [reads] the text, and the [runtime] when none of the packs that [needRuntime] is there.
     */
    fun unused(installed: Set<String>, ocr: Set<String>, reads: Boolean, runtime: String, needRuntime: Set<String>): Set<String> = buildSet {
        if (reads) addAll(installed intersect ocr)
        if (runtime in installed && installed.none { it in needRuntime }) add(runtime)
    }
}
