package org.quesel.audio

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import org.quesel.R
import org.quesel.core.settings.AudioSourceKind
import org.quesel.runSafely

/**
 * The invisible consent step between Settings or a sound search and [AudioCaptureService]:
 * asks for RECORD_AUDIO, then for playback starts the system's screen/audio-capture prompt and
 * hands its result to the service. It has no UI of its own and finishes immediately; refusals are
 * told with a Toast because a Snackbar would vanish with this window; a sound search shows them in
 * its own panel.
 *
 * Before starting the service it re-checks RECORD_AUDIO and, for playback, that the projection
 * result is present: the service must not be started without them, and the settings test or sound
 * search that asked must still be waiting.
 *
 * On Android 14+ the projection result must reach the already-started foreground service before
 * the service calls getMediaProjection, so the result is passed as extras and the service starts
 * itself in the foreground first.
 */
class AudioConsentActivity : ComponentActivity() {
    private val kind by lazy {
        AudioSourceKind.of(intent.getStringExtra(AudioCaptureService.EXTRA_SOURCE)) ?: AudioSourceKind.PLAYBACK
    }

    /** The [AudioCaptureHolder.search] that asked, 0 for the settings test. */
    private val search by lazy { intent.getLongExtra(AudioCaptureService.EXTRA_SEARCH, 0) }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) continueFlow() else deny(R.string.audio_denied_record)
    }

    private val projectionConsent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                startCapture(result.resultCode, data)
            } else {
                deny(R.string.audio_denied_projection)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No UI: a recreation must not ask again behind the user's back.
        if (savedInstanceState != null) {
            finish()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            continueFlow()
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun continueFlow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            deny(R.string.audio_denied_record)
            return
        }
        if (kind == AudioSourceKind.MICROPHONE) {
            startCapture(0, null)
            return
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        // A device without the system capture prompt cannot offer playback capture.
        val prompt = runSafely { manager?.let(::captureIntent) }.getOrNull()
        if (prompt == null) {
            deny(R.string.audio_projection_unavailable)
            return
        }
        projectionConsent.launch(prompt)
    }

    /** From Android 14 the prompt offers "a single app" first, whose sound alone is then heard: ask for the whole device. */
    private fun captureIntent(manager: MediaProjectionManager): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else manager.createScreenCaptureIntent()

    private fun startCapture(resultCode: Int, data: Intent?) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            deny(R.string.audio_denied_record)
            return
        }
        if (kind == AudioSourceKind.PLAYBACK && (resultCode != Activity.RESULT_OK || data == null)) {
            deny(R.string.audio_denied_projection)
            return
        }
        val seconds = intent.getIntExtra(AudioCaptureService.EXTRA_TEST_SECONDS, 0)
        if ((seconds > 0 && !AudioTest.isPending) || (search != 0L && AudioCaptureHolder.search != search)) {
            // The settings test timed out or the search ended while the prompt was open; starting the
            // service now would record an orphaned capture no screen reports.
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val call = Intent(this, AudioCaptureService::class.java)
            .setAction(AudioCaptureService.ACTION_START)
            .putExtra(AudioCaptureService.EXTRA_SOURCE, kind.wire)
            .putExtra(AudioCaptureService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(AudioCaptureService.EXTRA_TEST_SECONDS, seconds)
            .putExtra(AudioCaptureService.EXTRA_SEARCH, search)
        if (data != null) call.putExtra(AudioCaptureService.EXTRA_RESULT_DATA, data)
        // Android 12+ may refuse a foreground service started from the background; here the user
        // just answered a consent prompt, so a refusal is a device policy and is reported.
        val started = runSafely { startForegroundService(call) }
        if (started.isFailure) {
            deny(R.string.audio_start_failed)
            return
        }
        setResult(RESULT_OK)
        finish()
    }

    private fun deny(@StringRes message: Int) {
        AudioCaptureHolder.deniedAt = SystemClock.elapsedRealtime()
        if (search != 0L) {
            if (AudioCaptureHolder.search == search) AudioCaptureHolder.deniedRes = message
        } else Toast(this).apply {
            setText(message)
            duration = Toast.LENGTH_LONG
        }.show()
        setResult(RESULT_CANCELED)
        finish()
    }
}
