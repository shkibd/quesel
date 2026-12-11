package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.content.Context
import androidx.annotation.StringRes
import org.quesel.R

/**
 * A failed long-capture shot: the message to show, whether what was already captured is still
 * worth opening ([finish]), and whether the platform code is part of that message.
 */
internal class ShotFailure(@StringRes val message: Int, val finish: Boolean, val withCode: Boolean = false)

/** The message of a failed shot; [code] is only formatted into the messages that name it. */
internal fun Context.shotMessage(failure: ShotFailure, code: Int): String =
    if (failure.withCode) getString(failure.message, code) else getString(failure.message)

/** The message for a failed preflight shot, which never retries. */
internal fun Context.preflightFailure(code: Int): String =
    shotFailure(code)?.let { shotMessage(it, code) } ?: getString(R.string.ov_screenshot_failed, code)

/**
 * What a failed screenshot code means, or null when retrying can succeed (INTERVAL_TIME_SHORT,
 * INTERNAL_ERROR and codes the platform adds later). A locked or excluded screen ends the
 * capture; a window that blocks screenshots keeps what was captured before it. No accessibility
 * connection, or a display or window that is gone, cannot succeed on retry, so it must not cost
 * the retry backoff.
 */
internal fun shotFailure(code: Int): ShotFailure? = when (code) {
    Shots.LOCKED -> ShotFailure(R.string.ov_stopped_locked, finish = false)
    Shots.EXCLUDED -> ShotFailure(R.string.ov_not_captured_excluded, finish = false)
    AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
        ShotFailure(R.string.ov_app_blocks_screenshots, finish = true)
    AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS,
    AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY,
    AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW ->
        ShotFailure(R.string.ov_screenshot_failed, finish = false, withCode = true)
    else -> null
}
