package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage

/**
 * Inputs of the EdgeTAM outline networks (Meta, Apache-2.0; the RepViT encoder and SAM 2 mask
 * decoder, exported for ncnn): the whole screen squashed to [WIDTH] x [HEIGHT], close to a
 * phone's own shape, and one point prompt: "what is the object here?".
 */
internal object EdgeTam {
    const val WIDTH = 448
    const val HEIGHT = 1024
    /** Decoder prompt slots: one point, the rest padding. */
    const val POINTS = 5
    /** The decoder's mask logits are a quarter of the input size. */
    const val GRID_W = WIDTH / 4
    const val GRID_H = HEIGHT / 4

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** The encoder's picture, ImageNet-normalised. */
    fun tensor(img: ArgbImage): FloatArray = Squash.tensor(img, WIDTH, HEIGHT, MEAN, STD)

    /** The object at ([x], [y]) in frame pixels as a decoder prompt: coordinates and labels, the unused slots labelled -1. */
    fun pointPrompt(x: Float, y: Float, frameW: Int, frameH: Int): Pair<FloatArray, FloatArray> =
        floatArrayOf(x * WIDTH / frameW, y * HEIGHT / frameH).copyOf(POINTS * 2) to FloatArray(POINTS) { if (it == 0) 1f else -1f }
}
