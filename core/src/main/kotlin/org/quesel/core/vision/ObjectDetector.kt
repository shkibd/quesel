package org.quesel.core.vision

import org.quesel.core.geom.Weights
import org.quesel.core.geom.bilinear
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnNet
import java.io.IOException

/**
 * Anything that can propose an object box for a tap (the real detector or a test double).
 */
interface BoxDetector {
    fun detect(img: ArgbImage, tapX: Float, tapY: Float, cropSide: Int = 800,
               scoreThreshold: Float = 0.30f): PicoDet.Detection?
}

/**
 * Class-agnostic-enough object selection around a tap with PP-PicoDet (COCO's 80 classes).
 * The detector runs on a square crop around the finger (the screen area a person is pointing
 * at), so objects seen in feeds and web pages arrive at a useful size. The chosen box is the
 * smallest detection containing the tap; the caller falls back to an image region or the fixed
 * square when nothing is found.
 */
class ObjectDetector(private val net: NcnnNet, val inputSize: Int = PicoDet.INPUT) : BoxDetector {

    init {
        require(inputSize == PicoDet.INPUT) { "the converted model is fixed at 320x320" }
        require(net.outputs.size == PicoDet.OUTPUTS) {
            "the PicoDet export has ${net.outputs.size} outputs, expected ${PicoDet.OUTPUTS}"
        }
    }

    override fun detect(img: ArgbImage, tapX: Float, tapY: Float, cropSide: Int,
                        scoreThreshold: Float): PicoDet.Detection? {
        val w = img.width; val h = img.height
        val side = minOf(cropSide, w, h)
        if (side < 64) return null
        val ox = (tapX - side / 2f).coerceIn(0f, (w - side).toFloat())
        val oy = (tapY - side / 2f).coerceIn(0f, (h - side).toFloat())
        val tensor = FloatArray(3 * inputSize * inputSize)
        cropToTensor(img, ox.toInt(), oy.toInt(), side, inputSize, tensor)
        // A failed ncnn call (a bad crop, an inference error) leaves the fixed square, as the
        // smart-selection compromise says; Errors (OOM, a missing native symbol) must propagate.
        val outputs = try {
            net.runAll(tensor, intArrayOf(1, 3, inputSize, inputSize))
        } catch (e: IOException) {
            return null
        }
        // decodeAll throws if a feature level is missing/mis-shaped: a changed export fails
        // loudly here instead of selecting nothing on every tap.
        val dets = PicoDet.decodeAll(outputs, ox, oy, side.toFloat() / inputSize, side.toFloat() / inputSize,
            w, h, scoreThreshold)
        return PicoDet.choose(dets, tapX, tapY, w, h)
    }

    /**
     * Bilinear crop to the normalised BGR CHW tensor PicoDet expects. PaddleDetection's mean and
     * scale are folded into two constants per channel, as in the C++ reference conversion.
     */
    private fun cropToTensor(src: ArgbImage, x0: Int, y0: Int, side: Int, size: Int, out: FloatArray) {
        val plane = size * size
        val x = Weights(side, size)
        val y = Weights(side, size)
        val srcW = src.width
        val px = src.pixels
        var o = 0
        for (row in 0 until size) {
            val row0 = (y0 + y.low[row]) * srcW
            val row1 = (y0 + y.high[row]) * srcW
            val fy = y.weight[row]
            for (col in 0 until size) {
                val sx0 = x0 + x.low[col]; val sx1 = x0 + x.high[col]
                val fx = x.weight[col]
                val p00 = px[row0 + sx0]; val p10 = px[row0 + sx1]
                val p01 = px[row1 + sx0]; val p11 = px[row1 + sx1]
                val b = bilinear(p00, p10, p01, p11, 0, fx, fy)
                val g = bilinear(p00, p10, p01, p11, 8, fx, fy)
                val r = bilinear(p00, p10, p01, p11, 16, fx, fy)
                out[o] = b * B_SCALE - B_OFFSET
                out[plane + o] = g * G_SCALE - G_OFFSET
                out[2 * plane + o] = r * R_SCALE - R_OFFSET
                o++
            }
        }
    }

    private companion object {
        // (x - 103.53) * 0.017429 etc., written as scale * x - offset for one multiply.
        const val B_SCALE = 0.017429f
        const val G_SCALE = 0.017507f
        const val R_SCALE = 0.017125f
        const val B_OFFSET = 103.53f * B_SCALE
        const val G_OFFSET = 116.28f * G_SCALE
        const val R_OFFSET = 123.675f * R_SCALE
    }
}
