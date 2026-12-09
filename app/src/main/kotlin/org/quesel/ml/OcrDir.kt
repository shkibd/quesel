package org.quesel.ml

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.App
import org.quesel.BuildConfig
import java.io.File
import java.io.PrintWriter

/**
 * Test hook (debug and bench builds only, never release): reads every PNG in a directory under
 * the app's external files directory through [LocalOcr.run] with the current settings and
 * appends one JSON object per image and repeat to `ocr_results.jsonl` there. It logs only in
 * debug builds; in bench builds the finished JSONL (one line per image and repeat) is the signal. `maxSide` is 1600 like a full-screen read, or
 * 1280 like the read of a selection.
 *
 * The directory must resolve inside `getExternalFilesDir(null)`; `..` and symlinks that leave
 * that directory are rejected before any work starts.
 */
object OcrDir {
    fun run(context: Context, path: String, times: Int, maxSide: Int = 1600) {
        if (!BuildConfig.TEST_HOOKS) return
        val root = context.getExternalFilesDir(null)?.canonicalFile ?: run {
            // Right after an install the external files dir can be unavailable; start again.
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_DIR rejected $path: external files dir unavailable, start the app again")
            return
        }
        val dir = runCatching { File(path).canonicalFile }.getOrNull()
        if (dir == null || dir == root || !dir.path.startsWith(root.path + File.separator)) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_DIR rejected $path: not inside ${root.path}")
            return
        }
        if (!dir.isDirectory && !dir.mkdirs()) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_DIR could not create ${dir.path}")
            return
        }
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png", ignoreCase = true) }
            ?.filter { it.canonicalFile.path.startsWith(dir.path + File.separator) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_DIR no PNGs in ${dir.path}")
            return
        }
        val reps = times.coerceAtLeast(1)
        val out = File(dir, "ocr_results.jsonl")
        App.bg.execute {
            var count = 0
            PrintWriter(out).use { writer ->
                for (file in files) {
                    repeat(reps) { r ->
                        val object0 = JSONObject().put("file", file.name).put("repeat", r)
                        val bitmap = BitmapFactory.decodeFile(file.path)
                        if (bitmap == null) {
                            object0.put("error", "could not decode PNG")
                        } else {
                            try {
                                val lines = LocalOcr.run(bitmap.argb(), maxSide.coerceIn(320, 4096))
                                val stats = LocalOcr.lastRun
                                if (stats != null) {
                                    object0.put("det_ms", stats.detMs)
                                        .put("reader_ms", stats.readMs)
                                        .put("total_ms", stats.totalMs)
                                        .put("latin_calls", stats.latinCalls)
                                        .put("cyrillic_calls", stats.cyrillicCalls)
                                        .put("readers", JSONArray(stats.readers))
                                        .put("gated", stats.gated)
                                        .put("max_side", maxSide.coerceIn(320, 4096))
                                }
                                val arr = JSONArray()
                                for (line in lines) {
                                    val b = line.quad.bounds()
                                    val box = JSONArray().put(b[0].toDouble()).put(b[1].toDouble())
                                        .put(b[2].toDouble()).put(b[3].toDouble())
                                    arr.put(JSONObject().put("text", line.text)
                                        .put("confidence", line.confidence.toDouble()).put("box", box))
                                }
                                object0.put("lines", arr)
                            } catch (e: Exception) {
                                object0.put("error", e.message ?: e.javaClass.simpleName)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                        object0.put("vmhwm_kb", vmHwmKb())
                        writer.println(object0)
                        writer.flush()
                        count++
                    }
                }
            }
            if (BuildConfig.DEBUG) Log.i("Quesel", "OCR_DIR done $count")
        }
    }

    /** Peak resident set size of this process so far, in KiB. A test hook: -1 when /proc is unreadable. */
    private fun vmHwmKb(): Long = runCatching {
        File("/proc/self/status").useLines { lines -> lines.first { it.startsWith("VmHWM:") } }
            .substringAfter(":").trim().substringBefore(" ").toLong()
    }.getOrDefault(-1)
}
