package com.example.pokemonivreader.overlayqueue

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RegionIterator
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Computes and renders the full-workflow tap-exclusion overlay for external PiP / small windows.
 * Pure geometry and read-only visualization: never dispatches taps, captures screens, or blocks input.
 */
internal object GoPipPlacementGuide {
    data class RectBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val area: Long get() = width.toLong() * height.toLong()
        fun intersects(other: RectBox): Boolean =
            left < other.right && right > other.left && top < other.bottom && bottom > other.top
        fun toAndroidRect(): Rect = Rect(left, top, right, bottom)
    }

    enum class SmallWindowSource { ACTIVE_PIP, DEFAULT_PIP }

    data class ForbiddenZone(
        val id: String,
        val label: String,
        val rect: RectBox,
        val stageGroup: String,
    )

    data class DynamicInput(
        val firstCardNorm: DoubleArray? = null,
        val learnedYRatios: Map<GoLearningTarget, List<Float>> = emptyMap(),
    )

    data class Evaluation(
        val screenWidth: Int,
        val screenHeight: Int,
        val density: Float,
        val workArea: RectBox,
        val smallWindowWidth: Int,
        val smallWindowHeight: Int,
        val smallWindowSource: SmallWindowSource,
        val keyboardBounds: List<RectBox>,
        val assumedKeyboardZone: RectBox?,
        val activePipBounds: List<RectBox>,
        val zones: List<ForbiddenZone>,
        val safeCandidates: List<RectBox>,
        val maxFreeArea: RectBox?,
        val conflictingZones: List<String>,
    ) {
        val hasSafePlacement: Boolean get() = safeCandidates.isNotEmpty()
    }

    private data class NormZoneSpec(
        val id: String,
        val label: String,
        val stageGroup: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val learningTargets: List<GoLearningTarget> = emptyList(),
    )

    // Derived directly from GoTextInputAccessibilityService, GoWorkflowPolicy, GoButtonMatcher,
    // GoDetailCloseShape, GoCleanupScreen, GoFavoriteStar, GoBottomSearchConfirm, GoKeyboardVisual.
    private val baseSpecs = listOf(
        NormZoneSpec(
            id = "search_bar",
            label = "検索",
            stageGroup = "検索",
            left = 0.06f, top = 0.08f, right = 0.94f, bottom = 0.21f,
            learningTargets = listOf(GoLearningTarget.SEARCH),
        ),
        NormZoneSpec(
            id = "search_clear",
            label = "検索×",
            stageGroup = "検索",
            left = 0.80f, top = 0.07f, right = 1.00f, bottom = 0.25f,
            learningTargets = listOf(GoLearningTarget.SEARCH_CLEAR),
        ),
        NormZoneSpec(
            id = "cards_grid",
            label = "個体選択・一覧",
            stageGroup = "個体選択",
            left = 0.03f, top = 0.17f, right = 0.97f, bottom = 0.84f,
            learningTargets = listOf(GoLearningTarget.FIRST_CARD),
        ),
        NormZoneSpec(
            id = "nickname_pencil",
            label = "鉛筆",
            stageGroup = "名前入力",
            left = 0.44f, top = 0.24f, right = 0.88f, bottom = 0.48f,
            learningTargets = listOf(GoLearningTarget.NICKNAME),
        ),
        NormZoneSpec(
            id = "name_bar_ok",
            label = "名前バーOK",
            stageGroup = "名前確定",
            left = 0.64f, top = 0.36f, right = 0.96f, bottom = 0.64f,
        ),
        NormZoneSpec(
            id = "name_dialog_ok",
            label = "名前確定OK",
            stageGroup = "名前確定",
            left = 0.18f, top = 0.46f, right = 0.84f, bottom = 0.74f,
            learningTargets = listOf(GoLearningTarget.NAME_OK),
        ),
        NormZoneSpec(
            id = "detail_menu",
            label = "メニュー",
            stageGroup = "メニュー",
            left = 0.72f, top = 0.85f, right = 1.00f, bottom = 0.99f,
            learningTargets = listOf(GoLearningTarget.DETAIL_MENU),
        ),
        NormZoneSpec(
            id = "appraisal_button",
            label = "評価",
            stageGroup = "評価",
            left = 0.68f, top = 0.58f, right = 1.00f, bottom = 0.93f,
            learningTargets = listOf(GoLearningTarget.APPRAISAL),
        ),
        NormZoneSpec(
            id = "appraisal_dismiss",
            label = "評価閉じる",
            stageGroup = "評価",
            left = 0.30f, top = 0.86f, right = 0.70f, bottom = 0.98f,
        ),
        NormZoneSpec(
            id = "tag_menu",
            label = "TAG",
            stageGroup = "TAG",
            left = 0.48f, top = 0.28f, right = 0.98f, bottom = 0.86f,
            learningTargets = listOf(GoLearningTarget.TAG_MENU),
        ),
        NormZoneSpec(
            id = "tag_list_rows",
            label = "タグ一覧",
            stageGroup = "タグ一覧",
            left = 0.08f, top = 0.20f, right = 0.75f, bottom = 0.78f,
            learningTargets = listOf(
                GoLearningTarget.PREV,
                GoLearningTarget.SEND,
                GoLearningTarget.PENDING,
                GoLearningTarget.TALLEST,
            ),
        ),
        NormZoneSpec(
            id = "tag_done",
            label = "タグ確定",
            stageGroup = "タグ確定",
            left = 0.20f, top = 0.76f, right = 0.80f, bottom = 0.96f,
            learningTargets = listOf(GoLearningTarget.TAG_DONE),
        ),
        NormZoneSpec(
            id = "detail_close",
            label = "詳細×",
            stageGroup = "×",
            left = 0.35f, top = 0.80f, right = 0.65f, bottom = 0.99f,
            learningTargets = listOf(GoLearningTarget.DETAIL_CLOSE),
        ),
        NormZoneSpec(
            id = "select_all",
            label = "全選択",
            stageGroup = "一括整理",
            left = 0.58f, top = 0.025f, right = 1.00f, bottom = 0.15f,
            learningTargets = listOf(GoLearningTarget.SELECT_ALL),
        ),
        NormZoneSpec(
            id = "favorite_star",
            label = "お気に入り星",
            stageGroup = "一括整理",
            left = 0.78f, top = 0.01f, right = 1.00f, bottom = 0.22f,
            learningTargets = listOf(GoLearningTarget.FAVORITE_STAR),
        ),
        NormZoneSpec(
            id = "bulk_tag",
            label = "一括TAG",
            stageGroup = "一括整理",
            left = 0.05f, top = 0.72f, right = 0.95f, bottom = 0.98f,
            learningTargets = listOf(GoLearningTarget.BULK_TAG),
        ),
        NormZoneSpec(
            id = "search_bottom_ok",
            label = "下部白OK",
            stageGroup = "検索確定",
            left = 0.78f, top = 0.90f, right = 1.00f, bottom = 0.99f,
            learningTargets = listOf(GoLearningTarget.SEARCH_OK),
        ),
        NormZoneSpec(
            id = "ime_controls_right",
            label = "IME確定/閉じる",
            stageGroup = "検索確定",
            left = 0.76f, top = 0.80f, right = 1.00f, bottom = 1.00f,
            learningTargets = listOf(GoLearningTarget.IME_SEARCH, GoLearningTarget.IME_DISMISS),
        ),
        NormZoneSpec(
            id = "ime_controls_left",
            label = "ナビバー閉じる",
            stageGroup = "検索確定",
            left = 0.00f, top = 0.915f, right = 0.24f, bottom = 1.00f,
            learningTargets = listOf(GoLearningTarget.IME_DISMISS),
        ),
    )

    fun defaultSmallWindowSize(screenWidth: Int, screenHeight: Int, density: Float): Pair<Int, Int> {
        val safeW = screenWidth.coerceAtLeast(1)
        val safeH = screenHeight.coerceAtLeast(1)
        val d = density.coerceAtLeast(1f)
        val minW = (150f * d).roundToInt().coerceAtMost(safeW)
        val maxW = (240f * d).roundToInt().coerceAtMost(safeW).coerceAtLeast(minW)
        val w = (safeW * 0.45f).roundToInt().coerceIn(minW, maxW)
        val minH = (90f * d).roundToInt().coerceAtMost(safeH)
        val h = (w * 9f / 16f).roundToInt().coerceIn(minH, safeH)
        return w to h
    }

    fun evaluate(
        screenWidth: Int,
        screenHeight: Int,
        density: Float,
        safeInsets: RectBox = RectBox(0, 0, 0, 0),
        keyboardBounds: List<RectBox> = emptyList(),
        activePipBounds: List<RectBox> = emptyList(),
        dynamicInput: DynamicInput = DynamicInput(),
        smallWindowSizeOverride: Pair<Int, Int>? = null,
    ): Evaluation {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val workArea = RectBox(
            left = safeInsets.left.coerceIn(0, w - 1),
            top = safeInsets.top.coerceIn(0, h - 1),
            right = (w - safeInsets.right).coerceIn(1, w),
            bottom = (h - safeInsets.bottom).coerceIn(1, h),
        ).let { area ->
            if (area.right <= area.left || area.bottom <= area.top) RectBox(0, 0, w, h) else area
        }

        val validPips = activePipBounds.filter { it.width > 0 && it.height > 0 }
        val (smallW, smallH, source) = when {
            smallWindowSizeOverride != null -> Triple(
                smallWindowSizeOverride.first.coerceIn(1, w),
                smallWindowSizeOverride.second.coerceIn(1, h),
                SmallWindowSource.ACTIVE_PIP,
            )
            validPips.isNotEmpty() -> {
                val primary = validPips.maxBy { it.area }
                Triple(primary.width.coerceIn(1, w), primary.height.coerceIn(1, h), SmallWindowSource.ACTIVE_PIP)
            }
            else -> {
                val (dw, dh) = defaultSmallWindowSize(w, h, density)
                Triple(dw, dh, SmallWindowSource.DEFAULT_PIP)
            }
        }

        val zones = buildZones(w, h, keyboardBounds, dynamicInput)
        val validIme = keyboardBounds.filter { it.width > 0 && it.height > 0 }
        // Even when the keyboard is currently closed, search/name steps open an IME at the bottom ~42%,
        // pushing or occluding any small window placed there.
        val assumedIme = if (validIme.isEmpty()) {
            RectBox(0, (h * 0.58f).roundToInt(), w, h)
        } else null

        val blockingForSafePlacement = zones.map { it.rect } + validIme + listOfNotNull(assumedIme)
        val safeCandidates = findSafePlacements(workArea, blockingForSafePlacement, smallW, smallH)
        val maxFreeArea = findLargestFreeRect(workArea, blockingForSafePlacement)

        val conflicts = if (validPips.isEmpty()) {
            emptyList()
        } else {
            zones.filter { zone -> validPips.any { pip -> zone.rect.intersects(pip) } }
                .map { it.stageGroup }
                .distinct()
        }

        return Evaluation(
            screenWidth = w,
            screenHeight = h,
            density = density,
            workArea = workArea,
            smallWindowWidth = smallW,
            smallWindowHeight = smallH,
            smallWindowSource = source,
            keyboardBounds = validIme,
            assumedKeyboardZone = assumedIme,
            activePipBounds = validPips,
            zones = zones,
            safeCandidates = safeCandidates,
            maxFreeArea = maxFreeArea,
            conflictingZones = conflicts,
        )
    }

    private fun buildZones(
        w: Int,
        h: Int,
        keyboardBounds: List<RectBox>,
        dynamicInput: DynamicInput,
    ): List<ForbiddenZone> {
        val imeTop = keyboardBounds.filter { it.width > 0 && it.height > 0 }.minOfOrNull { it.top }
        val result = ArrayList<ForbiddenZone>(baseSpecs.size + 2)
        for (spec in baseSpecs) {
            var left = spec.left
            var top = spec.top
            var right = spec.right
            var bottom = spec.bottom

            if (spec.id == "cards_grid" && dynamicInput.firstCardNorm != null && dynamicInput.firstCardNorm.size >= 4) {
                val c = dynamicInput.firstCardNorm
                val x1 = min(c[0], c[2]).toFloat().coerceIn(0f, 1f)
                val y1 = min(c[1], c[3]).toFloat().coerceIn(0f, 1f)
                val x2 = max(c[0], c[2]).toFloat().coerceIn(0f, 1f)
                val y2 = max(c[1], c[3]).toFloat().coerceIn(0f, 1f)
                left = min(left, x1)
                top = min(top, y1)
                right = max(right, x2)
                bottom = max(bottom, y2)
            }

            for (target in spec.learningTargets) {
                val ratios = dynamicInput.learnedYRatios[target].orEmpty()
                for (yRatio in ratios) {
                    if (yRatio.isFinite() && yRatio in 0f..1f) {
                        top = min(top, (yRatio - 0.05f).coerceIn(0f, 1f))
                        bottom = max(bottom, (yRatio + 0.05f).coerceIn(0f, 1f))
                    }
                }
            }

            if (spec.id == "name_bar_ok" && imeTop != null) {
                val imeTopRatio = (imeTop.toFloat() / h).coerceIn(0.2f, 0.9f)
                top = min(top, (imeTopRatio - 0.14f).coerceAtLeast(0.20f))
                bottom = max(bottom, imeTopRatio)
            }

            val rect = RectBox(
                left = (w * left).roundToInt().coerceIn(0, w - 1),
                top = (h * top).roundToInt().coerceIn(0, h - 1),
                right = (w * right).roundToInt().coerceIn(1, w),
                bottom = (h * bottom).roundToInt().coerceIn(1, h),
            )
            if (rect.width > 0 && rect.height > 0) {
                result += ForbiddenZone(spec.id, spec.label, rect, spec.stageGroup)
            }
        }
        keyboardBounds.filter { it.width > 0 && it.height > 0 }.forEachIndexed { index, ime ->
            result += ForbiddenZone(
                id = "active_ime_$index",
                label = "キーボード",
                rect = RectBox(
                    left = ime.left.coerceIn(0, w),
                    top = ime.top.coerceIn(0, h),
                    right = ime.right.coerceIn(0, w),
                    bottom = ime.bottom.coerceIn(0, h),
                ),
                stageGroup = "キーボード",
            )
        }
        return result
    }

    internal fun findSafePlacements(
        workArea: RectBox,
        blocking: List<RectBox>,
        targetW: Int,
        targetH: Int,
        maxResults: Int = 4,
    ): List<RectBox> {
        if (targetW <= 0 || targetH <= 0 || targetW > workArea.width || targetH > workArea.height) {
            return emptyList()
        }
        val maxX = workArea.right - targetW
        val maxY = workArea.bottom - targetH
        val xs = buildSet {
            add(workArea.left)
            add(maxX)
            for (b in blocking) {
                if (b.right in workArea.left..maxX) add(b.right)
                val beforeLeft = b.left - targetW
                if (beforeLeft in workArea.left..maxX) add(beforeLeft)
            }
        }.sorted()
        val ys = buildSet {
            add(workArea.top)
            add(maxY)
            for (b in blocking) {
                if (b.bottom in workArea.top..maxY) add(b.bottom)
                val aboveTop = b.top - targetH
                if (aboveTop in workArea.top..maxY) add(aboveTop)
            }
        }.sorted()

        val found = mutableListOf<RectBox>()
        for (y in ys) {
            for (x in xs) {
                val candidate = RectBox(x, y, x + targetW, y + targetH)
                if (blocking.none { it.intersects(candidate) }) {
                    // Skip nearly identical overlapping candidates to keep distinct regions.
                    if (found.none { kotlin.math.abs(it.left - candidate.left) < targetW / 2 &&
                            kotlin.math.abs(it.top - candidate.top) < targetH / 2 }) {
                        found += candidate
                        if (found.size >= maxResults) return found
                    }
                }
            }
        }
        return found
    }

    internal fun findLargestFreeRect(workArea: RectBox, blocking: List<RectBox>): RectBox? {
        if (workArea.width <= 0 || workArea.height <= 0) return null
        val xs = (listOf(workArea.left, workArea.right) +
            blocking.flatMap { listOf(it.left, it.right) })
            .map { it.coerceIn(workArea.left, workArea.right) }
            .distinct()
            .sorted()
        val ys = (listOf(workArea.top, workArea.bottom) +
            blocking.flatMap { listOf(it.top, it.bottom) })
            .map { it.coerceIn(workArea.top, workArea.bottom) }
            .distinct()
            .sorted()
        if (xs.size < 2 || ys.size < 2) return null

        val cols = xs.size - 1
        val rows = ys.size - 1
        val free = Array(rows) { r ->
            BooleanArray(cols) { c ->
                val cell = RectBox(xs[c], ys[r], xs[c + 1], ys[r + 1])
                cell.width > 0 && cell.height > 0 && blocking.none { it.intersects(cell) }
            }
        }

        var best: RectBox? = null
        // Exact search over contiguous cell spans; grid size is <= ~45x45 so this is sub-millisecond.
        for (r1 in 0 until rows) {
            val colFree = BooleanArray(cols) { true }
            for (r2 in r1 until rows) {
                for (c in 0 until cols) {
                    if (!free[r2][c]) colFree[c] = false
                }
                var c = 0
                while (c < cols) {
                    if (!colFree[c]) {
                        c++
                        continue
                    }
                    val startC = c
                    while (c < cols && colFree[c]) c++
                    val candidate = RectBox(xs[startC], ys[r1], xs[c], ys[r2 + 1])
                    if (best == null || candidate.area > best.area) {
                        best = candidate
                    }
                }
            }
        }
        return best
    }

    fun summaryMessage(eval: Evaluation): String {
        val sizeTag = if (eval.smallWindowSource == SmallWindowSource.ACTIVE_PIP) "現在PiP" else "想定PiP"
        val sizeInfo = "${sizeTag} ${eval.smallWindowWidth}×${eval.smallWindowHeight}px"
        val imeInfo = if (eval.keyboardBounds.isNotEmpty()) "キーボード表示中" else "キーボード出現時も含めて検証"
        val conflictInfo = if (eval.conflictingZones.isNotEmpty()) {
            "・現在の小窓は ${eval.conflictingZones.joinToString(" / ")} と重なります"
        } else ""
        return if (eval.hasSafePlacement) {
            val best = eval.safeCandidates.first()
            "小窓の配置ガイド：安全な配置候補あり（${eval.safeCandidates.size}箇所・例: x=${best.left}..${best.right}, y=${best.top}..${best.bottom} / ${sizeInfo}・${imeInfo}）${conflictInfo}"
        } else {
            val maxText = eval.maxFreeArea?.let { "最大空き領域 ${it.width}×${it.height}px" } ?: "空き領域なし"
            "小窓の配置ガイド：安全な配置候補はありません（画面 ${eval.screenWidth}×${eval.screenHeight}px・${sizeInfo}・${maxText}・${imeInfo}）。自動入力中は小窓を閉じるか最小化してください${conflictInfo}"
        }
    }
}

/**
 * Transparent, non-touchable full-screen overlay drawing forbidden tap zones in translucent vermilion.
 * Does not intercept touches for GO or external PiP dragging.
 */
internal class GoPipPlacementGuideView(context: Context) : View(context) {
    private var evaluation: GoPipPlacementGuide.Evaluation? = null
    private val vermilionFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(92, 235, 76, 38)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 110, 64)
        style = Paint.Style.STROKE
        strokeWidth = 2f * context.resources.displayMetrics.density
    }
    private val safeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val d = context.resources.displayMetrics.density
        color = Color.argb(230, 56, 214, 118)
        style = Paint.Style.STROKE
        strokeWidth = 3f * d
        pathEffect = DashPathEffect(floatArrayOf(10f * d, 6f * d), 0f)
    }
    private val safeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(48, 56, 214, 118)
        style = Paint.Style.FILL
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(168, 22, 26, 34)
        style = Paint.Style.FILL
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * context.resources.displayMetrics.density
    }
    private val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 24, 28, 36)
        style = Paint.Style.FILL
    }
    private val bannerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * context.resources.displayMetrics.density
    }
    private val bannerSubText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 196, 170)
        textSize = 11f * context.resources.displayMetrics.density
    }
    private val unionRegion = Region()
    private val drawRect = Rect()
    private val rectF = RectF()

    fun update(eval: GoPipPlacementGuide.Evaluation) {
        evaluation = eval
        contentDescription = GoPipPlacementGuide.summaryMessage(eval)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val eval = evaluation ?: return
        val d = resources.displayMetrics.density

        // Compute non-overlapping union so translucent vermilion stays uniform and GO remains visible.
        unionRegion.setEmpty()
        for (zone in eval.zones) {
            unionRegion.op(zone.rect.toAndroidRect(), Region.Op.UNION)
        }
        val iterator = RegionIterator(unionRegion)
        while (iterator.next(drawRect)) {
            canvas.drawRect(drawRect, vermilionFill)
        }

        // Draw crisp boundaries and representative stage tags without cluttering every sub-box.
        val labeledPositions = mutableListOf<RectF>()
        val representativeIds = setOf(
            "search_bar", "cards_grid", "nickname_pencil", "name_dialog_ok",
            "tag_menu", "tag_list_rows", "tag_done", "detail_close", "detail_menu",
            "select_all", "bulk_tag", "favorite_star", "search_bottom_ok",
        )
        for (zone in eval.zones) {
            val r = zone.rect
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), borderPaint)
            if (zone.id !in representativeIds) continue
            val textW = labelText.measureText(zone.label)
            val padX = 5f * d
            val boxW = textW + padX * 2f
            val boxH = 18f * d
            val lx = (r.left + 4f * d).coerceAtMost((eval.screenWidth - boxW - 4f * d).coerceAtLeast(0f))
            val ly = (r.top + 4f * d).coerceAtMost((eval.screenHeight - boxH - 4f * d).coerceAtLeast(0f))
            val tagBox = RectF(lx, ly, lx + boxW, ly + boxH)
            if (labeledPositions.none { RectF.intersects(it, tagBox) }) {
                labeledPositions += tagBox
                canvas.drawRoundRect(tagBox, 4f * d, 4f * d, labelBg)
                canvas.drawText(zone.label, tagBox.left + padX, tagBox.bottom - 5f * d, labelText)
            }
        }

        for (candidate in eval.safeCandidates) {
            rectF.set(candidate.left.toFloat(), candidate.top.toFloat(),
                candidate.right.toFloat(), candidate.bottom.toFloat())
            canvas.drawRect(rectF, safeFill)
            canvas.drawRect(rectF, safeStroke)
        }

        val pad = 8f * d
        val line1 = if (eval.hasSafePlacement) {
            "小窓配置ガイド：安全な候補あり（緑枠）"
        } else {
            "小窓配置ガイド：安全な配置候補なし"
        }
        val maxText = eval.maxFreeArea?.let { "最大空き ${it.width}×${it.height}px" } ?: "空きなし"
        val line2 = "小窓 ${eval.smallWindowWidth}×${eval.smallWindowHeight}px / $maxText" +
            if (eval.conflictingZones.isNotEmpty()) " / 干渉: ${eval.conflictingZones.joinToString("・")}" else ""
        val bannerW = max(bannerText.measureText(line1), bannerSubText.measureText(line2)) + pad * 2f
        val left = ((eval.screenWidth - bannerW) / 2f).coerceAtLeast(pad)
        val top = (eval.workArea.top + 4f * d).coerceAtLeast(4f * d)
        val bannerRect = RectF(left, top, min(eval.screenWidth - pad, left + bannerW), top + 40f * d)
        canvas.drawRoundRect(bannerRect, 8f * d, 8f * d, bannerBg)
        canvas.drawText(line1, bannerRect.left + pad, bannerRect.top + 16f * d, bannerText)
        canvas.drawText(line2, bannerRect.left + pad, bannerRect.top + 33f * d, bannerSubText)
    }
}
