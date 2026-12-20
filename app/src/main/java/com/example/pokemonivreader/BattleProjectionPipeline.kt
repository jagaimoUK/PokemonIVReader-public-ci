package com.example.pokemonivreader

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer

/** Captures a user-consented projection through exactly one virtual display. */
internal class BattleProjectionPipeline(
    private val owner: Handler,
    cache: File,
    private val analyze: (Long, ByteBuffer) -> Unit,
    onPrivateVideo: (File, Long, BattleBoundaryCandidates.Candidate) -> Unit,
    private val failure: (Exception) -> Unit,
) : AutoCloseable {
    private val clock = BattleCaptureClock()
    private val video = BattleLiveEncodedVideo(cache, onPrivateVideo)
    private val info = MediaCodec.BufferInfo()
    private var frames: BattleProjectionFrames? = null
    private var encoder: MediaCodec? = null
    private var surface: Surface? = null
    private var closed = false
    private var attempted = false
    private val drain = Runnable { drainEncoder() }

    fun start(consented: MediaProjection, width: Int, height: Int, densityDpi: Int) {
        requireOwner()
        check(!closed && !attempted)
        attempted = true
        require(width in 240..1080 && height in 480..1920 && width < height && width % 2 == 0 && height % 2 == 0)
        try {
            val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = e
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                // This pipeline expects video timestamps in encoded output order.
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
            e.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = e.createInputSurface().also { surface = it }
            e.start()
            val analysisWidth = minOf(width, 320)
            val analysisHeight = (height.toLong() * analysisWidth / width).toInt()
            frames = BattleProjectionFrames(owner, input, width, height, analysisWidth, analysisHeight,
                onPresented = { time -> clock.presentVideo(time, System.nanoTime()) },
                analysis = { time, rgba -> clock.observationMs(time)?.let { analyze(it, rgba) } },
                onFailure = ::fail)
            checkNotNull(frames).attach(consented, densityDpi)
            owner.post(drain)
        } catch (error: Exception) {
            fail(error)
        }
    }

    /** Post completed observations to this handler; skip stale/out-of-order OCR work upstream. */
    fun observe(observation: BattleBoundaryCandidates.Observation) {
        requireOwner()
        if (!closed) try {
            video.observe(observation)
        } catch (error: Exception) {
            fail(error)
        }
    }

    /** Future playback callback must post to this same owner with bounded back-pressure. */
    fun acceptPlaybackTimestamp(reading: BattlePlaybackPcm.ClockReading): Boolean {
        requireOwner()
        return !closed && clock.acceptAudio(
            reading.frames, reading.timeNs, BattlePlaybackPcm.RATE, reading.observedNs)
    }

    fun verifiedAudioOffsetUs(): Long? {
        requireOwner()
        return if (closed) null else clock.audioOffsetUs()
    }

    private fun drainEncoder() {
        requireOwner()
        if (closed) return
        val e = encoder ?: return
        try {
            // Bound work per message; GL and OCR callbacks are not starved.
            repeat(8) {
                val id = e.dequeueOutputBuffer(info, 0)
                when {
                    id == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> video.formatAvailable(e.outputFormat)
                    id >= 0 -> try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(clock.acceptEncoded(info.presentationTimeUs)) { "Video time base could not be verified" }
                            video.videoBuffer(checkNotNull(e.getOutputBuffer(id)), info)
                        }
                    } finally {
                        e.releaseOutputBuffer(id, false)
                    }
                    else -> {
                        owner.postDelayed(drain, 12)
                        return
                    }
                }
            }
            owner.post(drain)
        } catch (error: Exception) {
            fail(error)
        }
    }

    private fun requireOwner() = check(Looper.myLooper() == owner.looper)

    private fun fail(error: Exception) {
        close()
        failure(error)
    }

    override fun close() {
        requireOwner()
        if (closed) return
        closed = true
        owner.removeCallbacks(drain)
        runCatching { frames?.close() }
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        runCatching { surface?.release() }
        video.close()
    }
}
