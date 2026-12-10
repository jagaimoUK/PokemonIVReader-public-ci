package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.*
import org.junit.Test

class GoFavoriteStarTest {
    private val width = GoButtonMatcher.WORK_WIDTH
    private val height = 710
    private val yellow = 0xfff9d345.toInt()
    private val gray = 0xffbdbdbd.toInt()

    private fun star(pixels: IntArray, left: Int, top: Int, color: Int) {
        val points = listOf(12 to 0, 15 to 8, 24 to 9, 17 to 15, 20 to 24,
            12 to 19, 4 to 24, 7 to 15, 0 to 9, 9 to 8)
        for (y in 0 until 24) for (x in 0 until 24) {
            var inside = false
            for (index in points.indices) {
                val (ax, ay) = points[index]
                val (bx, by) = points[(index + 1) % points.size]
                if ((ay > y) != (by > y) && x < ax + (y - ay) * (bx - ax).toFloat() / (by - ay))
                    inside = !inside
            }
            if (inside) pixels[(top + y) * width + left + x] = color
        }
    }

    @Test fun acceptsOnlyAUniqueYellowStarInTheControlArea() {
        val pixels = IntArray(width * height)
        star(pixels, 280, 72, yellow)
        star(pixels, 42, 72, yellow)
        val found = GoFavoriteStar.find(pixels, width, height)
        assertNotNull(found)
        assertEquals(292f, found!!.cx.toFloat(), 2f)
        assertTrue(GoFavoriteStar.hasYellow(pixels, width, height, found))

        star(pixels, 253, 113, yellow)
        assertNull(GoFavoriteStar.find(pixels, width, height))
    }

    @Test fun saturatedStarIsRecognizedOverWarmAnimatedBackground() {
        // The former broad "yellow" mask merged a sepia background into one giant
        // component and lost the star. Use no real user screenshots in tests.
        val sepia = 0xffe4bc88.toInt()
        val pixels = IntArray(width * height) { sepia }
        assertNull(GoFavoriteStar.find(pixels, width, height))
        star(pixels, 276, 42, yellow)
        val found = GoFavoriteStar.find(pixels, width, height)
        assertNotNull(found)
        assertTrue(GoFavoriteStar.hasYellow(pixels, width, height, found!!))
    }

    @Test fun grayStarAndYellowSquareDoNotIdentifyFavoriteControl() {
        val pixels = IntArray(width * height)
        star(pixels, 280, 72, gray)
        for (y in 108..128) for (x in 280..300) pixels[y * width + x] = yellow
        assertNull(GoFavoriteStar.find(pixels, width, height))
        assertFalse(GoFavoriteStar.hasYellow(pixels, width, height, GoWorkflowPolicy.Box(280, 72, 304, 96)))
    }
    @Test fun onlyVisibleOutlineProvesOff() {
        val pixels = IntArray(width * height) { 0xff5e8e80.toInt() }
        val white = 0xfff6f6f6.toInt()
        val shape = pixels.copyOf()
        star(shape, 280, 72, white)
        assertNull(GoFavoriteStar.findOutline(shape, width, height))
        for (y in 72..95) for (x in 280..303) {
            val i = y * width + x
            if (shape[i] == white && (-2..2).any { distance ->
                    shape[i + distance] != white || shape[i + distance * width] != white
                }) pixels[i] = white
        }
        assertNull(GoFavoriteStar.find(pixels, width, height))
        val outline = GoFavoriteStar.findOutline(pixels, width, height)
        assertNotNull(outline)
        assertEquals(292f, outline!!.cx.toFloat(), 2f)
    }

    @Test fun recognizesAntiAliasedThinOutlineOverFairyTintAndRejectsCameraLens() {
        val fairyPurple = 0xff704890.toInt()
        val tintedOutline = 0xffd2bad8.toInt() // min=186, chromaDiff=32 (simulates downscaled outline)
        val dimOutline = 0xff9a96a6.toInt()
        val pixels = IntArray(width * height) { fairyPurple }
        val shape = pixels.copyOf()
        star(shape, 278, 43, tintedOutline)
        for (y in 43..66) for (x in 278..301) {
            val i = y * width + x
            if (shape[i] == tintedOutline && (-1..1).any { d ->
                    shape[i + d] != tintedOutline || shape[i + d * width] != tintedOutline
                }) pixels[i] = tintedOutline
        }
        // Small circular white distractor (e.g., 10x10 camera lens below the star).
        for (y in 91..100) for (x in 284..293) {
            val dx = x - 288.5
            val dy = y - 95.5
            val dist = kotlin.math.hypot(dx, dy)
            if (dist in 3.0..4.5) pixels[y * width + x] = 0xfff0f0f0.toInt()
        }
        assertNull(GoFavoriteStar.find(pixels, width, height))
        val outline = GoFavoriteStar.findOutline(pixels, width, height)
        assertNotNull(outline)
        assertEquals(290f, outline!!.cx.toFloat(), 2f)
        assertEquals(55f, outline.cy.toFloat(), 2f)

        // Contrast fallback inside the previously tapped box detects dimmed unfavorited outline, never yellow.
        val dimPixels = IntArray(width * height) { 0xff453260.toInt() }
        for (y in 43..66) for (x in 278..301) {
            val i = y * width + x
            if (shape[i] == tintedOutline && (-1..1).any { d ->
                    shape[i + d] != tintedOutline || shape[i + d * width] != tintedOutline
                }) dimPixels[i] = dimOutline
        }
        val expectedBox = GoWorkflowPolicy.Box(278, 43, 302, 67)
        assertNotNull(GoFavoriteStar.verifyOutlineAt(dimPixels, width, height, expectedBox))
        // Translucent water bubble / glare touching the top-right corner of expectedBox still verifies outline.
        val bubblePixels = dimPixels.copyOf()
        for (y in 41..50) for (x in 295..303) bubblePixels[y * width + x] = 0xffd0ecf4.toInt()
        assertNotNull(GoFavoriteStar.verifyOutlineAt(bubblePixels, width, height, expectedBox))
        // A bubble alone without a star outline never falsely verifies OFF.
        val bubbleOnly = IntArray(width * height) { 0xff453260.toInt() }
        for (y in 41..50) for (x in 295..303) bubbleOnly[y * width + x] = 0xffd0ecf4.toInt()
        assertNull(GoFavoriteStar.verifyOutlineAt(bubbleOnly, width, height, expectedBox))
        star(dimPixels, 278, 43, yellow)
        assertNull(GoFavoriteStar.verifyOutlineAt(dimPixels, width, height, expectedBox))
    }
}
