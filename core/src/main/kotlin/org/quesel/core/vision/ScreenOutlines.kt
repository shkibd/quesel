package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.geom.Region
import org.quesel.core.ocr.ArgbImage
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** One object on the screen: its edge as a closed loop of frame pixels (interleaved x, y) and the box around it. */
class ObjectOutline(val loop: FloatArray, val score: Float) {
    val box: Box

    init {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = 0f; var b = 0f
        for (i in loop.indices step 2) {
            l = min(l, loop[i]); r = maxOf(r, loop[i]); t = min(t, loop[i + 1]); b = maxOf(b, loop[i + 1])
        }
        box = Box(l, t, r, b)
    }

    fun contains(x: Float, y: Float): Boolean = box.contains(x, y) && MaskOutline.contains(loop, x, y)

    /** The same outline when its image was a crop at ([dx], [dy]) of a larger one. */
    fun movedBy(dx: Int, dy: Int): ObjectOutline =
        if (dx == 0 && dy == 0) this else ObjectOutline(FloatArray(loop.size) { loop[it] + if (it % 2 == 0) dx else dy }, score)
}

/**
 * The objects of one frozen screen. One run of the finder ([OutlineNet.look]) names everything it
 * sees; each find is then judged: does the best name mean a thing rather than scenery, how sure is
 * the network that there is an object at all, and is it a whole or a part of another find.
 *
 * [prepare] does what is needed once per screen; [marks] and [at] read what it found. Where the
 * finder has no good answer to a tap (a mountain, an odd shape), [at] asks the second network about
 * that point; [warm] does the slow part of that ahead. Safe to use from several threads.
 */
class ScreenOutlines(private val frameW: Int, private val frameH: Int) {
    /** One mask that could be an object: [value] says how sure it is one, [panel] that it is a card, a chip or an icon rather than something in a picture. */
    private class Found(val mask: ObjectMask, val logits: ByteArray, val value: Float, val panel: Boolean) {
        /** The outline as shown, in frame pixels: only made for the few that are. */
        @Volatile var line: FloatArray? = null
        val share = mask.area.toFloat() / (mask.width * mask.height)
    }

    private val looking = Any()
    private var photo: PhotoMap? = null
    @Volatile private var finds: List<Found>? = null
    private val encoding = Any()
    @Volatile private var features: OutlineNet.Features? = null

    /** Whether [img] (the whole frame) shows any picture: without one there is nothing to mark. */
    fun open(img: ArgbImage): Boolean = photo(img).any

    private fun photo(img: ArgbImage): PhotoMap = synchronized(looking) { photo ?: PhotoMap.of(img).also { photo = it } }

    /** Runs what is needed once per screen, or waits for it. */
    fun prepare(net: OutlineNet, img: ArgbImage) {
        if (finds != null) return
        val map = photo(img)
        synchronized(looking) { if (finds == null) finds = net.look(img).mapNotNull { judge(it, map) } }
    }

    /** Runs what only a tap that the finder has no answer for needs, so that it does not wait. */
    fun warm(net: OutlineNet, img: ArgbImage) { encoded(net, img) }

    private fun encoded(net: OutlineNet, img: ArgbImage): OutlineNet.Features =
        features ?: synchronized(encoding) { features ?: net.encode(img).also { features = it } }

    private fun judge(f: OutlineNet.Find, map: PhotoMap): Found? {
        val mask = ObjectMask.of(f.mask, Yoloe.GRID_W, Yoloe.GRID_H) ?: return null
        if (mask.area < MIN_CELLS) return null
        val certain = Yoloe.likelihood(f.sure)
        val thing = max(Yoloe.likelihood(f.thing), if (certain >= SURE) LOOSE * Yoloe.likelihood(f.loose) else 0f)
        val share = mask.area.toFloat() / (mask.width * mask.height)
        val value = odds(thing) + OBJECT * odds(certain) - SCENERY * odds(Yoloe.likelihood(f.scenery)) + SIZE * ln(share / USUAL_SHARE)
        val fill = mask.area.toFloat() / ((mask.right - mask.left) * (mask.bottom - mask.top))
        return Found(mask, EdgeSnap.pack(f.mask, 0, f.mask.size), value,
            panel = (fill >= MAX_FILL && share >= PANEL_SHARE && certain < SURE) || map.busyShare(mask) < PhotoMap.BUSY)
    }

    /** The objects to mark, the best first, no two of them the same; [minSide] is in frame pixels. */
    fun marks(img: ArgbImage, minSide: Float, workers: OutlineNet.Workers, max: Int = MAX_MARKS): List<ObjectOutline> =
        best(finds.orEmpty().filter { worthMarking(it, minSide) }, max).map { outline(it, img, workers) }

    /**
     * The smaller objects in [region] (frame pixels), as [marks]: who circled something looks at it
     * closely, so less sure finds count too. [chosen] is the object the region was drawn around: it
     * is not one of its own parts.
     */
    fun parts(net: OutlineNet, img: ArgbImage, region: Box, chosen: Box?, minSide: Float): List<ObjectOutline> {
        prepare(net, img)
        val smaller = finds.orEmpty().filter {
            val box = it.box()
            worthMarking(it, minSide, PART_VALUE) && box.inside(region) >= PART_INSIDE &&
                box.area < LARGEST_PART * (chosen ?: region).area && (chosen == null || box.iou(chosen) < SAME_BOX)
        }
        return best(smaller, MAX_MARKS).map { outline(it, img, net.workers) }
    }

    private fun Box.inside(o: Box): Float {
        val w = min(right, o.right) - max(left, o.left); val h = min(bottom, o.bottom) - max(top, o.top)
        return if (w <= 0f || h <= 0f || area <= 0f) 0f else w * h / area
    }

    /** The surest of [finds], no two of them the same. */
    private fun best(finds: List<Found>, max: Int): List<Found> {
        val kept = ArrayList<Found>()
        for (f in finds.sortedByDescending { it.value }) if (kept.none { it.mask.iou(f.mask) >= SAME }) kept += f
        return whole(kept).take(max)
    }

    /**
     * Of finds inside one another either the outer one or the inner ones: a dog and its head are
     * one dog, but a table with three plates on it is three plates.
     */
    private fun whole(finds: List<Found>): List<Found> {
        val left = finds.toMutableList()
        for (outer in finds.sortedByDescending { it.mask.area }) {
            if (outer !in left) continue
            val inner = left.filter { it !== outer && it.isIn(outer) }
            if (inner.isEmpty()) continue
            val side = inner.filter { i -> inner.none { it !== i && i.isIn(it) } }.map { it.value }.sortedDescending()
            val several = side.size >= 2 && (side[0] + side[1]) / 2 > outer.value - SEVERAL
            if (several || inner.maxOf { it.value } - outer.value > SURER) left -= outer else left -= inner.toSet()
        }
        return left
    }

    private fun Found.isIn(o: Found) = mask.area < o.mask.area && mask.shared(o.mask) >= INSIDE * mask.area

    /**
     * The object under a tap at frame pixel ([x], [y]), or null when nothing there looks like one:
     * the best find there, otherwise the second network's answer about this very point, unless
     * [wanted] says that the tap is over.
     */
    fun at(net: OutlineNet, img: ArgbImage, x: Float, y: Float, wanted: () -> Boolean): ObjectOutline? {
        prepare(net, img)
        val best = finds.orEmpty().filter { it.share <= MAX_SHARE && it.covers(x, y) }.maxByOrNull { it.value }
        val found = if (best != null && best.value >= TAP_VALUE) best else if (wanted()) ask(net, img, x, y) else null
        return found?.let { outline(it, img, net.workers) }
    }

    /**
     * The object that [circle] (frame pixels) was drawn around, or null when it holds none or
     * several. The second network is only asked about a picture: a circle around text is common,
     * and waiting for it there would find nothing.
     */
    fun inside(net: OutlineNet, img: ArgbImage, circle: Box, wanted: () -> Boolean): ObjectOutline? {
        prepare(net, img)
        val sure = finds.orEmpty().filter { it.share <= MAX_SHARE && it.value >= TAP_VALUE }
        val pick = CircledObject.pick(circle, sure.map { it.box() })
        val found = when {
            pick.index >= 0 -> sure[pick.index]
            pick.several || !wanted() || !photo(img).pictureAt(circle.centerX / frameW, circle.centerY / frameH) -> null
            else -> ask(net, img, circle.centerX, circle.centerY)?.takeIf { CircledObject.pick(circle, listOf(it.box())).index == 0 }
        }
        return found?.let { outline(it, img, net.workers) }
    }

    private fun Found.box(): Box {
        val x = frameW.toFloat() / mask.width; val y = frameH.toFloat() / mask.height
        return Box(mask.left * x, mask.top * y, mask.right * x, mask.bottom * y)
    }

    private fun Found.covers(x: Float, y: Float) = mask[(x * mask.width / frameW).toInt(), (y * mask.height / frameH).toInt()]

    private fun ask(net: OutlineNet, img: ArgbImage, x: Float, y: Float): Found? {
        val question = EdgeTam.pointPrompt(x, y, frameW, frameH)
        val masks = net.decode(encoded(net, img), question.first, question.second)
        val plain = !photo(img).pictureAt(x / frameW, y / frameH)
        val cells = EdgeTam.GRID_W * EdgeTam.GRID_H
        return (0 until masks.count).mapNotNull { k ->
            ObjectMask.of(masks.logits, EdgeTam.GRID_W, EdgeTam.GRID_H, k * cells)
                ?.let { Found(it, EdgeSnap.pack(masks.logits, k * cells, cells), masks.quality[k], panel = false) }
        }.filter { it.mask.area >= MIN_CELLS && it.covers(x, y) && if (plain) isSeparate(it) else it.share <= MAX_SHARE && it.mask.edges < 3 }
            .maxByOrNull { it.value + WHOLE * ln(it.share / USUAL_SHARE) }
    }

    private fun worthMarking(f: Found, minSide: Float, least: Float = MARK_VALUE): Boolean {
        val w = (f.mask.right - f.mask.left).toFloat() * frameW / f.mask.width
        val h = (f.mask.bottom - f.mask.top).toFloat() * frameH / f.mask.height
        return f.value >= least && !f.panel && f.share <= MAX_SHARE && min(w, h) >= minSide
    }

    /** Outside a picture only a clear, separate shape counts (an app icon); cards and plain areas are the edge finder's. */
    private fun isSeparate(f: Found): Boolean {
        val m = f.mask
        return m.edges == 0 && f.share <= PLAIN_SHARE && m.area <= MAX_FILL * (m.right - m.left) * (m.bottom - m.top) && f.value >= PLAIN_QUALITY
    }

    private fun outline(f: Found, img: ArgbImage, workers: OutlineNet.Workers): ObjectOutline {
        val line = f.line ?: run {
            val snapped = EdgeSnap.line(f.logits, f.mask, img, workers)
            if (snapped != null) MaskOutline.toFrame(snapped, EdgeSnap.WIDTH, EdgeSnap.HEIGHT, frameW, frameH)
            else MaskOutline.toFrame(checkNotNull(MaskOutline.trace(FloatArray(f.logits.size) { f.logits[it].toFloat() }, f.mask.width, f.mask.height)), f.mask.width, f.mask.height, frameW, frameH)
        }.also { f.line = it }
        return ObjectOutline(line, f.value)
    }

    companion object {
        const val MAX_MARKS = 12
        /** Images between these height-to-width ratios are squashed to the networks' input as they are. */
        private const val SQUAREST = 1.3f
        private const val TALLEST = 2.6f

        /**
         * The part of a [width] x [height] image to look at for a tap at ([x], [y]): all of an upright
         * screen, but only a window around the finger in a landscape screen or a long screenshot,
         * which would be squashed beyond recognition.
         */
        fun window(width: Int, height: Int, x: Float, y: Float): Region {
            val w = minOf(width, (height / SQUAREST).toInt()).coerceAtLeast(1)
            val h = minOf(height, (width * TALLEST).toInt()).coerceAtLeast(1)
            return Region((x - w / 2f).toInt().coerceIn(0, width - w), (y - h / 2f).toInt().coerceIn(0, height - h), w, h)
        }

        // How sure a find is an object, from three likelihoods and its size. Chosen on 80 photo
        // screens and 50 memes and checked on 80 other screens (docs/research/objects.md).
        /** From this likelihood on the network is sure of an object, whatever its name. */
        private const val SURE = 0.3f
        /** What a name that is no thing's (a verb, a style) counts against one that is. */
        private const val LOOSE = 0.6f
        private const val OBJECT = 0.5f
        private const val SCENERY = 0.15f
        private const val SIZE = 0.15f
        private const val USUAL_SHARE = 0.03f
        private const val MARK_VALUE = 0f
        /** The same for the smaller objects in what was circled. */
        private const val PART_VALUE = -0.7f
        private const val PART_INSIDE = 0.7f
        /** Larger than this share of what was circled it is that itself. */
        private const val LARGEST_PART = 0.6f
        private const val SAME_BOX = 0.6f
        /** Under this the second network knows better what was tapped. */
        private const val TAP_VALUE = -1f

        /** Between the second network's answers its own guess of their quality favours small parts too much. */
        private const val WHOLE = 0.3f

        /** A large mask that fills its box is a card, a photo or a screen region, unless the network is sure of an object. */
        private const val MAX_FILL = 0.93f
        private const val PANEL_SHARE = 0.08f
        private const val MAX_SHARE = TapTarget.MAX_PICTURE_FRACTION
        private const val SAME = 0.75f
        private const val INSIDE = 0.8f
        /** How much surer an inner find must be to stand for the outer one. */
        private const val SURER = 1.5f
        /** Several inner finds stand for the outer one unless it is surer by this much. */
        private const val SEVERAL = 0.5f
        private const val MIN_CELLS = 12
        private const val PLAIN_SHARE = 0.25f
        private const val PLAIN_QUALITY = 0.6f

        private fun odds(p: Float): Float = p.coerceIn(0.001f, 0.999f).let { ln(it / (1 - it)) }
    }
}
