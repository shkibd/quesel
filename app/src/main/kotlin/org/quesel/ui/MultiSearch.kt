package org.quesel.ui

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Region
import org.quesel.core.ocr.composeRegions

/**
 * The picture uploaded when several areas are searched together: their crops laid out in one
 * image, in selection order, so a search service sees them as distinct pictures rather than as
 * one scene. It is encoded like any single selection, within the usual upload limit.
 */
object MultiSearch {
    /** [rects] of [frame] (its software pixels), each scaled straight into the composition. */
    fun jpeg(frame: ArgbImage, rects: List<android.graphics.Rect>, maxSide: Int = Prefs.imageMaxSide, quality: Int = Prefs.imageQuality): ByteArray {
        val regions = rects.map {
            val l = it.left.coerceIn(0, frame.width - 1); val t = it.top.coerceIn(0, frame.height - 1)
            Region(l, t, (it.right.coerceAtMost(frame.width) - l).coerceAtLeast(1), (it.bottom.coerceAtMost(frame.height) - t).coerceAtLeast(1))
        }
        val combined = composeRegions(frame, regions, maxSide, gap = maxOf(2, maxSide / 128))
        val bitmap = Bitmap.createBitmap(combined.width, combined.height, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        try {
            bitmap.setPixels(combined.pixels, 0, combined.width, 0, 0, combined.width, combined.height)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 95), out)) { App.instance.getString(R.string.set_encode_failed) }
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
