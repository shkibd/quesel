package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.min
import kotlin.math.sqrt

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
 * The objects of one frozen screen, found by asking the outline network "what is here?" at a grid
 * of points over its pictures. The network always answers, also about background, so its answers
 * are judged by what they share and look like: the same outline from several points, a clean edge,
 * a useful size, and not mostly the border of the photo.
 *
 * [open] and [step] do the work a little at a time, so it can stop for a selection and go on
 * later; [marks] and [at] read what has been found so far. Safe to use from several threads: a
 * call waits for at most one network run of another.
 */
class ScreenOutlines(private val frameW: Int, private val frameH: Int) {
    private class Candidate(val mask: ObjectMask, val loop: FloatArray, val quality: Float, val base: Float,
                            val fill: Float, val solid: Float, val rough: Float, val busy: Float) {
        val share = mask.area.toFloat() / (mask.width * mask.height)
        /** Screen edges the object touches. */
        val edges = (if (mask.left == 0) 1 else 0) + (if (mask.top == 0) 1 else 0) +
            (if (mask.right == mask.width) 1 else 0) + (if (mask.bottom == mask.height) 1 else 0)
    }

    private var photo: PhotoMap? = null
    private var features: OutlineNet.Features? = null
    private val pending = ArrayList<Int>()
    private val found = ArrayList<Candidate>()

    /** Finds the pictures of [img] (the whole frame). False when the screen has none: there is nothing to [step]. */
    @Synchronized
    fun open(img: ArgbImage): Boolean {
        if (photo == null) {
            val map = PhotoMap.of(img)
            photo = map
            // Every other point first, like a chessboard: half way through, the whole screen has been covered once.
            for (colour in 0..1) for (i in 0 until COLUMNS * ROWS) {
                if ((i % COLUMNS + i / COLUMNS) % 2 == colour && map.pictureAt(cellX(i), cellY(i))) pending += i
            }
        }
        return pending.isNotEmpty()
    }

    /** Grid points still to ask. */
    val left: Int @Synchronized get() = pending.size

    /** Asks about the next grid point; false when every point has been asked. */
    @Synchronized
    fun step(net: OutlineNet, img: ArgbImage): Boolean {
        if (!open(img)) return false
        ask(net, img, pending.removeAt(0))
        return pending.isNotEmpty()
    }

    /** The objects to mark, the best first, no two of them the same; [minSide] is in frame pixels. */
    @Synchronized
    fun marks(minSide: Float, max: Int = MAX_MARKS): List<ObjectOutline> {
        val map = photo ?: return emptyList()
        val ranked = found.map { it to score(it, found) }
            .filter { (c, s) -> s >= MARK_SCORE && worthMarking(c, minSide) }.sortedByDescending { it.second }
        val kept = ArrayList<ObjectMask>()
        val marks = ArrayList<ObjectOutline>()
        for ((c, s) in ranked) {
            if (marks.size == max) break
            val repeated = kept.any { k ->
                val both = c.mask.shared(k).toFloat()
                both / (c.mask.area + k.area - both) > SAME || both / min(c.mask.area, k.area) > INSIDE
            }
            if (repeated) continue
            // A backdrop is kept without a mark, or a smaller piece of it would get one instead.
            kept += c.mask
            if (!map.isBackdrop(c.mask, c.solid)) marks += outline(c, s)
        }
        return marks
    }

    /**
     * The object under a tap at frame pixel ([x], [y]), or null when nothing there looks like one.
     * The point itself is asked, and the grid points around it that have not been: their agreement
     * tells the object from its parts. [more] is checked before each of them, to end by a deadline.
     */
    @Synchronized
    fun at(net: OutlineNet, img: ArgbImage, x: Float, y: Float, more: () -> Boolean): ObjectOutline? {
        open(img)
        val map = photo ?: return null
        val gx = (x * EdgeTam.GRID_W / frameW).toInt().coerceIn(0, EdgeTam.GRID_W - 1)
        val gy = (y * EdgeTam.GRID_H / frameH).toInt().coerceIn(0, EdgeTam.GRID_H - 1)
        // Not kept: the marks must not depend on where the user tapped.
        val own = ask(net, img, x, y)
        val near = (0 until COLUMNS * ROWS).filter { map.pictureAt(cellX(it), cellY(it)) }.sortedBy {
            val dx = cellX(it) - gx; val dy = cellY(it) - gy
            dx * dx + dy * dy
        }.take(AROUND_TAP)
        for (i in near) {
            if (!more()) break
            if (pending.remove(i)) ask(net, img, i)
        }
        val here = (own + found).filter { it.mask[gx, gy] }
        val plain = !map.pictureAt(gx, gy)
        return here.filter { it.share <= MAX_SHARE && it.edges < 3 && (!plain || worthTakingOnPlain(it)) }
            .map { it to score(it, here) }.maxByOrNull { it.second }?.let { (c, s) -> outline(c, s) }
    }

    private fun ask(net: OutlineNet, img: ArgbImage, i: Int) {
        found += ask(net, img, (i % COLUMNS + 0.5f) * frameW / COLUMNS, (i / COLUMNS + 0.5f) * frameH / ROWS)
    }

    private fun ask(net: OutlineNet, img: ArgbImage, x: Float, y: Float): List<Candidate> {
        val map = photo ?: return emptyList()
        val f = features ?: net.encode(img).also { features = it }
        val (coords, labels) = EdgeTam.pointPrompt(x, y, frameW, frameH)
        val masks = net.decode(f, coords, labels)
        return (0 until masks.count).mapNotNull { candidate(map, masks, it) }
    }

    private fun candidate(map: PhotoMap, masks: OutlineNet.Masks, k: Int): Candidate? {
        val w = EdgeTam.GRID_W; val h = EdgeTam.GRID_H
        val offset = k * w * h
        val mask = ObjectMask.of(masks.logits, w, h, offset) ?: return null
        if (mask.area < MIN_CELLS) return null
        val loop = MaskOutline.trace(masks.logits, w, h, offset) ?: return null
        val area = kotlin.math.abs(MaskOutline.signedArea(loop))
        val hull = MaskOutline.hull(loop)
        val hullArea = kotlin.math.abs(MaskOutline.signedArea(hull))
        if (area <= 0f || hullArea <= 0f) return null
        // Something large stands in front of it: it is the background, however clean its outer edge.
        if (mask.area < area * (1f - MAX_HOLE)) return null
        val rough = MaskOutline.perimeter(loop) / MaskOutline.perimeter(hull)
        val quality = masks.quality[k].coerceIn(0f, 1f)
        val size = min(1f, sqrt(mask.area.toFloat() / (w * h) / FULL_SIZE))
        return Candidate(
            mask, loop, quality, base = quality * size * (1f - map.rimShare(mask)) * min(1f, CLEAN / rough),
            fill = area / ((mask.right - mask.left) * (mask.bottom - mask.top)), solid = area / hullArea,
            rough = rough, busy = map.busyShare(mask),
        )
    }

    /** [c]'s own marks times how strongly the other answers in [among] back it. */
    private fun score(c: Candidate, among: List<Candidate>): Float {
        var backing = 0f
        for (o in among) backing += maxOf(0f, c.mask.iou(o.mask) - 0.5f) * 2f * o.quality
        return c.base * (1f + backing)
    }

    private fun worthMarking(c: Candidate, minSide: Float): Boolean {
        val w = (c.mask.right - c.mask.left).toFloat() * frameW / EdgeTam.GRID_W
        val h = (c.mask.bottom - c.mask.top).toFloat() * frameH / EdgeTam.GRID_H
        return min(w, h) >= minSide && c.share <= MAX_SHARE && c.edges < 3 && c.busy >= PhotoMap.BUSY &&
            c.fill <= MAX_FILL && c.solid >= MIN_SOLID && c.rough <= MAX_ROUGH
    }

    /** Outside a picture only a clear, separate shape counts (an app icon); cards and plain areas are the edge finder's. */
    private fun worthTakingOnPlain(c: Candidate) =
        c.edges == 0 && c.share <= PLAIN_SHARE && c.fill <= MAX_FILL && c.quality >= PLAIN_QUALITY && c.solid >= MIN_SOLID

    private fun outline(c: Candidate, score: Float) =
        ObjectOutline(MaskOutline.toFrame(c.loop, EdgeTam.GRID_W, EdgeTam.GRID_H, frameW, frameH), score)

    private fun cellX(i: Int) = ((i % COLUMNS + 0.5f) * EdgeTam.GRID_W / COLUMNS).toInt()
    private fun cellY(i: Int) = ((i / COLUMNS + 0.5f) * EdgeTam.GRID_H / ROWS).toInt()

    companion object {
        const val COLUMNS = 8
        const val ROWS = 18
        const val MAX_MARKS = 12
        private const val AROUND_TAP = 16

        // Chosen on 84 desktop screens (docs/research/objects.md): the values trade marks on the
        // labelled objects against marks around background.
        private const val MARK_SCORE = 0.6f
        /** From this share of the screen on, size no longer counts in an object's favour. */
        private const val FULL_SIZE = 0.04f
        /** An edge up to this much longer than the hull around it is clean. */
        private const val CLEAN = 1.25f
        private const val MAX_ROUGH = 1.8f
        private const val MIN_SOLID = 0.5f
        /** A mask that fills its box is a card, a photo or a screen region, not an object in a picture. */
        private const val MAX_FILL = 0.92f
        private const val MAX_SHARE = TapTarget.MAX_PICTURE_FRACTION
        private const val PLAIN_SHARE = 0.25f
        private const val PLAIN_QUALITY = 0.6f
        private const val SAME = 0.5f
        private const val INSIDE = 0.8f
        private const val MIN_CELLS = 12
        /** Share of an object its holes may take; the labelled objects stay below 0.19. */
        private const val MAX_HOLE = 0.2f
    }
}
