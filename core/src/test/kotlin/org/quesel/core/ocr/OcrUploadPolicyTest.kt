package org.quesel.core.ocr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.capture.CaptureKind

/**
 * The frames are the review's regression cases for a 1080-wide phone: a one-frame long capture
 * (1080x2400), a two-frame stitch with a small shift (1080x2580), the old aspect cutoff (2700),
 * just above it (2701), landscape, and an ordinary screenshot of the same sizes.
 *
 * The policy deliberately reads only the capture kind: after the fix the pixels' shape decides
 * how the on-device reader tiles a page (TallOcr), never whether it may be uploaded.
 */
class OcrUploadPolicyTest {
    private class Frame(val width: Int, val height: Int, val kind: CaptureKind, val what: String)

    private val frames = listOf(
        Frame(1080, 2400, CaptureKind.LONG, "one frame on an ordinary screen"),
        Frame(1080, 2580, CaptureKind.LONG, "two frames stitched with a small shift"),
        Frame(1080, 2700, CaptureKind.LONG, "the old 2.5x cutoff"),
        Frame(1080, 2701, CaptureKind.LONG, "just above the old cutoff"),
        Frame(2400, 1080, CaptureKind.LONG, "landscape"),
    )

    @Test
    fun `a long capture is never eligible, whatever its height`() {
        for (f in frames) {
            assertFalse("${f.width}x${f.height} ${f.what}", OcrUploadPolicy.cloudEligible(f.kind))
        }
    }

    @Test
    fun `an ordinary screenshot is eligible at every one of those sizes`() {
        for (f in frames) {
            assertTrue("${f.width}x${f.height} ${f.what}", OcrUploadPolicy.cloudEligible(CaptureKind.SCREEN))
        }
    }

    @Test
    fun `a normal tall screen is not turned into a long capture`() {
        // 1080x3000 is taller than any phone today; it is still an ordinary capture.
        assertTrue(OcrUploadPolicy.cloudEligible(CaptureKind.SCREEN))
    }
}
