package org.quesel.ml

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.vision.EdgeTam
import org.quesel.core.vision.MaskOutline
import org.quesel.core.vision.ScreenObjects
import java.io.IOException

/**
 * Prototype: outlines that follow each marked object instead of its box. EdgeTAM's encoder runs
 * once over the whole screen (fp32: in fp16 its edges drift), then the decoder (fp16) turns each
 * detector box into a mask whose edge is traced in [MaskOutline]. The networks are read from the
 * `edgetam` model folder when present; nothing downloads them yet.
 */
object ObjectOutlines {
    const val PACK = "edgetam"
    private const val ENC_PARAM = "edgetam_enc_1024x448.ncnn.param"
    private const val ENC_BIN = "edgetam_enc_1024x448.ncnn.bin"
    private const val DEC_PARAM = "edgetam_dec_n5_1024x448.ncnn.param"
    private const val DEC_BIN = "edgetam_dec_n5_1024x448.ncnn.bin"

    /** True when all four network files are in place. Disk access: not on the main thread. */
    val ready: Boolean
        get() = listOf(ENC_PARAM, ENC_BIN, DEC_PARAM, DEC_BIN).all { Models.file(PACK, it).isFile }

    /**
     * The outline loops (frame pixels, interleaved x, y) of each marker, in the markers' order;
     * an empty list where the mask came out empty. Returns null once [cancelled]. Only inside
     * [Runtime.use].
     */
    fun trace(img: ArgbImage, markers: List<ScreenObjects.Marker>, cancelled: () -> Boolean): List<List<FloatArray>>? {
        val threads = Runtime.threads()
        val enc = Runtime.ncnn(Models.file(PACK, ENC_PARAM), Models.file(PACK, ENC_BIN), threads,
            recognizer = false, fp16 = false)
        val dec = Runtime.ncnn(Models.file(PACK, DEC_PARAM), Models.file(PACK, DEC_BIN), threads,
            recognizer = false, fp16 = true)
        val feats = enc.runInputs(
            listOf(NcnnNet.Input("in0", EdgeTam.tensor(img), 3, EdgeTam.HEIGHT, EdgeTam.WIDTH)),
            intArrayOf(index(enc, "out0"), index(enc, "out1"), index(enc, "out2")),
        )
        val logitsAt = index(dec, "out0")
        val iouAt = index(dec, "out1")
        val out = ArrayList<List<FloatArray>>(markers.size)
        for (m in markers) {
            if (cancelled()) return null
            val (coords, labels) = EdgeTam.boxPrompt(m.box, img.width, img.height)
            val res = dec.runInputs(
                listOf(
                    NcnnNet.Input("in0", feats[0].first, *feats[0].second),
                    NcnnNet.Input("in1", feats[1].first, *feats[1].second),
                    NcnnNet.Input("in2", feats[2].first, *feats[2].second),
                    NcnnNet.Input("in3", coords, EdgeTam.POINTS, 2),
                    NcnnNet.Input("in4", labels, EdgeTam.POINTS),
                ),
                intArrayOf(logitsAt, iouAt),
            )
            val (logits, shape) = res[0]
            val iou = res[1].first
            val masks = shape[0]
            val gh = shape[1]
            val gw = shape[2]
            var best = 0
            for (k in 1 until minOf(masks, iou.size)) if (iou[k] > iou[best]) best = k
            val plane = logits.copyOfRange(best * gw * gh, (best + 1) * gw * gh)
            val window = EdgeTam.gridWindow(m.box, img.width, img.height)
            val loops = MaskOutline.trace(plane, gw, gh, window)
            out.add(MaskOutline.toFrame(loops, gw, gh, img.width, img.height))
        }
        return out
    }

    private fun index(net: NcnnNet, name: String): Int =
        net.outputs.indexOf(name).takeIf { it >= 0 } ?: throw IOException("outline network has no $name")
}
