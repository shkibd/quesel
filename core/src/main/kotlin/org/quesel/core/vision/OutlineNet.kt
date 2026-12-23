package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnInput
import org.quesel.core.ocr.NcnnNet
import java.io.IOException

/** The outline networks as [ScreenOutlines] uses them, so its rules are testable without a model. */
interface OutlineNet {
    /** How the work of many small pieces is shared out. */
    val workers: Workers

    /** Everything the network takes for something on the screen: one run, once per screen. */
    fun look(img: ArgbImage): List<Find>

    /** What [decode] needs to know about the screen: slow, once per screen, and only for a tap that [look] has no answer for. */
    fun encode(img: ArgbImage): Features

    /** The masks for whatever is at one point ([EdgeTam.pointPrompt]). */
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

    /**
     * One find. [mask] is a [Yoloe.GRID_W] x [Yoloe.GRID_H] grid of logits. The others are logits too: how sure it is an object at
     * all ([sure]), and how well the best name for a [thing], for something [loose] (a verb, a
     * style) and for [scenery] (sky, darkness, a whole picture) fits.
     */
    class Find(val mask: FloatArray, val sure: Float, val thing: Float, val loose: Float, val scenery: Float)

    /** The encoder's answer, with the shape of each part. */
    class Features(val parts: List<Pair<FloatArray, IntArray>>)

    /** [count] logit grids of [EdgeTam.GRID_W] x [EdgeTam.GRID_H] one after another, each with the network's own quality guess. */
    class Masks(val logits: FloatArray, val quality: FloatArray) {
        val count: Int get() = quality.size
    }
}

/**
 * The networks in ncnn. [finder] is YOLOE and [names] its vocabulary; [encoder] and [decoder] are
 * EdgeTAM, asked for only where a tap needs them, so they are loaded on first use.
 */
class NcnnOutlineNet(private val finder: NcnnNet, private val names: NcnnNet, private val encoder: () -> NcnnNet, private val decoder: () -> NcnnNet,
                     override val workers: OutlineNet.Workers) : OutlineNet {
    override fun look(img: ArgbImage): List<OutlineNet.Find> {
        val levels = Yoloe.STRIDES.size
        val out = finder.runInputs(listOf(NcnnInput("in0", Yoloe.tensor(img), 3, Yoloe.HEIGHT, Yoloe.WIDTH)),
            indices(finder, *Array(levels * Yoloe.OUTPUTS + 1) { "out$it" })).map { it.first }
        val named = (0 until levels).flatMap { l ->
            val at = l * Yoloe.OUTPUTS
            name(l, Yoloe.places(l, out[at], out[at + 1], out[at + 2], out[at + 3]))
        }
        return workers.map(Yoloe.distinct(named)) { f -> OutlineNet.Find(Yoloe.mask(f.place, out.last()), f.place.sure, f.thing, f.loose, f.scenery) }
    }

    /** Each level has a vocabulary of its own; the network gives the best fit of each kind of name for every row. */
    private fun name(level: Int, places: List<Yoloe.Place>): List<Yoloe.Named> {
        if (places.isEmpty()) return emptyList()
        val rows = FloatArray(places.size * Yoloe.NAME)
        places.forEachIndexed { i, p -> p.name.copyInto(rows, i * Yoloe.NAME) }
        val fit = names.runInputs(listOf(NcnnInput("in$level", rows, places.size, Yoloe.NAME)), indices(names, "out$level")).first().first
        if (fit.size != places.size * 3) throw IOException("the name network returned an unexpected size")
        return places.mapIndexed { i, p -> Yoloe.Named(p, fit[3 * i], fit[3 * i + 1], fit[3 * i + 2]) }
    }

    override fun encode(img: ArgbImage): OutlineNet.Features {
        val net = encoder()
        val input = NcnnInput("in0", EdgeTam.tensor(img), 3, EdgeTam.HEIGHT, EdgeTam.WIDTH)
        return OutlineNet.Features(net.runInputs(listOf(input), indices(net, "out0", "out1", "out2")))
    }

    override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
        val net = decoder()
        val inputs = ArrayList<NcnnInput>(features.parts.size + 2)
        features.parts.forEachIndexed { i, (data, shape) -> inputs += NcnnInput("in$i", data, *shape) }
        inputs += NcnnInput("in${inputs.size}", coords, EdgeTam.POINTS, 2)
        inputs += NcnnInput("in${inputs.size}", labels, EdgeTam.POINTS)
        val (masks, quality) = net.runInputs(inputs, indices(net, "out0", "out1"))
        val plane = EdgeTam.GRID_W * EdgeTam.GRID_H
        if (masks.first.size != quality.first.size * plane) throw IOException("the outline network returned an unexpected mask size")
        return OutlineNet.Masks(masks.first, quality.first)
    }

    private fun indices(net: NcnnNet, vararg names: String) = IntArray(names.size) { i ->
        net.outputs.indexOf(names[i]).also { if (it < 0) throw IOException("the outline network has no ${names[i]}") }
    }
}
