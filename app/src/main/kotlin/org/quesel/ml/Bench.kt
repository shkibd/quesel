package org.quesel.ml

import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.ocr.OrtNet
import org.quesel.core.ocr.PaddleRecognizer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Debug
import android.os.SystemClock
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.quesel.BuildConfig
import org.quesel.Prefs

/** On-device micro benchmark with synthetic inputs (no screenshot, no network); test builds only. */
internal object Bench {
    private const val TEST_ONLY = "The benchmark is only available in test builds."
    /**
     * Debug: line reading under several engine settings on the same 20 dense lines, to pick the
     * defaults per phone. Each row: wall time per line.
     */
    fun sweep(): String {
        if (!BuildConfig.TEST_HOOKS) return TEST_ONLY
        return try { sweepBody() } finally {
            // A failed sweep must not leave the user's thread setting or the engine flags changed.
            Prefs.put("threads", "0")
            NcnnNet.fp16Arith = true; NcnnNet.fp16Storage = true
            DebugOptions.workers = null; DebugOptions.powersave = 0; DebugOptions.recThreads = null
            NcnnNet.powersave(0); Runtime.unloadAll()
        }
    }

    private fun sweepBody(): String = buildString {
        val w = 1080; val h = 2400
        val dense = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(dense).let { dc ->
            dc.drawColor(Color.WHITE)
            val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 32f }
            for (i in 0 until 20) dc.drawText("The river rises in the northern hills and flows south through farmland $i", 60f, 120f + i * 60, dp)
        }
        val img = dense.argb(); dense.recycle()
        Runtime.unloadAll()
        val quads = Runtime.use { LocalOcr.enginesForBench().detector.detect(img, 1600) }
        append("cpu ${java.lang.Runtime.getRuntime().availableProcessors()}, big ${NcnnNet.bigCores}, ${quads.size} lines\n")
        data class Cfg(val name: String, val arith: Boolean, val storage: Boolean, val workers: Int, val threads: Int, val ps: Int)
        val big = NcnnNet.bigCores.coerceAtLeast(1)
        val cfgs = listOf(
            Cfg("fp16 store, 4x1t", false, true, 4, 1, 0),
            Cfg("fp16 arith, 4x1t", true, true, 4, 1, 0),
            Cfg("fp32, 4x1t", false, false, 4, 1, 0),
            Cfg("fp16 arith, 1x4t", true, true, 1, 4, 0),
            Cfg("fp16 arith, 1x${big}t big", true, true, 1, big, 2),
            Cfg("fp16 arith, ${big}x1t big", true, true, big, 1, 2),
            Cfg("fp16 arith, 2x2t", true, true, 2, 2, 0),
        )
        for (c in cfgs) {
            NcnnNet.fp16Arith = c.arith; NcnnNet.fp16Storage = c.storage
            DebugOptions.workers = c.workers; DebugOptions.powersave = c.ps
            Runtime.unloadAll(); DebugOptions.recThreads = c.threads
            Runtime.use {
                val r = LocalOcr.enginesForBench().recognizers[0].second
                LocalOcr.recognize(r, img, quads.take(4)) // warm-up
                val t = SystemClock.elapsedRealtime()
                val out = LocalOcr.recognize(r, img, quads)
                val ms = SystemClock.elapsedRealtime() - t
                append("${c.name}: ${ms / quads.size.coerceAtLeast(1)} ms/line (${ms} ms) ${out.firstOrNull()?.text?.take(24)}\n")
            }
        }
        // ONNX Runtime on the same lines, for comparison (debug: rec.onnx pushed to models/ort-latin).
        val onnx = java.io.File(Models.dir("ort-latin"), "rec.onnx")
        if (onnx.exists() && Models.runtimeInstalled) for (th in listOf(4, 2)) {
            Prefs.put("threads", th.toString()); Runtime.unloadAll()
            Runtime.use {
                val base = LocalOcr.enginesForBench().recognizers[0].second
                val r = PaddleRecognizer(OrtNet(Runtime.session(onnx)), base.dictForBench)
                r.recognize(img, quads.take(4))
                val t = SystemClock.elapsedRealtime()
                val out = r.recognize(img, quads)
                val ms = SystemClock.elapsedRealtime() - t
                append("onnxruntime ${th} threads, sequential: ${ms / quads.size.coerceAtLeast(1)} ms/line (${ms} ms) ${out.firstOrNull()?.text?.take(24)}\n")
            }
        }
    }

    fun run(): String = if (!BuildConfig.TEST_HOOKS) TEST_ONLY else buildString {
        val w = 1080; val h = 2400
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 44f }
        val lines = listOf("Settings", "Network rules per feature", "Zażółć gęślą jaźń 2026", "Price: 1,234.56 EUR",
            "Contact: hello@example.org", "The quick brown fox jumps over the lazy dog")
        lines.forEachIndexed { i, s -> c.drawText(s, 60f, 200f + i * 110, p) }
        val qr = QRCodeWriter().encode("https://example.org/quesel", BarcodeFormat.QR_CODE, 360, 360)
        for (y in 0 until 360) for (x in 0 until 360) if (qr[x, y]) bmp.setPixel(600 + x, 1500 + y, Color.BLACK)

        // A dense page (~55 lines of small article text), the slow case for line reading.
        val dense = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(dense).let { dc ->
            dc.drawColor(Color.WHITE)
            val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 32f }
            val words = ("The river rises in the northern hills and flows south through farmland, small towns and two " +
                "reservoirs before it reaches the sea; its basin covers about 4,200 km² and was settled early in the " +
                "Bronze Age, when trade routes followed the valley towards the coast and the markets of the plain").split(' ')
            var k = 0
            for (i in 0 until 55) {
                val sb = StringBuilder()
                while (dp.measureText(sb.toString() + " " + words[k % words.size]) < w - 120) { sb.append(words[k % words.size]).append(' '); k++ }
                dc.drawText(sb.toString().trim(), 60f, 120f + i * 41, dp)
            }
        }
        val denseImg = dense.argb(); dense.recycle()

        fun pss() = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024
        append("Memory before: ${pss()} MB PSS\n")
        var t = SystemClock.elapsedRealtime()
        val img = bmp.argb()
        val codes = Qr.scan(img)
        append("QR scan (full screen, thorough): ${SystemClock.elapsedRealtime() - t} ms, ${codes.size} found\n")
        t = SystemClock.elapsedRealtime()
        val half = Bitmap.createScaledBitmap(bmp, w / 2, h / 2, true)
        val fast = Qr.scan(half.argb(), 2f, thorough = false); half.recycle()
        append("QR scan (automatic pass, half size): ${SystemClock.elapsedRealtime() - t} ms, ${fast.size} found\n")
        if (LocalOcr.ready) {
            Runtime.unloadAll()
            t = SystemClock.elapsedRealtime()
            LocalOcr.run(img, 1600)
            val cold = SystemClock.elapsedRealtime() - t
            t = SystemClock.elapsedRealtime()
            val res = LocalOcr.run(img, 1600)
            append("OCR full screen: cold $cold ms (loading), warm ${SystemClock.elapsedRealtime() - t} ms, " +
                "${res.size} lines, ${Runtime.threads()} threads\n")
            t = SystemClock.elapsedRealtime()
            val d = LocalOcr.run(denseImg, 1600)
            append("  dense page: ${SystemClock.elapsedRealtime() - t} ms, ${d.size} lines\n")
            append("Read: ${res.joinToString(" | ") { it.text }.take(160)}\n")
            append("Memory with OCR loaded: ${pss()} MB PSS\n")
        } else append("OCR: not installed\n")
        val route = LocalMt.route("de", "en") ?: LocalMt.route("pl", "en") ?: LocalMt.route(null, Prefs.targetLang)
        if (route != null && (!LocalMt.needsRuntime(route) || Models.runtimeInstalled)) {
            t = SystemClock.elapsedRealtime()
            val out = LocalMt.translate(listOf("Das ist ein kurzer Test der Übersetzung auf dem Gerät."), route)
            append("Translation (${route.joinToString("+")}): ${SystemClock.elapsedRealtime() - t} ms → ${out[0].take(80)}\n")
            append("Memory with translation loaded: ${pss()} MB PSS\n")
        } else append("Translation: no pair installed\n")
        bmp.recycle()
        Runtime.unloadAll()
        System.gc()
        append("Memory after unload: ${pss()} MB PSS")
    }
}
