package org.quesel.ui.lens

import android.graphics.Rect
import android.graphics.RectF
import org.quesel.App
import org.quesel.R
import org.quesel.capture.Pins
import org.quesel.capture.Shot
import org.quesel.core.ocr.TextGeometry
import org.quesel.ml.Qr
import org.quesel.ui.LensActivity

/**
 * Selection-owned side effects that are not the answer itself: pinning a crop, the automatic
 * QR scan of the opening screen, and the rectangle a history thumbnail should show.
 */
class SelectionTools(private val activity: LensActivity) {
    private val lens get() = activity.lens
    private val frames get() = activity.frames

    /** Keeps a small copy of the cropped selection above other apps through the accessibility service. */
    fun pin(region: RectF) {
        val f = frames.frame ?: return
        val left = region.left.toInt().coerceIn(0, f.width - 1)
        val top = region.top.toInt().coerceIn(0, f.height - 1)
        val right = region.right.toInt().coerceIn(left + 1, f.width)
        val bottom = region.bottom.toInt().coerceIn(top + 1, f.height)
        // The frame is in screenshot pixels; the pin window wants screen pixels. The lens may be
        // letterboxed and the canvas host is translated up while the results panel is open.
        val view = lens.mapToView(region)
        val loc = IntArray(2)
        lens.getLocationOnScreen(loc)
        val screenX = (loc[0] + view.left).toInt()
        val screenY = (loc[1] + view.top).toInt()
        val revealRect = RectF(loc[0] + view.left, loc[1] + view.top, loc[0] + view.right, loc[1] + view.bottom)
        val screen = activity.windowManager.currentWindowMetrics.bounds
        // PinWindow shows a new pin at 55 % × 50 % of the screen; storing a larger copy only
        // wastes process memory, since the window draws it down at that size.
        val maxW = (screen.width() * 0.55f).toInt().coerceAtLeast(1)
        val maxH = (screen.height() * 0.5f).toInt().coerceAtLeast(1)
        frames.onWorker {
            val pinned = frames.scaledCrop(f, Rect(left, top, right, bottom), maxW, maxH)
            App.ui {
                if (activity.isDestroyed) { pinned.recycle(); return@ui }
                if (!Pins.add(pinned, screenX, screenY, revealRect)) {
                    pinned.recycle()
                    activity.toast(if (Pins.full) activity.resources.getQuantityString(R.plurals.ov_pin_limit, Pins.MAX, Pins.MAX)
                        else activity.getString(R.string.ov_pin_needs_a11y))
                } else activity.toast(activity.getString(R.string.ov_pinned))
            }
        }
    }

    /** Scans the opening screen for codes; the half-size pass is only escalated when it may help. */
    fun scanCodes() {
        val f = frames.frame ?: return
        frames.runEager {
            frames.withPixels { full ->
                // Downscale for speed: most codes on a phone screen are large enough at half resolution.
                // The full-resolution multi-format pass (~0.3 s) then runs only when the half-size
                // pass found nothing but a QR-shaped structure is there; its own finder-pattern
                // pass is cheap, and no QR that pass would decode can be rejected by it first.
                // One prepared full-resolution bitmap serves both the hint and the decode.
                val codes = if (maxOf(f.width, f.height) <= 1400) Qr.scan(full, 1f, thorough = false) else {
                    val halfCodes = Qr.scan(TextGeometry.half(full), 2f, thorough = false)
                    if (halfCodes.isNotEmpty()) halfCodes
                    else {
                        val prepared = Qr.prepare(full)
                        if (Qr.qrLike(prepared)) Qr.scan(prepared, 1f, thorough = false) else emptyList()
                    }
                }
                Shot.mark("qr scanned")
                App.ui {
                    if (activity.isDestroyed || codes.isEmpty()) return@ui
                    // Found by the automatic scan: outlined on screen with a small preview under each.
                    activity.codeChips.setAuto(codes)
                }
            }
        }
    }

    /** The area a history thumbnail should show: the selection, or the selected words in Text mode. */
    fun thumbRect(): Rect? {
        lens.textSelectionBounds()?.let { r ->
            val f = frames.frame ?: return activity.selRect
            return Rect(r.left.toInt().coerceIn(0, f.width - 1), r.top.toInt().coerceIn(0, f.height - 1),
                r.right.toInt().coerceIn(1, f.width), r.bottom.toInt().coerceIn(1, f.height))
        }
        return activity.selRect
    }


}
