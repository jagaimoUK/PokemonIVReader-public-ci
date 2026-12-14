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
                        val centre = lines.filter { line -> line.inZone(frame, 0.32, 0.70, 0.30, 0.69) }
                            .map { it.text }
                        val result = lines.filter { line -> line.inZone(frame, 0.12, 0.88, 0.14, 0.72) }
                            .map { it.text }
                        val lower = lines.filter { line -> line.inZone(frame, 0.12, 0.88, 0.65, 0.97) }
                            .map { it.text }
                        val cp = lines.filter { BattleClipSignals.cpLabel(it.text) }
                        val splitCp = cp.any { it.inZone(frame, 0.0, 0.48, 0.02, 0.51) } &&
                            cp.any { it.inZone(frame, 0.52, 1.0, 0.02, 0.51) }
                        val splitBars = greenBar(frame, .03, .47, .44, .61) &&
                            greenBar(frame, .52, .95, .19, .36)
                        evidence += BattleClipSignals.observe(t, splitCp || splitBars, centre, result, lower)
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
