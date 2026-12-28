package org.quesel.core.live

import org.quesel.core.geom.Box

/**
 * The texts found on a live screen and where they are now. Every frame moves them along with the
 * content they belong to; only what is new is handed out to be read ([next]), and what was read
 * comes back with [add], also when the screen moved on in the meantime. All places are in pixels
 * of [Luma]. Not thread-safe: one thread owns it.
 */
class LiveScreen<T> {
    /**
     * A text at the place it was [read] at, and how it moved since; [line] is the height of one line.
     * [shown] is the part of its place that can still be seen when the rest left the screen or went
     * under a bar, else null.
     */
    class Block<T>(val read: Box, val line: Float, val value: T, val motion: Motion = Motion.STILL,
                   val state: State = State.KNOWN, val shown: Box? = null) {
        val box = motion.of(read)
        /** Its lines go on beyond the side of the screen, after a zoom. */
        internal val sideways get() = shown != null && shown.width < box.width - ScreenChange.CELL
        /** Enough of it can be seen to make sense; one looked at closely is cut like the text under it. */
        val readable get() = shown == null || sideways || shown.height >= box.height * MOST
        internal fun to(m: Motion) = if (m.still) this else Block(read, line, value, motion.then(m), state, shown?.let(m::of))
        internal fun to(s: State) = if (s == state) this else Block(read, line, value, motion, s, shown)
        internal fun seen(part: Box?) = Block(read, line, value, motion, state, part)
        internal fun cut(to: Box) = Block(read, line, value, motion, state, shown?.let { Areas.cut(it, to) } ?: to)
    }

    /** How sure a text is. */
    enum class State {
        KNOWN,
        /** Shown until its place was read again. */
        WANTED,
        /** As [WANTED], and the reading is under way. */
        READING,
    }

    /** What to read: [areas] of the last frame, without the texts at [known]. */
    class Job(val areas: List<Box>, val known: List<Box>)

    var blocks: List<Block<T>> = emptyList()
        private set
    /** The screen as it is now, and its cells that are still to be read. */
    private var now: ScreenChange? = null
    private var todo = BooleanArray(0)
    /** The cells that are being read, or null, and how many there were. */
    private var job: BooleanArray? = null
    private var jobSize = 0
    /** Everything in the areas that are being read, also what was not new there. */
    private var looked = BooleanArray(0)
    /** Where texts were that this reading replaced or did not find again. */
    private var unread = BooleanArray(0)
    /** What happened since the frame that is being read. */
    private val since = ArrayList<ScreenChange>()
    private val restless = Restless()

    val reading get() = job != null
    /** Something is left to read. */
    val waiting get() = blocks.any { it.state == State.WANTED } || now?.areas(todo)?.isNotEmpty() == true

    fun changed(c: ScreenChange) {
        restless.add(c)
        val old = blocks
        blocks = carried(old, c)
        todo = c.carried(todo, news = true)
        job = job?.let { c.carried(it, news = false) }
        looked = c.carried(looked, news = false); unread = c.carried(unread, news = false)
        if (job != null) since += c
        // A title bar that was read in one with the page below it: the text went one way, and what
        // stayed behind looks like nothing new although no text is there any more.
        c.reopen(todo, c.carried(c.within(old.map { it.box }), news = false), blocks.map { it.box })
        now = c
    }

    /** What to read of the last frame, or null when there is nothing to do or a reading is under way. */
    fun next(time: Long): Job? {
        val c = now
        if (job != null || c == null) return null
        val wanted = c.areas(todo) + blocks.filter { it.state == State.WANTED }.map { it.shown ?: it.box }
        // A video would be read without an end: places that never rest get their turn now and then.
        val areas = Areas.joined(wanted).filterNot { restless.at(it, time) }
        if (areas.isEmpty()) return null
        restless.read(areas, time)
        blocks = blocks.map { b -> if (b.state == State.WANTED && areas.any { (b.shown ?: b.box).let { s -> it.contains(s.centerX, s.centerY) } }) b.to(State.READING) else b }
        val taken = c.take(todo, areas)
        job = taken; jobSize = taken.count { it }; looked = c.within(areas); unread = BooleanArray(taken.size); since.clear()
        return Job(areas, blocks.filter { it.state == State.KNOWN }.map { it.box })
    }

    /** The reading [found] something; places are those of the frame it was given. More may follow until [done]. */
    fun add(found: List<Block<T>>) {
        if (job == null) return
        var here = found
        for (c in since) here = carried(here, c, fresh = true)
        val new = here.filter { b -> blocks.none { it.state == State.KNOWN && Areas.covered(b.box, it.box) > HALF } }
        val (replaced, stay) = blocks.partition { old -> old.state != State.KNOWN && new.any { Areas.covered(old.box, it.box) > HALF || Areas.covered(it.box, old.box) > HALF } }
        blocks = stay + new
        gone(replaced.map { it.box })
    }

    /** Everything that was found is added: what was read again and not found is gone. */
    fun done() {
        if (job == null) return
        val (lost, found) = blocks.partition { it.state == State.READING }
        blocks = found
        gone(lost.map { it.box })
        // A text that was read again in part, the rest under a bar or off the screen then, leaves the rest to be read.
        now?.reopen(todo, BooleanArray(unread.size) { unread[it] && !looked[it] }, blocks.map { it.box })
        job = null; since.clear()
    }

    private fun gone(places: List<Box>) { now?.within(places)?.let { for (i in it.indices) if (it[i]) unread[i] = true } }

    /** The reading ended without an answer: its places wait for the next one, or are given up. */
    fun failed(retry: Boolean) {
        val cells = job ?: return
        if (retry && cells.size == todo.size) for (i in cells.indices) if (cells[i]) todo[i] = true
        blocks = blocks.mapNotNull { if (it.state != State.READING) it else if (retry) it.to(State.WANTED) else null }
        job = null; since.clear()
    }

    /** The screen is something else now, or most of what is being read has left it: the reading under way only holds up the next. */
    fun outdated(c: ScreenChange): Boolean {
        val cells = job ?: return false
        return c.share > OTHER || c.carried(cells, news = false).count { it } < jobSize / 2
    }

    fun clear() { blocks = emptyList(); todo = BooleanArray(0); now = null; job = null; since.clear(); restless.clear() }

    /**
     * [list] after [c]; those that could not be followed as a whole are wanted again or gone. A
     * [fresh] one was never shown: when something else is in its place by now it need not be.
     */
    private fun carried(list: List<Block<T>>, c: ScreenChange, fresh: Boolean = false): List<Block<T>> = list.mapNotNull { b ->
        val t = c.follow(b.box)
        when {
            // Zoomed in, half of each line is outside: reading the rest again would only be worse.
            t != null && t.intact && (t.sideways || b.sideways && t.visible.height > t.motion.of(b.box).height - b.line * A_LINE) ->
                b.to(t.motion).seen(t.visible.takeIf { t.sideways })
            t != null && t.same -> {
                val now = b.to(t.motion)
                // Drawn much larger or smaller than it was read: the screen can be read better now.
                val stale = now.motion.scale !in 1 / GROWN..GROWN || c.news.any { touches(it, now) }
                if (now.box.height - t.shown.height > b.line * A_LINE) now.cut(t.shown).wanted()
                else if (stale) now.wanted() else now
            }
            fresh && t == null && !restless.hot(b.box) -> null
            // Its text or only what is behind it changed: nothing says yet that it is gone, unless the page scrolled.
            (t == null || t.motion.still) && !c.left(b.box) && (!c.moved && c.turned < OTHER_PAGE || restless.hot(b.box)) -> b.wanted()
            // Part of it left the screen or went under a bar.
            t != null && !t.motion.still && t.share > PART -> b.to(t.motion).cut(t.shown).wanted()
            else -> null
        }
    }

    private fun Block<T>.wanted() = if (state == State.KNOWN) to(State.WANTED) else this

    /** News inside a text or right next to it: a line or a paragraph that goes on has to be read as one. */
    private fun touches(news: Box, b: Block<T>): Boolean {
        val gap = b.line * NEXT_LINE
        val wide = minOf(news.right, b.box.right) - maxOf(news.left, b.box.left)
        val high = minOf(news.bottom, b.box.bottom) - maxOf(news.top, b.box.top)
        return if (high > b.line / 2) wide > -b.line * WORD_GAP
        // Below or above: only what is as wide as a word can be a line of it.
        else news.width > b.line * A_WORD && wide > minOf(news.width, b.box.width) / 2 && high > -gap
    }

    private companion object {
        const val GROWN = 1.25f
        const val MOST = 0.6f
        const val PART = 0.2f
        const val NEXT_LINE = 0.8f
        const val OTHER_PAGE = 0.5f
        const val OTHER = 0.35f
        const val HALF = 0.5f
        const val A_LINE = 0.75f
        const val WORD_GAP = 1.5f
        const val A_WORD = 2f
    }
}

/** Finds the parts of a screen that change all the time without moving: a video, an animation. */
internal class Restless {
    private var heat = FloatArray(0)
    private var cols = 0
    private var lastRead = 0L

    fun add(c: ScreenChange) {
        if (heat.size != c.cols * c.rows) { heat = FloatArray(c.cols * c.rows); cols = c.cols }
        // Content that moves is new where it comes in, which says nothing about the place.
        if (c.motions.any { !it.still }) { heat.fill(0f); return }
        for (i in heat.indices) heat[i] = heat[i] * COOL + if (c.isNew(i % cols, i / cols)) 1f else 0f
    }

    fun hot(b: Box): Boolean {
        if (cols == 0) return false
        val rows = heat.size / cols
        var n = 0; var hot = 0
        for (y in (b.top / ScreenChange.CELL).toInt().coerceIn(0, rows - 1)..(b.bottom / ScreenChange.CELL).toInt().coerceIn(0, rows - 1))
            for (x in (b.left / ScreenChange.CELL).toInt().coerceIn(0, cols - 1)..(b.right / ScreenChange.CELL).toInt().coerceIn(0, cols - 1)) {
                n++; if (heat[y * cols + x] > HOT) hot++
            }
        return hot * 4 > n
    }

    /** Whether [b] has to wait: it does not rest, and was read a moment ago. */
    fun at(b: Box, now: Long) = now - lastRead < PAUSE_MS && hot(b)

    fun read(areas: List<Box>, now: Long) { if (areas.any(::hot)) lastRead = now }

    fun clear() { heat = FloatArray(0); cols = 0; lastRead = 0L }

    private companion object {
        const val COOL = 0.7f
        const val HOT = 1.9f
        const val PAUSE_MS = 1500L
    }
}
