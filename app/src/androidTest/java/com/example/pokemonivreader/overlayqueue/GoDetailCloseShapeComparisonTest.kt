package com.example.pokemonivreader.overlayqueue

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoDetailCloseShapeComparisonTest {
    private data class Scene(val image: GoButtonMatcher.Gray, val target: Pair<Int, Int>?, val learned: Boolean = true)

    @Test fun compareLegacyAndOpenCvOnTheSameFrames() {
        val templateImage = scene(680, 160, 614, 26).image
        val pixels = FloatArray(26 * 26) { i -> templateImage.pixels[(601 + i / 26) * 320 + 147 + i % 26] }
        val template = GoButtonMatcher.Template(GoButtonMatcher.Gray(26, 26, pixels), 614f / 680)
        val frames = listOf(
            scene(680, 160, 614, 26),
            scene(640, 153, 585, 22, background = 215f),
            scene(740, 167, 685, 38, foreground = 196f),
            scene(560, 159, 519, 30).copy(learned = false),
            scene(680, 160, 609, 26, type = "plus"),
            scene(680, 160, 610, 30, type = "disk"),
            scene(680, 160, 607, 34, type = "occlusion"),
            scene(680, 215, 610, 30).copy(target = null),
            scene(680, 160, 610, 30, type = "no_disk"),
            scene(680, 160, 610, 26, type = "ambiguous"),
        )
        fun legacy(s: Scene): GoButtonMatcher.Box? {
            val region = GoButtonMatcher.Box(90, (s.image.height * .78f).toInt(), 230, s.image.height)
            val templates = if (s.learned) listOf(template) else emptyList()
            return GoButtonMatcher.detect(s.image, templates, region = region, minScore = .82f)?.box
                ?: GoButtonMatcher.detect(s.image, templates, contrastInvariant = true, region = region, minScore = .82f)?.box
        }
        fun measure(label: String, detect: (Scene) -> GoButtonMatcher.Box?): Pair<Int, Int> {
            val hits = mutableListOf<Boolean>()
            val falseHits = mutableListOf<Boolean>()
            val samples = mutableListOf<Long>()
            repeat(4) { round ->
                for ((index, frame) in frames.withIndex()) {
                    val before = System.nanoTime()
                    val box = detect(frame)
                    val elapsed = System.nanoTime() - before
                    val target = frame.target
                    if (round == 0) {
                        if (target == null) {
                            falseHits += box != null
                            if (box != null) Log.i("CloseShapeBenchmark", "$label false_fixture=$index x=${box.cx} y=${box.cy}")
                        } else hits += box != null && abs(box.cx - target.first) <= 5 && abs(box.cy - target.second) <= 5
                    } else samples += elapsed
                }
            }
            val detected = hits.count { it }
            val falseDetected = falseHits.count { it }
            Log.i("CloseShapeBenchmark",
                "$label matched=$detected/${hits.size} false=$falseDetected/${falseHits.size} " +
                    "median_ms=${samples.sorted()[samples.size / 2] / 1_000_000.0}")
            return detected to falseDetected
        }
        val old = measure("legacy", ::legacy)
        val shape = measure("opencv") { GoDetailCloseShape.find(it.image).box }
        val combined = measure("combined") { legacy(it) ?: GoDetailCloseShape.find(it.image).box }
        assertEquals(4 to 0, shape)
        assertTrue(combined.first > old.first)
        assertEquals(old.second, combined.second)
    }

    private fun scene(
        height: Int,
        cx: Int,
        cy: Int,
        size: Int,
        background: Float = 164f,
        foreground: Float = 245f,
        type: String = "cross",
    ): Scene {
        val width = 320
        fun sample(dx: Int, dy: Int): Float {
            val radius = size * .44
            val inDisk = dx * dx + dy * dy <= radius * radius
            val arm = size * .20
            val stroke = size * .065
            val diagonal = abs(dx) <= arm + stroke && abs(dy) <= arm + stroke &&
                min(abs(dx - dy), abs(dx + dy)) <= stroke * 1.4
            val plus = abs(dx) <= arm && abs(dy) <= arm && min(abs(dx), abs(dy)) <= stroke
            return when {
                type == "occlusion" && dx >= 0 && inDisk -> background
                type == "plus" && plus -> foreground
                type != "plus" && type != "disk" && diagonal -> foreground
                type != "no_disk" && inDisk -> 74f
                else -> background
            }
        }
        val pixels = FloatArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val center = if (type == "ambiguous" && x > cx) cx + 22 else if (type == "ambiguous") cx - 22 else cx
            sample(x - center, y - cy)
        }
        return Scene(GoButtonMatcher.Gray(width, height, pixels), (cx to cy).takeIf { type == "cross" })
    }
}
