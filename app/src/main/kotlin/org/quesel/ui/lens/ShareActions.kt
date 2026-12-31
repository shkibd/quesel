package org.quesel.ui.lens

import android.content.ClipData
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.ShareProvider
import org.quesel.core.history.HistoryKind
import org.quesel.core.history.HistoryPicture
import org.quesel.core.net.WebLinks
import org.quesel.history.HistoryStore
import org.quesel.ml.Code
import org.quesel.ml.NeedsModelException
import org.quesel.core.net.ServerReason
import org.quesel.net.BlockedException
import org.quesel.net.HttpException
import org.quesel.ui.EntityFinder
import org.quesel.ui.Haptics
import org.quesel.ui.LensActivity
import org.quesel.ui.copyText
import org.quesel.ui.downloadPrompt
import org.quesel.runSafely
import java.util.Locale

/** The browser intent for an absolute http(s) address with a host; null for anything else.
 *  Links, code results and history share this rule. */
internal fun webBrowserIntent(url: String): Intent? =
    if (WebLinks.isHttpUrl(url)) Intent(Intent.ACTION_VIEW, Uri.parse(url)) else null

/**
 * The small top-level actions (open, copy, share, save, codes), the feedback helper and the
 * single place an overlay result is written to history.
 */
class ShareActions(private val activity: LensActivity) {
    private val frames get() = activity.frames
    private val renderer get() = activity.renderer
    /** Guards the latest share tap and its offer: a late encode must not replace or leak an older one. */
    private val shareLock = Any()
    private var shareRequest = 0

    fun open(url: String) {
        // Links can come from result pages and SearXNG answers: web addresses only.
        val i = webBrowserIntent(url)
        if (i == null) { activity.notify(activity.getString(R.string.ov_not_web_address)); return }
        runSafely { activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { activity.notify(activity.getString(R.string.ov_no_browser)) }
    }

    /** Opens a QR/barcode result and records it in the history. */
    fun openCode(c: Code, intent: Intent) {
        // A code's action comes from the platform (maps, browser, dialer, mail). Without an app
        // for it the tap must still answer: the text is copied and the user told, as History does.
        if (runSafely { activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            reject()
            activity.copyText(c.text)
            activity.notify(activity.getString(R.string.ov_code_copied))
            return
        }
        // The thumbnail shows the code itself; without reliable bounds (or with the code off the
        // frame) none is stored rather than the whole screen.
        val thumb = frames.frame?.let { f -> c.thumbRect(f.width, f.height) }
        activity.recordHistory(HistoryKind.CODE, c.format.lowercase(Locale.US), c.text,
            url = intent.data?.toString().orEmpty(), thumb = thumb)
    }

    fun copy(t: String) {
        activity.copyText(t)
        Haptics.tick(activity.findViewById(R.id.root), HapticFeedbackConstants.CONFIRM)
        if (Build.VERSION.SDK_INT < 33) activity.notify(activity.getString(R.string.ov_copied))
    }

    fun shareText(t: String) {
        // The text stays in the overlay; a missing chooser must not end in an unhandled exception.
        runSafely {
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null))
        }.onFailure { activity.notify(activity.getString(R.string.ov_could_not_share_text)) }
    }

    fun shareImage(rect: Rect?) {
        val request = synchronized(shareLock) { ++shareRequest }
        frames.onWork {
            // A crop that cannot be encoded is a real failure and gets a message, not silence.
            val jpeg = runSafely { frames.selectionJpeg(rect) }.getOrElse {
                App.ui {
                    if (synchronized(shareLock) { shareRequest == request } && !activity.isDestroyed) activity.notify(activity.getString(R.string.ov_could_not_share))
                }
                return@onWork
            }
            // The latest-request check and the publication are one step: a newer tap cannot slip between.
            val uri = synchronized(shareLock) {
                if (shareRequest != request) null else ShareProvider.offer(activity.packageName, jpeg)
            } ?: return@onWork
            App.ui {
                // The activity can close while the encode runs; release what the chooser never got.
                if (synchronized(shareLock) { shareRequest != request } || activity.isDestroyed || activity.isFinishing) {
                    ShareProvider.release(uri)
                    return@ui
                }
                runSafely {
                    // The clip data gives the chooser a preview thumbnail; the read grant covers it.
                    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri("", uri)
                    activity.startActivity(Intent.createChooser(send, null))
                }.onFailure {
                    ShareProvider.release(uri)
                    activity.notify(activity.getString(R.string.ov_could_not_share))
                }
            }
        }
    }

    /**
     * Saves the selection (or the whole screen) at full resolution as PNG to Pictures/Quesel.
     * MediaStore insert of the app's own file: no storage permission needed.
     */
    // The lambda runs on App.work through FrameStore.onWork; lint cannot see through the executor
    // and assumes the UI thread, which is exactly what this method avoids.
    @android.annotation.SuppressLint("ThreadConstraint")
    fun saveImage(rect: Rect?) {
        val f = frames.frame ?: return
        frames.onWork {
            val r = runSafely {
                val reg = rect ?: Rect(0, 0, f.width, f.height)
                val bmp = frames.cropOf(f, reg)
                try {
                    // Milliseconds keep two saves from the same second apart.
                    val name = "Quesel_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(java.util.Date()) + ".png"
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/Quesel")
                        put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val cr = activity.contentResolver
                    val uri = cr.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error(activity.getString(R.string.ov_error_create_file))
                    try {
                        val stream = cr.openOutputStream(uri) ?: error(activity.getString(R.string.ov_error_open_file))
                        val written = stream.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        check(written) { activity.getString(R.string.ov_error_encode_image) }
                        val published = cr.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                        check(published == 1) { activity.getString(R.string.ov_error_publish_file) }
                        name
                    } catch (e: Exception) {
                        // The row is pending and invisible, so any later failure must roll it back;
                        // a failed delete (the volume itself is failing) must not replace the
                        // exception that stopped the save.
                        runSafely { cr.delete(uri, null, null) }
                        throw e
                    }
                } finally {
                    // cropOf hands over its own copy, but the frame itself is never recycled here.
                    if (bmp !== f) bmp.recycle()
                }
            }
            App.ui { if (!activity.isDestroyed) activity.notify(r.fold(
                { activity.getString(R.string.ov_saved_to_pictures) },
                { activity.getString(R.string.ov_save_failed, it.message) })) }
        }
    }

    /** Runs an entity action through the same paths the overlay uses for links, search and maps. */
    fun entityAction(a: EntityFinder.Action) {
        val query = a.query
        if (query != null) { activity.actions.textSearch(query); return }
        // No app for it (no maps or calendar app installed): say so, or the tap seems to do nothing.
        if (runSafely { activity.startActivity(a.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            reject()
            activity.notify(activity.getString(R.string.ov_no_app_for_action))
        }
    }

    fun reject() = Haptics.tick(activity.findViewById(R.id.root), HapticFeedbackConstants.REJECT)

    fun fail(e: Throwable, retry: () -> Unit) {
        reject()
        activity.results.removeAllViews()
        when (e) {
            is NeedsModelException -> activity.downloadPrompt(e.packIds, e.message ?: activity.getString(R.string.ov_download_needed), e, retry)
            is BlockedException -> renderer.card(e.message ?: activity.getString(R.string.ov_blocked), activity.getString(R.string.ov_settings)) { activity.openSettings() }
            is HttpException -> renderer.card(ServerReason.of(e.body)?.let { activity.getString(R.string.ov_server_reason, it, e.code) }
                ?: e.message ?: e.javaClass.simpleName, activity.getString(R.string.ov_retry), retry)
            else -> renderer.card(e.message ?: e.javaClass.simpleName, activity.getString(R.string.ov_retry), retry)
        }
        activity.panel.raise()
    }

    /**
     * One history entry for the overlay. The crop is made off the UI thread through a frame
     * lease; HistoryStore is called on the same worker, so a hardware frame is never read on the
     * main thread.
     */
    fun record(kind: HistoryKind, provider: String, text: String, url: String = "", from: String = "",
               to: String = "", thumb: Rect?) {
        if (!Prefs.historyOn) return
        // A Clear history since this overlay opened (every action of it started after that) drops
        // the entry, however late the result or its thumbnail arrives.
        val clears = activity.historyClears
        // The task is skipped once the overlay is released; `always` then writes the text entry
        // without a thumbnail, so a result recorded just before a close is never lost.
        var stored = false
        frames.onWorker({
            val crop = if (Prefs.historyThumbs && thumb != null) {
                frames.useFrame { f ->
                    // Whole-screen actions never save a thumbnail.
                    if (HistoryPicture.keeps(thumb.left, thumb.top, thumb.right, thumb.bottom, f.width, f.height)) thumbnail(f, thumb) else null
                }
            } else null
            // The store owns the copy from here, and recycles it.
            HistoryStore.record(activity.sourceName, kind, provider, text, url, from, to, thumb = crop, clearsSeen = clears)
            stored = true
        }, always = {
            if (!stored) HistoryStore.record(activity.sourceName, kind, provider, text, url, from, to, clearsSeen = clears)
        })
    }

    /** A software copy of [frame]'s [rect], at most [HistoryStore.THUMB_SIDE] px on the long side. */
    private fun thumbnail(frame: android.graphics.Bitmap, rect: Rect): android.graphics.Bitmap? = runSafely {
        if (frame.isRecycled) return@runSafely null
        val r = Rect(rect)
        if (!r.intersect(0, 0, frame.width, frame.height)) return@runSafely null
        frames.scaledCrop(frame, r, HistoryStore.THUMB_SIDE, HistoryStore.THUMB_SIDE)
    }.getOrNull()
}
