package org.quesel.ui

import android.graphics.Bitmap
import org.quesel.Prefs
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.composeCrops
import java.io.ByteArrayOutputStream

/**
 * The picture uploaded when several areas are searched together: their crops laid out in one
 * image, in selection order, so a search service sees them as distinct pictures rather than as
 * one scene. It is encoded like any single selection, within the usual upload limit.
 */
object MultiSearch {
    fun jpeg(parts: List<ArgbImage>, maxSide: Int = Prefs.imageMaxSide, quality: Int = Prefs.imageQuality): ByteArray {
        val combined = composeCrops(parts, maxSide, gap = maxOf(2, maxSide / 128))
        val bitmap = Bitmap.createBitmap(combined.width, combined.height, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        try {
            bitmap.setPixels(combined.pixels, 0, combined.width, 0, 0, combined.width, combined.height)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 95), out)) { "could not encode the combined image" }
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
