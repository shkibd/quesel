package org.quesel.audio

import android.content.Intent
import android.os.SystemClock
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.ui.M3PreferenceFragment
import java.lang.ref.WeakReference

/**
 * The Settings "Test capture" entry: starts a five-second run through the chosen source and
 * reports its seconds and peak in a Snackbar. The capture itself (and the exact five seconds)
 * belongs to [AudioCaptureService]; this only launches the consent screen and polls the result,
 * with a weak reference so a settings page that is gone is never held.
 *
 * The pending run survives rotation: a recreated Sound page calls [attach], and the poll waits
 * for a live page instead of dropping the result. It is also what [AudioConsentActivity] checks
 * before starting the service, so a consent answered after the timeout starts no orphan capture.
 */
object AudioTest {
    private const val SECONDS = 5
    private const val POLL_MS = 250L
    private const val TIMEOUT_MS = 60_000L

    private var pending = false
    private var startedAt = 0L
    private var fragment: WeakReference<M3PreferenceFragment>? = null

    /** Whether a settings test is still waiting for its result; the consent screen consults it. */
    internal val isPending: Boolean get() = pending

    private val poll = object : Runnable {
        override fun run() {
            if (!pending) return
            val f = fragment?.get()
            val result = AudioCaptureHolder.lastTest
            val failure = AudioCaptureHolder.failure
            if (f == null || !f.isAdded) {
                // Rotation or a temporarily gone page: keep waiting for a Sound page to attach,
                // but do not keep a pending run alive for ever when no page comes back.
                if (AudioCaptureHolder.capture == null &&
                    SystemClock.elapsedRealtime() - startedAt > TIMEOUT_MS) {
                    clear()
                    return
                }
                App.main.postDelayed(this, POLL_MS)
                return
            }
            if (result != null) {
                if (!f.isResumed) {
                    App.main.postDelayed(this, POLL_MS)
                    return
                }
                clear()
                showResult(f, result)
                return
            }
            if (failure != null) {
                if (!f.isResumed) {
                    App.main.postDelayed(this, POLL_MS)
                    return
                }
                clear()
                f.snack(f.getString(R.string.audio_test_failed, f.getString(failure.messageRes())))
                return
            }
            // A denied permission or projection prompt already showed its own Toast.
            if (AudioCaptureHolder.deniedAt >= startedAt) {
                clear()
                return
            }
            if (AudioCaptureHolder.capture == null &&
                SystemClock.elapsedRealtime() - startedAt > TIMEOUT_MS) {
                clear()
                if (f.isResumed) f.snack(f.getString(R.string.audio_test_not_started))
                return
            }
            App.main.postDelayed(this, POLL_MS)
        }
    }

    fun start(f: M3PreferenceFragment) {
        if (pending) return
        pending = true
        startedAt = SystemClock.elapsedRealtime()
        fragment = WeakReference(f)
        AudioCaptureHolder.failure = null
        AudioCaptureHolder.lastTest = null
        AudioCaptureHolder.deniedAt = 0
        f.startActivity(
            Intent(f.requireContext(), AudioConsentActivity::class.java)
                .putExtra(AudioCaptureService.EXTRA_SOURCE, Prefs.audioSource.wire)
                .putExtra(AudioCaptureService.EXTRA_TEST_SECONDS, SECONDS),
        )
        App.main.postDelayed(poll, POLL_MS)
    }

    /** Rebinds a pending run to the Sound page after the settings screen was recreated. */
    fun attach(f: M3PreferenceFragment) {
        if (pending) fragment = WeakReference(f)
    }

    private fun showResult(f: M3PreferenceFragment, result: AudioTestResult) {
        val text = if (result.peakDbfs.isInfinite()) {
            f.getString(R.string.audio_test_silent, result.seconds)
        } else {
            f.getString(R.string.audio_test_result, result.seconds, result.peakDbfs)
        }
        f.snack(text)
    }

    private fun clear() {
        pending = false
        fragment = null
        App.main.removeCallbacks(poll)
    }
}
