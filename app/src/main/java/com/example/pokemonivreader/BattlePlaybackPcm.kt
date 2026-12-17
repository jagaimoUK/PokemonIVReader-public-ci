package com.example.pokemonivreader

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.projection.MediaProjection
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GO-only internal playback source for the live pipeline. This class is not
 * enabled by the debug video-only button. Its eventual caller must get fresh
 * Android consent plus RECORD_AUDIO, and opt in before invoking this API.
 */
internal class BattlePlaybackPcm(
    private val context: Context,
    private val projection: MediaProjection,
    private val onBlock: (ShortArray, ClockReading) -> Boolean,
    private val failure: (Exception) -> Unit,
) : AutoCloseable {
    data class ClockReading(val frames: Long, val timeNs: Long, val observedNs: Long, val firstReadFrame: Long)
    companion object {
        const val RATE = 48_000
        const val GO_PACKAGE = "com.nianticlabs.pokemongo"
        private const val BLOCK_SAMPLES = 2_400
    }

    private val cancelled = AtomicBoolean(false)
    private var attempted = false
    private var recorder: AudioRecord? = null

    @Synchronized fun start(explicitPlaybackPermission: Boolean) {
        check(!attempted && !cancelled.get())
        attempted = true
        require(explicitPlaybackPermission &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val targetUid = context.packageManager.getApplicationInfo(GO_PACKAGE, 0).uid
        require(targetUid > 0 && targetUid != android.os.Process.myUid())
        val policy = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUid(targetUid)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(minimum in 1..38_400)
        val bufferBytes = maxOf(minimum, BLOCK_SAMPLES * 2) * 2
        val audio = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(policy).setAudioFormat(format).setBufferSizeInBytes(bufferBytes)
            .build()
        try {
            check(audio.state == AudioRecord.STATE_INITIALIZED)
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            recorder = audio
            Thread({ drain(audio, bufferBytes) }, "battle-go-pcm").apply {
                isDaemon = true
                start()
            }
        } catch (error: Exception) {
            recorder = null
            runCatching { audio.stop() }
            runCatching { audio.release() }
            throw error
        }
    }

    private fun drain(audio: AudioRecord, bufferBytes: Int) {
        val chunk = ShortArray(BLOCK_SAMPLES)
        val time = AudioTimestamp()
        val continuity = BattlePcmContinuity(maxOf(bufferBytes.toLong() / 2, BLOCK_SAMPLES * 4L))
        var nextReadFrame = 0L
        var initializedClock = false
        try {
            while (!cancelled.get()) {
                val count = audio.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                if (cancelled.get()) break
                check(count > 0) { "GO-only playback capture failed" }
                val firstReadFrame = nextReadFrame
                nextReadFrame += count
                if (audio.getTimestamp(time, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS) {
                    // Allow only a short measured startup before a hardware
                    // timestamp is available. Never synthesize or backfill it.
                    check(!initializedClock && nextReadFrame <= 9_600L &&
                        continuity.noteUnclockedStartup(count)) { "Android did not provide an audio clock" }
                    continue
                }
                initializedClock = true
                check(continuity.record(count, time.framePosition)) { "Playback frames lost or clock discontinuous" }
                if (!onBlock(chunk.copyOf(count), ClockReading(
                    time.framePosition, time.nanoTime, System.nanoTime(), firstReadFrame))) {
                    error("Playback receiver cannot keep up")
                }
            }
        } catch (error: Exception) {
            if (!cancelled.get()) failure(error)
        } finally {
            synchronized(this) {
                recorder = null
                runCatching { audio.stop() }
                runCatching { audio.release() }
            }
        }
    }

    @Synchronized override fun close() {
        if (!cancelled.compareAndSet(false, true)) return
        // Unblock read; its owner thread alone releases the recorder.
        runCatching { recorder?.stop() }
    }
}
