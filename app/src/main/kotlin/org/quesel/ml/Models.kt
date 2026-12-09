package org.quesel.ml

import android.os.Build
import org.json.JSONObject
import org.quesel.App
import org.quesel.net.Net
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Future
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

class ModelFile(val name: String, val url: String, val sha256: String, val size: Long)
class Pack(val id: String, val kind: String, val title: String, val files: List<ModelFile>,
           val script: String?, val src: String?, val tgt: String?, val engine: String? = null) {
    val size get() = files.sumOf { it.size }
}

/**
 * On-demand model store. Nothing is ever downloaded without an explicit tap in Settings.
 * Every file is pinned (immutable URL + SHA-256) in assets/models.json; partial downloads
 * resume with HTTP Range; files are verified before they become visible.
 */
object Models {
    const val RUNTIME = "runtime"

    private val catalog: JSONObject by lazy {
        JSONObject(App.instance.assets.open("models.json").bufferedReader().use { it.readText() })
    }

    val packs: List<Pack> by lazy {
        val arr = catalog.getJSONArray("packs")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val fa = o.getJSONArray("files")
            Pack(o.getString("id"), o.getString("kind"), o.getString("title"),
                (0 until fa.length()).map { j -> fa.getJSONObject(j).let { f ->
                    ModelFile(f.getString("name"), f.getString("url"), f.getString("sha256"), f.getLong("size")) } },
                o.optString("script").ifEmpty { null }, o.optString("src").ifEmpty { null }, o.optString("tgt").ifEmpty { null },
                o.optString("engine").ifEmpty { null })
        }
    }

    fun pack(id: String) = packs.firstOrNull { it.id == id }

    // ---- runtime (ONNX Runtime native engine, fetched as one entry of the official AAR) ----
    val abi: String? get() = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "x86_64") }
    private val runtimeInfo get() = catalog.getJSONObject("runtime")
    val runtimeVersion: String get() = runtimeInfo.getString("version")
    val runtimeSize: Long get() = abi?.let { runtimeInfo.getJSONObject("abis").getJSONObject(it).getLong("size") } ?: 0
    val runtimeDownloadSize: Long get() = abi?.let { runtimeInfo.getJSONObject("abis").getJSONObject(it).getLong("csize") } ?: 0
    fun runtimeFile() = File(dir(RUNTIME), "libonnxruntime.so")
    private val runtimeSha: String? get() = abi?.let { runtimeInfo.getJSONObject("abis").getJSONObject(it).getString("sha256") }
    val runtimeInstalled get() = runtimeSha?.let { current(runtimeFile(), it) } == true

    // ---- install state ----
    private val root get() = File(App.instance.noBackupFilesDir, "models")
    fun dir(id: String) = File(root, id)
    fun file(id: String, name: String) = File(dir(id), name)
    fun installed(id: String) = if (id == RUNTIME) runtimeInstalled else
        pack(id)?.files?.all { current(File(dir(id), it.name), it.sha256) } == true

    private fun current(f: File, sha256: String) = ModelStamps.current(f, sha256)
    private fun stamp(f: File, sha256: String) = ModelStamps.stamp(f, sha256)
    /** Hashes unstamped installed files once (see [ModelStamps]); run in the background at start. */
    fun verifyInstalled() = ModelStamps.verify(packs.flatMap { p -> p.files.map { File(dir(p.id), it.name) to it.sha256 } } +
        listOfNotNull(runtimeSha?.let { runtimeFile() to it }))
    fun installedPacks() = packs.filter { installed(it.id) }
    fun usedBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Removes models of packs no longer in the catalogue (e.g. Opus-MT pairs Firefox Translations replaced). */
    fun prune() {
        val known = packs.map { it.id }.toSet() + RUNTIME
        root.listFiles()?.filter { it.isDirectory && it.name !in known }?.forEach { Runtime.unloadAll(); it.deleteRecursively() }
        LocalOcr.invalidate()
    }

    fun delete(id: String) {
        Runtime.unloadAll()
        dir(id).deleteRecursively()
        notifyChanged(id)
    }

    // ---- progress observation (Settings UI) ----
    fun interface Listener { fun onChange(id: String, done: Long, total: Long, error: String?) }
    val listeners = CopyOnWriteArraySet<Listener>()
    private val jobs = HashMap<String, Future<*>>()
    private val cancelled: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    fun running(id: String) = synchronized(jobs) { jobs.containsKey(id) }
    private fun notifyChanged(id: String, done: Long = 0, total: Long = 0, err: String? = null) {
        LocalOcr.invalidate() // the cached LocalOcr.ready answer depends on what is installed
        App.ui { listeners.forEach { it.onChange(id, done, total, err) } }
    }

    /**
     * Asks a download to stop. Its job stays registered until the worker has really finished, so
     * a retry cannot start a second download over the same files in the meantime.
     */
    fun cancel(id: String) { synchronized(jobs) { cancelled.add(id); jobs[id]?.cancel(true) } }

    /** Starts (or resumes) an explicit, user-initiated download. */
    fun download(id: String) {
        synchronized(jobs) {
            if (jobs.containsKey(id)) return
            cancelled.remove(id)
            jobs[id] = App.io.submit {
                try {
                    if (id == RUNTIME) downloadRuntime() else downloadPack(pack(id) ?: error("unknown pack $id"))
                    notifyChanged(id)
                } catch (e: Throwable) {
                    notifyChanged(id, err = if (id in cancelled) "Cancelled" else (e.message ?: e.javaClass.simpleName))
                } finally {
                    synchronized(jobs) { jobs.remove(id) }
                }
            }
        }
        notifyChanged(id)
    }

    private fun downloadPack(p: Pack) {
        val total = p.size
        var base = 0L
        // Files an older catalog put here (e.g. the ONNX OCR models before ncnn) are dead weight.
        val keep = p.files.flatMap { listOf(it.name, it.name + ".part", it.name + ".sha256") }.toSet()
        dir(p.id).listFiles()?.filter { it.name !in keep }?.forEach { it.deleteRecursively() }
        for (f in p.files) {
            val dest = File(dir(p.id), f.name)
            if (!current(dest, f.sha256)) {
                // A file from an older catalogue: replaced, not resumed.
                if (dest.exists()) { Runtime.unloadAll(); dest.setWritable(true); dest.delete(); File(dest.path + ".part").delete() }
                fetchFile(p.id, f, dest) { n -> notifyChanged(p.id, base + n, total) }
            }
            base += f.size
        }
    }

    private fun fetchFile(id: String, f: ModelFile, dest: File, progress: (Long) -> Unit) {
        dest.parentFile!!.mkdirs()
        val part = File(dest.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        var have = if (part.exists()) part.length() else 0L
        if (have > f.size) { part.delete(); have = 0 }
        if (have > 0) part.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        var url = f.url
        for (hop in 0..5) {
            val c = Net.open(Net.MODELS, url, headers = if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap())
            c.readTimeout = 60_000
            try {
                val code = c.responseCode
                if (code in 300..399) { url = Net.requireHttpsRedirect(java.net.URL(java.net.URL(url), c.getHeaderField("Location")).toString()); continue }
                if (code == 200 && have > 0) { have = 0; md.reset(); part.delete() } // server ignored Range
                if (code != 200 && code != 206) throw IOException("HTTP $code for ${f.name}")
                c.inputStream.use { input ->
                    java.io.FileOutputStream(part, have > 0).use { out ->
                        val buf = ByteArray(1 shl 16); var n: Int; var last = 0L
                        while (input.read(buf).also { n = it } >= 0) {
                            if (Thread.interrupted() || id in cancelled) throw IOException("Cancelled")
                            out.write(buf, 0, n); md.update(buf, 0, n); have += n
                            // The catalogue pins each file's size: a host sending more is not trusted with the storage.
                            if (have > f.size) { part.delete(); throw IOException("${f.name} is larger than its pinned size") }
                            Net.received.addAndGet(n.toLong())
                            if (have - last > (256 shl 10)) { last = have; progress(have) }
                        }
                    }
                }
                break
            } finally { c.disconnect() }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(f.sha256, true)) { part.delete(); throw SecurityException("Checksum mismatch for ${f.name}: download discarded") }
        if (!part.renameTo(dest)) throw IOException("Could not store ${f.name}")
        dest.setReadOnly()
        stamp(dest, f.sha256)
        progress(have)
    }

    /**
     * Fetches only `jni/<abi>/libonnxruntime.so` out of the ~57 MB AAR using HTTP range requests
     * on the zip (central directory -> local header -> deflated entry): ~13-16 MB on the wire.
     */
    private fun downloadRuntime() {
        val abi = abi ?: throw IOException("Unsupported CPU ABI ${Build.SUPPORTED_ABIS.joinToString()}")
        val info = runtimeInfo.getJSONObject("abis").getJSONObject(abi)
        val url = runtimeInfo.getString("url")
        val entryName = info.getString("entry"); val sha = info.getString("sha256"); val size = info.getLong("size")
        val pinnedCsize = info.getLong("csize")

        fun range(from: Long, to: Long): ByteArray {
            val r = Net.request(Net.MODELS, url, headers = mapOf("Range" to "bytes=$from-$to"), maxBytes = (to - from + 1).toInt())
            if (r.code != 206) throw IOException("Server does not support range requests (HTTP ${r.code})")
            return r.body
        }
        val head = Net.open(Net.MODELS, url, "HEAD")
        val total = try { head.responseCode; head.contentLengthLong } finally { head.disconnect() }
        val tail = range(maxOf(0, total - 65_557), total - 1)
        val eocd = (tail.size - 22 downTo 0).firstOrNull { le32(tail, it) == 0x06054b50L } ?: throw IOException("Bad AAR")
        val cdSize = le32(tail, eocd + 12); val cdOff = le32(tail, eocd + 16)
        // Offsets and sizes come from the server: bound them before using them for requests.
        if (cdSize !in 46..(4L shl 20) || cdOff < 0 || cdOff + cdSize > total) throw IOException("Bad AAR directory")
        val cd = range(cdOff, cdOff + cdSize - 1)
        var p = 0; var locOff = -1L; var csize = 0L; var method = 0
        while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50L) {
            val nameLen = le16(cd, p + 28); val extra = le16(cd, p + 30); val comment = le16(cd, p + 32)
            if (String(cd, p + 46, nameLen) == entryName) {
                method = le16(cd, p + 10); csize = le32(cd, p + 20); locOff = le32(cd, p + 42); break
            }
            p += 46 + nameLen + extra + comment
        }
        if (locOff < 0) throw IOException("$entryName not found in AAR")
        // The catalogue pins the compressed size too: anything else is not the pinned library.
        if (csize != pinnedCsize || locOff + 30 + csize > total) throw IOException("$entryName has an unexpected size")
        val lh = range(locOff, locOff + 29)
        val dataOff = locOff + 30 + le16(lh, 26) + le16(lh, 28)

        val dest = runtimeFile(); dest.parentFile!!.mkdirs()
        val tmp = File(dest.path + ".part"); tmp.delete()
        val md = MessageDigest.getInstance("SHA-256")
        val c = Net.open(Net.MODELS, url, headers = mapOf("Range" to "bytes=$dataOff-${dataOff + csize - 1}"))
        c.readTimeout = 60_000
        try {
            if (c.responseCode != 206) throw IOException("HTTP ${c.responseCode}")
            val raw = c.inputStream
            val input = if (method == 8) InflaterInputStream(raw, Inflater(true), 1 shl 16) else raw
            input.use { inp -> tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16); var n: Int; var w = 0L; var last = 0L
                while (inp.read(buf).also { n = it } >= 0) {
                    if (Thread.interrupted() || RUNTIME in cancelled) throw IOException("Cancelled")
                    out.write(buf, 0, n); md.update(buf, 0, n); w += n
                    if (w > size) throw IOException("Runtime larger than its pinned size")
                    if (w - last > (512 shl 10)) { last = w; notifyChanged(RUNTIME, w, size) }
                }
            } }
            Net.received.addAndGet(csize)
        } finally { c.disconnect() }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(sha, true)) { tmp.delete(); throw SecurityException("Runtime checksum mismatch: discarded") }
        if (dest.exists()) { dest.setWritable(true); dest.delete() }
        if (!tmp.renameTo(dest)) throw IOException("Could not store runtime")
        dest.setReadOnly()
        stamp(dest, sha)
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, o: Int) = (le16(b, o) or (le16(b, o + 2) shl 16)).toLong() and 0xffffffffL
}
