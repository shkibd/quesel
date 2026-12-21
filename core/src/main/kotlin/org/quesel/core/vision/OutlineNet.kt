package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnInput
import org.quesel.core.ocr.NcnnNet
import java.io.IOException

/** The outline networks as [ScreenOutlines] uses them, so its rules are testable without a model. */
interface OutlineNet {
    /** The screen's features: slow, once per screen. */
    fun encode(img: ArgbImage): Features

    /** The masks for the object at one point ([EdgeTam.pointPrompt]). */
    fun decode(features: Features, coords: FloatArray, labels: FloatArray): Masks

    class Features(val parts: List<Pair<FloatArray, IntArray>>)

    /** [count] logit grids of [EdgeTam.GRID_W] x [EdgeTam.GRID_H] one after another, each with the network's own quality guess. */
    class Masks(val logits: FloatArray, val quality: FloatArray) {
        val count: Int get() = quality.size
    }
}

/** EdgeTAM in ncnn: [encoder] in fp32 (its edges drift in fp16), [decoder] in fp16. */
class EdgeTamNet(private val encoder: NcnnNet, private val decoder: NcnnNet) : OutlineNet {
    override fun encode(img: ArgbImage): OutlineNet.Features = OutlineNet.Features(
        encoder.runInputs(
            listOf(NcnnInput("in0", EdgeTam.tensor(img), 3, EdgeTam.HEIGHT, EdgeTam.WIDTH)),
            indices(encoder, "out0", "out1", "out2"),
        ),
    )

    override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
        val inputs = ArrayList<NcnnInput>(features.parts.size + 2)
        features.parts.forEachIndexed { i, (data, shape) -> inputs += NcnnInput("in$i", data, *shape) }
        inputs += NcnnInput("in${inputs.size}", coords, EdgeTam.POINTS, 2)
        inputs += NcnnInput("in${inputs.size}", labels, EdgeTam.POINTS)
        val (masks, quality) = decoder.runInputs(inputs, indices(decoder, "out0", "out1"))
        val plane = EdgeTam.GRID_W * EdgeTam.GRID_H
        if (masks.first.size != quality.first.size * plane) throw IOException("the outline network returned an unexpected mask size")
        return OutlineNet.Masks(masks.first, quality.first)
    }

    private fun indices(net: NcnnNet, vararg names: String) = IntArray(names.size) { i ->
        net.outputs.indexOf(names[i]).also { if (it < 0) throw IOException("the outline network has no ${names[i]}") }
    }
}
