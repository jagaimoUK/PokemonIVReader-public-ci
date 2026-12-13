package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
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
        val shape = measure("previous_on_legacy_fixtures") { PreviousGoDetailCloseShape.find(it.image).box }
        val combined = measure("learned_and_previous") { legacy(it) ?: PreviousGoDetailCloseShape.find(it.image).box }
        val bitmaps = frames.associateWith { scene ->
            val image = scene.image
            val colors = IntArray(image.pixels.size) { i ->
                val value = image.pixels[i].roundToInt()
                Color.rgb(value, value, value)
            }
            Bitmap.createBitmap(colors, image.width, image.height, Bitmap.Config.ARGB_8888)
        }
        try {
            val composite = measure("composite_on_legacy_fixtures") { GoDetailCloseShape.find(bitmaps.getValue(it)).box }
            assertEquals(shape.second, composite.second)
        } finally {
            bitmaps.values.forEach(Bitmap::recycle)
        }
        assertEquals(4 to 0, shape)
        assertTrue(combined.first > old.first)
        assertEquals(old.second, combined.second)
    }

    private enum class Glyph { X, PLUS, MENU, SLASH, DISK, X_WITHOUT_DISK, TWO_X }
    private enum class Cover { NONE, RIM, TIP, HALF, TOP_TOAST }
    private data class NativeFixture(
        val name: String,
        val width: Int = 720,
        val x: Double = .50,
        val y: Double = .915,
        val glyph: Glyph = Glyph.X,
        val cover: Cover = Cover.NONE,
        val radius: Double = .056,
        val background: Int = Color.rgb(132, 174, 119),
        val disk: Int = Color.rgb(42, 84, 64),
        val foreground: Int = Color.rgb(231, 252, 231),
        val expected: Boolean = true,
        val glyphScale: Double = 1.0,
        val searchClear: Boolean = false,
    ) {
        val height = (width * 2.12).roundToInt()
        val cx = (width * x).toFloat()
        val cy = (height * y).toFloat()

        fun render(): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(background)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
            fun button(x: Float, y: Float, kind: Glyph) {
                val r = (radius * width).toFloat()
                val arm = (.012 * width * glyphScale).toFloat()
                val stroke = (.004 * width * glyphScale).toFloat()
                if (kind != Glyph.X_WITHOUT_DISK) {
                    paint.color = disk
                    canvas.drawCircle(x, y, r, paint)
                }
                paint.color = foreground
                paint.strokeWidth = stroke
                when (kind) {
                    Glyph.X, Glyph.X_WITHOUT_DISK -> {
                        canvas.drawLine(x - arm, y - arm, x + arm, y + arm, paint)
                        canvas.drawLine(x - arm, y + arm, x + arm, y - arm, paint)
                    }
                    Glyph.PLUS -> {
                        canvas.drawLine(x - arm, y, x + arm, y, paint)
                        canvas.drawLine(x, y - arm, x, y + arm, paint)
                    }
                    Glyph.MENU -> for (row in -1..1) {
                        val lineY = y + row * arm * .72f
                        canvas.drawLine(x - arm, lineY, x + arm, lineY, paint)
                    }
                    Glyph.SLASH -> canvas.drawLine(x - arm, y + arm, x + arm, y - arm, paint)
                    Glyph.DISK, Glyph.TWO_X -> Unit
                }
                paint.color = background
                when (cover) {
                    Cover.NONE -> Unit
                    Cover.RIM -> canvas.drawRect(x - r, y - r - 1, x - r * .44f, y + r + 1, paint)
                    Cover.TIP -> canvas.drawRect(x + arm * .72f, y - arm - stroke, x + arm + stroke, y - arm * .70f, paint)
                    Cover.HALF -> canvas.drawRect(x, y - r - 1, x + r + 1, y + r + 1, paint)
                    Cover.TOP_TOAST -> {
                        paint.color = Color.rgb(34, 34, 38)
                        canvas.drawRoundRect(x - r * 2.8f, y - r * 1.45f, x + r * 2.8f, y - r * .55f, 18f, 18f, paint)
                    }
                }
            }
            if (glyph == Glyph.TWO_X) {
                button(cx - .06f * width, cy, Glyph.X)
                button(cx + .06f * width, cy, Glyph.X)
            } else button(cx, cy, glyph)
            if (searchClear) button(.88f * width, .15f * height, Glyph.X)
            return bitmap
        }
    }

    @Test fun suggestionCloseTracksPositionSizeAndResolutionWithSearchClearPresent() {
        assertTrue(OpenCVLoader.initLocal())
        val fixtures = listOf(
            NativeFixture("small_shifted_up_left", width = 360, x = .36, y = .74, radius = .044,
                glyphScale = .92, searchClear = true),
            NativeFixture("mid_resolution_shifted_right", width = 640, x = .63, y = .88, radius = .056,
                searchClear = true),
            NativeFixture("large_shifted_down", width = 1220, x = .51, y = .955, radius = .072,
                glyphScale = 1.24, searchClear = true),
        )
        for (fixture in fixtures) {
            val result = detectSuggestionClose(fixture)
            val box = result.box
            assertTrue("${fixture.name}: ${result.reason}", box != null &&
                abs(box.cx - fixture.cx) < fixture.width * .025f &&
                abs(box.cy - fixture.cy) < fixture.width * .025f)
        }
    }

    @Test fun suggestionCloseRejectsClearOnlyCompetingControlsAndLookalikes() {
        assertTrue(OpenCVLoader.initLocal())
        val fixtures = listOf(
            NativeFixture("clear_only", glyph = Glyph.DISK, searchClear = true),
            NativeFixture("above_sheet_footer", y = .68),
            NativeFixture("outside_sheet_center_band", x = .73),
            NativeFixture("two_controls", glyph = Glyph.TWO_X, radius = .044, searchClear = true),
            NativeFixture("plus", glyph = Glyph.PLUS),
            NativeFixture("menu", glyph = Glyph.MENU),
            NativeFixture("slash", glyph = Glyph.SLASH),
            NativeFixture("cross_without_circle", glyph = Glyph.X_WITHOUT_DISK),
        )
        for (fixture in fixtures) {
            val result = detectSuggestionClose(fixture)
            assertTrue("${fixture.name}: ${result.reason} ${result.box}", result.box == null)
            if (fixture.glyph == Glyph.TWO_X) assertEquals("ambiguous", result.reason)
        }
    }

    private fun detectSuggestionClose(fixture: NativeFixture): GoDetailCloseShape.Result {
        val bitmap = fixture.render()
        return try {
            val scene = GoWorkflowPolicy.Scene(searchSuggestions = true, width = bitmap.width, height = bitmap.height)
            val region = checkNotNull(GoWorkflowPolicy.searchSuggestionsCloseRegion(scene))
            GoDetailCloseShape.find(bitmap, region)
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun comparePreviousAndCompositeOnIdenticalNativeFrames() {
        assertTrue(OpenCVLoader.initLocal())
        val threads = Core.getNumThreads()
        Core.setNumThreads(1)
        val fixtures = listOf(
            NativeFixture("native_1220", width = 1220),
            NativeFixture("small_360", width = 360),
            NativeFixture("below_blur_boundary", width = 639),
            NativeFixture("at_blur_boundary", width = 640),
            NativeFixture("moved", x = .54, y = .944),
            NativeFixture("darkened", foreground = Color.rgb(151, 170, 151), background = Color.rgb(84, 113, 79),
                disk = Color.rgb(26, 61, 46)),
            NativeFixture("grayscale", background = Color.rgb(160, 160, 160), disk = Color.rgb(60, 60, 60),
                foreground = Color.rgb(230, 230, 230)),
            NativeFixture("partial_rim", cover = Cover.RIM),
            NativeFixture("partial_stroke", cover = Cover.TIP),
            NativeFixture("top_toast_460", width = 460, x = .484, y = .933, radius = .074,
                background = Color.rgb(250, 250, 250), disk = Color.rgb(32, 126, 133),
                foreground = Color.rgb(185, 248, 244), cover = Cover.TOP_TOAST),
            NativeFixture("detail_460_teal", width = 460, x = .484, y = .933, radius = .074,
                background = Color.rgb(250, 250, 250), disk = Color.rgb(32, 126, 133),
                foreground = Color.rgb(185, 248, 244)),
            NativeFixture("plus", glyph = Glyph.PLUS, expected = false),
            NativeFixture("menu", glyph = Glyph.MENU, expected = false),
            NativeFixture("single_slash", glyph = Glyph.SLASH, expected = false),
            NativeFixture("empty_disk", glyph = Glyph.DISK, expected = false),
            NativeFixture("no_disk", glyph = Glyph.X_WITHOUT_DISK, expected = false),
            NativeFixture("half_covered", cover = Cover.HALF, expected = false),
            NativeFixture("outside_center", x = .63, expected = false),
            NativeFixture("outside_vertical_band", y = .83, expected = false),
            NativeFixture("competing", glyph = Glyph.TWO_X, radius = .044, expected = false),
        )
        val images = fixtures.map(NativeFixture::render)
        data class Measurement(val hits: Int, val falseHits: Int)

        fun benchmark(label: String, detect: (Bitmap) -> GoDetailCloseShape.Result): Measurement {
            val samples = mutableListOf<Long>()
            val centerErrors = mutableListOf<Double>()
            var hits = 0
            var falseHits = 0
            repeat(4) { round ->
                for ((index, fixture) in fixtures.withIndex()) {
                    val start = System.nanoTime()
                    val result = detect(images[index])
                    val elapsed = System.nanoTime() - start
                    val box = result.box
                    if (round != 0) {
                        samples += elapsed
                    } else {
                        val localized = box != null &&
                            abs(box.cx - fixture.cx) <= .012 * fixture.width &&
                            abs(box.cy - fixture.cy) <= .012 * fixture.width
                        if (box != null && fixture.expected) {
                            centerErrors += kotlin.math.hypot((box.cx - fixture.cx).toDouble(), (box.cy - fixture.cy).toDouble())
                        }
                        if (fixture.expected && localized) hits++
                        if (!fixture.expected && box != null) falseHits++
                        Log.i("CloseShapeBenchmark", "$label ${fixture.name} expected=${fixture.expected} " +
                            "localized=$localized box=$box reason=${result.reason} score=${result.score}")
                    }
                }
            }
            val ordered = samples.sorted()
            val positive = fixtures.count { it.expected }
            val meanErr = if (centerErrors.isNotEmpty()) centerErrors.average() else -1.0
            val maxErr = centerErrors.maxOrNull() ?: -1.0
            Log.i("CloseShapeBenchmark", "$label matched=$hits/$positive false=$falseHits/${fixtures.size - positive} " +
                "median_ms=${ordered[ordered.size / 2] / 1_000_000.0} " +
                "p95_ms=${ordered[(.95 * ordered.size).roundToInt() - 1] / 1_000_000.0} " +
                "max_ms=${ordered.last() / 1_000_000.0} " +
                "mean_err_px=$meanErr max_err_px=$maxErr")
            return Measurement(hits, falseHits)
        }

        try {
            val previous = benchmark("previous_shape") {
                val gray = GoButtonTemplateStore.gray(it)
                val result = PreviousGoDetailCloseShape.find(gray)
                GoDetailCloseShape.Result(result.box?.let { box ->
                    val sx = it.width.toDouble() / GoButtonMatcher.WORK_WIDTH
                    val sy = it.height.toDouble() / gray.height
                    GoButtonMatcher.Box((box.left * sx).roundToInt(), (box.top * sy).roundToInt(),
                        (box.right * sx).roundToInt(), (box.bottom * sy).roundToInt())
                }, result.score, result.reason)
            }
            val composite = benchmark("composite_shape", GoDetailCloseShape::find)
            val baseTemplateBitmap = images[0]
            val templateGray = GoButtonTemplateStore.gray(baseTemplateBitmap)
            val cropRatio = templateGray.width.toFloat() / baseTemplateBitmap.width
            val tc = (fixtures[0].cx * cropRatio).roundToInt()
            val tr = (fixtures[0].cy * cropRatio).roundToInt()
            val tw = (.12 * templateGray.width).roundToInt()
            val tPixels = FloatArray(tw * tw) { i ->
                val y = (tr - tw / 2 + i / tw).coerceIn(0, templateGray.height - 1)
                val x = (tc - tw / 2 + i % tw).coerceIn(0, templateGray.width - 1)
                templateGray.pixels[y * templateGray.width + x]
            }
            val closeTemplate = GoButtonMatcher.Template(
                GoButtonMatcher.Gray(tw, tw, tPixels), fixtures[0].y.toFloat())
            fun matchTemplate320(bitmap: Bitmap, left: Float = .28f, top: Float = .78f,
                                 right: Float = .72f, bottom: Float = 1f): GoButtonMatcher.Box? {
                val gray = GoButtonTemplateStore.gray(bitmap)
                val reg = GoButtonMatcher.Box((gray.width * left).roundToInt(),
                    (gray.height * top).roundToInt(), (gray.width * right).roundToInt(),
                    (gray.height * bottom).roundToInt())
                val found = GoButtonMatcher.detect(gray, listOf(closeTemplate), region = reg, minScore = .82f)
                    ?: GoButtonMatcher.detect(gray, listOf(closeTemplate), contrastInvariant = true, region = reg, minScore = .82f)
                val b = found?.box ?: return null
                val s = bitmap.width.toFloat() / gray.width
                return GoButtonMatcher.Box((b.left * s).roundToInt(), (b.top * s).roundToInt(),
                    (b.right * s).roundToInt(), (b.bottom * s).roundToInt())
            }
            val currentOrder = benchmark("current_order_learned_first") { bmp ->
                val tBox = matchTemplate320(bmp)
                if (tBox != null) GoDetailCloseShape.Result(tBox, 1.0, "learned")
                else GoDetailCloseShape.find(bmp)
            }
            val opencvFirst = benchmark("opencv_prioritized") { bmp ->
                val s = GoDetailCloseShape.find(bmp)
                if (s.box != null || s.reason in setOf("ambiguous", "no_cross")) s
                else matchTemplate320(bmp, .38f, .82f, .62f, .99f)?.let {
                    GoDetailCloseShape.Result(it, 1.0, "learned")
                } ?: s
            }
            assertEquals(Measurement(fixtures.count { it.expected }, 0), composite)
            assertEquals(Measurement(fixtures.count { it.expected }, 0), opencvFirst)
            assertTrue(composite.hits >= previous.hits)
            assertTrue(composite.falseHits <= previous.falseHits)
            assertTrue(opencvFirst.hits >= currentOrder.hits)
            assertTrue(opencvFirst.falseHits <= currentOrder.falseHits)
        } finally {
            images.forEach(Bitmap::recycle)
            Core.setNumThreads(threads)
        }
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
