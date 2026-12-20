package org.quesel.capture

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.quesel.Prefs

/*
 * What is on screen right now, for the capture checks. These run on the main thread right before
 * a platform screenshot: the answer must describe the screen at that moment, so they are not
 * moved to a worker. Android 30-32 keep the node and window objects in a small pool: every one
 * read here goes back to it (recycling is a no-op from Android 13).
 */

fun EdgeService.keyguardLocked(): Boolean =
    getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true

/**
 * Whether an excluded app is visible anywhere on screen right now: in the focused window, in
 * the other half of split screen, or under a dialog or panel of another app. Every capture
 * path (triggers, bubble, tiles, long screenshots, live translation) checks this just before
 * taking the screenshot.
 *
 * [seen] carries the packages of windows read earlier for the same capture, by window id. A
 * window's package never changes, so a window read before the screenshot and unreadable after
 * it (the launcher animating under a hold on the bottom edge) is still known. Windows found
 * readable here are added to it.
 */
fun EdgeService.excludedOnScreen(seen: MutableMap<Int, String>? = null): Boolean {
    val excluded = Prefs.excludedApps
    if (excluded.isEmpty()) return false
    // The focused app; the cached package from window events only when the window is unknown.
    if ((focusedPackage() ?: foreground) in excluded) return true
    return try {
        val all = windows
        try {
            // An app window whose tree is not available (starting, redrawing, not responding) is
            // unknown, and so treated as excluded.
            all.any { w ->
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@any false
                val pkg = packageOf(w)?.also { seen?.put(w.id, it) } ?: seen?.get(w.id)
                (pkg ?: return@any true) in excluded
            }
        } finally { all.forEach(::recycle) }
    } catch (_: RuntimeException) {
        true // the window list could not be read (service disconnecting): unknown, do not capture
    }
}

/**
 * The app in the focused window, or the last package reported by a window change. Quesel's own
 * windows (the assistant session, a closing overlay) are never the source: empty means unknown.
 */
fun EdgeService.appOnScreen(): String =
    focusedPackage().orEmpty().takeIf { it != packageName }.orEmpty()
        .ifEmpty { foreground.takeIf { it != packageName }.orEmpty() }

/**
 * The active window as "package#window id", or empty when it is Quesel's own (the strip being
 * held is the active window then) or unknown. Sampled before and after a screenshot: two
 * different known windows mean the app text and the source may describe another screen.
 */
fun EdgeService.activeWindowKey(): String {
    val root = rootInActiveWindow ?: return ""
    val pkg = root.packageName?.toString()
    return (if (pkg == null || pkg == packageName) "" else "$pkg#${root.windowId}").also { recycle(root) }
}

private fun EdgeService.focusedPackage(): String? {
    val root = rootInActiveWindow ?: return null
    return root.packageName?.toString().also { recycle(root) }
}

private fun packageOf(w: AccessibilityWindowInfo): String? {
    val root = w.root ?: return null
    return root.packageName?.toString().also { recycle(root) }
}

@Suppress("DEPRECATION")
internal fun recycle(n: AccessibilityNodeInfo) { if (Build.VERSION.SDK_INT < 33) n.recycle() }

@Suppress("DEPRECATION")
internal fun recycle(w: AccessibilityWindowInfo) { if (Build.VERSION.SDK_INT < 33) w.recycle() }
