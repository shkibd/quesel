package org.quesel.ui

import org.quesel.Prefs

/**
 * Choices the quick setup page got since the user last saw it. An update changes no setting by
 * itself: the start page marks the quick setup row instead, and the page marks the new choices
 * the first time it is opened.
 */
internal object SetupNews {
    private const val SEEN = "setup_seen"
    /** Raise it when the page gets a choice people who already set Quesel up should know of. */
    private const val NOW = 1

    val pending: Boolean get() = (Prefs.sp.all[SEEN] as? Int ?: 0) < NOW

    /** The page was opened, or everything on it is new because the app is. */
    fun seen() { if (pending) Prefs.put(SEEN, NOW) }
}
