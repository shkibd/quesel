package org.quesel.core.net

/**
 * How long to wait before a result page is read again. The user waits for the first results, so
 * until they are there the page is looked at often; but reading takes the page's own time, which
 * it needs to load, so a slow read is followed by a longer wait.
 */
object ReadPace {
    /** What the reading is waiting for. */
    enum class Phase(internal val atLeast: Long, internal val share: Int) {
        /** The first results. */
        FIRST(80, 1),
        /** The rest of a page that is still loading, or an answer that is being written. */
        GROWING(300, 2),
        /** What comes after the page has loaded, such as a written overview. */
        LATE(1_200, 2),
    }

    /** The wait in ms after a read that took [cost] ms. */
    fun next(phase: Phase, cost: Long): Long = maxOf(phase.atLeast, cost.coerceIn(0, LONGEST) * phase.share)

    /**
     * What the next read is for: results are [shown], the page is [loaded], an answer is still being
     * written ([writing]), or the site shows something [elsewhere] than its results.
     */
    fun phase(shown: Boolean, loaded: Boolean, writing: Boolean, elsewhere: Boolean): Phase = when {
        !shown && !writing && !elsewhere -> Phase.FIRST
        !loaded || !shown || writing -> Phase.GROWING
        else -> Phase.LATE
    }

    /**
     * Whether [results] can be shown, [sinceStart] ms after the search began and [sinceLoaded] after
     * the page had loaded (null: it has not). The first pictures get their thumbnails last: shown
     * while some are [pending], the list would jump. Fewer results than usual are all there is once
     * the page has loaded and a moment has passed.
     */
    fun complete(results: Int, pending: Int, sinceStart: Long, sinceLoaded: Long?): Boolean =
        results >= (if (sinceLoaded != null && sinceLoaded > FEW_MS) 1 else ENOUGH) && (pending == 0 || sinceStart > PENDING_MS)

    /** Fewer results may be a page that is still being written. */
    private const val ENOUGH = 4
    private const val FEW_MS = 400L
    private const val PENDING_MS = 6_000L

    /** A read that waited for a busy page says nothing about its own cost. */
    private const val LONGEST = 1_000L
}
