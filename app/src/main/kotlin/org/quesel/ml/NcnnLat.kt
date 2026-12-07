package org.quesel.ml

import android.util.Log
import org.json.JSONObject
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.core.ocr.NcnnNet
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Fused-activation `.param` rewrites bundled for the OCR detector and the v5 script readers
 * (Latin, Cyrillic, CJK, Korean, Arabic, Greek, Thai, Devanagari). Each one is valid only for the `.bin` weights it was made from and loads only on
 * Quesel's patched ncnn, so it is used only while the pack's downloaded `.param` still has the
 * hash recorded in `assets/models.json`.
 */
object NcnnLat {
    private class Entry(val asset: String, val sha256: String, val original: String)

    private val index: Map<String, Entry> by lazy {
        val root = JSONObject(App.instance.assets.open("ncnn-lat/index.json").bufferedReader().use { it.readText() })
        val packs = root.getJSONArray("packs")
        (0 until packs.length()).associate { i ->
            val o = packs.getJSONObject(i)
            o.getString("id") to Entry(o.getString("asset"), o.getString("sha256"), o.getString("originalSha256"))
        }
    }

    /**
     * The rewrites are measured faster only on arm64. On x86_64 (emulators, Chromebooks) they
     * made recognition about half again slower with the same text, so there the original
     * `.param` is used until that is fixed.
     */
    private val measuredFaster = android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"

    /** Packs whose rewrite failed to load: the original `.param` is used for the rest of the session. */
    private val failed = HashSet<String>()

    /** Rewrites already extracted and checked in this process: their hash is not read again. */
    private val ready = HashMap<String, File>()

    /**
     * Loads [packId]'s network from its downloaded `.bin` and, when available, the bundled
     * rewritten `.param`. Falls back to the downloaded original if the rewrite is missing or
     * does not load.
     */
    @Synchronized
    fun load(packId: String, paramName: String, bin: File, threads: Int, recognizer: Boolean = true): NcnnNet {
        val lat = if (!measuredFaster || packId in failed) null else param(packId, paramName)
        if (lat != null) {
            try {
                return Runtime.ncnn(lat, bin, threads, recognizer)
            } catch (e: IOException) {
                failed += packId
                if (BuildConfig.DEBUG) Log.d("Quesel", "ncnn-lat $packId: ${e.message}; using the original .param")
            }
        }
        return Runtime.ncnn(Models.file(packId, paramName), bin, threads, recognizer)
    }

    /** The bundled rewrite for [packId]'s [paramName], extracted to no-backup storage, or null. */
    private fun param(packId: String, paramName: String): File? {
        val entry = index[packId] ?: return null
        val original = Models.pack(packId)?.files?.firstOrNull { it.name == paramName } ?: return null
        if (original.sha256 != entry.original) return null
        ready["$packId/$paramName"]?.let { return it }
        val dest = File(File(App.instance.noBackupFilesDir, "ncnn-lat"), "${packId}-${paramName}")
        return try {
            if (!dest.isFile || sha256(dest) != entry.sha256) extract(entry, dest)
            ready["$packId/$paramName"] = dest
            dest
        } catch (e: IOException) {
            null
        }
    }

    /** Writes the asset next to [dest] and renames it into place, so a reader never sees half a file. */
    private fun extract(entry: Entry, dest: File): File {
        dest.parentFile.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        App.instance.assets.open("ncnn-lat/${entry.asset}").use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        val got = sha256(tmp)
        if (got != entry.sha256) {
            tmp.delete()
            throw IOException("bundled ${entry.asset} does not match its pinned SHA-256")
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete()
            throw IOException("could not move ${entry.asset} into place")
        }
        return dest
    }

    private fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        md.digest().joinToString("") { "%02x".format(it) }
    }
}
