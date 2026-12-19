package org.quesel.ml

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.core.ocr6t.Ocr6tEngine
import org.quesel.runSafely
import java.io.File
import java.io.PrintWriter

/**
 * Debug hook (debug and bench builds only, never release): runs the ocr6t engine on every PNG
 * in <dir>/parity with <dir>/profiles/<profile>.txt and <dir>/models, and writes
 * <dir>/ocr6t_results.jsonl (same fields as the engine CLI reference: lines, word boxes,
 * missing models, stages). [dir] must resolve inside the app's external files directory.
 *
 * Push the exported fixtures once, e.g.
 *   adb push core/fixtures/ocr6t/. /sdcard/Android/data/org.quesel.debug/files/ocr6t/
 *   adb shell am start -n org.quesel.debug/org.quesel.ui.SettingsActivity \
 *       --es ocr6t_dir ocr6t --es ocr6t_profile best --ei repeat 1
 */
object Ocr6tProbe {
    fun run(context: Context, path: String, profileName: String, times: Int) {
        if (!BuildConfig.TEST_HOOKS) return
        val root = context.getExternalFilesDir(null)?.canonicalFile ?: run {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T rejected: external files dir unavailable")
            return
        }
        val dir = runSafely { File(path).canonicalFile }.getOrNull() ?: return
        if (!inside(root, dir)) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T rejected: not inside ${root.path}")
            return
        }
        val models = File(dir, "models")
        val profile = File(dir, "profiles/$profileName.txt")
        val images = File(dir, "parity")
        if (!inside(root, models) || !inside(root, profile) || !inside(root, images) ||
            !models.isDirectory || !profile.isFile || !images.isDirectory) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T rejected: missing models/profile/parity in ${dir.path}")
            return
        }
        val files = images.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png", ignoreCase = true) }
            ?.filter { inside(root, it) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR6T no PNGs in ${images.path}")
            return
        }
        val reps = times.coerceAtLeast(1)
        val out = File(dir, "ocr6t_results.jsonl")
        App.bg.execute {
            val started = System.currentTimeMillis()
            var count = 0
            PrintWriter(out).use { writer ->
                Ocr6tEngine.open(profile, models).use { engine ->
                    for (file in files) {
                        repeat(reps) { rep ->
                            val object0 = JSONObject().put("image", file.name).put("profile", profileName)
                                .put("repeat", rep)
                            val bitmap = BitmapFactory.decodeFile(file.path)
                            if (bitmap == null) {
                                object0.put("error", "could not decode PNG")
                            } else {
                                val image = bitmap.argb()
                                bitmap.recycle()
                                val result = runSafely { engine.run(image) }
                                val value = result.getOrNull()
                                if (value == null) {
                                    object0.put("error", result.exceptionOrNull()?.message ?: "read failed")
                                } else {
                                    object0.put("width", value.width).put("height", value.height)
                                    val missing = JSONArray()
                                    for (m in value.missingModels) missing.put(m)
                                    object0.put("missing_models", missing)
                                    val stages = JSONObject()
                                        .put("decode", value.stages.decodeMs)
                                        .put("det_pre", value.stages.detPreMs)
                                        .put("det_infer", value.stages.detInferMs)
                                        .put("det_post", value.stages.detPostMs)
                                        .put("crop", value.stages.cropMs)
                                        .put("cls", value.stages.clsMs)
                                        .put("load", value.stages.loadMs)
                                        .put("rec", value.stages.recMs)
                                        .put("total", value.stages.totalMs)
                                    object0.put("stages", stages)
                                    val lines = JSONArray()
                                    for (line in value.lines) {
                                        val points = JSONArray()
                                        for (i in 0 until 4) {
                                            points.put(JSONArray().put(line.quad.xs[i].toDouble())
                                                .put(line.quad.ys[i].toDouble()))
                                        }
                                        val words = JSONArray()
                                        for (word in line.words) {
                                            val wpoints = JSONArray()
                                            for (i in 0 until 4) {
                                                wpoints.put(JSONArray().put(word.quad.xs[i].toDouble())
                                                    .put(word.quad.ys[i].toDouble()))
                                            }
                                            words.put(JSONObject().put("text", word.text)
                                                .put("confidence", word.confidence.toDouble())
                                                .put("points", wpoints))
                                        }
                                        lines.put(JSONObject().put("text", line.text)
                                            .put("confidence", line.confidence.toDouble())
                                            .put("points", points)
                                            .put("words", words))
                                    }
                                    object0.put("lines", lines)
                                }
                            }
                            object0.put("vmhwm_kb", vmHwmKb())
                            writer.println(object0)
                            writer.flush()
                            count++
                        }
                    }
                    engine.trim()
                }
            }
            if (BuildConfig.DEBUG) {
                Log.i("Quesel", "OCR6T done $count in ${System.currentTimeMillis() - started} ms")
            }
        }
    }

    private fun inside(root: File, file: File): Boolean {
        val r = root.path
        val f = file.canonicalFile.path
        return f == r || f.startsWith(r + File.separator)
    }

    private fun vmHwmKb(): Long = runSafely {
        File("/proc/self/status").useLines { lines -> lines.first { it.startsWith("VmHWM:") } }
            .substringAfter(":").trim().substringBefore(" ").toLong()
    }.getOrDefault(-1)
}
