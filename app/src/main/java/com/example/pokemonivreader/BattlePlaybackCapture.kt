package com.example.pokemonivreader

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Collect only eligible internal Pokémon GO playback, never a microphone or another package. */
internal class BattlePlaybackCapture(context: Context, projection: MediaProjection, private val file: File) {
    private val bufferBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    private val record: AudioRecord
    private val stopping = AtomicBoolean(false)
    private var worker: Thread? = null
    @Volatile private var failed = false
    @Volatile private var peak = 0
    @Volatile var startNanos = 0L
        private set

    init {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        check(bufferBytes > 0)
        val uid = context.packageManager.getApplicationInfo("com.nianticlabs.pokemongo", 0).uid
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUid(uid)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val source = AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture).setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes * 2).build()
        if (source.state != AudioRecord.STATE_INITIALIZED) {
            source.release()
            error("GO playback input unavailable")
        }
        record = source
    }

    fun start() {
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        worker = Thread(::write, "GO-playback-recording").apply { start() }
    }

    fun requestStop() {
        stopping.set(true)
        runCatching { record.stop() }
        if (worker == null) runCatching { record.release() }
    }

    /** A permitted stream can still be all zero because the game is muted or disallows playback capture. */
    fun finish(): Boolean {
        requestStop()
        worker?.join(2500)
        return worker?.isAlive == false && !failed && peak >= 32 && startNanos > 0 && file.length() > 0
    }

    private fun write() {
        var codec: MediaCodec? = null
        var mux: MediaMuxer? = null
        var started = false
        try {
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = encoder
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferBytes)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val sink = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = sink
            val info = MediaCodec.BufferInfo()
            var track = -1
            var frames = 0L
            val pcm = ShortArray(minOf(bufferBytes / 2, 2048))
            val stamp = AudioTimestamp()
            var lastOriginCheck = 0L
            fun drain(wait: Long): Boolean {
                repeat(32) {
                    val index = encoder.dequeueOutputBuffer(info, wait)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(track == -1)
                            track = sink.addTrack(encoder.outputFormat)
                            sink.start()
                            started = true
                        }
                        index >= 0 -> {
                            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            try {
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    require(track >= 0)
                                    sink.writeSampleData(track, requireNotNull(encoder.getOutputBuffer(index)), info)
                                }
                            } finally {
                                encoder.releaseOutputBuffer(index, false)
                            }
                            if (end) return true
                        }
                    }
                }
                return false
            }
            while (!stopping.get()) {
                val input = encoder.dequeueInputBuffer(10_000)
                if (input < 0) { drain(0); continue }
                val dest = requireNotNull(encoder.getInputBuffer(input))
                dest.clear()
                val read = record.read(pcm, 0, minOf(pcm.size, dest.remaining() / 2), AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    if (!stopping.get()) error("GO playback stopped")
                    encoder.queueInputBuffer(input, 0, 0, frames * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                if (frames >= lastOriginCheck + RATE / 4 &&
                    record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                ) {
                    val clock = BattleRecordingPolicy.audioOrigin(stamp.nanoTime, stamp.framePosition, RATE)
                    check(startNanos == 0L || BattleRecordingPolicy.isAudioStable(startNanos, clock))
                    if (startNanos == 0L) startNanos = clock
                    lastOriginCheck = frames
                }
                for (i in 0 until read) {
                    val sample = pcm[i].toInt()
                    peak = maxOf(peak, abs(sample))
                    dest.put((sample and 255).toByte())
                    dest.put(((sample shr 8) and 255).toByte())
                }
                encoder.queueInputBuffer(input, 0, read * 2, frames * 1_000_000L / RATE, 0)
                frames += read
                drain(0)
            }
            val eos = encoder.dequeueInputBuffer(10_000)
            if (eos >= 0) runCatching {
                encoder.queueInputBuffer(eos, 0, 0, frames * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            var drained = false
            repeat(24) { if (!drained) drained = drain(10_000) }
            check(started && frames > 0)
            sink.stop()
            started = false
        } catch (_: Exception) {
            failed = true
        } finally {
            if (started) runCatching { mux?.stop() }
            runCatching { mux?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { record.release() }
        }
    }

    companion object {
        private const val RATE = 48_000

        /** Copy encoded AAC and video into one MP4, aligning each stream to a shared session origin. */
        fun join(video: File, audio: File, output: File, audioOffsetUs: Long) {
            require(BattleRecordingPolicy.isAllowedStartupOffset(audioOffsetUs))
            val v = MediaExtractor()
            val a = MediaExtractor()
            val mux = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var started = false
            try {
                v.setDataSource(video.absolutePath)
                a.setDataSource(audio.absolutePath)
                val vi = (0 until v.trackCount).first { v.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                val ai = (0 until a.trackCount).first { a.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                val fmt = v.getTrackFormat(vi)
                val durationUs = fmt.getLong(MediaFormat.KEY_DURATION)
                val audioDuration = a.getTrackFormat(ai).getLong(MediaFormat.KEY_DURATION)
                check(BattleRecordingPolicy.isAudioEndClose(durationUs, audioDuration, audioOffsetUs))
                if (fmt.containsKey(MediaFormat.KEY_ROTATION)) mux.setOrientationHint(fmt.getInteger(MediaFormat.KEY_ROTATION))
                val vo = mux.addTrack(fmt)
                val ao = mux.addTrack(a.getTrackFormat(ai))
                v.selectTrack(vi)
                a.selectTrack(ai)
                val videoBase = v.sampleTime
                val audioBase = a.sampleTime
                check(videoBase >= 0 && audioBase >= 0)
                val bytes = ByteBuffer.allocateDirect(4 * 1024 * 1024)
                val info = MediaCodec.BufferInfo()
                mux.start()
                started = true
                var audioCount = 0
                while (true) {
                    val vt = v.sampleTime.takeIf { it >= 0 }?.minus(videoBase) ?: Long.MAX_VALUE
                    val at = a.sampleTime.takeIf { it >= 0 }?.let { it - audioBase + audioOffsetUs } ?: Long.MAX_VALUE
                    val isAudio = at < vt
                    val time = minOf(at, vt)
                    if (time == Long.MAX_VALUE || time >= durationUs) break
                    val source = if (isAudio) a else v
                    if (time < 0L) {
                        check(isAudio)
                        source.advance()
                        continue
                    }
                    bytes.clear()
                    check(source.sampleSize in 1L..bytes.capacity().toLong())
                    val read = source.readSampleData(bytes, 0)
                    check(read > 0)
                    val key = if (source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, read, time, key)
                    mux.writeSampleData(if (isAudio) ao else vo, bytes, info)
                    if (isAudio) audioCount++
                    source.advance()
                }
                check(audioCount > 0)
                mux.stop()
                started = false
            } finally {
                if (started) runCatching { mux.stop() }
                mux.release()
                v.release()
                a.release()
            }
        }
    }
}
