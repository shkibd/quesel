package org.quesel.core.work

/**
 * One terminal outcome for a wait bounded by one absolute [deadline] on [now]'s clock:
 * [complete] delivers a value that arrived before the deadline, [fail] and [expire] deliver
 * null (no answer). Exactly one outcome is delivered, once; a completion after the deadline or
 * after another outcome was delivered is ignored.
 */
class DeadlineAnswer<T>(
    private val now: () -> Long,
    private val deadline: Long,
    private val deliver: (T?) -> Unit,
) {
    private val lock = Any()
    private var answered = false

    /** The waited future gave [value]: delivered unless the deadline already passed, then null. */
    fun complete(value: T): Boolean = finish(if (now() < deadline) value else null)

    /** The waited future failed or was superseded: a terminal answer with nothing. */
    fun fail(): Boolean = finish(null)

    /** The deadline passed while the future was still pending: a terminal answer with nothing. */
    fun expire(): Boolean = finish(null)

    private fun finish(value: T?): Boolean {
        val won = synchronized(lock) {
            if (answered) false else { answered = true; true }
        }
        if (won) deliver(value)
        return won
    }
}
