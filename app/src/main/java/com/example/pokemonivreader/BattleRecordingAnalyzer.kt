package com.example.pokemonivreader

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Decode selected local video into observations. Carry the decoder's frame clock through export. */
internal object BattleRecordingAnalyzer {
    private const val MAX_DURATION_US = 20L * 60 * 1_000_000
    private const val STEP_US = 500_000L
    private const val MAX_FRAME_COUNT = 180_000
    private const val WAIT_US = 5_000L
    private data class DecodePass(val points: List<BattleRecordingPoint>, val paused: Boolean)

    suspend fun analyze(
        context: Context,
        uri: Uri,
        info: BattleClipSource,
        startUs: Long,
        endUs: Long,
        detected: Boolean,
        pause: BattleRecordingPause? = null,
        onProgress: suspend (Int) -> Unit,
    ): BattleRecordingReview {
        require(uri.scheme == "content" && startUs >= 0 && startUs < endUs && endUs <= info.durationUs)
        require(info.durationUs <= MAX_DURATION_US && info.rotation in listOf(0, 90, 180, 270))
        require(abs(info.previewRatio - .45f) <= .032f)
        pause?.awaitRunning()
        val digest = MessageDigest.getInstance("SHA-256")
        // Keep a single read-only descriptor through decoding, pause and asset binding.
        // Reopening the URI for only one phase could bind points to a replaced file.
        val points = requireNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")).use { asset ->
            val extractor = MediaExtractor()
            val decoded = try {
                if (asset.declaredLength >= 0) {
                    extractor.setDataSource(asset.fileDescriptor, asset.startOffset, asset.declaredLength)
                } else {
                    extractor.setDataSource(asset.fileDescriptor)
                }
                val videos = (0 until extractor.trackCount).filter { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                }
                val video = videos.single()
                val format = extractor.getTrackFormat(video)
                extractor.selectTrack(video)
                val timestamps = sourceTimestamps(extractor, pause)
                var pass = DecodePass(emptyList(), true)
                while (pass.paused) {
                    pause?.awaitRunning()
                    pass = decodeInSupportedCodec(extractor, format, timestamps, startUs, endUs,
                        info.rotation, pass.points, pause, onProgress)
                }
                pass.points
            } finally {
                extractor.release()
            }
            check(decoded.isNotEmpty())
            val bytes = ByteArray(128 * 1024)
            val length = asset.declaredLength.takeIf { it >= 0 } ?: Long.MAX_VALUE
            var hashed = 0L
            while (hashed < length) {
                currentCoroutineContext().ensureActive()
                if (pause?.requested == true) pause.awaitRunning()
                // The extractor can move the descriptor's shared file cursor.
                // Read this asset's byte range by explicit offsets for the Web asset key.
                val count = Os.pread(asset.fileDescriptor, bytes, 0, minOf(length - hashed, bytes.size.toLong()).toInt(),
                    asset.startOffset + hashed)
                if (count == 0) break
                digest.update(bytes, 0, count)
                hashed += count
            }
            check(hashed > 0 && (asset.declaredLength < 0 || hashed == asset.declaredLength))
            decoded
        }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        pause?.awaitRunning()
        onProgress(100)
        return BattleRecordingReview(BattleRecordingReview.asset(salt, digest.digest()), startUs, endUs, detected, points)
    }

    private suspend fun decodeInSupportedCodec(
        source: MediaExtractor,
        format: MediaFormat,
        timestamps: List<Long>,
        startUs: Long,
        endUs: Long,
        rotation: Int,
        previous: List<BattleRecordingPoint>,
        pause: BattleRecordingPause?,
        onProgress: suspend (Int) -> Unit,
    ): DecodePass {
        val mimeType = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        val yuv = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, yuv)
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val preferred = codecs.findDecoderForFormat(format)
        val candidates = codecs.codecInfos.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) } &&
                yuv in info.getCapabilitiesForType(mimeType).colorFormats
        }.sortedBy { it.name != preferred }
        var failure: Exception? = null
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            if (pause?.requested == true) return DecodePass(previous, true)
            source.seekTo(previous.lastOrNull()?.ptsUs ?: startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            check(source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
            try {
                val decoder = MediaCodec.createByCodecName(candidate.name)
                try {
                    decoder.configure(format, null, null, 0)
                    decoder.start()
                    return decode(source, decoder, timestamps, startUs, endUs, rotation, previous, pause, onProgress)
                } finally {
                    runCatching { decoder.release() }
                }
            } catch (e: MediaCodec.CodecException) {
                failure = e
            } catch (e: IllegalArgumentException) {
                failure = e
            } catch (e: IOException) {
                failure = e
            }
        }
        throw IllegalStateException("No compatible YUV video decoder", failure)
    }

    private suspend fun sourceTimestamps(source: MediaExtractor, pause: BattleRecordingPause?): List<Long> {
        val times = ArrayList<Long>()
        while (source.sampleTrackIndex >= 0) {
            currentCoroutineContext().ensureActive()
            if (pause?.requested == true) pause.awaitRunning()
            check(times.size < MAX_FRAME_COUNT && source.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
            times.add(source.sampleTime)
            source.advance()
        }
        times.sort()
        // A leading edit requires an explicit playback mapping before analysis can be shared.
        require(times.firstOrNull() == 0L && times.zipWithNext().all { (a,b) -> a < b })
        return times
    }

    private suspend fun decode(
        source: MediaExtractor,
        decoder: MediaCodec,
        timestamps: List<Long>,
        startUs: Long,
        endUs: Long,
        rotation: Int,
        previous: List<BattleRecordingPoint>,
        pause: BattleRecordingPause?,
        onProgress: suspend (Int) -> Unit,
    ): DecodePass {
        val bufferInfo = MediaCodec.BufferInfo()
        val pixels = IntArray(BattleRecordingHud.WIDTH * BattleRecordingHud.HEIGHT)
        val points = ArrayList(previous)
        val completedUs = previous.lastOrNull()?.ptsUs
        var inputDone = false
        var outputDone = false
        var nextUs = completedUs?.let { nextSampleUs(startUs, it) } ?: startUs
        var lastPts = -1L
        var gap = false
        var lastOutput = SystemClock.elapsedRealtime()
        var progress = -1
        while (!outputDone) {
            currentCoroutineContext().ensureActive()
            if (pause?.requested == true) return DecodePass(points, true)
            check(SystemClock.elapsedRealtime() - lastOutput < 10_000L) { "Decoder stalled" }
            if (!inputDone) {
                val index = decoder.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    val done = source.sampleTrackIndex < 0 || (source.sampleTime >= endUs &&
                        source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    val input = requireNotNull(decoder.getInputBuffer(index))
                    input.clear()
                    if (done) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val size = source.readSampleData(input, 0)
                        check(size > 0)
                        decoder.queueInputBuffer(index, 0, size, source.sampleTime, 0)
                        source.advance()
                    }
                }
            }
            val index = decoder.dequeueOutputBuffer(bufferInfo, WAIT_US)
            if (index < 0) continue
            lastOutput = SystemClock.elapsedRealtime()
            try {
                outputDone = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (bufferInfo.size == 0 || bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) continue
                val us = bufferInfo.presentationTimeUs
                val frame = timestamps.binarySearch(us)
                check(frame >= 0 && us > lastPts) { "Unverified frame clock" }
                lastPts = us
                if (us !in startUs until endUs) continue
                if (completedUs != null && us <= completedUs) continue
                if (frame > 0 && us - timestamps[frame - 1] > 150_000L) gap = true
                if (us < nextUs) continue
                val reading = if (gap) null else requireNotNull(decoder.getOutputImage(index)).use { image ->
                    readPixels(image, decoder.outputFormat, rotation, pixels)
                    BattleRecordingHud.measure(pixels)
                }
                points.add(BattleRecordingPoint(frame, us, reading))
                nextUs = nextSampleUs(startUs, us)
                gap = false
                val complete = (95L * (us - startUs) / (endUs - startUs)).toInt()
                if (complete != progress) {
                    progress = complete
                    onProgress(complete)
                }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
        return DecodePass(points, false)
    }

    private fun nextSampleUs(startUs: Long, observedUs: Long) = startUs + ((observedUs - startUs) / STEP_US + 1) * STEP_US

    private fun readPixels(image: Image, format: MediaFormat, rotation: Int, pixels: IntArray) {
        require(image.format == ImageFormat.YUV_420_888)
        val crop = image.cropRect
        val planes = image.planes
        val data = planes.map { it.buffer }
        val start = data.map { it.position() }
        val width = crop.width()
        val height = crop.height()
        val swap = rotation % 180 != 0
        val displayWidth = if (swap) height else width
        val displayHeight = if (swap) width else height
        require(abs(displayWidth.toDouble() / displayHeight - .45) <= .032)
        val full = format.containsKey(MediaFormat.KEY_COLOR_RANGE) &&
            format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        val hd = format.containsKey(MediaFormat.KEY_COLOR_STANDARD) &&
            format.getInteger(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT709
        val widthUsed = minOf(displayWidth, (displayHeight * 9 + 10) / 20)
        val left = (displayWidth - widthUsed) / 2
        fun sample(plane: Int, x: Int, y: Int): Int {
            val channel = planes[plane]
            return data[plane].get(start[plane] + y * channel.rowStride + x * channel.pixelStride).toInt() and 255
        }
        for (row in 168 until 753) {
            if (row in 554..679) continue
            val dy = row * displayHeight / BattleRecordingHud.HEIGHT
            for (col in 0 until BattleRecordingHud.WIDTH) {
                val dx = left + col * widthUsed / BattleRecordingHud.WIDTH
                val x = crop.left + when (rotation) { 90 -> dy; 180 -> width - dx - 1; 270 -> width - dy - 1; else -> dx }
                val y = crop.top + when (rotation) { 90 -> height - dx - 1; 180 -> height - dy - 1; 270 -> dx; else -> dy }
                val lum = sample(0, x, y)
                val u = sample(1, x / 2, y / 2) - 128
                val v = sample(2, x / 2, y / 2) - 128
                val l = if (full) lum * 256 else (lum - 16).coerceAtLeast(0) * 298
                val r = l + v * if (hd) 459 else 409
                val g = l - u * (if (hd) 55 else 100) - v * (if (hd) 136 else 208)
                val b = l + u * if (hd) 541 else 516
                fun channel(value: Int) = ((value + 128) shr 8).coerceIn(0, 255)
                pixels[row * BattleRecordingHud.WIDTH + col] = (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
            }
        }
    }
}
