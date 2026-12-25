package org.quesel.core.net

/**
 * Follows a conversation that a page is still writing, by reading it again and again: which
 * answer is awaited, whether it is still growing, and the user's own words for each turn. Times
 * are in milliseconds of any clock that only goes forward.
 */
class ChatProgress(now: Long) {
    enum class State {
        /** The awaited answer has not begun. */ WAITING,
        /** It is being written. */ WRITING,
        /** It has not changed for a while. */ DONE,
        /** Nothing came: the page may have refused, or changed. */ LOST,
    }

    private val questions = HashMap<Int, String>()
    /** The turn whose answer is awaited or was read last. */
    private var turn = 0
    private var text = ""
    private var since = now
    /** The page was out of sight: which turn is the last one has to be read from it. */
    private var astray = false

    /** The user asked [question] after the last answer. */
    fun ask(question: String, now: Long) {
        turn++
        questions[turn] = question
        restart(now)
    }

    /** Reading begins again after the user had the page itself, where a question can have been given up or asked. */
    fun resume(now: Long) { astray = true; restart(now) }

    private fun restart(now: Long) { text = ""; since = now }

    fun step(answers: List<PageOverview>, now: Long): State {
        if (astray && answers.isNotEmpty()) {
            astray = false
            turn = answers.size - 1
            questions.keys.removeAll { it > turn }
        }
        // More turns than were asked here: the user went on in the page itself.
        if (answers.size > turn + 1) { turn = answers.size - 1; restart(now) }
        val current = answers.getOrNull(turn)?.text.orEmpty()
        if (current != text) { text = current; since = now }
        return when {
            text.isEmpty() -> if (now - since > PATIENCE_MS) State.LOST else State.WAITING
            now - since > QUIET_MS -> State.DONE
            else -> State.WRITING
        }
    }

    /** What the user asked in [turn], when it was asked here. */
    fun question(turn: Int): String? = questions[turn]

    companion object {
        const val PATIENCE_MS = 30_000L
        const val QUIET_MS = 4_000L
    }
}
