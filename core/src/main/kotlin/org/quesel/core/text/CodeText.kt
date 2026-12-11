package org.quesel.core.text

/** Checks on a scanned code payload before it becomes an intent for another app. */
object CodeText {
    /**
     * Whether [payload] contains a control character. A code is handed to another app as an
     * intent URI, where a line break or NUL could start a second value; such a payload is no
     * action at all.
     */
    fun hasControlCharacters(payload: String): Boolean = payload.any { it.isISOControl() }
}
