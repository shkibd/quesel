package org.quesel.ml

import org.quesel.core.net.ContentRange
import org.quesel.core.net.Feature
import org.quesel.core.zip.ZipIndex
import org.quesel.App
import org.quesel.R
import org.quesel.Sha256
import org.quesel.net.Net
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Explicit, user-initiated downloads of catalogue packs and the ONNX Runtime entry. One job per
 * model id; pack files resume with HTTP Range; every byte is pinned by size and SHA-256 before
 * it becomes visible.
 */
object ModelInstaller {
    private class Job(val id: String) {
        @Volatile var started = false
        /** A delete stopped the job: it reports no "cancelled" event of its own. */
        @Volatile var silent = false
        lateinit var future: Future<*>
        /** The connection the worker is reading, so a cancel aborts a stalled server. */
        @Volatile var connection: HttpURLConnection? = null
        /** Completes when the worker has left the model files; a delete waits for it. */
        val done = CompletableFuture<Unit>()
    }

    private val jobs = HashMap<String, Job>()
    private val cancelled: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    /** Ids whose files are being deleted, guarded by [jobs]: no download may start over them. */
    private val deleting = HashSet<String>()

    fun running(id: String) = synchronized(jobs) { jobs.containsKey(id) }

    /**
     * Asks a download to stop. Its job stays registered until the worker has really finished, so
     * a retry cannot start a second download over the same files in the meantime. A future that
     * was cancelled before it started never runs its callable's `finally`, so that entry is
     * dropped here.
     */
    fun cancel(id: String) {
        var removed: Job? = null
        var connection: HttpURLConnection? = null
        synchronized(jobs) {
            cancelled.add(id)
            val job = jobs[id] ?: return
            connection = job.connection
            job.future.cancel(true)
            if (!job.started) { jobs.remove(id); removed = job }
        }
        connection?.disconnect() // the stalled read fails now instead of at its timeout
        removed?.let {
            it.done.complete(Unit)
            Models.notifyChanged(id, err = App.instance.getString(R.string.ml_download_cancelled))
        }
    }

    /**
     * Stops the download of [id] for a delete, without the "cancelled" event: the delete reports
     * its own outcome. The returned future completes when the worker has left the files (at once
     * when none ran), and no new download for [id] can start until [finishDelete]. Null when a
     * delete of the same id is already running; a second one must not touch the files.
     */
    fun beginDelete(id: String): CompletableFuture<Unit>? {
        var orphan: Job? = null
        var connection: HttpURLConnection? = null
        val done = synchronized(jobs) {
            if (!deleting.add(id)) return null
            cancelled.add(id)
            val job = jobs[id]
            if (job == null) CompletableFuture.completedFuture(Unit)
            else {
                job.silent = true
                connection = job.connection
                job.future.cancel(true)
                if (!job.started) { jobs.remove(id); orphan = job }
                job.done
            }
        }
        connection?.disconnect() // abort a stalled read so the delete does not wait out the timeout
        orphan?.done?.complete(Unit)
        return done
    }

    /** The files are gone: downloads for [id] may start again. */
    fun finishDelete(id: String) { synchronized(jobs) { deleting.remove(id) } }

    /** Starts (or resumes) an explicit, user-initiated download. */
    fun download(id: String) {
        var removing = false
        synchronized(jobs) {
            if (jobs.containsKey(id)) return
            if (id in deleting) { removing = true; return@synchronized }
            cancelled.remove(id)
            val job = Job(id)
            jobs[id] = job
            job.future = App.io.submit {
                job.started = true
                var failure: String? = null
                try {
                    // A delete can cancel the future after FutureTask started it but before this
                    // line: check under the jobs lock before touching any file or socket, or the
                    // worker could recreate the pack directory the delete has just removed.
                    synchronized(jobs) {
                        if (jobs[id] !== job || id in cancelled || Thread.interrupted())
                            throw IOException(App.instance.getString(R.string.ml_download_cancelled))
                    }
                    if (id == Models.RUNTIME) downloadRuntime(job) else downloadPack(job, Models.pack(id) ?: error(App.instance.getString(R.string.ml_unknown_pack, id)))
                } catch (e: Throwable) {
                    failure = if (id in cancelled) App.instance.getString(R.string.ml_download_cancelled) else (e.message ?: e.javaClass.simpleName)
                } finally {
                    try {
                        // Remove the job before the final event: the listener reads running(id), and
                        // otherwise a fast main thread sees "Starting download…" with no event after.
                        // A cancelled-before-start job may already be gone; never remove a newer one.
                        val current = synchronized(jobs) { if (jobs[id] === job) { jobs.remove(id); true } else false }
                        if (current && !job.silent) Models.notifyChanged(id, err = failure)
                    } finally {
                        // A delete waiting on this job may now delete the files.
                        job.done.complete(Unit)
                    }
                }
            }
        }
        if (removing) {
            Models.notifyChanged(id, err = App.instance.getString(R.string.ml_delete_in_progress))
            return
        }
        Models.notifyChanged(id)
    }

    private fun downloadPack(job: Job, p: Pack) {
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
                fetchFile(job, f, dest) { n -> Models.notifyChanged(p.id, base + n, total) }
            }
            base += f.size
        }
    }

    private fun fetchFile(job: Job, f: ModelFile, dest: File, progress: (Long) -> Unit) {
        val id = job.id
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
            if (!register(job, c)) throw cancelledNow()
            try {
                val code = c.responseCode
                if (code in 300..399) { url = redirectTarget(url, c.getHeaderField("Location")); continue }
                if (code == 416 && have == f.size) {
                    // Some servers answer a zero-length tail this way instead of 206.
                    val got = Sha256.of(part)
                    if (got.equals(f.sha256, true)) { store(part, dest, f.sha256, got); progress(have); return }
                    part.delete(); have = 0; md.reset(); continue
                }
                // A 206 for another range, or with no Content-Range at all, must not be appended.
                if (code == 206 && !ContentRange.continues(c.getHeaderField("Content-Range"), have, f.size)) { have = 0; md.reset(); continue }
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
                if (have < f.size) throw java.io.EOFException("short read: $have / ${f.size}") // keep .part for the next attempt
                stored = true
                break
            } finally { unregister(job, c); c.disconnect() }
        }
        if (!stored) throw IOException(App.instance.getString(R.string.ml_no_usable_response, f.name))
        store(part, dest, f.sha256, Sha256.hex(md.digest()))
        progress(have)
    }

    /**
     * Fetches only `jni/<abi>/libonnxruntime.so` out of the ~57 MB AAR using HTTP range requests
     * on the zip (central directory -> local header -> deflated entry): ~13-16 MB on the wire.
     */
    private fun downloadRuntime(job: Job) {
        val abi = Models.abi ?: throw IOException(App.instance.getString(R.string.ml_unsupported_abi, android.os.Build.SUPPORTED_ABIS.joinToString()))
        val url = ModelCatalog.runtimeUrl
        val entryName = ModelCatalog.runtimeEntry ?: throw IOException(App.instance.getString(R.string.ml_no_runtime_entry, abi))
        val sha = ModelCatalog.runtimeSha ?: throw IOException(App.instance.getString(R.string.ml_no_runtime_hash, abi))
        val size = ModelCatalog.runtimeSize
        val pinnedCsize = ModelCatalog.runtimeCsize

        val total = archiveSize(job, url)
        val tail = range(job, url, maxOf(0, total - ZipIndex.MAX_END_RECORD), total - 1)
        val dir = ZipIndex.directory(tail, total) ?: throw IOException(App.instance.getString(R.string.ml_bad_aar))
        // Offsets and sizes come from the server: bound the directory before requesting it.
        if (dir.size !in 46..(4L shl 20)) throw IOException(App.instance.getString(R.string.ml_bad_aar_directory))
        val cd = range(job, url, dir.offset, dir.offset + dir.size - 1)
        val entry = ZipIndex.entry(cd, entryName) ?: throw IOException(App.instance.getString(R.string.ml_aar_entry_missing, entryName))
        // The catalogue pins the compressed size too: anything else is not the pinned library.
        if (pinnedCsize <= 0 || entry.compressedSize != pinnedCsize || entry.method !in 0..8)
            throw IOException(App.instance.getString(R.string.ml_aar_entry_size, entryName))
        if (entry.localHeaderOffset + 30 > total) throw IOException(App.instance.getString(R.string.ml_aar_entry_size, entryName))
        val lh = range(job, url, entry.localHeaderOffset, entry.localHeaderOffset + 29)
        val dataOff = ZipIndex.dataOffset(lh, entry, total)
            ?: throw IOException(App.instance.getString(R.string.ml_aar_entry_size, entryName))

        val dest = Models.runtimeFile()
        val parent = dest.parentFile ?: throw IOException(App.instance.getString(R.string.ml_no_parent_dir, dest.path))
        parent.mkdirs()
        val tmp = File(dest.path + ".part"); tmp.delete()
        val md = MessageDigest.getInstance("SHA-256")
        // A caller-supplied Inflater is not ended by InflaterInputStream.close(); end it here.
        val inflater = if (entry.method == 8) Inflater(true) else null
        try {
            val c = openRange(job, url, dataOff, dataOff + entry.compressedSize - 1)
            try {
                val raw = c.inputStream
                val input = if (inflater != null) InflaterInputStream(raw, inflater, 1 shl 16) else raw
                input.use { inp -> tmp.outputStream().use { out ->
                    try { pump(inp, out, md, 0, size, Models.RUNTIME, "Runtime", 512 shl 10, countReceived = false, progress = { w -> Models.notifyChanged(Models.RUNTIME, w, size) }) }
                    catch (e: PinnedSizeException) { tmp.delete(); throw e }
                } }
                Net.received.addAndGet(entry.compressedSize)
            } finally { unregister(job, c); c.disconnect() }
        } finally {
            inflater?.end()
        }
        store(tmp, dest, sha, Sha256.hex(md.digest()))
    }

    /** The archive length from a HEAD request, following up to five HTTPS redirects. */
    private fun archiveSize(job: Job, url: String): Long {
        var target = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, target, "HEAD")
            if (!register(job, c)) throw cancelledNow()
            try {
                val code = c.responseCode
                if (code in 300..399) { target = redirectTarget(target, c.getHeaderField("Location")); continue }
                if (code != 200) throw IOException(App.instance.getString(R.string.ml_http_status, code))
                val total = c.contentLengthLong
                if (total <= 0) throw IOException(App.instance.getString(R.string.ml_no_aar_size))
                return total
            } finally { unregister(job, c); c.disconnect() }
        }
        throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
    }

    /** One range request, following up to five HTTPS redirects; exactly [from]..[to] or an error. */
    private fun range(job: Job, url: String, from: Long, to: Long): ByteArray {
        val want = (to - from + 1).toInt()
        var target = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, target, headers = mapOf("Range" to "bytes=$from-$to"))
            if (!register(job, c)) throw cancelledNow()
            try {
                val code = c.responseCode
                if (code in 300..399) { target = redirectTarget(target, c.getHeaderField("Location")); continue }
                if (code != 206) throw IOException(App.instance.getString(R.string.ml_no_range_requests, code))
                // Read the body only after the status: a redirect's HTML body is not this range.
                val out = java.io.ByteArrayOutputStream(want)
                val buf = ByteArray(16 shl 10)
                c.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > want) throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
                    }
                }
                val bytes = out.toByteArray()
                if (bytes.size != want) throw IOException(App.instance.getString(R.string.ml_bad_aar))
                Net.received.addAndGet(bytes.size.toLong())
                return bytes
            } finally { unregister(job, c); c.disconnect() }
        }
        throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
    }

    /** Opens one registered 206 range response; the caller unregisters and closes it. */
    private fun openRange(job: Job, url: String, from: Long, to: Long): HttpURLConnection {
        var target = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, target, headers = mapOf("Range" to "bytes=$from-$to"))
            c.readTimeout = 60_000
            if (!register(job, c)) throw cancelledNow()
            var keep = false
            try {
                val code = c.responseCode
                when {
                    code in 300..399 -> target = redirectTarget(target, c.getHeaderField("Location"))
                    code == 206 -> { keep = true; return c }
                    else -> throw IOException(App.instance.getString(R.string.ml_http_for_file, code, "Runtime"))
                }
            } finally {
                if (!keep) { unregister(job, c); c.disconnect() }
            }
        }
        throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
    }

    /**
     * Publishes [c] as the job's open connection so a cancel can disconnect it. False (with the
     * connection closed) when the job was cancelled between opening the request and this call.
     */
    private fun register(job: Job, c: HttpURLConnection): Boolean {
        var ok = false
        synchronized(jobs) {
            if (jobs[job.id] === job && job.id !in cancelled && !Thread.interrupted()) {
                job.connection = c
                ok = true
            }
        }
        if (!ok) c.disconnect()
        return ok
    }

    private fun unregister(job: Job, c: HttpURLConnection) {
        synchronized(jobs) { if (job.connection === c) job.connection = null }
    }

    /** The exception a cancelled download reports. */
    private fun cancelledNow() = IOException(App.instance.getString(R.string.ml_download_cancelled))

    /** The HTTPS target of a redirect; a 3xx without a Location is a broken response. */
    private fun redirectTarget(from: String, location: String?): String {
        if (location.isNullOrBlank()) throw IOException(App.instance.getString(R.string.ml_redirect_missing))
        return Net.requireHttpsRedirect(URL(URL(from), location).toString())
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
}
