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
    /** One ML Kit request at a time. Dropped frames remain gaps, never synthetic evidence. */
    internal class LiveObserver(
        private val handler: android.os.Handler,
        private val width: Int,
        private val height: Int,
        private val onObservation: (BattleBoundaryCandidates.Observation) -> Unit,
    ) : AutoCloseable {
        private val reader = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        private var pending = false
        private var closed = false
        private var lastResultMs = -1L
        private var lastTwoMs = -1L

        fun consume(timeMs: Long, rgba: java.nio.ByteBuffer) {
            if (closed || pending) return
            require(rgba.remaining() == width * height * 4)
            val pixels = IntArray(width * height)
            // GLES stores rows from the bottom, whereas the shared OCR zones
            // assume an upright Android bitmap.
            for (y in height - 1 downTo 0) for (x in 0 until width) {
                val red = rgba.get().toInt() and 255
                val green = rgba.get().toInt() and 255
                val blue = rgba.get().toInt() and 255
                val alpha = rgba.get().toInt() and 255
                pixels[y * width + x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
            }
            val frame = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            val hud = bothBars(frame)
            val ring = !hud && lastResultMs >= 0 && timeMs - lastResultMs in 0L..4_000L && rewardRing(frame)
            if (!brightOpeningShape(frame) && !likelyCaption(frame) && !ring) {
                frame.recycle()
                onObservation(BattleBoundaryCandidates.Observation(timeMs, bothBattleHud = hud))
                return
            }
            pending = true
            val task = try {
                reader.process(InputImage.fromBitmap(frame, 0))
            } catch (error: RuntimeException) {
                pending = false
                frame.recycle()
                throw error
            }
            task.addOnCompleteListener(directExecutor) { complete ->
                try {
                    if (complete.isSuccessful) {
                        val lines = complete.result.textBlocks.flatMap { block -> block.lines }
                        val centre = lines.filter { it.inZone(frame, .29, .72, .30, .69) }.map { it.text }
                        val cap = lines.filter { it.inZone(frame, .12, .88, .14, .72) }.map { it.text }
                        val below = lines.filter { it.inZone(frame, .12, .88, .65, .97) }.map { it.text }
                        val cp = lines.filter { BattleClipSignals.cpLabel(it.text) }
                        val cpOnBoth = cp.any { it.inZone(frame, 0.0, .48, .02, .51) } &&
                            cp.any { it.inZone(frame, .52, 1.0, .02, .51) }
                        val inferredOne = brightOne(frame)
                        handler.post {
                            if (closed) return@post
                            val middle = if (lastTwoMs >= 0 && timeMs - lastTwoMs in 250L..1_800L && inferredOne &&
                                centre.none { it.trim() in setOf("1", "2", "3", "GO", "GO!") }) centre + "1" else centre
                            val evidence = BattleClipSignals.observe(timeMs, hud || cpOnBoth, middle, cap, below, ring)
                            if (evidence.centralCountdown == 2) lastTwoMs = timeMs
                            if (evidence.resultText) lastResultMs = timeMs
                            onObservation(evidence)
                        }
                    }
                } finally {
                    frame.recycle()
                    handler.post { pending = false }
                }
            }
        }

        override fun close() {
            closed = true
            reader.close()
        }
    }

    private class OcrBudgetExceeded(val frameMs: Long, val phase: String) :
        IllegalStateException("Offline OCR exceeded its time budget ($phase at ${frameMs}ms)")

    private const val INTERVAL_MS = BattleScanWindowPlanner.OCR_STEP_MS
    private val ringX = (0 until 24).map { cos(it * PI / 12) }
    private val ringY = (0 until 24).map { sin(it * PI / 12) }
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
            val diagnostics = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            val coarse = sortedMapOf<Long, BattleBoundaryCandidates.Observation>()
            val hints = mutableListOf<BattleScanWindowPlanner.Hint>()
            val deadline = SystemClock.elapsedRealtime() + 120_000L + minOf(durationMs / 2, 90_000L)
            var firstOpening: Long? = null
            val coarseStep = if (durationMs > 360_000L) 1_500L else 1_000L
            for (t in 0 until durationMs step coarseStep) {
                currentCoroutineContext().ensureActive()
                check(SystemClock.elapsedRealtime() < deadline) { "Offline geometry scan exceeded its time budget" }
                val frame = frames.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, scaledW, scaledH)
                    ?: continue
                try {
                    if (frame.height <= frame.width) continue
                    val hud = bothBars(frame)
                    val digit = brightOpeningShape(frame)
                    if (digit && firstOpening == null) firstOpening = t
                    val eligibleTail = !hud && firstOpening?.let { t - it >= 9_000L } == true
                    val ring = eligibleTail && rewardRing(frame)
                    val caption = eligibleTail && likelyCaption(frame)
                    hints += BattleScanWindowPlanner.Hint(t, digit, caption, ring)
                    coarse[t] = BattleBoundaryCandidates.Observation(t, bothBattleHud = hud, rewardRing = ring)
                    if (diagnostics && (digit || ring || caption))
                        Log.i("BattleClipDebug", "coarse videoMs=$t opening=$digit caption=$caption ring=$ring")
                } finally { frame.recycle() }
                if (t % 5_000L == 0L) onProgress((35 * t / durationMs).toInt())
            }
            val dense = BattleScanWindowPlanner.denseTimes(durationMs, hints).toSet()
            if (diagnostics) Log.i("BattleClipDebug", "coarse frames=${coarse.size} dense frames=${dense.size}")
            if (dense.isEmpty()) {
                onProgress(100)
                return emptyList()
            }
            val timeline = (coarse.keys + dense).sorted()
            val recognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            try {
                val evidence = ArrayDeque<BattleBoundaryCandidates.Observation>(8)
                val stream = BattleBoundaryCandidates.Stream()
                val candidates = mutableListOf<BattleBoundaryCandidates.Candidate>()
                fun accept(observation: BattleBoundaryCandidates.Observation) {
                    stream.append(observation)?.let(candidates::add)
                    if (evidence.size == 8) evidence.removeFirst()
                    evidence.addLast(observation)
                }
                var resolvedDense = 0
                var firstRecognition = true
                var primaryMisses = 0
                var optionalEnabled = true
                var pending: Task<*>? = null
                var likelyBattleSince: Long? = null
                for (t in timeline) {
                    currentCoroutineContext().ensureActive()
                    if (t !in dense) {
                        coarse[t]?.let(::accept)
                        continue
                    }
                    check(SystemClock.elapsedRealtime() < deadline) { "Offline scan exceeded its time budget" }
                    resolvedDense++
                    if (resolvedDense % 4 == 0) onProgress(35 + 65 * resolvedDense / dense.size)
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
                        val splitBars = bothBars(frame)
                        val anchor = likelyBattleSince
                        if (splitBars && anchor != null && t - anchor in 2_000L..600_000L) {
                            // A result cannot pass the pairing gate while both battle HP bars are visible.
                            // Keep a positive HUD observation without spending Japanese OCR on those frames.
                            accept(BattleBoundaryCandidates.Observation(t, bothBattleHud = true))
                            if (resolvedDense % 4 == 0) onProgress(35 + 65 * resolvedDense / dense.size)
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
                        accept(observation)
                        if (diagnostics) Log.i("BattleClipDebug", "signals videoMs=$t count=${observation.centralCountdown} go=${observation.centralGo} hud=${observation.bothBattleHud} result=${observation.resultText}")
                        if (observation.resultText) likelyBattleSince = null
                        if (observation.centralCountdown == 1 && twoAt != null && t - twoAt in 250L..1_800L &&
                            recent.any { it.centralCountdown == 3 && twoAt - it.timeMs in 250L..1_800L }
                        ) likelyBattleSince = t
                    } finally {
                        if (releaseFrame) frame.recycle()
                    }
                    if (resolvedDense % 4 == 0) onProgress(35 + 65 * resolvedDense / dense.size)
                }
                onProgress(100)
                return candidates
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
        val xs = ringX
        val ys = ringY
        val pixels = IntArray(w * h)
        frame.getPixels(pixels, 0, w, 0, 0, w, h)
        for (cy in (h * .39).toInt()..(h * .56).toInt() step 4) {
            for (cx in (w * .46).toInt()..(w * .55).toInt() step 3) {
                for (r in (w * .11).toInt()..(w * .27).toInt() step 2) {
                    var bright = 0
                    for (i in xs.indices) {
                        val rgb = pixels[(cy + r * ys[i]).toInt() * w + (cx + r * xs[i]).toInt()]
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

    private fun bothBars(frame: Bitmap) = greenBar(frame, .03, .47, .44, .61) &&
        greenBar(frame, .52, .95, .19, .54)

    private fun bright(argb: Int): Boolean =
        ((argb shr 16) and 255) >= 239 && ((argb shr 8) and 255) >= 239 && (argb and 255) >= 239

    private fun brightOpeningShape(frame: Bitmap): Boolean {
        val w = frame.width
        val h = frame.height
        val left = (w * .23).toInt()
        val right = (w * .77).toInt()
        val top = (h * .37).toInt()
        val bottom = (h * .65).toInt()
        val row = IntArray(right - left)
        var xmin = right
        var xmax = left
        var ymin = bottom
        var ymax = top
        var total = 0
        for (y in top until bottom) {
            frame.getPixels(row, 0, row.size, left, y, row.size, 1)
            for (j in row.indices) if (bright(row[j])) {
                xmin = minOf(xmin, left + j)
                xmax = maxOf(xmax, left + j)
                ymin = minOf(ymin, y)
                ymax = maxOf(ymax, y)
                total++
            }
        }
        val height = ymax - ymin + 1
        val width = xmax - xmin + 1
        return height >= h * .09 && height <= h * .24 && width > 0 && width <= height * .9 &&
            (xmin + xmax) / 2 >= w * .37 && (xmin + xmax) / 2 <= w * .63 &&
            total > width * height * .20 && total < width * height * .88
    }

    private fun likelyCaption(frame: Bitmap): Boolean {
        val w = frame.width
        val h = frame.height
        val left = (w * .08).toInt()
        val right = (w * .92).toInt()
        val row = IntArray(right - left)
        var textRows = 0
        for (y in (h * .37).toInt() until (h * .66).toInt()) {
            frame.getPixels(row, 0, row.size, left, y, row.size, 1)
            var first = row.size
            var last = -1
            var active = 0
            var groups = 0
            var previous = false
            for (i in row.indices) {
                val white = bright(row[i])
                if (white) {
                    first = minOf(first, i)
                    last = i
                    active++
                    if (!previous) groups++
                }
                previous = white
            }
            if (last - first >= w * .24 && active >= w * .06 && groups >= 5) textRows++
        }
        return textRows >= 4 && textRows <= h * .12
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
