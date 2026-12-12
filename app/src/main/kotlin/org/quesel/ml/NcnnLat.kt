package org.quesel.ml

import android.util.Log
import org.json.JSONObject
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Sha256
import org.quesel.core.ocr.NcnnNet
import org.quesel.runSafely
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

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

    /** Rewrites already read and checked in this process: the asset is not hashed again. */
    private val ready = HashMap<String, ByteArray>()

    /** The old extracted copies are removed once per process. */
    private val legacyCleaned = AtomicBoolean()

    /**
     * Loads [packId]'s network from its downloaded `.bin` and, when available, the bundled
     * rewritten `.param`. Falls back to the downloaded original if the rewrite is missing or
     * does not load.
     */
    @Synchronized
    fun load(packId: String, paramName: String, bin: File, threads: Int, recognizer: Boolean = true): NcnnNet {
        cleanLegacyExtracts()
        val param = if (!measuredFaster || packId in failed) null else param(packId, paramName)
        if (param != null) {
            try {
                // The network lives in Runtime's nets cache (keyed by a name that cannot be a
                // file path), so idle unload closes it and purges ncnn memory like any other.
                return Runtime.ncnn(param, "ncnn-lat:$packId/$paramName", bin, threads, recognizer)
            } catch (e: IOException) {
                failed += packId
                if (BuildConfig.DEBUG) Log.d("Quesel", "ncnn-lat $packId: ${e.message}; using the original .param")
            }
        }
        return Runtime.ncnn(Models.file(packId, paramName), bin, threads, recognizer)
    }

    /**
     * Deletes the `.param` copies older builds extracted into no-backup storage; the rewrite is
     * read from the APK now. [load] runs on a worker, so the walk is off the main thread, and the
     * guard keeps it to one attempt per process.
     */
    private fun cleanLegacyExtracts() {
        if (!legacyCleaned.compareAndSet(false, true)) return
        // Best effort: a leftover copy only wastes a little storage, and an I/O failure here must
        // never fail an OCR read; the next process tries again.
        runSafely { File(App.instance.noBackupFilesDir, "ncnn-lat").deleteRecursively() }
    }

    /** The bundled rewrite for [packId]'s [paramName], checked against its pinned hash, or null. */
    private fun param(packId: String, paramName: String): ByteArray? {
        val entry = index[packId] ?: return null
        val original = Models.pack(packId)?.files?.firstOrNull { it.name == paramName } ?: return null
        if (original.sha256 != entry.original) return null
        ready["$packId/$paramName"]?.let { return it }
        return try {
            // Hash the asset bytes before ncnn sees them: an extracted copy could go stale or
            // differ from the pinned asset, in memory there is nothing between hash and load.
            val bytes = App.instance.assets.open("ncnn-lat/${entry.asset}").use { it.readBytes() }
            if (Sha256.of(bytes) != entry.sha256) {
                throw IOException("bundled ${entry.asset} does not match its pinned SHA-256")
            }
            ready["$packId/$paramName"] = bytes
            bytes
        } catch (e: IOException) {
            // A missing or damaged rewrite only costs speed: load() falls back to the original .param.
            null
        }
    }
}
