package org.quesel.ml

import android.graphics.PointF
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.FormatException
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.GenericMultipleBarcodeReader
import com.google.zxing.qrcode.detector.Detector
import org.quesel.core.ocr.ArgbImage

class Code(val text: String, val format: String, val points: List<PointF>) {
    /**
     * The code's area in frame pixels. For a QR code the reported points are the centres of the
     * finder patterns, 3.5 modules in from the edges: widen by about that much.
     */
    fun bounds(): android.graphics.RectF? = android.graphics.RectF().takeIf { bounds(it) }

    /** [bounds] without allocating: drawing a frame's codes must not create a rect per code. */
    fun bounds(out: android.graphics.RectF): Boolean {
        if (points.size < 2) return false
        out.set(points[0].x, points[0].y, points[0].x, points[0].y)
        points.forEach { out.union(it.x, it.y) }
        val grow = if (points.size >= 3) maxOf(out.width(), out.height()) * 0.14f else 0f
        out.inset(-(grow + 8f), -(grow + 8f))
        return true
    }

    /**
     * [bounds] clipped to a [width] x [height] frame in whole frame pixels: the history thumbnail
     * of the code alone. Null when there are no reliable bounds or they miss the frame entirely.
     */
    fun thumbRect(width: Int, height: Int): android.graphics.Rect? {
        val b = android.graphics.RectF()
        if (!bounds(b)) return null
        val r = org.quesel.core.geom.thumbnailRect(b.left, b.top, b.right, b.bottom, width, height) ?: return null
        return android.graphics.Rect(r.left, r.top, r.right, r.bottom)
    }
}

object Qr {
    private val formats = listOf(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC,
            BarcodeFormat.PDF_417, BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.ITF)
    private val hard = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to formats)
    private val fast = mapOf(DecodeHintType.POSSIBLE_FORMATS to formats)

    /**
     * One image's luminance source and binarizer. Build it once and pass it to [qrLike] and
     * [scan]: both read the same black matrix, so an escalated full-resolution screen is
     * binarized once instead of twice or three times.
     */
    fun prepare(img: ArgbImage): BinaryBitmap =
        BinaryBitmap(HybridBinarizer(RGBLuminanceSource(img.width, img.height, img.pixels)))

    /**
     * Finds all codes in [img]; [scale] maps points back if the image was downscaled.
     * [thorough]: TRY_HARDER (several times slower); for user selections, not the automatic whole-screen pass.
     */
    fun scan(img: ArgbImage, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f, thorough: Boolean = true): List<Code> =
        scan(prepare(img), scale, dx, dy, thorough)

    /** [scan] on an already prepared image. */
    // A screen without a barcode is the normal case; zxing signals it by throwing.
    fun scan(bitmap: BinaryBitmap, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f, thorough: Boolean = true): List<Code> = runCatching {
        GenericMultipleBarcodeReader(MultiFormatReader()).decodeMultiple(bitmap, if (thorough) hard else fast).map { r ->
            Code(r.text, r.barcodeFormat.name, r.resultPoints.orEmpty().filterNotNull().map { PointF(dx + it.x * scale, dy + it.y * scale) })
        }.distinctBy { it.text }
    }.getOrDefault(emptyList())

    /**
     * Whether zxing's QR detector finds the three finder patterns in [img]. The detector is the
     * first step of every QR decode, so a full-resolution image it rejects cannot hold a QR the
     * full-resolution multi-format pass would return: this hint escalates to that pass without
     * losing a code, while a screen with no QR-shaped structure skips it.
     */
    fun qrLike(img: ArgbImage): Boolean = qrLike(prepare(img))

    /** [qrLike] on an image [prepare] already built. */
    fun qrLike(bitmap: BinaryBitmap): Boolean = try {
        Detector(bitmap.blackMatrix).detect(fast)
        true
    } catch (e: NotFoundException) { false } catch (e: FormatException) { true }
    // Any other detector failure only means "maybe": escalating to the full pass costs time, not correctness.
    // An Error (an OOM while binarizing) is not a decoder answer and must propagate.
    catch (e: Exception) { true }
}
