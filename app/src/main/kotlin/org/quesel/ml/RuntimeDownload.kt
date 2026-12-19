package org.quesel.ml

import org.quesel.App
import org.quesel.R
import org.quesel.Sha256
import org.quesel.core.net.BoundedInputStream
import org.quesel.core.net.ContentRange
import org.quesel.core.net.Feature
import org.quesel.core.zip.ZipIndex
import org.quesel.net.Net
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Fetches only `jni/<abi>/libonnxruntime.so` out of the ~57 MB AAR using HTTP range requests
 * on the zip: central directory, then the entry's local header, then its deflated data. That
 * is ~13-16 MB on the wire instead of the whole archive.
 */
internal object RuntimeDownload {
    /** Downloads the pinned runtime for [job]'s ABI; the caller has already registered the job. */
    fun download(job: ModelInstaller.Job) {
        val abi = Models.abi ?: throw IOException(App.instance.getString(R.string.ml_unsupported_abi, android.os.Build.SUPPORTED_ABIS.joinToString()))
        val url = ModelCatalog.runtimeUrl
        val entryName = ModelCatalog.runtimeEntry ?: throw IOException(App.instance.getString(R.string.ml_no_runtime_entry, abi))
        val sha = ModelCatalog.runtimeSha ?: throw IOException(App.instance.getString(R.string.ml_no_runtime_hash, abi))
        val size = ModelCatalog.runtimeSize
        val pinnedCsize = ModelCatalog.runtimeCsize

        val total = archiveSize(job, url)
        val tail = range(job, url, maxOf(0, total - ZipIndex.MAX_END_RECORD), total - 1, total)
        val dir = ZipIndex.directory(tail, total) ?: throw IOException(App.instance.getString(R.string.ml_bad_aar))
        // Offsets and sizes come from the server: bound the directory before requesting it.
        if (dir.size !in 46..(4L shl 20)) throw IOException(App.instance.getString(R.string.ml_bad_aar_directory))
        val cd = range(job, url, dir.offset, dir.offset + dir.size - 1, total)
        val entry = ZipIndex.entry(cd, entryName) ?: throw IOException(App.instance.getString(R.string.ml_aar_entry_missing, entryName))
        // The catalogue pins the compressed size too: anything else is not the pinned library.
        if (entry.method != 0 && entry.method != 8) throw IOException(App.instance.getString(R.string.ml_bad_aar))
        if (pinnedCsize <= 0 || entry.compressedSize != pinnedCsize) throw IOException(App.instance.getString(R.string.ml_aar_entry_size, entryName))
        if (entry.localHeaderOffset + 30 > total) throw IOException(App.instance.getString(R.string.ml_aar_entry_size, entryName))
        val lh = range(job, url, entry.localHeaderOffset, entry.localHeaderOffset + 29, total)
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
            val c = openRange(job, url, dataOff, dataOff + entry.compressedSize - 1, total)
            try {
                // Never read past the compressed size the archive declares for this entry.
                val raw = BoundedInputStream(c.inputStream, entry.compressedSize)
                val input = if (inflater != null) InflaterInputStream(raw, inflater, 1 shl 16) else raw
                input.use { inp -> tmp.outputStream().use { out ->
                    try { ModelInstaller.pump(inp, out, md, 0, size, Models.RUNTIME, "Runtime", 512 shl 10, countReceived = false, progress = { w -> Models.notifyChanged(Models.RUNTIME, w, size) }) }
                    catch (e: ModelInstaller.PinnedSizeException) { tmp.delete(); throw e }
                } }
                Net.received.addAndGet(entry.compressedSize)
            } finally { ModelInstaller.unregister(job, c); c.disconnect() }
        } finally {
            inflater?.end()
        }
        ModelInstaller.store(tmp, dest, sha, Sha256.hex(md.digest()))
    }

    /** The archive length from a HEAD request, following up to five HTTPS redirects. */
    private fun archiveSize(job: ModelInstaller.Job, url: String): Long {
        var target = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, target, "HEAD")
            if (!ModelInstaller.register(job, c)) throw ModelInstaller.cancelledNow()
            try {
                val code = c.responseCode
                if (code in 300..399) { target = ModelInstaller.redirectTarget(target, c.getHeaderField("Location")); continue }
                if (code != 200) throw IOException(App.instance.getString(R.string.ml_http_status, code))
                val total = c.contentLengthLong
                if (total <= 0) throw IOException(App.instance.getString(R.string.ml_no_aar_size))
                return total
            } finally { ModelInstaller.unregister(job, c); c.disconnect() }
        }
        throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
    }

    /** One range request, following up to five HTTPS redirects; exactly [from]..[to] or an error. */
    private fun range(job: ModelInstaller.Job, url: String, from: Long, to: Long, total: Long): ByteArray {
        val want = (to - from + 1).toInt()
        var target = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, target, headers = mapOf("Range" to "bytes=$from-$to"))
            if (!ModelInstaller.register(job, c)) throw ModelInstaller.cancelledNow()
            try {
                val code = c.responseCode
                if (code in 300..399) { target = ModelInstaller.redirectTarget(target, c.getHeaderField("Location")); continue }
                if (code != 206) throw IOException(App.instance.getString(R.string.ml_no_range_requests, code))
                val cr = ContentRange.parse(c.getHeaderField("Content-Range"))
                if (cr == null || cr.start != from || cr.end != to || cr.total != total)
                    throw IOException(App.instance.getString(R.string.ml_bad_aar))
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
            } finally { ModelInstaller.unregister(job, c); c.disconnect() }
        }
        throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
    }

    /**
     * Opens one registered 206 response for exactly [from]..[to] of [archiveSize]; the caller
     * unregisters and closes it.
     */
    private fun openRange(job: ModelInstaller.Job, url: String, from: Long, to: Long, archiveSize: Long): HttpURLConnection {
        var target = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, target, headers = mapOf("Range" to "bytes=$from-$to"))
            c.readTimeout = 60_000
            if (!ModelInstaller.register(job, c)) throw ModelInstaller.cancelledNow()
            var keep = false
            try {
                val code = c.responseCode
                when {
                    code in 300..399 -> target = ModelInstaller.redirectTarget(target, c.getHeaderField("Location"))
                    code == 206 -> {
                        val range = ContentRange.parse(c.getHeaderField("Content-Range"))
                        if (range == null || range.start != from || range.end != to || range.total != archiveSize)
                            throw IOException(App.instance.getString(R.string.ml_bad_aar))
                        keep = true; return c
                    }
                    else -> throw IOException(App.instance.getString(R.string.ml_http_for_file, code, "Runtime"))
                }
            } finally {
                if (!keep) { ModelInstaller.unregister(job, c); c.disconnect() }
            }
        }
        throw IOException(App.instance.getString(R.string.ml_no_usable_response, "Runtime"))
    }
}
