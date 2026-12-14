package com.example.pokemonivreader

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Offline and opt-in. Keep OCR separate from the original video/sample clock:
 * the exporter remuxes the original tracks rather than the downscaled analysis frames.
 */
internal object BattleClipScanner {
    private const val INTERVAL_MS = 500L
    private val directExecutor = Executor { it.run() }
    private const val MAX_DURATION_MS = 20L * 60L * 1000L

    suspend fun scan(
        context: Context,
        uri: Uri,
        durationMs: Long,
        onProgress: suspend (Int) -> Unit,
    ): List<BattleBoundaryCandidates.Candidate> {
        require(durationMs in 1..MAX_DURATION_MS)
        val frames = MediaMetadataRetriever()
        try {
            frames.setDataSource(context, uri)
            val rawW = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val width = if (rotation % 180 != 0) rawH else rawW
            val height = if (rotation % 180 != 0) rawW else rawH
            require(width > 0 && height > width && height <= width * 4)
            val scaledW = width.coerceAtMost(360)
            val scaledH = (height.toLong() * scaledW / width).toInt()
            val recognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            try {
                val evidence = mutableListOf<BattleBoundaryCandidates.Observation>()
                for (t in 0 until durationMs step INTERVAL_MS) {
                    currentCoroutineContext().ensureActive()
                    val frame = frames.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, scaledW, scaledH)
                        ?: continue
                    var releaseFrame = true
                    try {
                        if (frame.height <= frame.width) continue
                        val task = recognizer.process(InputImage.fromBitmap(frame, 0))
                        val ocr = try {
                            Tasks.await(task, 8, TimeUnit.SECONDS)
                        } catch (e: Exception) {
                            releaseFrame = false
                            task.addOnCompleteListener(directExecutor) { frame.recycle() }
                            throw e
                        }
                        val lines = ocr.textBlocks.flatMap { block -> block.lines }
                        val centre = lines.filter { line -> line.inZone(frame, 0.29, 0.72, 0.30, 0.69) }
                            .map { it.text }.let { initial ->
                                if (initial.any { it.trim() in setOf("1", "2", "3", "GO", "GO!") }) initial
                                else initial + centreFallback(frame, recognizer)
                            }
                        val result = lines.filter { line -> line.inZone(frame, 0.12, 0.88, 0.14, 0.72) }
                            .map { it.text }
                        val lower = lines.filter { line -> line.inZone(frame, 0.12, 0.88, 0.65, 0.97) }
                            .map { it.text }
                        val cp = lines.filter { BattleClipSignals.cpLabel(it.text) }
                        val splitCp = cp.any { it.inZone(frame, 0.0, 0.48, 0.02, 0.51) } &&
                            cp.any { it.inZone(frame, 0.52, 1.0, 0.02, 0.51) }
                        val splitBars = greenBar(frame, .03, .47, .44, .61) &&
                            greenBar(frame, .52, .95, .19, .54)
                        val noHud = !splitCp && !splitBars
                        val ringRelevant = evidence.takeLast(8).any { it.resultText }
                        evidence += BattleClipSignals.observe(t, !noHud, centre, result, lower,
                            rewardRing = noHud && ringRelevant && rewardRing(frame))
                    } finally {
                        if (releaseFrame) frame.recycle()
                    }
                    if (t % 2_000L == 0L) onProgress((100 * t / durationMs).toInt())
                }
                onProgress(100)
                return BattleBoundaryCandidates.infer(evidence)
            } finally {
                recognizer.close()
            }
        } finally {
            frames.release()
        }
    }

    private fun centreFallback(frame: Bitmap, recognizer: com.google.mlkit.vision.text.TextRecognizer): List<String> {
        val left = (frame.width * .18).toInt()
        val top = (frame.height * .37).toInt()
        val width = (frame.width * .65).toInt()
        val height = (frame.height * .31).toInt()
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, left, top, width, height)
        var light = 0
        for (i in pixels.indices) {
            val rgb = pixels[i]
            val r = (rgb shr 16) and 255
            val g = (rgb shr 8) and 255
            val b = rgb and 255
            val white = r > 220 && g > 220 && b > 220
            pixels[i] = if (white) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            if (white) light++
        }
        if (light < pixels.size / 50 || light > pixels.size / 3) return emptyList()
        val crop = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        var cleanup = true
        try {
            val task = recognizer.process(InputImage.fromBitmap(crop, 0))
            val result = try {
                Tasks.await(task, 8, TimeUnit.SECONDS)
            } catch (e: Exception) {
                cleanup = false
                task.addOnCompleteListener(directExecutor) { crop.recycle() }
                throw e
            }
            return result.text.lines()
        } finally {
            if (cleanup) crop.recycle()
        }
    }

    // Reward animation corroborates an already detected result title. It is
    // never a result on its own (the same shape also occurs before matches).
    private fun rewardRing(frame: Bitmap): Boolean {
        val w = frame.width
        val h = frame.height
        val xs = (0 until 24).map { cos(it * PI / 12) }
        val ys = (0 until 24).map { sin(it * PI / 12) }
        for (cy in (h * .39).toInt()..(h * .56).toInt() step 4) {
            for (cx in (w * .46).toInt()..(w * .55).toInt() step 3) {
                for (r in (w * .11).toInt()..(w * .27).toInt() step 2) {
                    var bright = 0
                    for (i in xs.indices) {
                        val rgb = frame.getPixel((cx + r * xs[i]).toInt(), (cy + r * ys[i]).toInt())
                        val red = (rgb shr 16) and 255
                        val green = (rgb shr 8) and 255
                        val blue = rgb and 255
                        if (green >= 160 && blue >= 190 && blue >= red + 8 && green >= red - 5) bright++
                    }
                    if (bright >= 19) return true
                }
            }
        }
        return false
    }

    private fun Text.Line.inZone(frame: Bitmap, x0: Double, x1: Double, y0: Double, y1: Double): Boolean {
        val box = boundingBox ?: return false
        val x = box.exactCenterX() / frame.width
        val y = box.exactCenterY() / frame.height
        return x >= x0 && x <= x1 && y >= y0 && y <= y1
    }

    // A bright horizontal green run with limited thickness. Searching only
    // opposite halves and still requiring the exact countdown prevents green
    // scenery, charging flashes and damage meters from being start evidence alone.
    private fun greenBar(bmp: Bitmap, x0: Double, x1: Double, y0: Double, y1: Double): Boolean {
        val left = (bmp.width * x0).toInt()
        val span = (bmp.width * x1).toInt() - left
        val row = IntArray(span)
        val minimum = (bmp.width * .12).toInt()
        var consecutive = 0
        for (y in (bmp.height * y0).toInt()..(bmp.height * y1).toInt()) {
            bmp.getPixels(row, 0, span, left, y, span, 1)
            var run = 0
            var haveRun = false
            for (argb in row) {
                val r = (argb shr 16) and 255
                val g = (argb shr 8) and 255
                val b = argb and 255
                run = if (g >= 120 && g - r >= 22 && g - b >= 16) run + 1 else 0
                if (run >= minimum) {
                    haveRun = true
                    break
                }
            }
            if (haveRun) consecutive++ else {
                if (consecutive in 2..(bmp.height / 45)) return true
                consecutive = 0
            }
        }
        return consecutive in 2..(bmp.height / 45)
    }
}
