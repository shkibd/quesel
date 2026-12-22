package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.abs
import kotlin.math.ln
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
 * The objects of one frozen screen, found by asking the outline network "what is here?" about every
 * clue ([OutlineNet.look]) and then at a grid of points over the screen's pictures. The network
 * always answers, also about background, so each answer is judged: is it something other than sky,
 * ground or wall with sky, ground or wall around it, does it match a clue as a whole, do several
 * answers agree, is it a useful size.
 *
 * [open] and [step] do the work a little at a time, so it can stop for a selection and go on
 * later; [marks] and [at] read what has been found so far. Safe to use from several threads: a
 * call waits for at most one network run of another.
 */
class ScreenOutlines(private val frameW: Int, private val frameH: Int) {
    private class Candidate(val mask: ObjectMask, val loop: FloatArray, val logits: ByteArray, val quality: Float, val base: Float,
                            val background: Float, val fill: Float, val busy: Float) {
        /** The outline as shown, in frame pixels: only made for the few that are. */
        var line: FloatArray? = null
        val share = mask.area.toFloat() / (mask.width * mask.height)
    }

    private var photo: PhotoMap? = null
    private var clues: OutlineNet.Clues? = null
    private var shapes: List<ObjectMask> = emptyList()
    private var features: OutlineNet.Features? = null
    private val boxes = ArrayList<Box>()
    private val points = ArrayList<Int>()
    private val found = ArrayList<Candidate>()

    /** Finds the pictures of [img] (the whole frame). False when the screen has none: there is nothing to [step]. */
    @Synchronized
    fun open(img: ArgbImage): Boolean {
        val map = photo ?: PhotoMap.of(img).also { photo = it }
        return if (clues == null) (0 until COLUMNS * ROWS).any { map.pictureAt(cellX(it), cellY(it)) } else anyLeft()
    }

    /** Whether every clue has been asked about, which finds most objects; the rest is a search for more. */
    val cluesAsked: Boolean @Synchronized get() = clues != null && boxes.isEmpty()

    /** Questions asked so far, for the log. */
    var asked = 0
        private set

    /** Looks for clues, then asks a few questions at a time; false when there is none left. */
    @Synchronized
    fun step(net: OutlineNet, img: ArgbImage): Boolean {
        if (!open(img)) return false
        when {
            clues == null -> look(net, img)
            boxes.isNotEmpty() -> found += ask(net, img, boxes.take(net.workers.count).also(boxes::removeAll).map(::prompt))
            else -> found += ask(net, img, openPoints().take(net.workers.count).toList().also(points::removeAll).map(::prompt))
        }
        return anyLeft()
    }

    /** The points still to ask about: none that lies in an object already found, which would only be found again. */
    private fun openPoints(): Sequence<Int> {
        val sure = found.filter { it.base >= MARK_SCORE && looksLikeOne(it) }
        return points.asSequence().filter { p -> sure.none { it.mask[cellX(p), cellY(p)] } }
    }

    private fun anyLeft() = boxes.isNotEmpty() || openPoints().any()

    private fun look(net: OutlineNet, img: ArgbImage) {
        val map = photo ?: return
        val c = net.look(img)
        clues = c
        shapes = c.scene.shapes(map::inPicture)
        boxes += c.boxes.map { it.box }
        val sx = frameW.toFloat() / EdgeTam.GRID_W; val sy = frameH.toFloat() / EdgeTam.GRID_H
        val minSide = minOf(frameW, frameH) * MIN_CLUE
        for (s in shapes) {
            val b = Box(s.left * sx, s.top * sy, s.right * sx, s.bottom * sy)
            if (min(b.width, b.height) >= minSide && s.area <= MAX_SHARE * s.width * s.height && boxes.none { it.iou(b) > SAME_CLUE }) boxes += b
        }
        // Every other point, like a chessboard: asking the rest too found nothing more.
        points += (0 until COLUMNS * ROWS).filter {
            (it % COLUMNS + it / COLUMNS) % 2 == 0 && map.pictureAt(cellX(it), cellY(it)) && c.scene.background(cellX(it), cellY(it)) < BACKDROP
        }
    }

    /** The objects to mark, the best first, no two of them the same; [minSide] is in frame pixels. */
    @Synchronized
    fun marks(minSide: Float, max: Int = MAX_MARKS): List<ObjectOutline> {
        val kept = ArrayList<ObjectMask>()
        val marks = ArrayList<ObjectOutline>()
        for ((c, s) in found.filter { worthMarking(it, minSide) }.map { it to score(it, found) }.sortedByDescending { it.second }) {
            if (marks.size == max || s < MARK_SCORE) break
            val repeated = kept.any { k ->
                val both = c.mask.shared(k).toFloat()
                both / (c.mask.area + k.area - both) > SAME || both / min(c.mask.area, k.area) > INSIDE
            }
            if (repeated) continue
            kept += c.mask
            marks += outline(c, s)
        }
        return marks
    }

    /**
     * The object under a tap at frame pixel ([x], [y]), or null when nothing there looks like one.
     * The point itself is asked, the clues around it and the grid points near it that have not
     * been, a few at a time: their agreement tells the object from its parts. [more] is checked
     * before each few, to end by a deadline.
     */
    @Synchronized
    fun at(net: OutlineNet, img: ArgbImage, x: Float, y: Float, more: () -> Boolean): ObjectOutline? {
        open(img)
        val map = photo ?: return null
        if (clues == null) look(net, img)
        val gx = (x * EdgeTam.GRID_W / frameW).toInt().coerceIn(0, EdgeTam.GRID_W - 1)
        val gy = (y * EdgeTam.GRID_H / frameH).toInt().coerceIn(0, EdgeTam.GRID_H - 1)
        val around = boxes.filter { it.contains(x, y) }.map { b -> prompt(b) to { boxes -= b } } + points.sortedBy {
            val dx = cellX(it) - gx; val dy = cellY(it) - gy
            dx * dx + dy * dy
        }.take(AROUND_TAP).map { i -> prompt(i) to { points -= i } }
        // The finger's own point goes first, and is not kept: the marks must not depend on where the user tapped.
        val first = around.take(net.workers.count - 1)
        first.forEach { (_, taken) -> taken() }
        val answers = answer(net, img, listOf(EdgeTam.pointPrompt(x, y, frameW, frameH)) + first.map { it.first })
        val own = answers.first()
        found += answers.drop(1).flatten()
        for (some in around.drop(first.size).chunked(net.workers.count)) {
            if (!more()) break
            some.forEach { (_, taken) -> taken() }
            found += ask(net, img, some.map { it.first })
        }
        val here = (own + found).filter { it.mask[gx, gy] }
        val plain = !map.pictureAt(gx, gy)
        return here.filter { it.share <= MAX_SHARE && it.mask.edges < 3 && (if (plain) worthTakingOnPlain(it) else it.background <= MAX_BACKGROUND) }
            .map { it to score(it, here, BACKED_TAP) }.maxByOrNull { it.second }?.let { (c, s) -> outline(c, s) }
    }

    private fun prompt(i: Int) =
        EdgeTam.pointPrompt((i % COLUMNS + 0.5f) * frameW / COLUMNS, (i / COLUMNS + 0.5f) * frameH / ROWS, frameW, frameH)

    private fun prompt(box: Box) = EdgeTam.boxPrompt(box, frameW, frameH)

    private fun ask(net: OutlineNet, img: ArgbImage, prompts: List<Pair<FloatArray, FloatArray>>) = answer(net, img, prompts).flatten()

    /** The candidates each of [prompts] gives, side by side: judging them takes time too. */
    private fun answer(net: OutlineNet, img: ArgbImage, prompts: List<Pair<FloatArray, FloatArray>>): List<List<Candidate>> {
        val map = photo; val scene = clues?.scene
        if (map == null || scene == null) return prompts.map { emptyList() }
        val f = features ?: net.encode(img).also { features = it }
        asked += prompts.size
        return net.workers.map(prompts) { (coords, labels) ->
            val masks = net.decode(f, coords, labels)
            (0 until masks.count).mapNotNull { candidate(map, scene, masks, it) }
        }
    }

    private fun candidate(map: PhotoMap, scene: SceneMap, masks: OutlineNet.Masks, k: Int): Candidate? {
        val w = EdgeTam.GRID_W; val h = EdgeTam.GRID_H
        val offset = k * w * h
        val mask = ObjectMask.of(masks.logits, w, h, offset) ?: return null
        if (mask.area < MIN_CELLS) return null
        val loop = MaskOutline.trace(masks.logits, w, h, offset) ?: return null
        val area = abs(MaskOutline.signedArea(loop))
        val hullArea = abs(MaskOutline.signedArea(MaskOutline.hull(loop)))
        if (area <= 0f || hullArea <= 0f) return null
        var sure = 0; var likely = 0
        for (i in offset until offset + w * h) { if (masks.logits[i] > 1f) sure++; if (masks.logits[i] > -1f) likely++ }
        var inside = 0f
        mask.forEach { x, y -> inside += scene.background(x, y) }
        val background = inside / mask.area
        val solid = area / hullArea
        val base = STABLE * sure / likely + SIZE * sqrt(min(1f, mask.area.toFloat() / (w * h) / FULL_SIZE)) + SOLID * solid -
            EDGE * mask.edges - RIM * map.rimShare(mask) - BACKGROUND * background + SURROUNDED * around(map, scene, mask) -
            (if (map.isBackdrop(mask, solid)) CORNERED else 0f) + SHAPE * (shapes.maxOfOrNull { it.iou(mask) } ?: 0f) + BOX * boxMatch(mask)
        return Candidate(mask, loop, EdgeSnap.pack(masks.logits, offset), masks.quality[k].coerceIn(0f, 1f), base, background,
            fill = area / ((mask.right - mask.left) * (mask.bottom - mask.top)), busy = map.busyShare(mask))
    }

    /** How much of what lies right around [mask] is background: a whole object stands on it, a part of one does not. */
    private fun around(map: PhotoMap, scene: SceneMap, mask: ObjectMask): Float {
        var n = 0
        var back = 0f
        mask.forEachAround(2, 4) { x, y -> if (map.inPicture(x, y)) { n++; back += scene.background(x, y) } }
        return if (n == 0) 0f else back / n
    }

    private fun boxMatch(mask: ObjectMask): Float {
        val sx = frameW.toFloat() / mask.width; val sy = frameH.toFloat() / mask.height
        val own = Box(mask.left * sx, mask.top * sy, mask.right * sx, mask.bottom * sy)
        return clues?.boxes?.maxOfOrNull { it.box.iou(own) } ?: 0f
    }

    /** [c]'s own marks and how strongly the answers in [among], itself included, back it. */
    private fun score(c: Candidate, among: List<Candidate>, weight: Float = BACKED): Float {
        var backing = 0f
        for (o in among) backing += maxOf(0f, c.mask.iou(o.mask) - 0.5f) * 2f * o.quality
        return c.base + weight * ln(1f + backing)
    }

    private fun worthMarking(c: Candidate, minSide: Float): Boolean {
        val w = (c.mask.right - c.mask.left).toFloat() * frameW / EdgeTam.GRID_W
        val h = (c.mask.bottom - c.mask.top).toFloat() * frameH / EdgeTam.GRID_H
        return min(w, h) >= minSide && looksLikeOne(c)
    }

    private fun looksLikeOne(c: Candidate) =
        c.share <= MAX_SHARE && c.quality >= MIN_QUALITY && c.busy >= PhotoMap.BUSY && c.fill <= MAX_FILL

    /** Outside a picture only a clear, separate shape counts (an app icon); cards and plain areas are the edge finder's. */
    private fun worthTakingOnPlain(c: Candidate) =
        c.mask.edges == 0 && c.share <= PLAIN_SHARE && c.fill <= MAX_FILL && c.quality >= PLAIN_QUALITY

    private fun outline(c: Candidate, score: Float): ObjectOutline {
        val line = c.line ?: run {
            val snapped = features?.let { EdgeSnap.line(c.logits, c.mask, it.picture) }
            if (snapped != null) MaskOutline.toFrame(snapped, EdgeTam.WIDTH, EdgeTam.HEIGHT, frameW, frameH)
            else MaskOutline.toFrame(c.loop, EdgeTam.GRID_W, EdgeTam.GRID_H, frameW, frameH)
        }.also { c.line = it }
        return ObjectOutline(line, score)
    }

    private fun cellX(i: Int) = ((i % COLUMNS + 0.5f) * EdgeTam.GRID_W / COLUMNS).toInt()
    private fun cellY(i: Int) = ((i / COLUMNS + 0.5f) * EdgeTam.GRID_H / ROWS).toInt()

    companion object {
        const val COLUMNS = 8
        const val ROWS = 18
        const val MAX_MARKS = 12
        private const val AROUND_TAP = 16

        // What speaks for and against an answer, and how much of it earns a mark. Chosen on 80
        // desktop screens and checked on 80 others (docs/research/objects.md).
        private const val STABLE = 0.6f
        private const val SIZE = 0.5f
        private const val SOLID = 0.7f
        private const val EDGE = 0.1f
        private const val RIM = 0.4f
        private const val BACKGROUND = 0.9f
        private const val SURROUNDED = 1f
        private const val CORNERED = 0.4f
        private const val SHAPE = 1.6f
        private const val BOX = 2.3f
        private const val BACKED = 0.2f
        /** At a tap something is there for sure, and what most answers agree on tells which: the whole or a part. */
        private const val BACKED_TAP = 2.2f
        private const val MARK_SCORE = 3.4f

        /** From this share of the screen on, size no longer counts in an object's favour. */
        private const val FULL_SIZE = 0.04f
        /** A mask that fills its box is a card, a photo or a screen region, not an object in a picture. */
        private const val MAX_FILL = 0.92f
        private const val MAX_SHARE = TapTarget.MAX_PICTURE_FRACTION
        /** Under this the network itself says that there is nothing: a detector box on rows of settings gets such answers. */
        private const val MIN_QUALITY = 0.05f
        private const val PLAIN_SHARE = 0.25f
        private const val PLAIN_QUALITY = 0.6f
        private const val SAME = 0.5f
        private const val INSIDE = 0.8f
        private const val MIN_CELLS = 12
        /** At a tap: what is more background than this is the sky or the road, not the thing meant. */
        private const val MAX_BACKGROUND = 0.8f
        /** A place this likely to be background is not asked about. */
        private const val BACKDROP = 0.5f
        /** Of the frame's short side: 48 dp, the smallest object worth a mark. */
        private const val MIN_CLUE = 48f / 360
        /** Two clues this alike would get the same answer. */
        private const val SAME_CLUE = 0.8f
    }
}
