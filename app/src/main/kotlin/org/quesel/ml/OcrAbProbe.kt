package org.quesel.ml

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.PrintWriter
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.runSafely
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.OcrTextWords
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.TextLine
import org.quesel.core.queselocr.QueselOcrBridge
import org.quesel.core.queselocr.QueselOcrProbeLine
import org.quesel.core.queselocr.QueselOcrProbeRecord
import org.quesel.core.queselocr.QueselOcrProbeWord
import org.quesel.core.queselocr.QueselOcrReport
import org.quesel.core.queselocr.QueselOcrStageTimes
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.OcrSpeed

/**
 * Debug/bench-only A/B probe: `ocr_ab_dir=<dir inside external files>` runs every PNG/JPG in
 * that folder with the chosen engine (`ocr_ab_engine=classic|quesel-ocr`) and speed
 * (`ocr_ab_speed=fast|balanced|accurate`), through the same [LocalOcr.run] the overlay uses,
 * decoding each image outside the timed region. `repeat=N` reruns each image N times (first
 * run stored as `cold_ms`); `scripts=latin,cjk,...` sets the Classic script setting for the
 * run and restores it afterwards, as are the engine and speed settings. Writes
 * `<dir>/ocr_ab_<engine>_<speed>.jsonl` in the Quesel OCR CLI format plus a final summary record.
 * Logs only counts and timings, never screen text.
 */
object OcrAbProbe {
    fun run(
        context: Context,
        path: String,
        engineName: String,
        speedName: String,
        scripts: String?,
        times: Int,
        maxSide: Int,
    ) {
        if (!BuildConfig.TEST_HOOKS) return
        val dir = HookFiles.dir(context, path, "OCR_AB") ?: return
        val engine = OcrEngine.of(engineName)
        val speed = OcrSpeed.of(speedName)
        if (engine == null || speed == null) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_AB rejected: bad engine/speed")
            return
        }
        val files = dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".png", true) || it.name.endsWith(".jpg", true) || it.name.endsWith(".jpeg", true)) }
            ?.filter { HookFiles.inside(dir, it) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) {
            if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_AB no PNG/JPG in the folder")
            return
        }
        val reps = times.coerceAtLeast(1)
        val side = maxSide.coerceIn(320, 4096)
        val profile = if (engine == OcrEngine.QUESEL_OCR) QueselOcrBridge.profileFor(speed) else speed.wire
        val out = File(dir, "ocr_ab_${engine.wire}_${speed.wire}.jsonl")
        val sp = Prefs.sp
        val oldEngine = if (sp.contains("ocr_engine")) runSafely { sp.getString("ocr_engine", null) }.getOrNull() else null
        val oldSpeed = if (sp.contains("ocr_speed")) runSafely { sp.getString("ocr_speed", null) }.getOrNull() else null
        val oldScripts = if (sp.contains("ocr_scripts")) runSafely { sp.getStringSet("ocr_scripts", null) }?.getOrNull()?.toSet() else null
        val hadEngine = sp.contains("ocr_engine")
        val hadSpeed = sp.contains("ocr_speed")
        val hadScripts = sp.contains("ocr_scripts")

        App.bg.execute {
            runSafely {
                try {
                    Prefs.put("ocr_engine", engine.wire)
                    Prefs.put("ocr_speed", speed.wire)
                    if (scripts != null) {
                        val ids = Script.known(scripts.split(',').map { it.trim() }.filter { it.isNotEmpty() })
                        Prefs.put("ocr_scripts", ids.mapTo(LinkedHashSet()) { it.id })
                    }
                    Runtime.unloadAll()
                    LocalOcr.invalidate()

                    var images = 0
                    val medians = ArrayList<Double>()
                    PrintWriter(out).use { writer ->
                        for (file in files) {
                            val bitmap = runSafely { BitmapFactory.decodeFile(file.path) }.getOrNull()
                            if (bitmap == null) {
                                val record = QueselOcrProbeRecord(file.name, engine.wire, 0, 0, emptyList(), null, null, emptyList(), error = "could not decode")
                                writer.println(QueselOcrReport.recordJson(record)); writer.flush()
                                images++
                                continue
                            }
                            val img = runSafely { bitmap.argb() }.getOrNull()
                            bitmap.recycle()
                            if (img == null) {
                                val record = QueselOcrProbeRecord(file.name, engine.wire, 0, 0, emptyList(), null, null, emptyList(), error = "could not read pixels")
                                writer.println(QueselOcrReport.recordJson(record)); writer.flush()
                                images++
                                continue
                            }
                            val latencies = ArrayList<Double>(reps)
                            var lines: List<QueselOcrProbeLine> = emptyList()
                            var stages: QueselOcrStageTimes? = null
                            var missing: List<String> = emptyList()
                            var error: String? = null
                            repeat(reps) {
                                val t0 = SystemClock.elapsedRealtimeNanos()
                                val result = runSafely { LocalOcr.run(img, side) }
                                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
                                latencies.add(ms)
                                result.onSuccess { read ->
                                    error = null
                                    lines = probeLines(read)
                                    if (engine == OcrEngine.QUESEL_OCR) {
                                        stages = QueselOcr.lastStages
                                        missing = QueselOcr.lastMissing
                                    } else {
                                        val st = LocalOcr.lastRun
                                        if (st != null) {
                                            stages = QueselOcrStageTimes(
                                                0.0, 0.0, st.detMs.toDouble(), 0.0, 0.0, 0.0, 0.0,
                                                st.readMs.toDouble(), st.totalMs.toDouble(),
                                            )
                                        }
                                    }
                                }.onFailure {
                                    error = it.message ?: it.javaClass.simpleName
                                }
                            }
                            val record = QueselOcrProbeRecord(
                                file.name, engine.wire, img.width, img.height, latencies,
                                latencies.firstOrNull(), stages, lines, missing, error,
                            )
                            writer.println(QueselOcrReport.recordJson(record)); writer.flush()
                            if (latencies.isNotEmpty()) medians.add(QueselOcrReport.median(latencies))
                            images++
                        }
                        val peakMb = HookFiles.vmHwmKb().let { if (it >= 0) it / 1024.0 else 0.0 }
                        writer.println(QueselOcrReport.summaryJson(engine.wire, profile, images, medians, peakMb))
                        writer.flush()
                    }
                    if (BuildConfig.DEBUG) Log.i("Quesel", "OCR_AB done $images images, ${engine.wire}/$profile, ${medians.size} medians")
                } finally {
                    Prefs.put("ocr_engine", if (hadEngine) oldEngine else null)
                    Prefs.put("ocr_speed", if (hadSpeed) oldSpeed else null)
                    Prefs.put("ocr_scripts", if (hadScripts) oldScripts else null)
                    Runtime.unloadAll()
                    LocalOcr.invalidate()
                }
            }.onFailure {
                if (BuildConfig.DEBUG) Log.w("Quesel", "OCR_AB failed: ${it.message}")
            }
        }
    }

    private fun probeLines(lines: List<TextLine>): List<QueselOcrProbeLine> = lines.map { line ->
        val words = OcrTextWords.words(listOf(line)).map { w ->
            QueselOcrProbeWord(
                w.text,
                Quad(
                    floatArrayOf(w.left, w.right, w.right, w.left),
                    floatArrayOf(w.top, w.top, w.bottom, w.bottom),
                ),
                line.confidence,
            )
        }
        QueselOcrProbeLine(line.text, line.quad, line.confidence, words)
    }
}
