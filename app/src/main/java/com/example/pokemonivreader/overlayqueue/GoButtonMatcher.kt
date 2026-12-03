package com.example.pokemonivreader.overlayqueue

import kotlin.math.*

/** Local exemplar matching, not a trained neural network. Coordinates are never memorized as taps. */
internal object GoButtonMatcher {
    const val WORK_WIDTH = 320
    const val MAX_TEMPLATE_WIDTH = 72
    const val MAX_TEMPLATE_HEIGHT = 48
    data class Gray(val width: Int, val height: Int, val pixels: FloatArray)
    data class Template(val image: Gray, val yRatio: Float)
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val cx get() = (left + right) / 2f
        val cy get() = (top + bottom) / 2f
        fun intersects(b: Box) = left < b.right && right > b.left && top < b.bottom && bottom > b.top
    }
    data class Match(val box: Box, val score: Float)

    class PencilDiagnostics {
        var templateCount: Int? = null
        var validTemplateCount: Int? = null
        var hintRegion: Box? = null
        private var normalBounds: Box? = null
        private var contrastBounds: Box? = null
        var candidateCount = 0
        var bestScore: Float? = null
        var nextScore: Float? = null
        var bestScoredPosition = -1f
        var reason = "not_started"

        fun searched(contrast: Boolean, bounds: Box) {
            val previous = if (contrast) contrastBounds else normalBounds
            val combined = previous?.let {
                Box(minOf(it.left, bounds.left), minOf(it.top, bounds.top),
                    maxOf(it.right, bounds.right), maxOf(it.bottom, bounds.bottom))
            } ?: bounds
            if (contrast) contrastBounds = combined else normalBounds = combined
        }

        fun evidence(): String {
            fun Box?.coordinates() = this?.let { "${it.left},${it.top}..${it.right},${it.bottom}" } ?: "none"
            return "templates=${templateCount ?: "unknown"} validTemplates=${validTemplateCount ?: "unknown"}" +
                " normalBounds=${normalBounds.coordinates()} contrastBounds=${contrastBounds.coordinates()}" +
                " hintBounds=${hintRegion.coordinates()} candidates=$candidateCount" +
                " best=${bestScore ?: bestScoredPosition.takeIf { it > -1f } ?: "none"}" +
                " nextDistinct=${nextScore ?: "none"} matcherReason=$reason"
        }
    }

    fun resize(image: Gray, w: Int, h: Int): Gray {
        val pixels = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = ((x + .5f) * image.width / w - .5f).coerceIn(0f, image.width - 1f)
            val sy = ((y + .5f) * image.height / h - .5f).coerceIn(0f, image.height - 1f)
            val x0 = sx.toInt(); val y0 = sy.toInt()
            val x1 = min(x0 + 1, image.width - 1); val y1 = min(y0 + 1, image.height - 1)
            val dx = sx - x0; val dy = sy - y0
            pixels[y * w + x] = (image.pixels[y0 * image.width + x0] * (1 - dx) +
                image.pixels[y0 * image.width + x1] * dx) * (1 - dy) +
                (image.pixels[y1 * image.width + x0] * (1 - dx) + image.pixels[y1 * image.width + x1] * dx) * dy
        }
        return Gray(w, h, pixels)
    }

    fun valid(template: Template): Boolean {
        val g = template.image
        if (g.width !in 12..MAX_TEMPLATE_WIDTH || g.height !in 12..MAX_TEMPLATE_HEIGHT || g.pixels.size != g.width * g.height ||
            !template.yRatio.isFinite() || template.yRatio !in .04f.. .999f ||
            g.pixels.any { !it.isFinite() || it !in 0f..255f }) return false
        val mean = g.pixels.average()
        return g.pixels.sumOf { (it - mean).pow(2) } / g.pixels.size >= 16.0
    }

    /** All coordinates, including exclusions, use a 320px wide portrait image. */
    fun detectPencil(
        image: Gray, templates: List<Template>, name: Box?,
        diagnostics: PencilDiagnostics? = null, expired: () -> Boolean,
    ): Match? {
        diagnostics?.templateCount = templates.size
        if (templates.isEmpty()) {
            diagnostics?.validTemplateCount = 0
            diagnostics?.reason = "no_templates"
            return null
        }
        if (expired()) {
            diagnostics?.reason = "scan_interrupted"
            return null
        }
        if (image.width != WORK_WIDTH || image.height !in 400..900) {
            diagnostics?.reason = "unsupported_image_size"
            return null
        }
        val region = name?.let {
            // The pencil is normally immediately to the right of the OCR name row.
            Box((it.right - 12).coerceAtLeast(0), it.cy.toInt() - 40,
                (it.right + 92).coerceAtMost(image.width), it.cy.toInt() + 40)
        }
        diagnostics?.hintRegion = region
        val candidates = ArrayList<Match>()
        val complete = scan(image, templates, emptyList(), false, region, region != null, .88f, candidates,
            pencil = true, diagnostics = diagnostics, expired = expired) &&
            // Check for competing shapes even when the preferred region has a match.
            scan(image, templates, emptyList(), true, null, false, .82f, candidates,
                pencil = true, extraRegion = region, diagnostics = diagnostics, expired = expired)
        val match = if (complete || diagnostics != null) uniqueMatch(candidates, .82f, diagnostics) { box ->
            name != null && box.cx - name.right in 0f..58f &&
                abs(box.cy - name.cy) <= maxOf(8f, (name.bottom - name.top) * .65f)
        } else null
        if (!complete) diagnostics?.reason = "scan_interrupted"
        return match.takeIf { complete }
    }

    fun detect(image: Gray, templates: List<Template>, excluded: List<Box> = emptyList(),
        contrastInvariant: Boolean = false, region: Box? = null, dense: Boolean = false,
        minScore: Float = .88f): Match? {
        val candidates = ArrayList<Match>()
        if (!scan(image, templates, excluded, contrastInvariant, region, dense, minScore, candidates)) return null
        return uniqueMatch(candidates, minScore)
    }

    private fun scan(
        image: Gray, templates: List<Template>, excluded: List<Box>, contrastInvariant: Boolean,
        region: Box?, dense: Boolean, minScore: Float, candidates: MutableList<Match>,
        pencil: Boolean = false, extraRegion: Box? = null, diagnostics: PencilDiagnostics? = null,
        expired: () -> Boolean = { false },
    ): Boolean {
        if (templates.isEmpty() || expired()) return false
        if (image.width != WORK_WIDTH || image.height !in 400..900) return false
        val stride = image.width + 1
        val sums = DoubleArray(stride * (image.height + 1))
        val squares = DoubleArray(sums.size)
        for (y in 0 until image.height) {
            var sum = 0.0; var square = 0.0
            for (x in 0 until image.width) {
                val v = image.pixels[y * image.width + x].toDouble()
                sum += v; square += v * v
                val i = (y + 1) * stride + x + 1
                sums[i] = sums[i - stride] + sum; squares[i] = squares[i - stride] + square
            }
        }
        fun area(a: DoubleArray, x: Int, y: Int, w: Int, h: Int) =
            a[(y + h) * stride + x + w] - a[y * stride + x + w] - a[(y + h) * stride + x] + a[y * stride + x]
        val scales = when {
            contrastInvariant -> listOf(.6f,.75f,.9f,1f,1.15f,1.35f,1.6f)
            pencil && region != null -> listOf(.85f, .9f, .95f, 1f, 1.05f, 1.1f, 1.15f)
            pencil -> listOf(.9f,1f,1.1f)
            else -> listOf(.8f,.9f,1f,1.1f,1.2f)
        }
        val usableTemplates = templates.filter(::valid).take(GoButtonTemplateStore.MAX_SAMPLES + 2)
        diagnostics?.validTemplateCount = usableTemplates.size
        for (template in usableTemplates) for (scale in scales) {
            if (Thread.currentThread().isInterrupted || expired()) return false
            val w = (template.image.width * scale).roundToInt(); val h = (template.image.height * scale).roundToInt()
            val t = resize(template.image, w, h)
            val mean = t.pixels.average(); val centered = DoubleArray(w * h) { t.pixels[it] - mean }
            val energy = centered.sumOf { it * it }
            if (energy < 1) continue
            val minX = maxOf(0, region?.left ?: 0)
            val maxX = minOf(image.width, region?.right ?: image.width) - w
            val halfBand = if (pencil && !contrastInvariant) .045f else .12f
            val learnedMinY = ((template.yRatio - halfBand) * image.height).toInt().coerceIn(0, image.height - h)
            val learnedMaxY = ((template.yRatio + halfBand) * image.height).toInt().coerceIn(learnedMinY, image.height - h)
            val minY = region?.top?.coerceAtLeast(0)
                ?: minOf(learnedMinY, extraRegion?.top?.coerceAtLeast(0) ?: learnedMinY)
            val maxY = region?.let { minOf(it.bottom, image.height) - h }
                ?: maxOf(learnedMaxY, extraRegion?.let { minOf(it.bottom, image.height) - h } ?: learnedMaxY)
            if (minX <= maxX && minY <= maxY)
                diagnostics?.searched(contrastInvariant, Box(minX, minY, maxX + w, maxY + h))
            fun score(x: Int, y: Int): Float {
                if (x !in minX..maxX || y !in minY..maxY) return -1f
                if (extraRegion != null && y !in learnedMinY..learnedMaxY &&
                    (x < extraRegion.left || x + w > extraRegion.right || y < extraRegion.top ||
                        y + h > extraRegion.bottom)) return -1f
                if (excluded.isNotEmpty() && excluded.any { it.intersects(Box(x, y, x + w, y + h)) }) return -1f
                val sum = area(sums, x, y, w, h); val n = w * h
                if (!contrastInvariant && abs(sum / n - mean) > 30) return -1f
                val variance = area(squares, x, y, w, h) - sum * sum / n
                if (contrastInvariant) {
                    if (variance < maxOf(4.0*n,energy*.04)) return -1f
                } else if (variance < energy * .35 || variance > energy * 2.8) return -1f
                var dot = 0.0
                for (dy in 0 until h) for (dx in 0 until w)
                    dot += centered[dy * w + dx] * image.pixels[(y + dy) * image.width + x + dx]
                return (dot / sqrt(variance * energy)).toFloat()
            }
            val scanStep = if (dense) 1 else 2
            val seedFloor = minOf(.72f, minScore - .10f)
            val candidateFloor = minOf(.80f, minScore - .04f)
            for (y in minY..maxY step scanStep) {
                if (pencil && expired()) return false
                for (x in minX..maxX step scanStep) {
                    val seed = score(x, y)
                    if (diagnostics != null && seed > diagnostics.bestScoredPosition)
                        diagnostics.bestScoredPosition = seed
                    if (seed < seedFloor) continue
                    var best = Match(Box(x, y, x + w, y + h), -1f)
                    for (dy in -1..1) for (dx in -1..1) {
                        val score = score(x + dx, y + dy)
                        if (score > best.score)
                            best = Match(Box(x + dx, y + dy, x + dx + w, y + dy + h), score)
                    }
                    if (diagnostics != null && best.score > diagnostics.bestScoredPosition)
                        diagnostics.bestScoredPosition = best.score
                    if (best.score >= candidateFloor) candidates.add(best)
                }
            }
        }
        return !expired()
    }

    private fun uniqueMatch(
        candidates: List<Match>, minScore: Float, diagnostics: PencilDiagnostics? = null,
        byName: (Box) -> Boolean = { false },
    ): Match? {
        val best = candidates.maxByOrNull { it.score }
        diagnostics?.candidateCount = candidates.size
        diagnostics?.bestScore = best?.score
        if (best == null) {
            diagnostics?.reason = when {
                diagnostics?.validTemplateCount == 0 -> "no_valid_templates"
                diagnostics?.bestScoredPosition == -1f -> "no_scored_positions"
                else -> "below_candidate_threshold"
            }
            return null
        }
        val acceptedByName = best.score < minScore && best.score >= .81f && byName(best.box)
        val accepted = best.score >= minScore || acceptedByName
        if (!accepted && diagnostics == null) return null
        // Nearby positions/scales are one button. Two distinct plausible buttons mean no tap.
        val competitor = candidates.asSequence().filter {
            abs(it.box.cx - best.box.cx) > (best.box.right - best.box.left) ||
                abs(it.box.cy - best.box.cy) > (best.box.bottom - best.box.top)
        }.maxOfOrNull { it.score }
        diagnostics?.nextScore = competitor
        val unique = competitor == null || best.score - competitor >= .06f
        diagnostics?.reason = when {
            !accepted -> "below_acceptance_threshold"
            !unique -> "competing_candidate"
            acceptedByName -> "matched_by_name_row"
            else -> "matched"
        }
        return best.takeIf { accepted && unique }
    }
}
