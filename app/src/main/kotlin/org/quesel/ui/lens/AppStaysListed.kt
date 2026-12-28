package org.quesel.ui.lens

import android.app.Activity
import android.view.WindowManager.LayoutParams
import java.util.concurrent.CompletableFuture
import org.quesel.App

/** The read of the apps' text never takes longer than this. */
private const val LONGEST_MS = 1500L

/**
 * Keeps the app under the overlay readable until [read], the read of its text, is done. Android
 * no longer lists a window to accessibility services once another one covers it completely, and
 * the overlay is often on screen before a long page is read. So its window first stands one pixel
 * to the right: the column it leaves free is enough. The window has not been shown yet when this
 * is called, and is moved, not resized, so nothing in it is laid out again.
 */
internal fun Activity.keepAppListed(read: CompletableFuture<*>) {
    if (read.isDone) return
    // Only a window that lets touches beside it through leaves anything free.
    val flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_NO_LIMITS
    window.attributes = window.attributes.also { it.x = 1; it.flags = it.flags or flags }
    var moved = true
    val back = Runnable {
        if (moved && !isDestroyed) window.attributes = window.attributes.also { it.x = 0; it.flags = it.flags and flags.inv() }
        moved = false
    }
    read.whenComplete { _, _ -> App.ui { window.decorView.removeCallbacks(back); back.run() } }
    window.decorView.postDelayed(back, LONGEST_MS)
}
