package com.example.pokemonivreader

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Values describe pixels in the recording. In particular, gauge depth is not energy. */
internal data class BattleHudReading(val ownHp: Int?, val opponentHp: Int?, val leftGauge: Int?, val rightGauge: Int?)

internal object BattleRecordingHud {
    const val WIDTH = 360
    const val HEIGHT = 800
    private val ring = (0 until 96).map { angle ->
        val radians = angle * PI / 48
        cos(radians) to sin(radians)
    }

    fun measure(image: IntArray): BattleHudReading {
        require(image.size == WIDTH * HEIGHT)
        val own = hp(image, 310 until 542, 14..149)
        val foe = hp(image, 175 until 398, 160..250)
        // Outside a visible HUD, decorative circles do not count as charge buttons.
        return BattleHudReading(own, foe, if (own != null && foe != null) gauge(image, 111) else null,
            if (own != null && foe != null) gauge(image, 248) else null)
    }

    private fun red(rgb: Int) = rgb ushr 16 and 255
    private fun green(rgb: Int) = rgb ushr 8 and 255
    private fun blue(rgb: Int) = rgb and 255
    private fun luma(rgb: Int) = (red(rgb) + 2 * green(rgb) + blue(rgb)) / 4.0
    private fun filled(rgb: Int): Boolean {
        val r = red(rgb)
        val g = green(rgb)
        val b = blue(rgb)
        return (g > 142 && g - r > 66 && b > 95 && g - b > 18) ||
            (g > 165 && r > 172 && g - b > 45 && r - b > 42) ||
            (r > 175 && g < 94 && b < 110 && r - g > 95)
    }

    private data class Bar(val x: Int, val y: Int, val width: Int)

    private fun hp(image: IntArray, rows: IntRange, columns: IntRange): Int? {
        fun pixel(x: Int, y: Int) = image[y * WIDTH + x]
        var found: Bar? = null
        for (y in rows) for (x in columns) {
            if (filled(pixel(x - 1, y)) || !filled(pixel(x, y)) || !filled(pixel(x + 3, y)) ||
                !filled(pixel(x, y + 2)) || !filled(pixel(x + 3, y + 2))) continue
            for (top in y - 5..y - 2) for (height in listOf(9, 10, 8)) {
                var upper = 0
                var lower = 0
                for (k in 2..95 step 2) {
                    if (abs(luma(pixel(x + k, top)) - luma(pixel(x + k, top + 1))) > 19) upper++
                    if (abs(luma(pixel(x + k, top + height)) - luma(pixel(x + k, top + height - 1))) > 19) lower++
                }
                if (minOf(upper, lower) < 27) continue
                var width = 0
                var gap = false
                var obscured = 0
                for (k in 0 until 98) {
                    if ((3..6).count { filled(pixel(x + k, top + it)) } >= 3) {
                        if (gap) obscured++ else width++
                    } else gap = true
                }
                if (width < 4 || obscured > 1) continue
                if ((width + 2 until 98).count { luma(pixel(x + it, top + 4)) > 155 } > maxOf(1.0, (96 - width) * .2)) continue
                if (found != null && (abs(found.x - x) + abs(found.y - top) > 7 || abs(found.width - width) > 4)) return null
                found = Bar(x, top, width)
            }
        }
        return found?.let { (1000.0 * it.width / 98).roundToInt() }
    }

    private data class Gauge(val depth: Int, val strength: Double)

    private fun gauge(image: IntArray, cx: Int): Int? {
        val cy = 716
        fun pixel(x: Int, y: Int) = image[y * WIDTH + x]
        fun rgb(x: Int, y: Int): List<Int> = pixel(x, y).let { listOf(red(it), green(it), blue(it)) }
        var bright = 0
        var contour = 0
        for ((dx, dy) in ring) {
            fun at(radius: Int) = pixel((cx + radius * dx).roundToInt(), (cy + radius * dy).roundToInt())
            val outer = at(33)
            if (minOf(red(outer), green(outer), blue(outer)) > 202) bright++
            if ((25..29).any { radius ->
                    val a = at(radius - 1)
                    val b = at(radius + 1)
                    maxOf(abs(red(a) - red(b)), abs(green(a) - green(b)), abs(blue(a) - blue(b))) > 14
                }) contour++
        }
        if (bright > 96 * .45 || contour < 96 * .51) return null
        val candidates = mutableListOf<Gauge>()
        for (depth in -25..25) {
            val half = sqrt((27 * 27 - (abs(depth) + 1) * (abs(depth) + 1)).toDouble()).toInt() - 2
            if (half < 5) continue
            val delta = IntArray(half * 2)
            val sums = IntArray(3)
            val squares = IntArray(3)
            var left = 0
            var right = 0
            for (x in -half until half) {
                val below = rgb(cx + x, cy + depth + 1)
                val above = rgb(cx + x, cy + depth - 1)
                for (channel in 0..2) {
                    sums[channel] += below[channel]
                    squares[channel] += below[channel] * below[channel]
                }
                val rise = (0..2).maxOf { below[it] - above[it] }
                delta[x + half] = rise
                if (rise >= 29) if (x < 0) left++ else right++
            }
            val agreement = minOf(left, right).toDouble() / half
            if (agreement < .57) continue
            val deviation = (0..2).sumOf { i ->
                val mean = sums[i].toDouble() / delta.size
                sqrt((squares[i].toDouble() / delta.size - mean * mean).coerceAtLeast(0.0))
            } / 3
            if (deviation >= 46) continue
            delta.sort()
            candidates.add(Gauge(depth, agreement * (delta[half - 1] + delta[half]) / 2))
        }
        val best = candidates.maxWithOrNull(compareBy<Gauge> { it.strength }.thenBy { it.depth }) ?: return null
        if (abs(best.depth) > 24 || candidates.any { abs(it.depth - best.depth) > 3 && it.strength >= .65 * best.strength }) return null
        return (1000.0 * (28 - best.depth) / 56).roundToInt()
    }
}

internal data class BattleRecordingPoint(val frame: Int, val ptsUs: Long, val reading: BattleHudReading?)

internal data class BattleRecordingReview(
    val asset: String,
    val startUs: Long,
    val endUs: Long,
    val detected: Boolean,
    val points: List<BattleRecordingPoint>,
) {
    init {
        require(asset.matches(Regex("[a-f0-9]{64}")))
        require(startUs in 0 until endUs && endUs <= 86_400_000_000L)
        require(points.size in 1..4096 && points.all { it.frame >= 0 && it.ptsUs in startUs until endUs })
        require(points.zipWithNext().all { (a,b) -> a.frame < b.frame && a.ptsUs < b.ptsUs })
    }

    val scenes: List<BattleRecordingPoint> get() {
        val changes = points.zipWithNext().mapNotNull { (a, b) ->
            fun changed(left: Int?, right: Int?) = left != null && right != null && abs(left - right) >= 100
            if (b.ptsUs - a.ptsUs <= 750_000 && (changed(a.reading?.ownHp, b.reading?.ownHp) ||
                    changed(a.reading?.opponentHp, b.reading?.opponentHp))) b else null
        }
        return (listOf(points.first()) + changes.take(10) + points.last()).distinctBy { it.ptsUs }
    }

    fun toJson(): String = JSONObject().apply {
        put("schema", "battle_video_review_v2")
        put("asset", asset)
        put("clock", JSONArray(listOf(1, 1_000_000, 0, startUs)))
        put("method", "portrait")
        put("sampled", true)
        put("points", JSONArray(points.map { row ->
            val reading = row.reading
            val metrics = listOf(reading?.ownHp, reading?.opponentHp, reading?.leftGauge, reading?.rightGauge)
            val quality = when {
                reading == null -> "gap"
                metrics.any { it == null } -> "partial"
                else -> "ok"
            }
            JSONArray(listOf(row.frame, row.ptsUs, row.ptsUs - startUs) + metrics.map { it ?: JSONObject.NULL } + quality)
        }))
        put("events", JSONArray())
        put("windows", JSONArray())
        put("engine", JSONObject.NULL)
        put("stream", JSONObject().apply {
            put("schema", "battle_video_stream_position_v1")
            put("boundary", if (detected) "auto" else "manual")
            put("offset_us", 0)
            put("end_us", endUs)
        })
    }.toString().also { require(it.length <= 240_000) { "Analysis file exceeds the Web size limit" } }

    companion object {
        fun asset(salt: ByteArray, hash: ByteArray): String {
            require(salt.size == 16 && hash.size == 32)
            fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            val prefix = hex(salt)
            val binding = MessageDigest.getInstance("SHA-256").digest((prefix + hex(hash)).toByteArray(Charsets.UTF_8))
            return prefix + hex(binding).take(32)
        }
    }
}
