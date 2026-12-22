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
 * [prepare] does what is needed once per screen, [step] asks one question, so the search can stop
 * for a selection and go on later; [marks] and [at] read what has been found so far. Safe to use
 * from several threads, and nobody waits for another's question: only [prepare] is waited for.
 */
class ScreenOutlines(private val frameW: Int, private val frameH: Int) {
    private class Candidate(val mask: ObjectMask, val loop: FloatArray, val logits: ByteArray, val quality: Float, val base: Float,
                            val background: Float, val fill: Float, val busy: Float) {
        /** The outline as shown, in frame pixels: only made for the few that are. */
        @Volatile var line: FloatArray? = null
        val share = mask.area.toFloat() / (mask.width * mask.height)
    }

    /** What every question needs, made once. */
    private class Screen(val photo: PhotoMap, val features: OutlineNet.Features, val clues: OutlineNet.Clues, val shapes: List<ObjectMask>, val workers: OutlineNet.Workers)

    /** Held while the once-per-screen networks run; [photo] and [features] keep what a stopped [prepare] had done. */
    private val preparing = Any()
    private var photo: PhotoMap? = null
    private var features: OutlineNet.Features? = null
    @Volatile private var screen: Screen? = null

    /** Guards the lists below, for moments only: no network runs inside it. */
    private val lock = Any()
    private val boxes = ArrayList<Box>()
    private val points = ArrayList<Int>()
    private val found = ArrayList<Candidate>()

    /** Whether [img] (the whole frame) shows any picture: without one there is nothing to [step]. */
    fun open(img: ArgbImage): Boolean = synchronized(preparing) {
        val map = photo ?: PhotoMap.of(img).also { photo = it }
        (0 until COLUMNS * ROWS).any { map.pictureAt(cellX(it), cellY(it)) }
    }

    /**
     * Runs what is needed once per screen: the encoder, then the look for clues. True when both
     * are done. [stopped] is checked between the two; the next call goes on from there.
     */
    fun prepare(net: OutlineNet, img: ArgbImage, stopped: () -> Boolean = { false }): Boolean {
        if (screen != null) return true
        synchronized(preparing) {
            if (screen != null) return true
            if (stopped()) return false
            val map = photo ?: PhotoMap.of(img).also { photo = it }
            val f = features ?: net.encode(img).also { features = it }
            if (stopped()) return false
            val clues = net.look(img)
            val shapes = clues.scene.shapes(map::inPicture)
            synchronized(lock) { collect(map, clues, shapes) }
            screen = Screen(map, f, clues, shapes, net.workers)
        }
        return true
    }

    /** Whether every clue has been asked about, which finds most objects; the rest is a search for more. */
    val cluesAsked: Boolean get() = screen != null && synchronized(lock) { boxes.isEmpty() }

    /** Questions asked so far, for the log. */
    @Volatile var asked = 0
        private set

    /** Asks the next questions, [AT_ONCE] side by side, about clues while there are any; false when there is none left. */
    fun step(net: OutlineNet, img: ArgbImage): Boolean {
        if (screen == null && !open(img)) return false
        prepare(net, img)
        val s = screen ?: return false
        val questions = synchronized(lock) {
            (0 until AT_ONCE).mapNotNull { boxes.removeFirstOrNull()?.let(::prompt) ?: openPoints().firstOrNull()?.also { points -= it }?.let(::prompt) }
        }
        val answers = askAll(net, s, questions)
        return synchronized(lock) { answers.forEach { found += it }; boxes.isNotEmpty() || openPoints().any() }
    }

    /** The points still to ask about: none that lies in an object already found, which would only be found again. */
    private fun openPoints(): Sequence<Int> {
        val sure = found.filter { it.base >= MARK_SCORE && looksLikeOne(it) }
        return points.asSequence().filter { p -> sure.none { it.mask[cellX(p), cellY(p)] } }
    }

    private fun collect(map: PhotoMap, clues: OutlineNet.Clues, shapes: List<ObjectMask>) {
        boxes += clues.boxes.map { it.box }
        val sx = frameW.toFloat() / EdgeTam.GRID_W; val sy = frameH.toFloat() / EdgeTam.GRID_H
        val minSide = minOf(frameW, frameH) * MIN_CLUE
        for (s in shapes) {
            val b = Box(s.left * sx, s.top * sy, s.right * sx, s.bottom * sy)
            if (min(b.width, b.height) >= minSide && s.area <= MAX_SHARE * s.width * s.height && boxes.none { it.iou(b) > SAME_CLUE }) boxes += b
        }
        // Every other point, like a chessboard: asking the rest too found nothing more.
        points += (0 until COLUMNS * ROWS).filter {
            (it % COLUMNS + it / COLUMNS) % 2 == 0 && map.pictureAt(cellX(it), cellY(it)) && clues.scene.background(cellX(it), cellY(it)) < BACKDROP
        }
    }

    /** The objects to mark, the best first, no two of them the same; [minSide] is in frame pixels. */
    fun marks(minSide: Float, max: Int = MAX_MARKS): List<ObjectOutline> {
        val found = synchronized(lock) { ArrayList(found) }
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
     * The point itself is asked, then the clues around it and the grid points near it that have
     * not been: their agreement tells the object from its parts. [more] is checked before each of
     * those, to end by a deadline; only where nothing is known yet, one is asked in any case.
     */
    fun at(net: OutlineNet, img: ArgbImage, x: Float, y: Float, more: () -> Boolean): ObjectOutline? {
        prepare(net, img)
        val s = screen ?: return null
        val gx = (x * EdgeTam.GRID_W / frameW).toInt().coerceIn(0, EdgeTam.GRID_W - 1)
        val gy = (y * EdgeTam.GRID_H / frameH).toInt().coerceIn(0, EdgeTam.GRID_H - 1)
        val extra = synchronized(lock) { if (found.any { it.mask[gx, gy] }) null else takeNear(x, y, gx, gy) }
        val first = askAll(net, s, listOfNotNull(EdgeTam.pointPrompt(x, y, frameW, frameH), extra))
        // Not kept: the marks must not depend on where the user tapped.
        val own = first[0]
        synchronized(lock) { first.drop(1).forEach { found += it } }
        for (i in 1 until AROUND_TAP) {
            val question = synchronized(lock) {
                // With every clue here asked about, more questions change nothing.
                val settled = boxes.none { it.contains(x, y) } && found.any { it.mask[gx, gy] }
                if (settled || !more()) null else takeNear(x, y, gx, gy)
            } ?: break
            val answers = ask(net, s, question)
            synchronized(lock) { found += answers }
        }
        val here = (own + synchronized(lock) { ArrayList(found) }).filter { it.mask[gx, gy] }
        val plain = !s.photo.pictureAt(gx, gy)
        return here.filter { it.share <= MAX_SHARE && it.mask.edges < 3 && (if (plain) worthTakingOnPlain(it) else it.background <= MAX_BACKGROUND) }
            .map { it to score(it, here, BACKED_TAP) }.maxByOrNull { it.second }?.let { (c, score) -> outline(c, score) }
    }

    /** The next question about ([x], [y]), cell ([gx], [gy]), taken off the lists. */
    private fun takeNear(x: Float, y: Float, gx: Int, gy: Int): Pair<FloatArray, FloatArray>? {
        boxes.firstOrNull { it.contains(x, y) }?.let { boxes -= it; return prompt(it) }
        val near = points.minByOrNull { val dx = cellX(it) - gx; val dy = cellY(it) - gy; dx * dx + dy * dy } ?: return null
        points -= near
        return prompt(near)
    }

    private fun prompt(i: Int) =
        EdgeTam.pointPrompt((i % COLUMNS + 0.5f) * frameW / COLUMNS, (i / COLUMNS + 0.5f) * frameH / ROWS, frameW, frameH)

    private fun prompt(box: Box) = EdgeTam.boxPrompt(box, frameW, frameH)

    private fun askAll(net: OutlineNet, s: Screen, questions: List<Pair<FloatArray, FloatArray>>): List<List<Candidate>> {
        if (questions.size < 2) return questions.map { ask(net, s, it) }
        val answers = arrayOfNulls<List<Candidate>>(questions.size)
        s.workers.all(questions.indices.map { i -> { answers[i] = ask(net, s, questions[i]) } })
        return answers.map { it.orEmpty() }
    }

    private fun ask(net: OutlineNet, s: Screen, question: Pair<FloatArray, FloatArray>): List<Candidate> {
        asked++ // for the log only: a lost count does no harm
        val masks = net.decode(s.features, question.first, question.second)
        return (0 until masks.count).mapNotNull { candidate(s, masks, it) }
    }

    private fun candidate(s: Screen, masks: OutlineNet.Masks, k: Int): Candidate? {
        val map = s.photo; val scene = s.clues.scene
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
            (if (map.isBackdrop(mask, solid)) CORNERED else 0f) + SHAPE * (s.shapes.maxOfOrNull { it.iou(mask) } ?: 0f) + BOX * boxMatch(s, mask)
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

    private fun boxMatch(s: Screen, mask: ObjectMask): Float {
        val sx = frameW.toFloat() / mask.width; val sy = frameH.toFloat() / mask.height
        val own = Box(mask.left * sx, mask.top * sy, mask.right * sx, mask.bottom * sy)
        return s.clues.boxes.maxOfOrNull { it.box.iou(own) } ?: 0f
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
            val snapped = screen?.let { EdgeSnap.line(c.logits, c.mask, it.features.picture, it.workers) }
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
        /**
         * The decoder gains little from more than half of the threads, so two questions share them.
         * A tap that needs two answers then has both after hardly more than the time of one.
         */
        const val AT_ONCE = 2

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
