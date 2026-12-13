package org.quesel.core.ocr

import org.quesel.core.capture.CaptureKind

/**
 * Whether a captured frame may go to online text recognition (Google Cloud Vision).
 *
 * A long capture is always read on device, whatever its height: the old aspect-ratio test let an
 * ordinary-height page stitched from scrolling capture through to the uploader. The frame's
 * shape now only decides how the on-device reader tiles a tall image (TallOcr), never whether
 * the pixels leave the phone.
 */
object OcrUploadPolicy {
    /** True only for a frame captured once from the screen; a long capture never uploads. */
    fun cloudEligible(kind: CaptureKind): Boolean = kind == CaptureKind.SCREEN
}
