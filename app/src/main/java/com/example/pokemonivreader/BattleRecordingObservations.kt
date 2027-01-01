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

    // Button diameters and distance from the bottom use the same scale as x.
    // Scaling y by the entire height would turn circular rims into ellipses.
    fun sourceRow(row: Int, width: Int, height: Int): Int =
        if (row >= 672) height - (HEIGHT - row) * width / WIDTH else row * height / HEIGHT

    fun measure(image: IntArray): BattleHudReading {
        require(image.size == WIDTH * HEIGHT)
        val own = hp(image, 310 until 542, 14..149)
        val foe = hp(image, 175 until 398, 160..250)
        // Results and other screens may also contain split circles.
        if (own == null && foe == null) return BattleHudReading(null, null, null, null)
        val left = gauge(image, 111)
        val right = gauge(image, 248)
        // A single centred button occupies the first slot. Never duplicate it.
        val single = if (left == null && right == null) gauge(image, 180) else null
        return BattleHudReading(own, foe, left ?: single, right)
    }

    private fun red(rgb: Int) = rgb ushr 16 and 255
    private fun green(rgb: Int) = rgb ushr 8 and 255
    private fun blue(rgb: Int) = rgb and 255
    private fun luma(rgb: Int) = (red(rgb) + 2 * green(rgb) + blue(rgb)) / 4.0
    private enum class Ink { GREEN, YELLOW, RED, TRACK, OTHER }

    private fun ink(rgb: Int): Ink {
        val r = red(rgb)
        val g = green(rgb)
        val b = blue(rgb)
        return when {
            g > 142 && g - r > 66 && b > 70 && g - b > 18 -> Ink.GREEN
            g > 165 && r > 172 && g - b > 45 && r - b > 42 -> Ink.YELLOW
            r > 175 && g < 94 && b < 110 && r - g > 95 -> Ink.RED
            maxOf(r, g, b) - minOf(r, g, b) <= 32 && luma(rgb) in 40.0..149.0 -> Ink.TRACK
            else -> Ink.OTHER
        }
    }

    // Locate the two long rails and their ends independently of the coloured run.
    private fun hp(image: IntArray, rows: IntRange, columns: IntRange): Int? {
        fun pixel(x: Int, y: Int) = image[y * WIDTH + x]
        fun edge(x: Int, y: Int, step: Int) =
            abs(luma(pixel(x, y)) - luma(pixel(x, y + step))) > 19
        var found: Int? = null
        // The translucent HUD has a bright outer rectangle. Its dark unfilled
        // area can carry the background hue. Locate both uprights, then require
        // the two horizontal edges across most of their span.
        var lastY = -1
        var lastX = -1
        for (y in rows) for (x in columns) {
            fun upright(col: Int, inside: Int): Boolean {
                val rim = luma(pixel(col, y))
                if (rim < 145 || rim - luma(pixel(col + inside, y)) < 45) return false
                return (y - 3..y + 3).count { row ->
                    luma(pixel(col, row)) - luma(pixel(col + inside, row)) > 45
                } >= 6
            }
            if (!upright(x, 1)) continue
            val right = (x + 102..x + 104).firstOrNull { upright(it, -2) } ?: continue
            fun rail(row: Int, step: Int) = (x + 4 until right - 3 step 3).count {
                luma(pixel(it, row)) - luma(pixel(it, row + step)) > 35
            } >= 25
            if (!(4..6).any { rail(y - it, 1) } || !(4..6).any { rail(y + it, -1) }) continue
            if (lastY >= 0) {
                if (abs(x - lastX) > 1 || y - lastY > 2) return null
                continue
            }
            lastX = x
            lastY = y
            found = readBar(image, x + 3, right - 3, y, translucent = true) ?: return null
        }
        // Flat tracks have contrasting top and bottom edges at the track itself.
        for (y in rows) for (x in columns) {
            if (!edge(x, y, -1)) continue
            if (abs(luma(pixel(x, y)) - luma(pixel(x - 1, y))) < 19 ||
                ink(pixel(x, y)) != Ink.TRACK) continue
            val end = (x + 95..x + 101).firstOrNull {
                abs(luma(pixel(it, y)) - luma(pixel(it - 1, y))) > 19
            } ?: continue
            val bottom = (y + 6..y + 8).firstOrNull { b ->
                edge(x, b, 1) && (x until end step 2).count { col ->
                    edge(col, y, -1) && edge(col, b, 1) &&
                        ink(pixel(col, y)) == Ink.TRACK && ink(pixel(col, b)) == Ink.TRACK
                } >= 43
            } ?: continue
            if (found != null) return null
            found = readBar(image, x, end, (y + bottom) / 2, translucent = false) ?: return null
        }
        return found
    }

    private fun readBar(image: IntArray, x: Int, end: Int, middle: Int, translucent: Boolean): Int? {
        var fill: Ink? = null
        var width = 0
        var firstRed = 0
        var trail = false
        var empty = false
        var uncertain = 0
        for (col in x until end) {
            fun sample(row: Int): Ink {
                val rgb = image[row * WIDTH + col]
                val ink = ink(rgb)
                return if (translucent && ink == Ink.OTHER && luma(rgb) < 108) Ink.TRACK else ink
            }
            val color = sample(middle)
            val votes = (middle - 1..middle + 2).count { sample(it) == color }
            if (color == Ink.OTHER || votes < 3) {
                // A compression fringe at the fill boundary is not evidence of an empty bar.
                if (!translucent || ++uncertain > 2) return null
                continue
            }
            when {
                color == Ink.TRACK -> empty = true
                empty -> return null
                fill == null || (color == fill && !trail) -> {
                    if (color == Ink.RED) {
                        // Two distinct reds can both pass the low HP classifier.
                        // Without a reliable boundary do not count the entire flash.
                        val rgb = image[middle * WIDTH + col]
                        if (width == 0) firstRed = rgb
                        if (maxOf(abs(red(rgb) - red(firstRed)), abs(green(rgb) - green(firstRed)),
                                abs(blue(rgb) - blue(firstRed))) > 32) return null
                    }
                    fill = color
                    width++
                }
                color == Ink.RED -> trail = true
                else -> return null
            }
        }
        if (width == 0 && uncertain != 0) return null
        return (1000.0 * width / (end - x)).roundToInt()
    }

    private data class Gauge(val depth: Int, val strength: Double)

    private fun gauge(image: IntArray, anchor: Int): Int? {
        // Score radial edges on both sides of the expected rim before measuring its interior.
        var cx = anchor
        var cy = 716
        var bestScore = 0
        for (y in 706..726 step 2) for (x in anchor - 8..anchor + 8 step 2) {
            var score = 0
            for (i in ring.indices step 4) {
                val (dx, dy) = ring[i]
                fun at(radius: Int) = image[(y + radius * dy).roundToInt() * WIDTH + (x + radius * dx).roundToInt()]
                if (abs(luma(at(26)) - luma(at(30))) > 20) score++
                if (abs(luma(at(27)) - luma(at(29))) > 20) score++
            }
            if (score > bestScore) {
                bestScore = score
                cx = x
                cy = y
            }
        }
        if (bestScore < 34) return null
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
        // Without an internal edge the fill endpoint is unknown. Flat colours
        // alone cannot distinguish an empty button from a full one.
        val candidates = mutableListOf<Gauge>()
        for (depth in -25..25) {
            val half = sqrt((27 * 27 - (abs(depth) + 1) * (abs(depth) + 1)).toDouble()).toInt() - 2
            if (half < 5) continue
            val skip = if (abs(depth) < 12) 10 else 0
            val delta = IntArray((half - skip) * 2)
            val sums = IntArray(3)
            val squares = IntArray(3)
            var left = 0
            var right = 0
            for (x in -half until half) {
                if (x in -skip until skip) continue
                val below = rgb(cx + x, cy + depth + 1)
                val above = rgb(cx + x, cy + depth - 1)
                for (channel in 0..2) {
                    sums[channel] += below[channel]
                    squares[channel] += below[channel] * below[channel]
                }
                val rise = (0..2).maxOf { below[it] - above[it] }
                delta[if (x < 0) x + half else x + half - 2 * skip] = rise
                if (rise >= 29) if (x < 0) left++ else right++
            }
            val agreement = minOf(left, right).toDouble() / (half - skip)
            if (agreement < .57) continue
            val deviation = (0..2).sumOf { i ->
                val mean = sums[i].toDouble() / delta.size
                sqrt((squares[i].toDouble() / delta.size - mean * mean).coerceAtLeast(0.0))
            } / 3
            if (deviation >= 46) continue
            delta.sort()
            candidates.add(Gauge(depth, agreement * (delta[half - skip - 1] + delta[half - skip]) / 2))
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
    val originUs: Long = 0,
) {
    init {
        require(asset.matches(Regex("[a-f0-9]{64}")))
        require(startUs in 0 until endUs && endUs <= 86_400_000_000L)
        require(originUs in 0..86_400_000_000L)
        require(points.all { point ->
            val r = point.reading
            listOf(r?.ownHp, r?.opponentHp, r?.leftGauge, r?.rightGauge).all { it == null || it in 0..1000 }
        })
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
        put("clock", JSONArray(listOf(1, 1_000_000, originUs, startUs)))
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
            JSONArray(listOf(row.frame, originUs + row.ptsUs, row.ptsUs - startUs) + metrics.map { it ?: JSONObject.NULL } + quality)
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
