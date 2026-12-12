package com.example.pokemonivreader

import android.graphics.Rect
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

/** Bounded multi-scale comparison of binary color silhouettes.
 * The generic 24x24 masks retain detached flame tips and all eight star rays.
 * No screenshot, nickname, CP, or other user data is stored in the templates.
 */
internal object BoxBadgeTemplateMatcher {
    const val MIN_SCORE = 0.78
    private val nativeReady by lazy {
        try { OpenCVLoader.initLocal() }
        catch (_: LinkageError) { false }
        catch (_: Exception) { false }
    }
    internal val shadowRows = listOf(
        ".........#..............",
        ".........#..............",
        "........###.............",
        "........####............",
        "..#.....#####...........",
        "..#.....######..........",
        ".##.....#######.........",
        "###.....#######.........",
        "###.....########........",
        ".##.....########........",
        "........#######.........",
        "....#..########...#.....",
        "....############...#....",
        "....############...##...",
        "....#################...",
        "....#################...",
        "....################....",
        "....################....",
        ".....##############.....",
        ".....#############.....#",
        "......############....##",
        "...##############...###.",
        "....############....###.",
        ".......#######.....##...",
    )
    internal val purifiedRows = listOf(
        "...........##...........",
        "..........####..........",
        "..........####..........",
        "..........####..........",
        "..........####..........",
        "......##..####..###.....",
        ".....####.####.####.....",
        ".....##############.....",
        "......############......",
        ".......####...###.......",
        ".#.....###....###.......",
        "#########......#########",
        "#########......#########",
        ".########......########.",
        ".......###....###.......",
        "......############......",
        "......#############.....",
        ".....####.####.####.....",
        ".....###..####..###.....",
        "..........####..........",
        "..........####..........",
        "..........####..........",
        "...........###..........",
        "...........###..........",
    )
    data class Scores(val shadow: Double, val purified: Double)

    fun score(
        shadow: ByteArray, purified: ByteArray, width: Int, height: Int,
        slotWidth: Int, obscured: List<Rect>,
    ): Scores? {
        if (!nativeReady) return null
        return try {
            Scores(best(shadow, width, height, slotWidth, obscured, shadowRows, 60.0 / 54),
                best(purified, width, height, slotWidth, obscured, purifiedRows, 73.0 / 72))
        } catch (_: LinkageError) {
            null
        } catch (_: org.opencv.core.CvException) {
            null
        }
    }

    private fun best(
        mask: ByteArray, width: Int, height: Int, slotWidth: Int,
        obscured: List<Rect>, rows: List<String>, aspect: Double,
    ): Double {
        if (mask.none { it != 0.toByte() }) return 0.0
        val image = Mat()
        val pattern = Mat()
        val resized = Mat()
        val scores = Mat()
        try {
            image.create(height, width, CvType.CV_8UC1)
            image.put(0, 0, mask)
            pattern.create(24, 24, CvType.CV_8UC1)
            pattern.put(0, 0, rows.joinToString("").map { if (it == '#') (-1).toByte() else 0.toByte() }.toByteArray())
            var best = 0.0
            for (percent in 12..24 step 2) {
                val w = (slotWidth * percent / 100.0).roundToInt()
                val h = (w * aspect).roundToInt()
                if (w < 2 || h < 2 || w > width || h > height) continue
                Imgproc.resize(pattern, resized, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_NEAREST)
                Imgproc.matchTemplate(image, resized, scores, Imgproc.TM_CCORR_NORMED)
                val peak = Core.minMaxLoc(scores)
                if (!peak.maxVal.isFinite()) continue
                val x = peak.maxLoc.x.toInt()
                val y = peak.maxLoc.y.toInt()
                if (obscured.any { Rect.intersects(it, Rect(x, y, x + w, y + h)) }) continue
                best = maxOf(best, peak.maxVal)
            }
            return best.coerceIn(0.0, 1.0)
        } finally {
            scores.release()
            resized.release()
            pattern.release()
            image.release()
        }
    }
}
