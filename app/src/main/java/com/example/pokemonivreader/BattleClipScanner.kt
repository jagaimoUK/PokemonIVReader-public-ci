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

    private const val INTERVAL_MS = BattleScanWindowPlanner.OCR_STEP_MS
    private val ringX = (0 until 24).map { cos(it * PI / 12) }
    private val ringY = (0 until 24).map { sin(it * PI / 12) }
    private val directExecutor = Executor { it.run() }
    private const val MAX_DURATION_MS = 20L * 60L * 1000L
    internal data class WindowResult(val observations: List<BattleBoundaryCandidates.Observation>, val coarseCount: Int, val denseCount: Int)
    internal enum class ScanFailureKind { TIMEOUT, UNSUPPORTED_FORMAT, WINDOW_REJECTED }
    internal class ScanFailure(val guidance: String, val kind: ScanFailureKind) : IllegalStateException(guidance)

    suspend fun scan(
        context: Context,
        uri: Uri,
        durationMs: Long,
        onProgress: suspend (Int) -> Unit,
    ): List<BattleBoundaryCandidates.Candidate> {
        // Preserve old single-call contract for any existing callsites.
        if (durationMs !in 1..MAX_DURATION_MS) throw ScanFailure("この一括検出は20分までです。範囲ごとの検出を利用してください。", ScanFailureKind.WINDOW_REJECTED)
        return BattleBoundaryCandidates.infer(scanWindow(context, uri, durationMs,
            BattleScanWindowPlanner.ScanWindow(0L, durationMs), onProgress).observations)
    }

    suspend fun scanWindow(
        context: Context, uri: Uri, durationMs: Long, window: BattleScanWindowPlanner.ScanWindow,
        onProgress: suspend (Int) -> Unit,
    ): WindowResult {
        if (!(durationMs > 0 && window.start >= 0 && window.end <= durationMs &&
            window.start < window.end && window.end - window.start <= MAX_DURATION_MS))
            throw ScanFailure("走査範囲を作れませんでした。", ScanFailureKind.WINDOW_REJECTED)
        val spanMs = window.end - window.start
        val frames = MediaMetadataRetriever()
        try {
            frames.setDataSource(context, uri)
            val rawW = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val width = if (rotation % 180 != 0) rawH else rawW
            val height = if (rotation % 180 != 0) rawW else rawH
            if (!(width > 0 && height > width && height <= width * 4)) throw ScanFailure("縦向きの対応形式を選んでください。", ScanFailureKind.UNSUPPORTED_FORMAT)
            val scaledW = width.coerceAtMost(360)
            val scaledH = (height.toLong() * scaledW / width).toInt()
            val diagnostics = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            val coarse = sortedMapOf<Long, BattleBoundaryCandidates.Observation>()
            val hints = mutableListOf<BattleScanWindowPlanner.Hint>()
            val deadline = SystemClock.elapsedRealtime() + 120_000L + minOf(spanMs / 2, 90_000L)
            var firstOpening: Long? = null
            var previousHud = false
            var anyHud = false
            val coarseStep = if (spanMs > 360_000L) 1_500L else 1_000L
            for (t in window.start until window.end step coarseStep) {
                currentCoroutineContext().ensureActive()
                if (SystemClock.elapsedRealtime() >= deadline) throw ScanFailure("この範囲の検出が時間上限に達しました。確定済みの範囲は残ります。", ScanFailureKind.TIMEOUT)
                val frame = frames.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, scaledW, scaledH)
                    ?: continue
                try {
                    if (frame.height <= frame.width) continue
                    val hud = bothBars(frame)
                    val secondary = hud || reviewBars(frame)
                    val hudStart = secondary && !previousHud
                    previousHud = secondary
                    anyHud = anyHud || secondary
                    val digit = brightOpeningShape(frame)
                    if (digit && firstOpening == null) firstOpening = t
                    // Tail OCR scheduling does not require the opening glyph.
                    // It is only allocation; strict pairing still checks real observations.
                    val eligibleTail = !hud
                    val ring = eligibleTail && (firstOpening != null || anyHud) && rewardRing(frame)
                    val caption = eligibleTail && likelyCaption(frame)
                    hints += BattleScanWindowPlanner.Hint(t, digit, caption, ring, hudStart)
                    coarse[t] = BattleBoundaryCandidates.Observation(t, bothBattleHud = hud, rewardRing = ring, reviewHud = secondary, visualHint = if (secondary) visualReplayHint(frame) else null)
                    if (diagnostics && (digit || ring || caption))
                        Log.i("BattleClipDebug", "coarse videoMs=$t opening=$digit caption=$caption ring=$ring")
                } finally { frame.recycle() }
                if ((t - window.start) % 5_000L == 0L) onProgress((35 * (t - window.start) / spanMs).toInt())
            }
            val dense = BattleScanWindowPlanner.denseTimes(durationMs, hints, window.start, window.end).toSet()
            if (diagnostics) Log.i("BattleClipDebug", "coarse frames=${coarse.size} dense frames=${dense.size}")
            if (dense.isEmpty()) {
                onProgress(100)
                return WindowResult(coarse.values.toList(), coarse.size, 0)
            }
            val timeline = (coarse.keys + dense).sorted()
            val recognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            try {
                val evidence = mutableListOf<BattleBoundaryCandidates.Observation>()
                var resolvedDense = 0
                var firstRecognition = true
                var primaryMisses = 0
                var optionalEnabled = true
                var pending: Task<*>? = null
                var likelyBattleSince: Long? = null
                for (t in timeline) {
                    currentCoroutineContext().ensureActive()
                    if (t !in dense) {
                        coarse[t]?.let(evidence::add)
                        continue
                    }
                    if (SystemClock.elapsedRealtime() >= deadline) throw ScanFailure("この範囲の文字確認が時間上限に達しました。確定済みの範囲は残ります。", ScanFailureKind.TIMEOUT)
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
                        val broadBars = splitBars || reviewBars(frame)
                        val anchor = likelyBattleSince
                        if (splitBars && anchor != null && t - anchor in 2_000L..600_000L) {
                            // A result cannot pass the pairing gate while both battle HP bars are visible.
                            // Keep a positive HUD observation without spending Japanese OCR on those frames.
                            evidence += BattleBoundaryCandidates.Observation(t, bothBattleHud = true, reviewHud = true, visualHint=visualReplayHint(frame))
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
                                if (initial.any { it.trim() in setOf("1", "2", "3", "GO", "GO!", "VS", "BATTLE STARTING") }) initial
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
                            rewardRing = noHud && ringRelevant && rewardRing(frame), reviewHud = broadBars || splitCp,
                            clockMinuteOfDay = BattleClipSignals.clockMinute(lines.filter { it.inZone(frame,0.0,1.0,0.0,0.10) }.map { it.text }),
                            visualHint = if (broadBars || splitCp) visualReplayHint(frame) else null)
                        evidence += observation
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
                return WindowResult(evidence, coarse.size, dense.size)
            } finally {
                recognizer.close()
            }
        } catch (_: OcrBudgetExceeded) {
            throw ScanFailure("この範囲の文字認識が時間上限に達しました。確定済みの範囲は残ります。", ScanFailureKind.TIMEOUT)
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

    /** Coarse visual hint only; no native exact PTS or calibrated canonical
     * fingerprint. This is NEVER a verified content-duplicate decision. */
    private fun visualReplayHint(frame:Bitmap):Long {
        fun luminance(x:Int,y:Int):Int {
            val p=frame.getPixel(x,y)
            return (77*((p shr 16) and 255)+150*((p shr 8) and 255)+29*(p and 255)) shr 8
        }
        var value=0L
        for(y in 0..7){
            val py=(frame.height*(0.18+0.64*y/7.0)).toInt().coerceAtMost(frame.height-1)
            for(x in 0..7){
                val left=(frame.width*(0.10+0.80*x/8.0)).toInt().coerceAtMost(frame.width-1)
                val right=(frame.width*(0.10+0.80*(x+1)/8.0)).toInt().coerceAtMost(frame.width-1)
                if(luminance(left,py)>luminance(right,py))value=value or (1L shl (y*8+x))
            }
        }
        return value
    }

    private fun bothBars(frame: Bitmap) = greenBar(frame, .03, .47, .44, .61) &&
        greenBar(frame, .52, .95, .19, .54)

    // Wider visual search handles moving bars but is review/ROI-scheduling only.
    // Never used as strict bothBattleHud or as automatic start/end evidence.
    private fun reviewBars(frame: Bitmap) = greenBar(frame, .03, .45, .44, .77) &&
        greenBar(frame, .49, .95, .19, .55)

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
