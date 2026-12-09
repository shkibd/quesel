package org.quesel.ml

import org.quesel.core.net.Feature
import org.quesel.App
import org.quesel.R
import org.quesel.Sha256
import org.quesel.net.Net
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Future
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Explicit, user-initiated downloads of catalogue packs and the ONNX Runtime entry. One job per
 * model id; pack files resume with HTTP Range; every byte is pinned by size and SHA-256 before
 * it becomes visible.
 */
object ModelInstaller {
    private class Job {
        @Volatile var started = false
        lateinit var future: Future<*>
    }

    private val jobs = HashMap<String, Job>()
    private val cancelled: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    fun running(id: String) = synchronized(jobs) { jobs.containsKey(id) }

    /**
     * Asks a download to stop. Its job stays registered until the worker has really finished, so
     * a retry cannot start a second download over the same files in the meantime. A future that
     * was cancelled before it started never runs its callable's `finally`, so that entry is
     * dropped here.
     */
    fun cancel(id: String) {
        var removed = false
        synchronized(jobs) {
            cancelled.add(id)
            val job = jobs[id] ?: return
            job.future.cancel(true)
            if (!job.started) { jobs.remove(id); removed = true }
        }
        if (removed) Models.notifyChanged(id, err = App.instance.getString(R.string.ml_download_cancelled))
    }

    /** Starts (or resumes) an explicit, user-initiated download. */
    fun download(id: String) {
        synchronized(jobs) {
            if (jobs.containsKey(id)) return
            cancelled.remove(id)
            val job = Job()
            jobs[id] = job
            job.future = App.io.submit {
                job.started = true
                var failure: String? = null
                try {
                    if (id == Models.RUNTIME) downloadRuntime() else downloadPack(Models.pack(id) ?: error(App.instance.getString(R.string.ml_unknown_pack, id)))
                } catch (e: Throwable) {
                    failure = if (id in cancelled) App.instance.getString(R.string.ml_download_cancelled) else (e.message ?: e.javaClass.simpleName)
                } finally {
                    // Remove the job before the final event: the listener reads running(id), and
                    // otherwise a fast main thread sees "Starting download…" with no event after.
                    // A cancelled-before-start job may already be gone; never remove a newer one.
                    val current = synchronized(jobs) { if (jobs[id] === job) { jobs.remove(id); true } else false }
                    if (current) Models.notifyChanged(id, err = failure)
                }
            }
        }
        Models.notifyChanged(id)
    }

    private fun downloadPack(p: Pack) {
        val total = p.size
        var base = 0L
        // Files an older catalog put here (e.g. the ONNX OCR models before ncnn) are dead weight.
        val keep = p.files.flatMap { listOf(it.name, it.name + ".part", it.name + ".sha256") }.toSet()
        Models.dir(p.id).listFiles()?.filter { it.name !in keep }?.forEach { it.deleteRecursively() }
        for (f in p.files) {
            val dest = File(Models.dir(p.id), f.name)
            if (!Models.current(dest, f.sha256)) {
                // A file from an older catalogue: replaced, not resumed.
                if (dest.exists()) { Runtime.unloadAll(); dest.setWritable(true); dest.delete(); File(dest.path + ".part").delete() }
                fetchFile(p.id, f, dest) { n -> Models.notifyChanged(p.id, base + n, total) }
            }
            base += f.size
        }
    }

    private fun fetchFile(id: String, f: ModelFile, dest: File, progress: (Long) -> Unit) {
        val parent = dest.parentFile ?: throw IOException(App.instance.getString(R.string.ml_no_parent_dir, dest.path))
        parent.mkdirs()
        val part = File(dest.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        var have = if (part.exists()) part.length() else 0L
        if (have > f.size) { part.delete(); have = 0 }
        if (have == f.size && have > 0) {
            // A previous run wrote every byte but stopped before the rename. Asking for
            // "bytes=<size>-" gets HTTP 416, so verify what is there and store it.
            val got = Sha256.of(part)
            if (got.equals(f.sha256, true)) { store(part, dest, f.sha256, got); progress(have); return }
            part.delete(); have = 0
        }
        if (have > 0) part.inputStream().use { Sha256.update(md, it) }
        var url = f.url
        var stored = false
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, url, headers = if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap())
            c.readTimeout = 60_000
            try {
                val code = c.responseCode
                if (code in 300..399) { url = Net.requireHttpsRedirect(java.net.URL(java.net.URL(url), c.getHeaderField("Location")).toString()); continue }
                if (code == 416 && have == f.size) {
                    // Some servers answer a zero-length tail this way instead of 206.
                    val got = Sha256.of(part)
                    if (got.equals(f.sha256, true)) { store(part, dest, f.sha256, got); progress(have); return }
                    part.delete(); have = 0; md.reset(); continue
                }
                if (code == 200 && have > 0) { have = 0; md.reset(); part.delete() } // server ignored Range
                if (code != 200 && code != 206) throw IOException(App.instance.getString(R.string.ml_http_for_file, code, f.name))
                c.inputStream.use { input ->
                    java.io.FileOutputStream(part, have > 0).use { out ->
                        have = try {
                            pump(input, out, md, have, f.size, id, f.name, 256 shl 10, countReceived = true, progress = progress)
                        } catch (e: PinnedSizeException) {
                            part.delete(); throw e
                        }
                    }
                }
                stored = true
                break
            } finally { c.disconnect() }
        }
        if (!stored) throw IOException(App.instance.getString(R.string.ml_no_usable_response, f.name))
        store(part, dest, f.sha256, Sha256.hex(md.digest()))
        progress(have)
    }

    /**
     * Fetches only `jni/<abi>/libonnxruntime.so` out of the ~57 MB AAR using HTTP range requests
     * on the zip (central directory -> local header -> deflated entry): ~13-16 MB on the wire.
     */
    private fun downloadRuntime() {
        val abi = Models.abi ?: throw IOException(App.instance.getString(R.string.ml_unsupported_abi, android.os.Build.SUPPORTED_ABIS.joinToString()))
        val url = ModelCatalog.runtimeUrl
        val entryName = ModelCatalog.runtimeEntry ?: throw IOException(App.instance.getString(R.string.ml_no_runtime_entry, abi))
        val sha = ModelCatalog.runtimeSha ?: throw IOException(App.instance.getString(R.string.ml_no_runtime_hash, abi))
        val size = ModelCatalog.runtimeSize
        val pinnedCsize = ModelCatalog.runtimeCsize

        fun range(from: Long, to: Long): ByteArray {
            val r = Net.request(Feature.MODELS, url, headers = mapOf("Range" to "bytes=$from-$to"), maxBytes = (to - from + 1).toInt())
            if (r.code != 206) throw IOException(App.instance.getString(R.string.ml_no_range_requests, r.code))
            return r.body
        }
        val head = Net.open(Feature.MODELS, url, "HEAD")
        val total = try { head.responseCode; head.contentLengthLong } finally { head.disconnect() }
        val tail = range(maxOf(0, total - 65_557), total - 1)
        val eocd = (tail.size - 22 downTo 0).firstOrNull { le32(tail, it) == 0x06054b50L } ?: throw IOException(App.instance.getString(R.string.ml_bad_aar))
        val cdSize = le32(tail, eocd + 12); val cdOff = le32(tail, eocd + 16)
        // Offsets and sizes come from the server: bound them before using them for requests.
        if (cdSize !in 46..(4L shl 20) || cdOff < 0 || cdOff + cdSize > total) throw IOException(App.instance.getString(R.string.ml_bad_aar_directory))
        val cd = range(cdOff, cdOff + cdSize - 1)
        var p = 0; var locOff = -1L; var csize = 0L; var method = 0
        while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50L) {
            val nameLen = le16(cd, p + 28); val extra = le16(cd, p + 30); val comment = le16(cd, p + 32)
            if (String(cd, p + 46, nameLen) == entryName) {
                method = le16(cd, p + 10); csize = le32(cd, p + 20); locOff = le32(cd, p + 42); break
            }
            p += 46 + nameLen + extra + comment
        }
        if (locOff < 0) throw IOException(App.instance.getString(R.string.ml_aar_entry_missing, entryName))
        // The catalogue pins the compressed size too: anything else is not the pinned library.
        if (csize != pinnedCsize || locOff + 30 + csize > total) throw IOException(App.instance.getString(R.string.ml_aar_entry_size, entryName))
        val lh = range(locOff, locOff + 29)
        val dataOff = locOff + 30 + le16(lh, 26) + le16(lh, 28)

        val dest = Models.runtimeFile()
        val parent = dest.parentFile ?: throw IOException(App.instance.getString(R.string.ml_no_parent_dir, dest.path))
        parent.mkdirs()
        val tmp = File(dest.path + ".part"); tmp.delete()
        val md = MessageDigest.getInstance("SHA-256")
        val c = Net.open(Feature.MODELS, url, headers = mapOf("Range" to "bytes=$dataOff-${dataOff + csize - 1}"))
        c.readTimeout = 60_000
        try {
            if (c.responseCode != 206) throw IOException(App.instance.getString(R.string.ml_http_status, c.responseCode))
            val raw = c.inputStream
            val input = if (method == 8) InflaterInputStream(raw, Inflater(true), 1 shl 16) else raw
            input.use { inp -> tmp.outputStream().use { out ->
                try { pump(inp, out, md, 0, size, Models.RUNTIME, "Runtime", 512 shl 10, countReceived = false, progress = { w -> Models.notifyChanged(Models.RUNTIME, w, size) }) }
                catch (e: PinnedSizeException) { tmp.delete(); throw e }
            } }
            Net.received.addAndGet(csize)
        } finally { c.disconnect() }
        store(tmp, dest, sha, Sha256.hex(md.digest()))
    }

    /**
     * The one copy loop: writes [input] into [out], hashes it, checks the pinned [limit],
     * cancels with the job and reports progress in [progressEvery] steps.
     */
    private fun pump(input: InputStream, out: OutputStream, md: MessageDigest, start: Long, limit: Long,
                     id: String, label: String, progressEvery: Long, countReceived: Boolean,
                     progress: (Long) -> Unit): Long {
        val buf = ByteArray(1 shl 16)
        var have = start
        var last = start
        while (true) {
            val n = input.read(buf)
            if (n < 0) return have
            if (Thread.interrupted() || id in cancelled) throw IOException(App.instance.getString(R.string.ml_download_cancelled))
            out.write(buf, 0, n); md.update(buf, 0, n); have += n
            if (have > limit) throw PinnedSizeException(label)
            if (countReceived) Net.received.addAndGet(n.toLong())
            if (have - last > progressEvery) { last = have; progress(have) }
        }
    }

    private fun store(part: File, dest: File, expected: String, got: String) {
        if (!got.equals(expected, true)) {
            part.delete()
            throw SecurityException(App.instance.getString(R.string.ml_checksum_mismatch, dest.name))
        }
        if (dest.exists()) { dest.setWritable(true); dest.delete() }
        if (!part.renameTo(dest)) throw IOException(App.instance.getString(R.string.ml_could_not_store, dest.name))
        dest.setReadOnly()
        ModelStamps.stamp(dest, expected)
    }

    /** The host sent more than the catalogue's pinned size. */
    private class PinnedSizeException(label: String) : IOException(App.instance.getString(R.string.ml_file_too_large, label))

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, o: Int) = (le16(b, o) or (le16(b, o + 2) shl 16)).toLong() and 0xffff_ffffL
}
