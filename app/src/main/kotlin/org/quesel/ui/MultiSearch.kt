package org.quesel.ui

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Region
import org.quesel.core.ocr.composeCrops
import org.quesel.core.ocr.composeRegions
import org.quesel.core.ocr.cutOut

/**
 * The picture uploaded when several areas are searched together: their crops laid out in one
 * image, in selection order, so a search service sees them as distinct pictures rather than as
 * one scene. It is encoded like any single selection, within the usual upload limit. An object
 * searched without its background goes the same way.
 */
object MultiSearch {
    /**
     * [rects] of [frame] (its software pixels), each scaled straight into the composition. Where
     * [objects] has an object's edge, what lies outside it is left white.
     */
    fun jpeg(frame: ArgbImage, rects: List<android.graphics.Rect>, objects: List<FloatArray?> = emptyList(), maxSide: Int = Prefs.imageMaxSide, quality: Int = Prefs.imageQuality): ByteArray {
        val regions = rects.map {
            val l = it.left.coerceIn(0, frame.width - 1); val t = it.top.coerceIn(0, frame.height - 1)
            Region(l, t, (it.right.coerceAtMost(frame.width) - l).coerceAtLeast(1), (it.bottom.coerceAtMost(frame.height) - t).coerceAtLeast(1))
        }
        val gap = maxOf(2, maxSide / 128)
        val combined = if (objects.all { it == null }) composeRegions(frame, regions, maxSide, gap)
        else composeCrops(regions.mapIndexed { i, r -> cutOut(frame, r, objects.getOrNull(i)) }, maxSide, gap)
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
