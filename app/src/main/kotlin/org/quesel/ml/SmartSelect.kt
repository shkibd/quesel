package org.quesel.ml

import android.graphics.RectF
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.vision.Box
import org.quesel.core.vision.ObjectDetector
import org.quesel.core.vision.ObjectSelector

/**
 * The object under a tap: PP-PicoDet on a crop around the finger, plus the image region the
 * accessibility tree reported and the edge-based region finder. Pure work in
 * [org.quesel.core.vision]; this object only supplies the downloaded model and keeps the idle
 * unload timer from closing it mid-run. Call from a worker thread.
 */
object SmartSelect {
    const val PACK = "select-picodet"

    val ready get() = Models.installed(PACK)

    fun missing(): List<String> = if (ready) emptyList() else listOf(PACK)

    fun select(img: ArgbImage, tapX: Float, tapY: Float, region: RectF?): Box? = Runtime.use {
        val detector = if (ready) ObjectDetector(Runtime.ncnn(
            Models.file(PACK, "picodet.param"), Models.file(PACK, "picodet.bin"),
            threads = Runtime.threads())) else null
        val r = region?.let { Box(it.left, it.top, it.right, it.bottom) }
        ObjectSelector(detector).select(img, tapX, tapY, r)
    }
}
