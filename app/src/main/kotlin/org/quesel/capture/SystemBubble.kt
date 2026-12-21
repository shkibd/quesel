package org.quesel.capture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import org.quesel.Prefs
import org.quesel.core.settings.BubbleStyle
import org.quesel.R
import org.quesel.runSafely
import org.quesel.ui.LensActivity

/**
 * The platform bubble ("chat head") form of the floating button, chosen with the Bubble style
 * setting. It is a conversation-style notification with a long-lived shortcut and
 * [Notification.BubbleMetadata]; tapping the bubble opens [BubbleActivity], which asks the
 * accessibility service for a capture. This form needs POST_NOTIFICATIONS on Android 13+.
 *
 * [Bubble] calls [show] and [hide] according to the same visibility rules as the overlay bubble;
 * the Settings screen uses [status] to explain a platform refusal and to offer the system bubble
 * settings.
 */
object SystemBubble {
    fun offMessage(context: Context): String = context.getString(R.string.ov_bubble_off_message)
    private const val CHANNEL = "bubble_v2"
    private const val LEGACY_CHANNEL = "bubble"
    private const val SHORTCUT = "quesel_capture"
    private const val ID = 0x51E1
    private const val TAG = "quesel.bubble"

    /** Whether a bubble notification was posted (and not cancelled) in this process. */
    @Volatile private var posted = false
    private var checkedAt = 0L

    fun shown() = posted

    /** Posts or updates the bubble notification; silently does nothing when it cannot appear. */
    fun show(context: Context) {
        if (!Prefs.bubbleOn || Prefs.bubbleStyle != BubbleStyle.SYSTEM) { hide(context); return }
        if (LensActivity.current != null || Shot.bitmap != null) { hide(context); return }
        val svc = EdgeService.instance
        if (svc != null && svc.appOnScreen() in Prefs.excludedApps) { hide(context); return }
        // Asking the notification service is a binder call on every window change: trust the
        // posted flag (the dismiss receiver clears it) and re-check now and then.
        if (posted && SystemClock.elapsedRealtime() - checkedAt < 30_000) return
        if (posted && active(context)) { checkedAt = SystemClock.elapsedRealtime(); return }
        if (!canNotify(context)) { posted = false; return }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        // Posting a bubble notification the system will not show as a bubble only leaves a normal
        // notification behind; leave the setting's explanation to the Settings screen instead.
        if (!nm.areBubblesAllowed()) { posted = false; return }
        ensureChannel(context, nm)
        if (nm.getNotificationChannel(CHANNEL)?.canBubble() == false) { posted = false; return }
        val person = person(context)
        if (!pushShortcut(context, person)) return
        val pi = PendingIntent.getActivity(
            context, 0,
            Intent(context, BubbleActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val delete = PendingIntent.getBroadcast(
            context, 1,
            Intent(context, BubbleDismissReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val bubble = Notification.BubbleMetadata.Builder(SHORTCUT)
            .setDesiredHeight((280 * context.resources.displayMetrics.density).toInt())
            .setAutoExpandBubble(false)
            .setSuppressNotification(false)
            .setDeleteIntent(delete)
            .build()
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.ov_bubble_capture_hint))
            .setStyle(Notification.MessagingStyle(person)
                .addMessage(context.getString(R.string.ov_bubble_capture_hint), System.currentTimeMillis(), person))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setShortcutId(SHORTCUT)
            .setBubbleMetadata(bubble)
            .setContentIntent(pi)
            .setDeleteIntent(delete)
            .setOnlyAlertOnce(true)
            // Silent in place: a rebuild of the bubble must not sound or vibrate, on any channel.
            .setSound(null)
            .setVibrate(null)
            .setShowWhen(false)
            .build()
        logged("bubble notification") { nm.notify(TAG, ID, n) }
            .onSuccess { posted = true; checkedAt = SystemClock.elapsedRealtime() }
    }

    /** Cancels the bubble, if any. Safe when the style is the overlay one. */
    fun hide(context: Context) {
        runSafely { context.getSystemService(NotificationManager::class.java)?.cancel(TAG, ID) } // not posted: harmless
        posted = false
        if (!Prefs.bubbleOn || Prefs.bubbleStyle != BubbleStyle.SYSTEM) removeShortcut(context)
    }

    /** Whether the bubble can be posted at all right now. */
    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return nm.areNotificationsEnabled()
    }

    /** Whether this app's bubble notification is still active. */
    private fun active(context: Context): Boolean = runSafely {
        context.getSystemService(NotificationManager::class.java)?.activeNotifications
            ?.any { it.id == ID && it.tag == TAG } == true
    }.getOrDefault(false) // no notification service: treat as not posted

    /** The user dismissed the bubble, so turn the setting off like the overlay's dismiss target. */
    fun dismissed(context: Context) {
        Prefs.put("bubble_on", false)
        hide(context)
        Toast.makeText(context, offMessage(context), Toast.LENGTH_LONG).show()
    }

    /** A short explanation for the Settings row, and whether tapping it can help. */
    fun status(context: Context): String {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return context.getString(R.string.ov_bubble_notifications_off)
        val nm = context.getSystemService(NotificationManager::class.java)
            ?: return context.getString(R.string.ov_bubble_notifications_unavailable)
        if (!nm.areNotificationsEnabled()) return context.getString(R.string.ov_bubble_notifications_off)
        if (!nm.areBubblesAllowed()) return context.getString(R.string.ov_bubble_bubbles_off)
        ensureChannel(context, nm)
        if (nm.getNotificationChannel(CHANNEL)?.canBubble() == false)
            return context.getString(R.string.ov_bubble_channel_off)
        return context.getString(R.string.ov_bubble_allowed)
    }

    /** Opens this app's system bubble settings, falling back to its notification settings. */
    fun openSettings(context: Context) {
        val app = Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        logged("bubble settings") { context.startActivity(app) }.onFailure {
            logged("notification settings") {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun ensureChannel(context: Context, nm: NotificationManager) {
        // The old channel was created with IMPORTANCE_DEFAULT. A channel's importance can only be
        // lowered by creating it again, and an existing id keeps the user's old settings; a new id
        // starts at low importance and the old channel is removed, so an upgrade stops alerting.
        if (nm.getNotificationChannel(LEGACY_CHANNEL) != null) nm.deleteNotificationChannel(LEGACY_CHANNEL)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, context.getString(R.string.ov_bubble_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.ov_bubble_channel_desc)
            setShowBadge(false)
            setAllowBubbles(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        nm.createNotificationChannel(ch)
    }

    private fun person(context: Context) = Person.Builder()
        .setName(context.getString(R.string.app_name))
        .setImportant(true)
        .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
        .build()

    private fun pushShortcut(context: Context, person: Person): Boolean = logged("bubble shortcut") {
        val shortcut = ShortcutInfo.Builder(context, SHORTCUT)
            .setShortLabel(context.getString(R.string.ov_shortcut_capture))
            .setLongLabel(context.getString(R.string.ov_shortcut_long))
            .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(context, BubbleActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            .setLongLived(true)
            .setPerson(person)
            .setRank(0)
            .build()
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return@logged false
        sm.pushDynamicShortcut(shortcut)
        // The SDK's push is void, so check that it was actually published (rate limit, support).
        sm.dynamicShortcuts.any { it.id == SHORTCUT }
    }.getOrDefault(false)

    /** Removes the long-lived capture shortcut once the system bubble is no longer used. */
    private fun removeShortcut(context: Context) {
        runSafely {
            val sm = context.getSystemService(ShortcutManager::class.java) ?: return@runSafely
            sm.removeLongLivedShortcuts(listOf(SHORTCUT))
            sm.removeDynamicShortcuts(listOf(SHORTCUT))
        } // an already removed shortcut: harmless
    }
}
