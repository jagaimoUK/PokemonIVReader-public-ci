package com.example.pokemonivreader

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Remux a verified video match and a local, AAC-LC pretrimmed match separately from both original files. */
internal object BattleMatchAvMuxer {
    sealed interface Outcome {
        data class Synchronized(val output: File) : Outcome
        /** Another result category, never relabel as sound-enabled or publish silently. */
        data class VideoOnly(val original: File, val reason: BattleMatchAudioTiming.Skip) : Outcome
    }

    data class AudioSegment(
        val source: File,
        val firstEncodedPacketSessionUs: Long,
        /** Must be proven on decoded or source PCM inside this match, not before it. */
        val audibleInsideMatch: Boolean,
    )

    fun join(
        video: File,
        videoSessionFirstUs: Long,
        audio: AudioSegment?,
    ): Outcome {
        fun keep(reason: BattleMatchAudioTiming.Skip) = Outcome.VideoOnly(video, reason)
        if (audio == null || !audio.source.isFile) return keep(BattleMatchAudioTiming.Skip.NO_TRACK)
        if (!audio.audibleInsideMatch) return keep(BattleMatchAudioTiming.Skip.SILENT)
        if (video.canonicalFile == audio.source.canonicalFile) return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
        val shift = BattleMatchAudioTiming.offset(videoSessionFirstUs, audio.firstEncodedPacketSessionUs)
            ?: return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
        val v = MediaExtractor()
        val a = MediaExtractor()
        var joined: File? = null
        var mux: MediaMuxer? = null
        var started = false
        var complete = false
        try {
            v.setDataSource(video.absolutePath)
            a.setDataSource(audio.source.absolutePath)
            val vi = (0 until v.trackCount).singleOrNull { v.getTrackFormat(it)
                .getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC }
                ?: return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
            val ai = (0 until a.trackCount).singleOrNull { a.getTrackFormat(it)
                .getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC }
                ?: return keep(BattleMatchAudioTiming.Skip.NO_TRACK)
            val vf = v.getTrackFormat(vi)
            val af = a.getTrackFormat(ai)
            if (af.getInteger(MediaFormat.KEY_SAMPLE_RATE) != BattlePlaybackPcm.RATE)
                return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
            val duration = vf.getLong(MediaFormat.KEY_DURATION)
            if (duration !in 1L..BattleMatchAudioTiming.MAX_MATCH_US)
                return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
            v.selectTrack(vi)
            a.selectTrack(ai)
            val vBase = v.sampleTime
            val aBase = a.sampleTime
            if (vBase < 0 || aBase < 0 || v.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0)
                return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
            val coverage = BattleMatchAudioTiming.AudioCoverage(duration)
            val audioBeforeTrim = BattleMatchAudioTiming.StreamTiming()
            val videoBeforeTrim = BattleMatchAudioTiming.StreamTiming()
            joined = File.createTempFile("av-staged-", ".mp4", video.parentFile)
            val writer = MediaMuxer(joined.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = writer
            if (vf.containsKey(MediaFormat.KEY_ROTATION)) writer.setOrientationHint(vf.getInteger(MediaFormat.KEY_ROTATION))
            val videoTrack = writer.addTrack(vf)
            val audioTrack = writer.addTrack(af)
            val bytes = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            writer.start()
            started = true
            while (true) {
                val vt = v.sampleTime.takeIf { it >= 0L }?.minus(vBase) ?: Long.MAX_VALUE
                val rawAt = a.sampleTime.takeIf { it >= 0L }?.minus(aBase)
                val at = rawAt?.plus(shift) ?: Long.MAX_VALUE
                if (vt == Long.MAX_VALUE && at >= duration) break
                val isAudio = at < vt && at < duration
                val time = if (isAudio) at else vt
                val src = if (isAudio) a else v
                val timelineOk = if (isAudio) audioBeforeTrim.strictlyIncreasing(checkNotNull(rawAt))
                    else videoBeforeTrim.strictlyIncreasing(time)
                if (!timelineOk) return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
                if (isAudio && time < 0L) {
                    a.advance()
                    continue
                }
                if (isAudio && !coverage.include(time)) return keep(BattleMatchAudioTiming.Skip.NO_MATCH_COVERAGE)
                if (!isAudio && time >= duration) return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
                bytes.clear()
                if (src.sampleSize !in 1..bytes.capacity().toLong()) return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
                val read = src.readSampleData(bytes, 0)
                if (read <= 0) return keep(BattleMatchAudioTiming.Skip.INVALID_TIMELINE)
                val key = if (!isAudio && src.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                bufferInfo.set(0, read, time, key)
                writer.writeSampleData(if (isAudio) audioTrack else videoTrack, bytes, bufferInfo)
                src.advance()
            }
            if (!coverage.complete()) return keep(BattleMatchAudioTiming.Skip.NO_MATCH_COVERAGE)
            writer.stop()
            started = false
            complete = true
            return Outcome.Synchronized(joined)
        } catch (_: Exception) {
            return keep(BattleMatchAudioTiming.Skip.WRITE_FAILED)
        } finally {
            if (started) runCatching { mux?.stop() }
            runCatching { mux?.release() }
            runCatching { v.release() }
            runCatching { a.release() }
            if (!complete) joined?.delete()
        }
    }
}
