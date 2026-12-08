package org.quesel.ui

import android.content.Intent

/** Smart actions for text found on screen: links, e-mail, phone numbers, QR payloads, dates, addresses, prices. */
object Entities {
    /** [query] is a web search to run through the overlay's normal search path, not an intent to launch. */
    class Action(val label: String, val intent: Intent, val query: String? = null)

    /** Cheap actions for [text]; callable on the UI thread. */
    fun find(text: String): List<Action> = EntityFinder.find(text)

    /** All actions, including the on-device classifier's; the classifier runs on a worker thread. */
    fun findAsync(text: String, done: (List<Action>) -> Unit) = EntityFinder.findAsync(text, done)

    /** Starts the slow pass for [text] in the background; [done] runs on the UI thread once cached. */
    fun prefetch(text: String, done: () -> Unit) = EntityFinder.prefetch(text, done)

    /** Drops the selection-text cache when the overlay closes. */
    fun clear() = EntityFinder.clear()

    /** Actions for a decoded QR/barcode payload. */
    fun forCode(payload: String): List<Action> = EntityFinder.forCode(payload)
}
