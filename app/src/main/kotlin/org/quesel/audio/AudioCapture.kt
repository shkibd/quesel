package org.quesel.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import org.quesel.App
import org.quesel.core.audio.Downmix
import org.quesel.core.audio.PcmRing
import org.quesel.core.audio.Resampler
import org.quesel.runSafely

/**
 * One audio capture: an [AudioRecord] read on [App.io], downmixed to mono and resampled into a
 * [PcmRing] of the last [SECONDS] seconds at 16 kHz. The settings test and, later, a recognizer
 * read the ring; nothing is written to disk.
 *
 * [start] and [stop] are idempotent. A missing permission, a refused or revoked projection and a
 * device that cannot open the requested source all end the capture with a [CaptureState.Failed]
 * reason, so the caller can say why instead of leaving a silent, dead service.
 */
class AudioCapture(
    private val context: Context,
    private val source: AudioSource,
    listener: Listener? = null,
) {
    fun interface Listener {
        fun onState(state: CaptureState)
    }

    companion object {
        const val TARGET_RATE = Resampler.DEFAULT_RATE
        const val SECONDS = 30
        /** Rates playback capture and microphones commonly run at; the first that opens wins. */
        private val RATES = intArrayOf(48_000, 44_100)
        private const val BUFFER_MS = 100
    }

    val ring = PcmRing(TARGET_RATE * SECONDS, TARGET_RATE)

    /** Cleared by the owner when a late callback must no longer reach it. */
    @Volatile var listener: Listener? = listener

    private val lock = Any()
    @Volatile private var running = false
    private var active = false
    private var record: AudioRecord? = null

    /** How many seconds of audio the ring holds now. */
    val seconds: Double get() = ring.size.toDouble() / TARGET_RATE

    fun start() {
        synchronized(lock) {
            if (active) return
            active = true
            running = true
        }
        App.io.execute { loop() }
    }

    fun stop() {
        running = false
        // Unblocks a pending read on the capture thread. A record that already stopped throws
        // IllegalStateException here; that is the normal race and harmless.
        val r = synchronized(lock) { record }
        runSafely { r?.stop() }
    }

    private fun loop() {
        var rec: AudioRecord? = null
        var failure: AudioFailure? = null
        try {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                failure = AudioFailure.PERMISSION
                return
            }
            rec = open()
            if (rec == null) {
                failure = AudioFailure.INIT
                return
            }
            synchronized(lock) { record = rec }
            if (!running) return
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                failure = AudioFailure.INIT
                return
            }
            dispatch(CaptureState.Started)
            consume(rec)
        } catch (e: SecurityException) {
            failure = AudioFailure.PERMISSION
        } catch (e: IllegalStateException) {
            // A stop by the user also interrupts a read; then this is not a failure.
            if (running) failure = AudioFailure.READ
        } finally {
            running = false
            val r = rec
            synchronized(lock) {
                record = null
                active = false
            }
            if (r != null) {
                runSafely { r.stop() }
                runSafely { r.release() }
            }
            val reason = failure
            dispatch(if (reason != null) CaptureState.Failed(reason) else CaptureState.Stopped)
        }
    }

    /** Opens the best supported record for the source; null when none of the rates works. */
    private fun open(): AudioRecord? {
        // Checked again here so the permission is provably present when AudioRecord is built;
        // the outer loop reports a revoked permission before this call.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        val playback = source as? AudioSource.Playback
        val channels = if (playback != null) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val channelCount = if (playback != null) 2 else 1
        for (rate in RATES) {
            val min = AudioRecord.getMinBufferSize(rate, channels, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val buffer = maxOf(min, rate * channelCount * 2 * BUFFER_MS / 1_000)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(channels)
                .build()
            val builder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(buffer)
            if (playback != null) {
                // The projection can already be stopped or the device may not support playback
                // capture: try the next rate instead of crashing the service.
                val config = runSafely {
                    AudioPlaybackCaptureConfiguration.Builder(playback.projection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build()
                }.getOrNull() ?: continue
                builder.setAudioPlaybackCaptureConfig(config)
            } else {
                builder.setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            // A rate or source this device cannot open is an expected refusal: try the next one.
            val record = try {
                builder.build()
            } catch (e: UnsupportedOperationException) {
                continue
            } catch (e: IllegalArgumentException) {
                continue
            } catch (e: IllegalStateException) {
                continue
            }
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            runSafely { record.release() }
        }
        return null
    }

    private fun consume(rec: AudioRecord) {
        val channelCount = if (source is AudioSource.Playback) 2 else 1
        val frames = (rec.sampleRate * BUFFER_MS / 1_000).coerceAtLeast(256)
        val downmix = Downmix(channelCount)
        val resampler = Resampler(rec.sampleRate, TARGET_RATE)
        val raw = ShortArray(frames * channelCount)
        val mono = ShortArray(frames + 1)
        val out = ShortArray((frames.toLong() * TARGET_RATE / rec.sampleRate).toInt() + 8)
        while (running) {
            val n = rec.read(raw, 0, raw.size)
            if (n < 0) throw IllegalStateException("AudioRecord.read returned $n")
            if (n == 0) continue
            val m = downmix.process(raw, 0, n, mono)
            val o = resampler.process(mono, 0, m, out)
            if (o > 0) ring.write(out, 0, o)
        }
    }

    private fun dispatch(state: CaptureState) {
        val l = listener ?: return
        App.ui { if (listener === l) l.onState(state) }
    }
}
