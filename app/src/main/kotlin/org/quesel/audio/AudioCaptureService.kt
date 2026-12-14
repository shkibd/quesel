package org.quesel.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.widget.Toast
import androidx.core.content.IntentCompat
import org.quesel.App
import org.quesel.R
import org.quesel.core.audio.Level
import org.quesel.core.settings.AudioSourceKind
import org.quesel.ui.SettingsActivity
import org.quesel.runSafely

/**
 * The foreground service that owns one [AudioCapture] and, for playback, the user's
 * [MediaProjection]. Playback starts with the `mediaProjection` type only after the projection
 * consent result has reached the service (Android 14 requires the service to be in the
 * foreground before `getMediaProjection`); the microphone run uses only the `microphone` type.
 *
 * It stops when the user taps Stop, when the projection is revoked, or when a [AudioTest] run's
 * seconds are up. [AudioCaptureHolder] exposes the running capture to in-process callers.
 */
class AudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "org.quesel.audio.action.START"
        const val ACTION_STOP = "org.quesel.audio.action.STOP"
        const val EXTRA_SOURCE = "org.quesel.audio.extra.SOURCE"
        const val EXTRA_RESULT_CODE = "org.quesel.audio.extra.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "org.quesel.audio.extra.RESULT_DATA"
        const val EXTRA_TEST_SECONDS = "org.quesel.audio.extra.TEST_SECONDS"

        private const val CHANNEL = "audio_capture"
        private const val NOTIFICATION_ID = 0x51E2
    }

    private var capture: AudioCapture? = null
    @Volatile private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    @Volatile private var stopping = false
    private var testSeconds = 0

    /** A callback that belongs to [mp] only, so an older revoked projection cannot end a newer run. */
    private fun callbackFor(mp: MediaProjection) = object : MediaProjection.Callback() {
        override fun onStop() {
            // The system or the user ended screen capture; the audio stream is gone with it.
            if (!stopping) App.main.post { if (!stopping && projection === mp) fail(AudioFailure.PROJECTION) }
        }
    }

    private val testDone = Runnable {
        val cap = capture ?: return@Runnable
        val seconds = minOf(testSeconds.toDouble(), cap.seconds)
        AudioCaptureHolder.lastTest = AudioTestResult(seconds, Level.peakDbfs(cap.ring.latest(seconds)))
        finish()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish()
            return START_NOT_STICKY
        }
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        stopCapture()
        stopping = false
        testSeconds = intent.getIntExtra(EXTRA_TEST_SECONDS, 0).coerceAtLeast(0)
        AudioCaptureHolder.failure = null
        AudioCaptureHolder.lastTest = null
        val kind = AudioSourceKind.of(intent.getStringExtra(EXTRA_SOURCE)) ?: AudioSourceKind.PLAYBACK
        val permitted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        try {
            // With the permission missing, start with the manifest's types first: the 5 s
            // foreground deadline must not be missed. A media-projection getMediaProjection call
            // (which needs the typed service) is never reached without the permission.
            val type = if (permitted) foregroundType(kind) else ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
            startForeground(NOTIFICATION_ID, notification(kind), type)
        } catch (e: SecurityException) {
            // The microphone permission or the projection type was refused between the consent
            // screen and here: say why and leave, never run a capture the system will not show.
            val reason = if (permitted) AudioFailure.PROJECTION else AudioFailure.PERMISSION
            AudioCaptureHolder.failure = reason
            toast(getString(reason.messageRes()))
            stopSelf()
            return START_NOT_STICKY
        }
        if (!permitted) {
            fail(AudioFailure.PERMISSION)
            return START_NOT_STICKY
        }
        val source = when (kind) {
            AudioSourceKind.MICROPHONE -> AudioSource.Microphone
            AudioSourceKind.PLAYBACK -> {
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val manager = getSystemService(MediaProjectionManager::class.java)
                val mp = if (data == null) null else runSafely { manager?.getMediaProjection(code, data) }.getOrNull()
                if (mp == null) {
                    fail(AudioFailure.PROJECTION)
                    return START_NOT_STICKY
                }
                val callback = callbackFor(mp)
                mp.registerCallback(callback, App.main)
                projectionCallback = callback
                projection = mp
                AudioSource.Playback(mp)
            }
        }
        val cap = AudioCapture(applicationContext, source) { state -> onCaptureState(state) }
        capture = cap
        AudioCaptureHolder.capture = cap
        if (testSeconds > 0) App.main.postDelayed(testDone, testSeconds * 1_000L)
        cap.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true
        stopCapture()
        runSafely { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun onCaptureState(state: CaptureState) {
        when (state) {
            CaptureState.Started, CaptureState.Stopped -> Unit
            is CaptureState.Failed -> if (capture != null) fail(state.reason)
        }
    }

    private fun fail(reason: AudioFailure) {
        AudioCaptureHolder.failure = reason
        toast(getString(reason.messageRes()))
        finish()
    }

    private fun finish() {
        if (stopping) return
        stopping = true
        stopCapture()
        runSafely { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    /** Stops the capture and the projection, and removes it from the process-wide holder. */
    private fun stopCapture() {
        App.main.removeCallbacks(testDone)
        val cap = capture
        capture = null
        cap?.listener = null
        cap?.stop()
        if (AudioCaptureHolder.capture === cap) AudioCaptureHolder.capture = null
        val mp = projection
        projection = null
        val callback = projectionCallback
        projectionCallback = null
        if (mp != null) {
            // Unregister first: our own stop must not come back as a revoked projection.
            if (callback != null) runSafely { mp.unregisterCallback(callback) }
            // Already stopped by the system is harmless.
            runSafely { mp.stop() }
        }
    }

    private fun foregroundType(kind: AudioSourceKind): Int =
        if (kind == AudioSourceKind.PLAYBACK) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE

    private fun notification(kind: AudioSourceKind): Notification {
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, AudioCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = getString(
            if (kind == AudioSourceKind.PLAYBACK) R.string.audio_capture_playback
            else R.string.audio_capture_microphone,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(getString(R.string.audio_capture_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(
                Notification.Action.Builder(
                    // A platform icon: notification icons are loaded without the app's theme,
                    // where a ?attr/ colour in our own vectors would not resolve.
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    getString(R.string.audio_stop), stop,
                ).build(),
            )
            .build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.audio_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.audio_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
        )
    }

    private fun toast(text: String) {
        Toast(this).apply {
            setText(text)
            duration = Toast.LENGTH_LONG
        }.show()
    }
}

/** The sentence for a capture failure, shared by the service and the settings test. */
internal fun AudioFailure.messageRes(): Int = when (this) {
    AudioFailure.PERMISSION -> R.string.audio_failed_permission
    AudioFailure.PROJECTION -> R.string.audio_failed_projection
    AudioFailure.INIT -> R.string.audio_failed_init
    AudioFailure.READ -> R.string.audio_failed_read
}
