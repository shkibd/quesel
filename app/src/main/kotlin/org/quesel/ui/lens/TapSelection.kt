package org.quesel.ui.lens

import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.geom.Box
import org.quesel.core.net.Feature
import org.quesel.core.ocr.OcrUploadPolicy
import org.quesel.core.vision.ObjectOutline
import org.quesel.core.vision.RegionFinder
import org.quesel.core.vision.TapTarget
import org.quesel.ml.Outlines
import org.quesel.net.CloudOcr
import org.quesel.net.Net
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.downloadPrompt
import org.quesel.ui.dp

/**
 * A tap: the square is already on screen, and this narrows it to what is under the finger. In
 * order: an object already glowing there, a small picture the app reported, the object the outline
 * networks find, the app's larger picture, a rectangle with straight edges, the square itself.
 */
internal class TapSelection(private val activity: LensActivity, private val selection: SelectionController) {
    private val lens get() = activity.lens
    private val areas get() = activity.areas
    private val frames get() = activity.frames

    /** What a tap selected: the rectangle, and the object's edge when it is known. */
    private class Target(val rect: RectF, val outline: ObjectOutline? = null)

    /**
     * Selects at frame pixel ([tapX], [tapY]). A local action starts on [square] after
     * [LOCAL_WAIT_MS] if the search is still busy and runs again on the object, so a slow phone
     * still reacts at once. An upload may not (it would send the screen twice): it waits for the
     * object, up to [UPLOAD_WAIT_MS].
     */
    fun select(square: RectF, tapX: Float, tapY: Float) {
        // Several areas are on screen together: a tap inside another one's rectangle makes it the
        // one being edited (turning it on if it was off) instead of starting a new tap selection.
        // While adding an area, a tap is the new area, wherever it lands.
        if (areas.size > 1 && !lens.addMode) {
            val hit = areas.areas.indexOfFirst { it !== areas.current && it.rectF.contains(tapX, tapY) }
            if (hit >= 0) { areas.areas[hit].on = true; selection.switchArea(hit); return }
        }
        activity.objects.pause()
        val my = activity.smartGen.next()
        val add = selection.takeAddMode(); lens.addMode = false
        if (!Prefs.smartSelect) { selection.newSelection(square, add = add); return }
        val f = frames.frame ?: return
        val width = f.width; val height = f.height
        // The first answer makes the area; a better one replaces its rectangle and runs again.
        var placed = false
        fun deliver(t: Target, after: (() -> Unit)? = null) {
            if (t.rect != square) lens.refineSelection(t.rect)
            if (placed) selection.editSelection(t.rect, t.outline) else selection.newSelection(t.rect, after, add, t.outline)
            placed = true
        }
        val marked = if (Prefs.markObjects) lens.objectMarks.hit(tapX, tapY) else null
        if (marked != null) { deliver(around(marked, width, height)); return }

        // Pictures from this overlay's own capture only; a read that has not arrived yet gives none.
        // A picture covering most of the screen is a window or a container, not the object tapped.
        val picture = activity.reader.imageAt(tapX, tapY)?.takeIf { TapTarget.isPicture(it.width(), it.height(), width, height) }?.let { RectF(it) }
        val ready = Outlines.ready
        // Without the networks they are offered, but only after this selection has been answered.
        val offer = { Outlines.missing().let { if (it.isNotEmpty()) activity.downloadPrompt(it, activity.getString(R.string.ov_smart_select_model)) { } } }
        // A small picture or icon is exactly the object; no need to spend a model run on it.
        if (picture != null && (!ready || picture.width() * picture.height() < width.toFloat() * height * SMALL_PICTURE)) {
            deliver(Target(picture), offer); return
        }
        val uploads = uploads()
        var started = false
        // The timeout belongs to the tap's generation: the next tap or the overlay closing
        // removes it, and the worker removes it when the object arrives first.
        val timeout = if (!ready) null else my.postDelayed(if (uploads) UPLOAD_WAIT_MS else LOCAL_WAIT_MS) {
            if (!activity.isDestroyed && lens.selection == square) { started = true; deliver(Target(square)) }
        }
        val deadline = SystemClock.elapsedRealtime() + SEARCH_MS
        frames.onWork {
            // Of ten rapid taps only the last one runs: the others stop here.
            if (my.isCancelled) return@onWork
            val result = runSafely { find(tapX, tapY, picture, width, height, deadline) { my.isCancelled } }
            if (BuildConfig.DEBUG && result.isFailure) android.util.Log.w("Quesel", "tap selection failed", result.exceptionOrNull())
            App.ui {
                if (my.isCancelled || activity.isDestroyed) return@ui
                timeout?.let { my.remove(it) }
                if (lens.selection != square) return@ui
                val target = result.getOrNull()
                if (target != null && !(started && uploads)) deliver(target, offer)
                else if (!started) deliver(Target(square), offer)
            }
        }
    }

    private fun find(x: Float, y: Float, picture: RectF?, width: Int, height: Int, deadline: Long, stopped: () -> Boolean): Target? {
        val found = activity.objects.at(x, y, deadline, stopped)
        return when {
            found != null && (picture == null || TapTarget.isInside(Box(picture.left, picture.top, picture.right, picture.bottom), found.box)) ->
                around(found, width, height)
            picture != null -> Target(picture)
            stopped() -> null
            else -> {
                val side = minOf(EDGE_SEARCH_SIDE, width, height)
                val left = (x - side / 2f).toInt().coerceIn(0, width - side)
                val top = (y - side / 2f).toInt().coerceIn(0, height - side)
                RegionFinder.find(frames.pixelsFast(Rect(left, top, left + side, top + side)), x - left, y - top)
                    ?.let { Target(RectF(it.left + left, it.top + top, it.right + left, it.bottom + top)) }
            }
        }
    }

    /** The rectangle around an object, with a little air so that the brackets do not touch it. */
    private fun around(o: ObjectOutline, width: Int, height: Int): Target {
        val air = activity.dp(4)
        val b = Box(o.box.left - air, o.box.top - air, o.box.right + air, o.box.bottom + air).clamp(width, height)
        return Target(RectF(b.left, b.top, b.right, b.bottom), o)
    }

    /** Whether what happens after a selection sends it somewhere. A long capture never uploads its frame for reading. */
    private fun uploads(): Boolean = Prefs.afterSelection == SelectionAction.IMAGE ||
        (OcrUploadPolicy.cloudEligible(frames.kind) && activity.online && CloudOcr.ready && Net.allowed(Feature.OCR)) ||
        (Prefs.afterSelection == SelectionAction.TRANSLATE && activity.actions.translationMayUpload())

    private companion object {
        const val LOCAL_WAIT_MS = 250L
        const val UPLOAD_WAIT_MS = 1500L
        /** From the tap on: until when the outline networks may start another question to improve an answer they already have. */
        const val SEARCH_MS = 60L
        /** Pictures below this share of the screen are taken as they are. */
        const val SMALL_PICTURE = 0.06f
        const val EDGE_SEARCH_SIDE = 800
    }
}
