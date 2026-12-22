package org.quesel.capture

import android.graphics.Bitmap
import org.quesel.core.ocr.LongShot

/**
 * Copies the stitched rows band by band and drops each band after it is copied, so the full
 * IntArray is never held next to the full bitmap (the stitcher used to return one).
 */
internal fun LongShot.RawBands.toBitmap(): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    var row = 0
    for (i in bands.indices) {
        val band = bands[i] ?: continue
        val rows = minOf(bandRows, height - row)
        bmp.setPixels(band, 0, width, 0, row, width, rows)
        bands[i] = null
        row += rows
    }
    return bmp
}
