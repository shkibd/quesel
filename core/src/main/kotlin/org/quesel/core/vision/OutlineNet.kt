package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnInput
import org.quesel.core.ocr.NcnnNet
import java.io.IOException

/** The outline networks as [ScreenOutlines] uses them, so its rules are testable without a model. */
interface OutlineNet {
    /** How the work of many small runs is shared out. */
    val workers: Workers

    /** Where things are, roughly: quick, once per screen, before the first question. */
    fun look(img: ArgbImage): Clues

    /** The screen's features: slow, once per screen. */
    fun encode(img: ArgbImage): Features

    /** The masks for the object at one point or in one box ([EdgeTam.pointPrompt], [EdgeTam.boxPrompt]). */
    fun decode(features: Features, coords: FloatArray, labels: FloatArray): Masks

    /** [all] runs its jobs, up to [count] side by side, and returns when every one has ended. */
    class Workers(val count: Int, val all: (List<() -> Unit>) -> Unit) {
        fun <I, O : Any> map(items: List<I>, work: (I) -> O): List<O> {
            val out = arrayOfNulls<Any>(items.size)
            all(items.mapIndexed { i, item -> { out[i] = work(item) } })
            @Suppress("UNCHECKED_CAST") // each slot was filled by its own job, or all() threw
            return out.map { it as O }
        }
    }

    class Clues(val boxes: List<ObjectBox>, val scene: SceneMap)

    /** The encoder's answer in [parts], and the [picture] it was asked about ([EdgeTam.tensor]). */
    class Features(val parts: List<Pair<FloatArray, IntArray>>, val picture: FloatArray)

    /** [count] logit grids of [EdgeTam.GRID_W] x [EdgeTam.GRID_H] one after another, each with the network's own quality guess. */
    class Masks(val logits: FloatArray, val quality: FloatArray) {
        val count: Int get() = quality.size
    }
}

/**
 * EdgeTAM in ncnn: [encoder] in fp32 (its edges drift in fp16) on all threads, [decoder] in fp16;
 * with PP-PicoDet ([detector]) and TopFormer ([scene]) for the clues. Those three are small and run
 * often: one thread for each run and several runs side by side use a phone's cores far better.
 */
class EdgeTamNet(private val encoder: NcnnNet, private val decoder: NcnnNet,
                 private val detector: NcnnNet, private val scene: NcnnNet, override val workers: OutlineNet.Workers) : OutlineNet {
    override fun look(img: ArgbImage): OutlineNet.Clues {
        val survey = SceneMap.Survey(img)
        val search = ObjectBoxes.Search(img)
        // The longer ones first, so that no worker is left with one at the end.
        workers.all(survey.jobs { scene.runAll(it, intArrayOf(1, 3, SceneMap.INPUT, SceneMap.INPUT)) } +
            search.jobs { detector.runAll(it, intArrayOf(1, 3, PicoDet.INPUT, PicoDet.INPUT)) })
        return OutlineNet.Clues(search.boxes(), survey.map())
    }

    override fun encode(img: ArgbImage): OutlineNet.Features {
        val picture = EdgeTam.tensor(img)
        return OutlineNet.Features(encoder.runInputs(listOf(NcnnInput("in0", picture, 3, EdgeTam.HEIGHT, EdgeTam.WIDTH)),
            indices(encoder, "out0", "out1", "out2")), picture)
    }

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
