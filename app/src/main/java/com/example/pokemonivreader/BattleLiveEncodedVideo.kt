package com.example.pokemonivreader

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Private video-only codec consumer, with no capture permission or UI of its own.
 * Invoke on the worker serializing the H.264 drain and accepted OCR observations.
 * The caller must establish the shared monotonic media/observation epoch before
 * invoking [observe]; codec PTS are not assumed to share System.nanoTime().
 */
internal class BattleLiveEncodedVideo(
    cacheDir: File,
    private val verifiedFile: (File, Long, BattleBoundaryCandidates.Candidate) -> Unit,
) : AutoCloseable {
    private val staging = File(cacheDir, "live-battle-clip-private")
    private var format: MediaFormat? = null
    private var basePtsUs: Long? = null
    private val clips = BattleVideoPreRollSession(openPending = ::openPending)

    fun formatAvailable(videoFormat: MediaFormat) {
        check(format == null) { "Video format changed; start a fresh recording session" }
        require(videoFormat.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC)
        format = videoFormat
    }

    fun videoBuffer(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size == 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        checkNotNull(format)
        require(info.size in 1..8 * 1024 * 1024 && info.offset >= 0 &&
            info.offset.toLong() + info.size <= buffer.capacity())
        val view = buffer.duplicate().apply {
            clear()
            limit(info.offset + info.size)
            position(info.offset)
        }
        val data = ByteArray(info.size).also { view.get(it) }
        val first = basePtsUs ?: info.presentationTimeUs.also { basePtsUs = it }
        clips.sample(BattleVideoPreRollSession.EncodedSample(
            info.presentationTimeUs - first,
            info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0,
            data,
        ))
    }

    fun observe(observationInVideoTime: BattleBoundaryCandidates.Observation) {
        if (basePtsUs != null) clips.observe(observationInVideoTime)
    }

    private fun openPending(): BattleVideoPreRollSession.Pending {
        val current = checkNotNull(format)
        check(staging.isDirectory || staging.mkdirs())
        val file = File.createTempFile("trial-", ".mp4", staging)
        return try {
            PendingMux(file, current)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private inner class PendingMux(private val file: File, videoFormat: MediaFormat) :
        BattleVideoPreRollSession.Pending {
        private var mux: MediaMuxer? = MediaMuxer(
            file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var base: Long? = null
        private val track: Int
        init {
            val writer = checkNotNull(mux)
            try {
                track = writer.addTrack(videoFormat)
                writer.start()
            } catch (error: Exception) {
                mux = null
                runCatching { writer.release() }
                throw error
            }
        }

        override fun append(sample: BattleVideoPreRollSession.EncodedSample) {
            val origin = base ?: sample.ptsUs.also {
                check(sample.sync)
                base = it
            }
            val info = MediaCodec.BufferInfo().apply {
                set(0, sample.data.size, sample.ptsUs - origin,
                    if (sample.sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            }
            checkNotNull(mux).writeSampleData(track, ByteBuffer.wrap(sample.data), info)
        }

        override fun verified(candidate: BattleBoundaryCandidates.Candidate) {
            val writer = checkNotNull(mux)
            mux = null
            try {
                writer.stop()
            } finally {
                writer.release()
            }
            // This call transfers ownership of the still PRIVATE file. The
            // consumer should run the exact boundary trim before making a
            // MediaStore row; this adapter never publishes to the gallery.
            verifiedFile(file, checkNotNull(base), candidate)
        }

        override fun discard() {
            mux?.let { writer ->
                runCatching { writer.stop() }
                runCatching { writer.release() }
            }
            mux = null
            file.delete()
        }
    }

    override fun close() = clips.close()
}
