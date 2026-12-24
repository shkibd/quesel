package org.quesel.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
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
 * `startForeground` always receives one concrete declared type, never
 * `FOREGROUND_SERVICE_TYPE_MANIFEST`: on Android 14+ that expands to every manifest type, and a
 * missing `RECORD_AUDIO` then throws a SecurityException instead of establishing the foreground
 * state. If the permission is gone, the service starts with the one declared type that does not
 * need it (media projection), reports the failure and stops at once.
 *
 * It stops when the user taps Stop, when the projection is revoked, when a [AudioTest] run's
 * seconds are up, or when the sound search it records for ended.
 * [AudioCaptureHolder] exposes the running capture to in-process callers.
 */
class AudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "org.quesel.audio.action.START"
        const val ACTION_STOP = "org.quesel.audio.action.STOP"
        const val EXTRA_SOURCE = "org.quesel.audio.extra.SOURCE"
        const val EXTRA_RESULT_CODE = "org.quesel.audio.extra.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "org.quesel.audio.extra.RESULT_DATA"
        const val EXTRA_TEST_SECONDS = "org.quesel.audio.extra.TEST_SECONDS"
        /** The [AudioCaptureHolder.search] this capture belongs to. */
        const val EXTRA_SEARCH = "org.quesel.audio.extra.SEARCH"

        /** Starts recording [kind] for the search [search]; playback also needs its projection result. */
        fun startIntent(context: Context, kind: AudioSourceKind, search: Long): Intent =
            Intent(context, AudioCaptureService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_SOURCE, kind.wire).putExtra(EXTRA_SEARCH, search)

        private const val CHANNEL = "audio_capture"
        private const val NOTIFICATION_ID = 0x51E2
        /** A sound search is over before, its wait for the song included; one nobody ended must not go on. */
        private const val SEARCH_LIMIT_MS = 90_000L
    }

    private var capture: AudioCapture? = null
    @Volatile private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    @Volatile private var stopping = false
    private var testSeconds = 0
    private var testTimerArmed = false
    private var search = 0L
    private val searchLimit = Runnable { finish() }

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
        search = intent.getLongExtra(EXTRA_SEARCH, 0)
        AudioCaptureHolder.failure = null
        AudioCaptureHolder.lastTest = null
        val kind = AudioSourceKind.of(intent.getStringExtra(EXTRA_SOURCE)) ?: AudioSourceKind.PLAYBACK
        val permitted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val data = if (kind == AudioSourceKind.PLAYBACK) {
            IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        } else null
        val projectionReady = kind == AudioSourceKind.PLAYBACK && data != null && intent.hasExtra(EXTRA_RESULT_CODE)
        if (!startForegroundFor(kind, permitted, projectionReady)) {
            // No declared type could be entered: report and stop inside the foreground deadline
            // rather than run the capture unseen.
            val reason = if (permitted) AudioFailure.PROJECTION else AudioFailure.PERMISSION
            AudioCaptureHolder.failure = reason
            toast(getString(reason.messageRes()))
            stopSelf()
            return START_NOT_STICKY
        }
        // The search ended while the service started; it had to reach the foreground first.
        if (search != 0L && AudioCaptureHolder.search != search) {
            finish()
            return START_NOT_STICKY
        }
        if (!permitted) {
            fail(AudioFailure.PERMISSION)
            return START_NOT_STICKY
        }
        val source = when (kind) {
            AudioSourceKind.MICROPHONE -> AudioSource.Microphone
            AudioSourceKind.PLAYBACK -> {
                if (data == null) {
                    fail(AudioFailure.PROJECTION)
                    return START_NOT_STICKY
                }
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val manager = getSystemService(MediaProjectionManager::class.java)
                val mp = runSafely { manager?.getMediaProjection(code, data) }.getOrNull()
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
        AudioCaptureHolder.publish(cap, search)
        cap.start()
        if (search != 0L) App.main.postDelayed(searchLimit, SEARCH_LIMIT_MS)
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
            CaptureState.Started -> {
                // The 5 s test window starts when the recorder actually runs, not while
                // AudioRecord is still initialising.
                val cap = capture
                if (cap != null && testSeconds > 0 && !testTimerArmed) {
                    testTimerArmed = true
                    App.main.postDelayed(testDone, testSeconds * 1_000L)
                }
            }
            CaptureState.Stopped -> Unit
            is CaptureState.Failed -> if (capture != null) fail(state.reason)
        }
    }

    private fun fail(reason: AudioFailure) {
        AudioCaptureHolder.failure = reason
        // A sound search shows the reason in its panel.
        if (search == 0L) toast(getString(reason.messageRes()))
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
        App.main.removeCallbacks(searchLimit)
        testTimerArmed = false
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

    /**
     * Enters the foreground with one concrete declared type. Playback with a projection result
     * uses `mediaProjection`; microphone (also the safe fallback when a playback intent lost its
     * result) uses `microphone`; without RECORD_AUDIO only `mediaProjection` is possible, since
     * the microphone type would throw.
     */
    private fun startForegroundFor(kind: AudioSourceKind, permitted: Boolean, projectionReady: Boolean): Boolean {
        val notification = notification(kind)
        for (type in foregroundCandidates(kind, permitted, projectionReady)) {
            try {
                startForeground(NOTIFICATION_ID, notification, type)
                return true
            } catch (e: SecurityException) {
                // Permission refused between the check and the call: try the next safe type.
            }
        }
        return false
    }

    private fun foregroundCandidates(kind: AudioSourceKind, permitted: Boolean, projectionReady: Boolean): List<Int> {
        // The per-type FGS permissions exist from Android 14 (API 34); before it the manifest
        // type alone is what matters, and checkSelfPermission for an unknown name is DENIED.
        val typed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val projection = !typed || checkSelfPermission(android.Manifest.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION) ==
            PackageManager.PERMISSION_GRANTED
        val microphone = !typed || checkSelfPermission(android.Manifest.permission.FOREGROUND_SERVICE_MICROPHONE) ==
            PackageManager.PERMISSION_GRANTED
        val out = ArrayList<Int>(3)
        if (permitted && kind == AudioSourceKind.PLAYBACK && projectionReady && projection) {
            out += ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        if (!permitted && projection) out += ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (permitted && microphone) out += ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return out
    }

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
