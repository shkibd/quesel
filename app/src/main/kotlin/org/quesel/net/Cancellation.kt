package org.quesel.net

/** Whether work that may be superseded has been cancelled; a cancelled request sends nothing more. */
fun interface Cancellation {
    fun isCancelled(): Boolean

    companion object {
        val NONE: Cancellation = Cancellation { false }
    }
}
