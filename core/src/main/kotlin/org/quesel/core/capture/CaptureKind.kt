package org.quesel.core.capture

/**
 * How a captured frame was made: once from the screen, or stitched by the scrolling capture.
 * A scrolling session that ended after a single frame is still [LONG]. The kind travels with
 * the frame so the overlay does not have to guess from the picture's shape whether the capture
 * is a long screenshot (FEATURES.md promises those are always read on device).
 */
enum class CaptureKind { SCREEN, LONG }
