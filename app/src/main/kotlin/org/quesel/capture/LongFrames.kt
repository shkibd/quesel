package org.quesel.capture

import android.graphics.Bitmap
import android.view.WindowInsets
import android.view.WindowManager
import org.quesel.core.ocr.LongShot

/**
 * The status bar (with the cutout) and navigation bar heights in screen pixels: fixed rows of
 * every long-capture frame, even when the clock or an icon in them changes during the capture.
 */
internal fun systemBars(svc: EdgeService): Pair<Int, Int> = runCatching { // unknown insets: stitch the whole frame
    val insets = svc.getSystemService(WindowManager::class.java).maximumWindowMetrics.windowInsets
    val type = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
    val i = insets.getInsetsIgnoringVisibility(type)
    i.top to i.bottom
}.getOrDefault(0 to 0)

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
