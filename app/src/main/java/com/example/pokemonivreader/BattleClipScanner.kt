package com.example.pokemonivreader

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import android.util.Log
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Offline and opt-in. Keep OCR separate from the original video/sample clock:
 * the exporter remuxes the original tracks rather than the downscaled analysis frames.
 */
internal object BattleClipScanner {
    private class OcrBudgetExceeded(val frameMs: Long, val phase: String) :
        IllegalStateException("Offline OCR exceeded its time budget ($phase at ${frameMs}ms)")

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
                val diagnostics = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
                val deadline = SystemClock.elapsedRealtime() + 120_000L
                var firstRecognition = true
                var primaryMisses = 0
                var optionalEnabled = true
                var pending: Task<*>? = null
                var likelyBattleSince: Long? = null
                for (t in 0 until durationMs step INTERVAL_MS) {
                    currentCoroutineContext().ensureActive()
                    check(SystemClock.elapsedRealtime() < deadline) { "Offline scan exceeded its time budget" }
                    if (pending?.isComplete == false) {
                        delay(500)
                        if (pending?.isComplete == false && ++primaryMisses >= 3) throw OcrBudgetExceeded(t, "previous-task")
                        continue
                    }
                    val frame = frames.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, scaledW, scaledH)
                        ?: continue
                    var releaseFrame = true
                    try {
                        if (frame.height <= frame.width) continue
                        val splitBars = greenBar(frame, .03, .47, .44, .61) && greenBar(frame, .52, .95, .19, .54)
                        val anchor = likelyBattleSince
                        if (splitBars && anchor != null && t - anchor in 2_000L..600_000L) {
                            // A result cannot pass the pairing gate while both battle HP bars are visible.
                            // Keep a positive HUD observation without spending Japanese OCR on those frames.
                            evidence += BattleBoundaryCandidates.Observation(t, bothBattleHud = true)
                            if (t % 2_000L == 0L) onProgress((100 * t / durationMs).toInt())
                            continue
                        }
                        val task = recognizer.process(InputImage.fromBitmap(frame, 0))
                        pending = task
                        val ocr = try {
                            awaitRecognition(task, if (firstRecognition) 45_000L else 10_000L, deadline, t, "primary", diagnostics).also { firstRecognition = false; primaryMisses = 0 }
                        } catch (e: Exception) {
                            releaseFrame = false
                            task.addOnCompleteListener(directExecutor) { frame.recycle() }
                            if (e is OcrBudgetExceeded && !firstRecognition && ++primaryMisses < 3) continue
                            throw e
                        }
                        val lines = ocr.textBlocks.flatMap { block -> block.lines }
                        val recent = evidence.takeLast(8)
                        val twoAt = recent.lastOrNull { it.centralCountdown == 2 }?.timeMs
                        val oneShape = twoAt?.let { t - it in 250L..1_800L } == true && brightOne(frame)
                        val centre = lines.filter { line -> line.inZone(frame, 0.29, 0.72, 0.30, 0.69) }
                            .map { it.text }.let { initial ->
                                if (initial.any { it.trim() in setOf("1", "2", "3", "GO", "GO!") }) initial
                                else if (oneShape) initial + "1"
                                else if (!optionalEnabled) initial
                                else try {
                                    initial + centreFallback(frame, recognizer, deadline, t, diagnostics) { pending = it }
                                } catch (_: OcrBudgetExceeded) {
                                    optionalEnabled = false
                                    initial
                                }
                            }
                        val result = lines.filter { line -> line.inZone(frame, 0.12, 0.88, 0.14, 0.72) }
                            .map { it.text }
                        val lower = lines.filter { line -> line.inZone(frame, 0.12, 0.88, 0.65, 0.97) }
                            .map { it.text }
                        val cp = lines.filter { BattleClipSignals.cpLabel(it.text) }
                        val splitCp = cp.any { it.inZone(frame, 0.0, 0.48, 0.02, 0.51) } &&
                            cp.any { it.inZone(frame, 0.52, 1.0, 0.02, 0.51) }

                        val noHud = !splitCp && !splitBars
                        val ringRelevant = evidence.takeLast(8).any { it.resultText }
                        val observation = BattleClipSignals.observe(t, !noHud, centre, result, lower,
                            rewardRing = noHud && ringRelevant && rewardRing(frame))
                        evidence += observation
                        if (diagnostics) Log.i("BattleClipDebug", "signals videoMs=$t count=${observation.centralCountdown} go=${observation.centralGo} hud=${observation.bothBattleHud} result=${observation.resultText}")
                        if (observation.resultText) likelyBattleSince = null
                        if (observation.centralCountdown == 1 && twoAt != null && t - twoAt in 250L..1_800L &&
                            recent.any { it.centralCountdown == 3 && twoAt - it.timeMs in 250L..1_800L }
                        ) likelyBattleSince = t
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

    // Model loading can be slower on the first invocation, especially after installation.
    // This is limited to an explicitly requested offline scan; cancellation is immediate.
    private suspend fun awaitRecognition(
        task: Task<Text>, timeoutMs: Long, deadline: Long, frameMs: Long, phase: String, diagnostics: Boolean,
    ): Text {
        val before = SystemClock.elapsedRealtime()
        val remaining = (deadline - before).coerceAtMost(timeoutMs)
        if (remaining <= 0L) throw OcrBudgetExceeded(frameMs, phase)
        val result = withTimeoutOrNull(remaining) {
        suspendCancellableCoroutine { continuation ->
            task.addOnCompleteListener(directExecutor) { complete ->
                if (!continuation.isActive) return@addOnCompleteListener
                if (complete.isSuccessful) continuation.resume(complete.result)
                else continuation.resumeWithException(complete.exception ?: IllegalStateException("Offline OCR did not complete"))
            }
        }
        }
        if (diagnostics) Log.i("BattleClipDebug", "phase=$phase videoMs=$frameMs workMs=${SystemClock.elapsedRealtime() - before} ok=${result != null}")
        return result ?: throw OcrBudgetExceeded(frameMs, phase)
    }

    private suspend fun centreFallback(
        frame: Bitmap, recognizer: com.google.mlkit.vision.text.TextRecognizer,
        deadline: Long, frameMs: Long, diagnostics: Boolean, onTask: (Task<*>) -> Unit,
    ): List<String> {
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
            onTask(task)
            val result = try {
                awaitRecognition(task, 2_000L, deadline, frameMs, "optional", diagnostics)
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

    // Only eligible in the narrow window after an exact "2". A broad number,
    // title/bar or a small isolated white glyph is not the tall thin countdown 1.
    private fun brightOne(bmp: Bitmap): Boolean {
        val x0 = (bmp.width * .25).toInt()
        val x1 = (bmp.width * .75).toInt()
        val y0 = (bmp.height * .38).toInt()
        val y1 = (bmp.height * .64).toInt()
        val row = IntArray(x1 - x0)
        var minX = x1
        var maxX = x0
        var minY = y1
        var maxY = y0
        var count = 0
        for (y in y0 until y1) {
            bmp.getPixels(row, 0, row.size, x0, y, row.size, 1)
            for (i in row.indices) {
                val p = row[i]
                if (((p shr 16) and 255) < 240 || ((p shr 8) and 255) < 240 || (p and 255) < 240) continue
                minX = minOf(minX, x0 + i)
                maxX = maxOf(maxX, x0 + i)
                minY = minOf(minY, y)
                maxY = maxOf(maxY, y)
                count++
            }
        }
        val width = maxX - minX + 1
        val height = maxY - minY + 1
        return height in (bmp.height * .09).toInt()..(bmp.height * .23).toInt() &&
            width > 0 && width < height * .65 &&
            (minX + maxX) / 2 in (bmp.width * .39).toInt()..(bmp.width * .61).toInt() &&
            count > width * height * .27 && count < width * height * .88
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
