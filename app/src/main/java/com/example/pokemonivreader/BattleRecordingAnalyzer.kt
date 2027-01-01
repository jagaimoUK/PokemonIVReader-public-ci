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
import android.system.OsConstants
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Decode selected local video into observations. Carry the decoder's frame clock through export. */
internal object BattleRecordingAnalyzer {
    private const val MAX_BYTES = 4L * 1024 * 1024 * 1024
    private const val LOCAL_ONLY = "長さを確認できる端末内の録画を選んでください。クラウドの録画は端末に保存してから開いてください。"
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
        require(uri.scheme == "content")
        requireAnalysisRange(startUs, endUs, info.durationUs)
        requireRecording(info.rotation in listOf(0, 90, 180, 270), BattleClipSource.LAYOUT_ERROR)
        info.checkAnalysisLayout()
        pause?.awaitRunning()
        val digest = MessageDigest.getInstance("SHA-256")
        // Keep a single read-only descriptor through decoding, pause and asset binding.
        // Reopening the URI for only one phase could bind points to a replaced file.
        val (points, originUs) = (context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw java.io.FileNotFoundException()).use { asset ->
            val stat = Os.fstat(asset.fileDescriptor)
            val length = asset.length
            requireRecording(OsConstants.S_ISREG(stat.st_mode) && length > 0 &&
                asset.startOffset in 0..(stat.st_size - length), LOCAL_ONLY)
            requireRecording(length <= MAX_BYTES, "分析は4 GiB以下の録画に対応しています。")
            val clock: BattleRecordingClock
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
                val video = videos.singleOrNull() ?: throw RecordingInputError("映像トラックが1本の録画を選んでください。")
                val format = extractor.getTrackFormat(video)
                val audio = (0 until extractor.trackCount).firstOrNull { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
                val audioStart = audio?.let {
                    extractor.selectTrack(it)
                    val first = extractor.sampleTime
                    extractor.unselectTrack(it)
                    first
                }
                extractor.selectTrack(video)
                val w = format.getInteger(MediaFormat.KEY_WIDTH)
                val h = format.getInteger(MediaFormat.KEY_HEIGHT)
                requireRecording(w in 1..4096 && h in 1..4096 && w.toLong() * h <= 9_000_000,
                    "分析可能な映像サイズを超えています。")
                clock = sourceClock(extractor, startUs, endUs, info.durationUs, pause)
                // Do not collapse a real audio lead into the first video frame.
                requireRecording(clock.originUs == 0L || audioStart == null || audioStart >= clock.originUs,
                    "映像より先に音声が始まる録画は時刻を照合できません。")
                onProgress(5)
                var pass = DecodePass(emptyList(), true)
                while (pass.paused) {
                    pause?.awaitRunning()
                    pass = decodeInSupportedCodec(extractor, format, clock,
                        info.rotation, pass.points, pause, onProgress)
                }
                pass.points
            } finally {
                extractor.release()
            }
            check(decoded.isNotEmpty())
            val bytes = ByteArray(128 * 1024)
            var percent = 85
            onProgress(percent)
            var hashed = 0L
            while (hashed < length) {
                currentCoroutineContext().ensureActive()
                if (pause?.requested == true) pause.awaitRunning()
                // The extractor can move the descriptor's shared file cursor.
                // Read this asset's byte range by explicit offsets for the Web asset key.
                val count = Os.pread(asset.fileDescriptor, bytes, 0, minOf(length - hashed, bytes.size.toLong()).toInt(),
                    asset.startOffset + hashed)
                requireRecording(count > 0, LOCAL_ONLY)
                digest.update(bytes, 0, count)
                hashed += count
                val next = 85 + (14 * hashed / length).toInt()
                if (next > percent) {
                    percent = next
                    onProgress(next)
                }
            }
            pause?.awaitRunning()
            // Revalidate the URI after a pause or a long read, without rebinding the hash.
            (context.contentResolver.openAssetFileDescriptor(uri, "r") ?: throw java.io.FileNotFoundException()).use {
                val now = Os.fstat(it.fileDescriptor)
                requireRecording(stat.st_dev == now.st_dev && stat.st_ino == now.st_ino &&
                    stat.st_mtim == now.st_mtim && stat.st_size == now.st_size &&
                    asset.startOffset == it.startOffset && length == it.length,
                    "録画が変わりました。「録画を選ぶ」から開き直してください。")
            }
            decoded to clock.originUs
        }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        pause?.awaitRunning()
        onProgress(100)
        return BattleRecordingReview(BattleRecordingReview.asset(salt, digest.digest()), startUs, endUs, detected, points, originUs)
    }

    private suspend fun decodeInSupportedCodec(
        source: MediaExtractor,
        format: MediaFormat,
        clock: BattleRecordingClock,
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
            if (previous.size == clock.samples.size) return DecodePass(previous, false)
            source.seekTo(clock.samples[previous.size].rawUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            requireRecording(source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0, CLOCK_ERROR)
            try {
                val decoder = MediaCodec.createByCodecName(candidate.name)
                try {
                    try {
                        decoder.configure(format, null, null, 0)
                        decoder.start()
                    } catch (e: IllegalArgumentException) {
                        failure = e
                        continue
                    }
                    return decode(source, decoder, clock, rotation, previous, pause, onProgress)
                } finally {
                    runCatching { decoder.release() }
                }
            } catch (e: MediaCodec.CodecException) {
                failure = e
            } catch (e: IOException) {
                failure = e
            }
        }
        throw RecordingInputError("端末で分析用の映像を復号できません。別の形式の録画を選んでください。").apply {
            initCause(failure)
        }
    }

    private suspend fun sourceClock(source: MediaExtractor, startUs: Long, endUs: Long,
                                    durationUs: Long, pause: BattleRecordingPause?): BattleRecordingClock {
        val old = LongArray(MAX_FRAME_COUNT)
        val summary = BattleRecordingPtsSummary()
        while (source.sampleTrackIndex >= 0) {
            currentCoroutineContext().ensureActive()
            if (pause?.requested == true) pause.awaitRunning()
            requireRecording(source.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0,
                "保護された映像は分析できません。")
            if (summary.count < old.size) old[summary.count] = source.sampleTime
            summary.add(source.sampleTime)
            source.advance()
        }
        summary.finish()
        // Preserve old short-source behavior exactly, including full PTS sort.
        if (summary.count <= old.size && summary.maxUs <= MAX_REVIEW_POSITION_US) return BattleRecordingClock(old.copyOf(summary.count), startUs, endUs, durationUs)
        requireRecording(summary.valid, CLOCK_ERROR)
        val index = BattleRecordingWindowIndex(summary, startUs, endUs, durationUs, MAX_FRAME_COUNT)
        // Reuse the same MediaExtractor / same read-only asset. Verify counts
        // and origin across both metadata passes before decoding any observation.
        source.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        while (source.sampleTrackIndex >= 0) {
            currentCoroutineContext().ensureActive()
            if (pause?.requested == true) pause.awaitRunning()
            requireRecording(source.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0,
                "保護された映像は分析できません。")
            index.add(source.sampleTime, source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
            source.advance()
        }
        return index.finish()
    }

    private suspend fun decode(
        source: MediaExtractor,
        decoder: MediaCodec,
        clock: BattleRecordingClock,
        rotation: Int,
        previous: List<BattleRecordingPoint>,
        pause: BattleRecordingPause?,
        onProgress: suspend (Int) -> Unit,
    ): DecodePass {
        val bufferInfo = MediaCodec.BufferInfo()
        val pixels = IntArray(BattleRecordingHud.WIDTH * BattleRecordingHud.HEIGHT)
        val points = ArrayList(previous)
        val pending = mutableMapOf<Long, BattleRecordingPoint>()
        val window = clock.DecodeWindow(source.sampleTime)
        val wanted = clock.samples.drop(previous.size).associateBy { it.rawUs }
        var inputDone = false
        var outputDone = false
        var lastOutput = SystemClock.elapsedRealtime()
        var progress = -1
        while (!outputDone) {
            currentCoroutineContext().ensureActive()
            if (pause?.requested == true) {
                // Recheck the last sample if we stopped during the final EOS drain.
                val prefix = if (points.size == clock.samples.size) points.dropLast(1) else points
                return DecodePass(prefix, true)
            }
            check(SystemClock.elapsedRealtime() - lastOutput < 10_000L) { "Decoder stalled" }
            if (!inputDone) {
                val index = decoder.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    val done = window.finished || source.sampleTrackIndex < 0
                    val input = requireNotNull(decoder.getInputBuffer(index))
                    input.clear()
                    if (done) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        requireRecording(source.sampleSize in 1L..input.capacity().toLong(),
                            "映像フレームが大きすぎるか、読み込めません。")
                        val size = source.readSampleData(input, 0)
                        check(size > 0)
                        val time = source.sampleTime
                        window.submit(time)
                        decoder.queueInputBuffer(index, 0, size, time, 0)
                        if (!window.finished) source.advance()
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
                window.receive(us)
                val sample = wanted[us] ?: continue
                val reading = if (sample.gap) null else requireNotNull(decoder.getOutputImage(index)).use { image ->
                    readPixels(image, decoder.outputFormat, rotation, pixels)
                    BattleRecordingHud.measure(pixels)
                }
                pending[us] = BattleRecordingPoint(sample.frame, us - clock.originUs, reading)
                // Retain only a contiguous prefix on pause. Discard and re-decode any reordered tail.
                while (points.size < clock.samples.size) {
                    points += pending.remove(clock.samples[points.size].rawUs) ?: break
                }
                val complete = 5 + 79 * points.size / clock.samples.size
                if (complete != progress) {
                    progress = complete
                    onProgress(complete)
                }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
        requireRecording(points.size == clock.samples.size, CLOCK_ERROR)
        return DecodePass(points, false)
    }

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
        requireRecording(displayWidth.toFloat() / displayHeight in 0.418f..0.482f, BattleClipSource.LAYOUT_ERROR)
        val full = format.containsKey(MediaFormat.KEY_COLOR_RANGE) &&
            format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        val hd = format.containsKey(MediaFormat.KEY_COLOR_STANDARD) &&
            format.getInteger(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT709
        // HUD positions are relative to the full displayed width, including the outer bar ends.
        fun sample(plane: Int, x: Int, y: Int): Int {
            val channel = planes[plane]
            return data[plane].get(start[plane] + y * channel.rowStride + x * channel.pixelStride).toInt() and 255
        }
        for (row in 168 until 762) {
            if (row in 554..671) continue
            val dy = BattleRecordingHud.sourceRow(row, displayWidth, displayHeight)
            for (col in 0 until BattleRecordingHud.WIDTH) {
                val dx = col * displayWidth / BattleRecordingHud.WIDTH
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
