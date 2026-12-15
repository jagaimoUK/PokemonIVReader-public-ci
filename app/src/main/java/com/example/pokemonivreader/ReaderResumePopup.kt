package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Compact overlay shown when auto/box scan pauses or stops,
 * guiding the user with a 3-column BOX minimap, optional on-device reference screenshot, and resume actions.
 */
internal class ReaderResumePopup(
    private val context: Context,
    private val purifiedEvaluation: BoxPurifiedEvaluationSetting? = null,
    private val boxPreviewResults: (() -> BoxPurificationPreviewSession.Snapshot?)? = null,
    private val sendBoxPreview: ((isStillRequested: () -> Boolean, report: (String) -> Unit) -> Unit)? = null,
) {
    private enum class FloatingSize { STANDARD, EXPANDED }
    private enum class BoxSettingsPage { ROOT, DISPLAY, COLLECTION, LOGS, EVALUATION, PREVIEW_RESULTS }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    @Volatile private var root: View? = null
    private var rootParams: WindowManager.LayoutParams? = null
    @Volatile private var mapRoot: View? = null
    private var mapParams: WindowManager.LayoutParams? = null
    private var slotActionDialog: AlertDialog? = null
    private var cpInput: AlertDialog? = null
    private var referenceDialog: AlertDialog? = null
    private var boxSettingsDialog: AlertDialog? = null
    private val help = ReaderActionHelp(context)
    private var floatingSize = FloatingSize.STANDARD
    private var mapExpanded = true
    private var floatingOrigin: Pair<Int, Int>? = null
    private var mapOrigin: Pair<Int, Int>? = null
    private var mapScrollY: Int = 0
    private var lastFocusRow: Int? = null

    val isShowing: Boolean get() = root != null || mapRoot != null

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    private fun rounded(color: Int, radiusDp: Int = 14) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun cellBackground(fillColor: Int, strokeColor: Int, strokeDp: Int = 1, radiusDp: Int = 8) =
        GradientDrawable().apply {
            setColor(fillColor)
            setStroke(dp(strokeDp), strokeColor)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun wrappedText(
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        initialText: String = "",
    ) = TextView(context).apply {
        text = initialText
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
    }

    private fun roundedButton(
        label: String,
        color: Int,
        description: String? = null,
        sizeSp: Float = 12f,
        bold: Boolean = false,
        enabled: Boolean = true,
        minHeightDp: Int = 40,
        onClick: () -> Unit,
    ) = TextView(context).apply {
        text = label
        textSize = sizeSp
        gravity = Gravity.CENTER
        minHeight = dp(minHeightDp)
        setPadding(dp(8), dp(5), dp(8), dp(5))
        setTextColor(Color.WHITE)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
        background = rounded(color, 12)
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.45f
        setOnClickListener { if (isEnabled) onClick() }
        if (!description.isNullOrBlank()) {
            help.attachLongPress(this, description)
        }
    }

    fun showBoxResume(
        state: BoxReverseCheckpoint.State,
        stopReasonText: String,
        stopLog: String? = null,
        cpReport: String? = null,
        onOpenLogs: (() -> Unit)? = null,
        onResume: (BoxReverseCheckpoint.State) -> Unit,
        onSkip: (() -> BoxReverseCheckpoint.State?)? = null,
        onReset: (() -> Unit)? = null,
        onRestart: (() -> Unit)? = null,
    ) {
        if (!Settings.canDrawOverlays(context)) return
        dismiss()
        var currentState = state
        val titleView = wrappedText(13f, Color.WHITE, bold = true)
        val guideView = wrappedText(12f, Color.rgb(214, 232, 222))
        lateinit var skipBtn: TextView
        fun bind(s: BoxReverseCheckpoint.State) {
            currentState = s
            titleView.text = "ボックス読取 停止（${s.progressSummary()}）"
            val hint = s.nextResumeHint()?.let { "\n$it" } ?: ""
            guideView.text = if (s.collectingCps) {
                "Pokémon GOで同じボックス一覧を表示してください。取得済みCPから再開します。\n$stopReasonText"
            } else {
                "次は ${s.nextTargetLabel()}$hint\nPokémon GOでその個体の詳細か評価画面を開いて再開してください。\n$stopReasonText"
            }
            skipBtn.visibility = if (onSkip != null && !s.collectingCps && s.cpIndex > 0) View.VISIBLE else View.GONE
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.argb(238, 34, 49, 42), 16)
        }
        container.addView(titleView)
        container.addView(guideView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val resumeBtn = TextView(context).apply {
            text = if (state.collectingCps) "CP収集を再開" else "この個体から再開"
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = rounded(Color.rgb(46, 139, 87), 12)
            setOnClickListener {
                dismiss()
                onResume(currentState)
            }
        }
        skipBtn = TextView(context).apply {
            text = "スキップ"
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setTextColor(Color.rgb(232, 242, 233))
            background = rounded(Color.rgb(73, 99, 86), 12)
            setOnClickListener {
                val next = onSkip?.invoke()
                if (next != null) bind(next) else dismiss()
            }
        }
        val closeBtn = TextView(context).apply {
            text = "閉じる"
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setTextColor(Color.rgb(200, 214, 206))
            background = rounded(Color.rgb(58, 76, 68), 12)
            setOnClickListener { dismiss() }
        }
        actions.addView(resumeBtn, LinearLayout.LayoutParams(0, -2, 1.4f))
        actions.addView(skipBtn, LinearLayout.LayoutParams(0, -2, 0.9f).apply { marginStart = dp(6) })
        actions.addView(closeBtn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        container.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val secondaryActions = LinearLayout(context)
        if (onRestart != null) {
            secondaryActions.addView(
                roundedButton(
                    label = "最初から読み直す",
                    color = Color.rgb(66, 98, 128),
                    description = "現在のCPリストを退避して、最初からボックスCPを読み直します。",
                    onClick = { dismiss(); onRestart() },
                ),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
        }
        if (onReset != null || !stopLog.isNullOrBlank() || !cpReport.isNullOrBlank() ||
            onOpenLogs != null || purifiedEvaluation != null
        ) {
            secondaryActions.addView(
                boxSettingsButton {
                    showBoxSettings(
                        reset = onReset?.let { reset -> { dismiss(); reset() } },
                        stopLog = stopLog,
                        cpReport = cpReport,
                        openLogs = onOpenLogs?.let { open -> { dismiss(); open() } },
                    )
                },
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (secondaryActions.childCount > 0) marginStart = dp(6)
                },
            )
        }
        if (secondaryActions.childCount > 0) {
            container.addView(secondaryActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }

        bind(state)
        attachBottom(container)
    }

    fun showBoxCpGaps(
        review: BoxReverseAutoScan.BoxCpReview,
        onDecision: (BoxReverseAutoScan.BoxCpDecision) -> Unit,
    ): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        val missingIndices = review.missing.map { it.index }
        val selectedFocus = review.focusIndex
            ?: missingIndices.lastOrNull()
            ?: (review.collectedCps.lastIndex.takeIf { it >= 0 })

        fun renderCurrent() {
            dismissWindowOnly()
            val metrics = context.resources.displayMetrics
            val screenW = metrics.widthPixels.coerceAtLeast(dp(200))
            val screenH = metrics.heightPixels.coerceAtLeast(dp(240))
            val margin = dp(8)

            // 1. Separated Action Bar Window (root)
            val actionWidth = when (floatingSize) {
                FloatingSize.STANDARD -> dp(288)
                FloatingSize.EXPANDED -> dp(356)
            }.coerceAtMost((screenW - dp(16)).coerceAtLeast(dp(180)))

            val actionContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val pad = dp(10)
                setPadding(pad, pad, pad, pad)
                background = rounded(Color.argb(245, 34, 49, 42), 16)
            }

            val actionHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val actionDrag = wrappedText(12f, Color.rgb(176, 206, 190), bold = true, initialText = "⋮⋮ ").apply {
                setPadding(dp(2), dp(2), dp(4), dp(2))
            }
            val titleText = review.title ?: "ボックスCP未認識 ${review.missing.size}件"
            val titleView = wrappedText(
                sizeSp = if (floatingSize == FloatingSize.EXPANDED) 13.5f else 12.5f,
                color = Color.WHITE,
                bold = true,
                initialText = titleText,
            )
            actionHeader.addView(actionDrag)
            actionHeader.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

            if (review.collectedCps.isNotEmpty()) {
                actionHeader.addView(
                    roundedButton(
                        label = if (mapExpanded) "マップ隠す" else "マップ表示",
                        color = Color.rgb(66, 98, 128),
                        description = "未認識一括マップの表示と非表示を切り替えます。",
                        sizeSp = 11f,
                        minHeightDp = 30,
                        onClick = {
                            mapExpanded = !mapExpanded
                            renderCurrent()
                        },
                    ),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                )
            }
            actionContainer.addView(actionHeader)

            val total = review.collectedCps.size
            if (total > 0) {
                val excludedCount = review.excludedSlots.count { it in review.collectedCps.indices }
                val activeTotal = (total - excludedCount).coerceAtLeast(0)
                val summary = buildString {
                    append("保存 ${review.savedCount}/$activeTotal  未認識 ${review.missing.size}件")
                    if (excludedCount > 0) append("  ×除外 ${excludedCount}件")
                }
                actionContainer.addView(
                    wrappedText(11f, Color.rgb(214, 232, 222), initialText = summary),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
                )
            } else if (review.missing.isNotEmpty()) {
                actionContainer.addView(
                    wrappedText(
                        sizeSp = 12f,
                        color = Color.WHITE,
                        initialText = review.missing.joinToString("\n") { it.label },
                    ),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
                )
            }

            review.message?.takeIf { it.isNotBlank() }?.let { message ->
                actionContainer.addView(
                    wrappedText(
                        sizeSp = if (floatingSize == FloatingSize.EXPANDED) 12f else 11f,
                        color = Color.rgb(214, 232, 222),
                        initialText = message,
                    ),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
                )
            }

            fun addAction(
                row: LinearLayout,
                label: String,
                description: String,
                color: Int,
                enabled: Boolean = true,
                marginStartDp: Int = 0,
                run: () -> Unit,
            ) {
                row.addView(
                    roundedButton(
                        label = label,
                        color = color,
                        description = description,
                        sizeSp = if (floatingSize == FloatingSize.EXPANDED) 12f else 11f,
                        enabled = enabled,
                        minHeightDp = if (floatingSize == FloatingSize.EXPANDED) 40 else 36,
                        onClick = run,
                    ),
                    LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (marginStartDp > 0) marginStart = dp(marginStartDp)
                    },
                )
            }

            val primary = LinearLayout(context)
            val secondary = LinearLayout(context)
            val footer = LinearLayout(context)

            addAction(
                primary,
                "この画面を再読み取り",
                "Pokémon GOに表示されている一覧から未認識のCPを補います。",
                Color.rgb(46, 139, 87),
            ) {
                onDecision(BoxReverseAutoScan.BoxCpDecision.Recollect)
            }
            addAction(
                primary,
                "個体値へ",
                "表示中のBOXから個体値読み取りを始めます。",
                if (review.missing.isEmpty()) Color.rgb(46, 139, 87) else Color.rgb(73, 99, 86),
                marginStartDp = 6,
            ) {
                onDecision(BoxReverseAutoScan.BoxCpDecision.StartIv)
            }

            addAction(
                secondary,
                "操作を続ける",
                "取得済みCPを保持して、確認済みの位置からCP収集を再開します。",
                Color.rgb(66, 98, 128),
                review.canContinueCollection,
            ) {
                onDecision(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
            }
            val editableIndices = review.collectedCps.indices.filter { it !in review.readSlots }
            addAction(
                secondary,
                "CP手入力",
                "未認識枠や誤認識したCPを手入力で補完・修正します。",
                Color.rgb(88, 114, 148),
                review.missing.isNotEmpty() || editableIndices.isNotEmpty(),
                marginStartDp = 6,
            ) {
                val inputSlots = if (review.missing.isNotEmpty()) {
                    review.missing
                } else {
                    editableIndices.map { idx ->
                        val cpNote = review.collectedCps[idx]?.let { " (現在 CP$it)" }.orEmpty()
                        BoxReverseAutoScan.MissingCp(
                            idx,
                            "${BoxReverseCheckpoint.missingCpPosition(review.collectedCps, idx)}$cpNote",
                        )
                    }
                }
                val preferred = selectedFocus?.takeIf { idx -> inputSlots.any { it.index == idx } }
                    ?: inputSlots.lastOrNull()?.index
                showCpInput(
                    inputSlots,
                    preferred,
                    onDecision,
                    initialCp = preferred?.let { review.collectedCps.getOrNull(it) },
                    isExistingEdit = { idx -> review.collectedCps.getOrNull(idx) != null },
                )
            }

            if (review.collectedCps.isNotEmpty()) {
                addAction(
                    footer,
                    "最初から読み直す",
                    "現在のCPリストを退避して消去し、最初からボックスCPを読み直します。",
                    Color.rgb(66, 98, 128),
                ) {
                    onDecision(BoxReverseAutoScan.BoxCpDecision.RestartFromBeginning)
                }
            }
            footer.addView(
                boxSettingsButton {
                    showBoxSettings(
                        resize = {
                            floatingSize = if (floatingSize == FloatingSize.STANDARD) {
                                FloatingSize.EXPANDED
                            } else FloatingSize.STANDARD
                            renderCurrent()
                        },
                        reset = { onDecision(BoxReverseAutoScan.BoxCpDecision.Reset) },
                        openLogs = review.onOpenLogs,
                        stopLog = if (review.onOpenLogs == null) review.diagnosticLog else null,
                        logClipboardLabel = "BOX診断ログ",
                    )
                },
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (footer.childCount > 0) marginStart = dp(6)
                },
            )

            actionContainer.addView(primary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            actionContainer.addView(secondary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
            actionContainer.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })

            val actionAvailableH = (screenH - dp(72)).coerceAtLeast(dp(120))
            actionContainer.measure(
                View.MeasureSpec.makeMeasureSpec(actionWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val actionH = actionContainer.measuredHeight.coerceAtMost(actionAvailableH)
            val actionDefaultOrigin = ((screenW - actionWidth - margin).coerceAtLeast(margin)) to
                ((screenH - actionH - dp(20)).coerceAtLeast(margin))
            val actionPanel = if (actionContainer.measuredHeight > actionAvailableH) {
                android.widget.ScrollView(context).apply { addView(actionContainer) }
            } else actionContainer
            attachDraggableWindow(
                panel = actionPanel,
                width = actionWidth,
                height = if (actionContainer.measuredHeight > actionAvailableH) actionAvailableH else WindowManager.LayoutParams.WRAP_CONTENT,
                measuredHeight = actionH,
                dragView = actionHeader,
                defaultOrigin = actionDefaultOrigin,
                savedOrigin = floatingOrigin,
                onOriginChange = { floatingOrigin = it },
                onAttached = { v, p ->
                    root = v
                    rootParams = p
                },
            )

            // 2. Separated All-in-One Minimap Window (mapRoot)
            if (total > 0 && mapExpanded) {
                val mapWidth = when (floatingSize) {
                    FloatingSize.STANDARD -> dp(268)
                    FloatingSize.EXPANDED -> dp(348)
                }.coerceAtMost((screenW - dp(16)).coerceAtLeast(dp(180)))

                val mapContainer = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    val pad = dp(9)
                    setPadding(pad, pad, pad, pad)
                    background = rounded(Color.argb(245, 27, 42, 35), 16)
                }

                val mapHeader = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val mapDrag = wrappedText(12f, Color.rgb(176, 206, 190), bold = true, initialText = "⋮⋮ ").apply {
                    setPadding(dp(2), dp(2), dp(4), dp(2))
                }
                val mapTitle = wrappedText(
                    sizeSp = if (floatingSize == FloatingSize.EXPANDED) 13f else 12f,
                    color = Color.WHITE,
                    bold = true,
                    initialText = "未認識一括マップ（${review.missing.size}件）",
                )
                mapHeader.addView(mapDrag)
                mapHeader.addView(mapTitle, LinearLayout.LayoutParams(0, -2, 1f))
                val nextSizeLabel = if (floatingSize == FloatingSize.STANDARD) "拡大" else "標準"
                val nextSize = if (floatingSize == FloatingSize.STANDARD) FloatingSize.EXPANDED else FloatingSize.STANDARD
                mapHeader.addView(
                    roundedButton(
                        label = nextSizeLabel,
                        color = Color.rgb(66, 98, 128),
                        sizeSp = 11f,
                        minHeightDp = 28,
                        onClick = {
                            floatingSize = nextSize
                            renderCurrent()
                        },
                    ),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                )
                mapHeader.addView(
                    roundedButton(
                        label = "隠す",
                        color = Color.rgb(58, 76, 68),
                        sizeSp = 11f,
                        minHeightDp = 28,
                        onClick = {
                            mapExpanded = false
                            renderCurrent()
                        },
                    ),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                )
                mapContainer.addView(mapHeader)

                val gridView = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    background = cellBackground(Color.rgb(24, 36, 30), Color.rgb(73, 99, 86), 1, 10)
                }
                val maxRow = (total - 1) / 3
                var targetScrollView: android.widget.ScrollView? = null
                var scrollTargetRowView: View? = null
                val focusRow = selectedFocus?.div(3)

                for (r in 0..maxRow) {
                    val rowView = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    rowView.addView(
                        TextView(context).apply {
                            text = "${r + 1}"
                            textSize = 10.5f
                            gravity = Gravity.END or Gravity.CENTER_VERTICAL
                            setTextColor(Color.rgb(160, 192, 176))
                            setPadding(dp(2), 0, dp(4), 0)
                        },
                        LinearLayout.LayoutParams(dp(22), -2),
                    )
                    for (c in 0..2) {
                        val idx = r * 3 + c
                        val inRange = idx in review.collectedCps.indices
                        val cp = review.collectedCps.getOrNull(idx)
                        val isExcluded = inRange && idx in review.excludedSlots
                        val isMissing = inRange && cp == null && !isExcluded
                        val isRead = inRange && idx in review.readSlots
                        val isFocus = idx == selectedFocus
                        val badge = review.badgeLabel(idx)
                        val shadowBadge = badge == "🔥"
                        val cellText = when {
                            !inRange -> "—"
                            isExcluded -> "× 空き"
                            cp != null && badge != null && !shadowBadge -> "$cp\n$badge"
                            cp != null -> "$cp"
                            idx in review.uncertainTailSlots -> "位置\n未確定"
                            else -> "🔴 ?"
                        }
                        val bg = when {
                            isMissing -> cellBackground(Color.rgb(108, 34, 34), Color.rgb(235, 76, 76), 2, 8)
                            isExcluded -> cellBackground(Color.rgb(44, 50, 48), Color.rgb(130, 145, 140), 1, 8)
                            isFocus && cp != null -> cellBackground(Color.rgb(42, 88, 64), Color.rgb(106, 214, 148), 2, 8)
                            cp != null -> cellBackground(Color.rgb(46, 68, 57), Color.rgb(80, 110, 95), 1, 8)
                            else -> cellBackground(Color.rgb(32, 44, 38), Color.rgb(62, 78, 70), 1, 8)
                        }
                        val cell = TextView(context).apply {
                            text = cellText
                            if (shadowBadge) {
                                val size = dp(if (floatingSize == FloatingSize.EXPANDED) 16 else 14)
                                val flame = context.getDrawable(R.drawable.ic_box_shadow_badge)?.mutate()
                                flame?.setBounds(0, 0, size, size)
                                setCompoundDrawables(null, null, null, flame)
                                compoundDrawablePadding = dp(1)
                                contentDescription = "$cp シャドウ"
                            }
                            textSize = if (floatingSize == FloatingSize.EXPANDED) 13f else 11.5f
                            gravity = Gravity.CENTER
                            minHeight = dp(if (floatingSize == FloatingSize.EXPANDED) 36 else 28)
                            setPadding(dp(4), dp(3), dp(4), dp(3))
                            setTextColor(
                                when {
                                    isMissing -> Color.WHITE
                                    isExcluded -> Color.rgb(190, 200, 196)
                                    else -> Color.rgb(228, 242, 234)
                                }
                            )
                            if (isMissing || cp != null) setTypeface(typeface, android.graphics.Typeface.BOLD)
                            background = bg
                            if (inRange && (!isRead || idx in review.savedRecordSlots)) {
                                setOnClickListener {
                                    showSlotActionDialog(idx, review, onDecision)
                                }
                            }
                        }
                        rowView.addView(
                            cell,
                            LinearLayout.LayoutParams(0, -2, 1f).apply {
                                if (c > 0) marginStart = dp(4)
                            },
                        )
                    }
                    if (focusRow == r) scrollTargetRowView = rowView
                    gridView.addView(
                        rowView,
                        LinearLayout.LayoutParams(-1, -2).apply {
                            if (r > 0) topMargin = dp(4)
                        },
                    )
                }

                val maxGridHeight = ((screenH * 0.42f).toInt()).coerceAtLeast(dp(140))
                gridView.measure(
                    View.MeasureSpec.makeMeasureSpec(mapWidth - dp(18), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                val gridWrapper: View = if (gridView.measuredHeight > maxGridHeight) {
                    android.widget.ScrollView(context).apply {
                        addView(gridView)
                        setOnScrollChangeListener { _, _, scrollY, _, _ -> mapScrollY = scrollY }
                        targetScrollView = this
                    }
                } else gridView
                val gridLp = if (gridView.measuredHeight > maxGridHeight) {
                    LinearLayout.LayoutParams(-1, maxGridHeight).apply { topMargin = dp(5) }
                } else {
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
                }
                mapContainer.addView(gridWrapper, gridLp)
                mapContainer.addView(
                    wrappedText(
                        sizeSp = 10.5f,
                        color = Color.rgb(196, 224, 210),
                        initialText = "枠をタップでCP・区分の修正／画像確認",
                    ),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
                )

                mapContainer.measure(
                    View.MeasureSpec.makeMeasureSpec(mapWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                val mapAvailableH = (screenH - dp(72)).coerceAtLeast(dp(120))
                val mapH = mapContainer.measuredHeight.coerceAtMost(mapAvailableH)
                val mapDefaultOrigin = ((screenW - mapWidth - margin).coerceAtLeast(margin)) to dp(48)
                attachDraggableWindow(
                    panel = mapContainer,
                    width = mapWidth,
                    height = if (mapContainer.measuredHeight > mapAvailableH) mapAvailableH else WindowManager.LayoutParams.WRAP_CONTENT,
                    measuredHeight = mapH,
                    dragView = mapHeader,
                    defaultOrigin = mapDefaultOrigin,
                    savedOrigin = mapOrigin,
                    onOriginChange = { mapOrigin = it },
                    onAttached = { v, p ->
                        mapRoot = v
                        mapParams = p
                    },
                )
                if (targetScrollView != null) {
                    val sv = targetScrollView!!
                    val targetRow = scrollTargetRowView
                    val focusChanged = focusRow != lastFocusRow
                    lastFocusRow = focusRow
                    val savedY = mapScrollY
                    sv.post {
                        val destY = if (focusChanged && targetRow != null) (targetRow.top - dp(28)).coerceAtLeast(0)
                        else savedY.coerceAtLeast(0)
                        sv.scrollTo(0, destY)
                    }
                }
            }
        }

        renderCurrent()
        return isShowing
    }

    private fun showSlotActionDialog(
        index: Int,
        review: BoxReverseAutoScan.BoxCpReview,
        onDecision: (BoxReverseAutoScan.BoxCpDecision) -> Unit,
    ) {
        slotActionDialog?.dismiss()
        val rowNum = index / 3 + 1
        val colName = listOf("左列", "中列", "右列")[index % 3]
        val isExcluded = index in review.excludedSlots
        val currentCp = review.collectedCps.getOrNull(index)
        val ref = review.referenceForIndex?.invoke(index)

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
        }
        body.addView(
            wrappedText(
                sizeSp = 12f,
                color = Color.rgb(60, 74, 68),
                initialText = when {
                    isExcluded -> "この枠は「× 空き枠（個体なし）」に設定されています。"
                    index in review.readSlots -> "保存済みのCP$currentCp。個体値・CPは変更せず区分だけを訂正します。"
                    currentCp != null -> "現在 CP$currentCp が記録されています。誤認識がある場合は「CPを修正する」から正しい値に変更できます。"
                    else -> "この位置にポケモンがいない場合は「× 空き枠」に、CPが読める場合は「CPを手入力」を選んでください。"
                },
            ),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) },
        )

        lateinit var dialog: AlertDialog
        if (index !in review.readSlots) {
        if (isExcluded) {
            body.addView(
                roundedButton(
                    label = "× を取り消して未認識に戻す",
                    color = Color.rgb(66, 98, 128),
                    bold = true,
                    onClick = {
                        dialog.dismiss()
                        onDecision(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(index, exclude = false))
                    },
                ),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) },
            )
        } else {
            body.addView(
                roundedButton(
                    label = "× 空き枠（個体なし）にする",
                    color = Color.rgb(168, 56, 56),
                    bold = true,
                    onClick = {
                        dialog.dismiss()
                        onDecision(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(index, exclude = true))
                    },
                ),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) },
            )
        }

        body.addView(
            roundedButton(
                label = if (currentCp != null) "CPを修正する" else "CPを手入力する",
                color = Color.rgb(46, 139, 87),
                bold = true,
                onClick = {
                    dialog.dismiss()
                    val slots = if (review.missing.any { it.index == index }) review.missing else {
                        listOf(BoxReverseAutoScan.MissingCp(index, BoxReverseCheckpoint.missingCpPosition(review.collectedCps, index))) +
                            review.missing
                    }
                    showCpInput(
                        slots,
                        index,
                        onDecision,
                        initialCp = currentCp,
                        isExistingEdit = { idx -> review.collectedCps.getOrNull(idx) != null },
                    )
                },
            ),
            LinearLayout.LayoutParams(-1, -2).apply {
                if ((!isExcluded && currentCp != null) || ref != null) bottomMargin = dp(8)
            },
        )

        if (!isExcluded && currentCp != null) {
            body.addView(
                roundedButton(
                    label = "未認識（?）に戻す",
                    color = Color.rgb(122, 86, 48),
                    onClick = {
                        dialog.dismiss()
                        onDecision(BoxReverseAutoScan.BoxCpDecision.ClearCp(index))
                    },
                ),
                LinearLayout.LayoutParams(-1, -2).apply { if (ref != null) bottomMargin = dp(8) },
            )
        }

        }
        if (!isExcluded && currentCp != null && (index !in review.readSlots || index in review.savedRecordSlots)) {
            val observed = review.slotStatuses[index]?.takeIf { it.cp == currentCp && index !in review.unverifiedStatusSlots }
            body.addView(wrappedText(12f, Color.rgb(60, 74, 68),
                initialText = "区分：${if (index in review.readSlots) review.savedHistoryStatuses[index]?.label ?: "履歴を確認できません" else observed?.hint?.label ?: "未確認"}"))
            body.addView(roundedButton(
                label = "区分だけ再読み取り",
                color = Color.rgb(66, 98, 128),
                onClick = {
                    dialog.dismiss()
                    onDecision(BoxReverseAutoScan.BoxCpDecision.RecollectStatus(index))
                },
            ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            body.addView(roundedButton(
                label = "区分を手動変更",
                color = Color.rgb(66, 98, 128),
                onClick = {
                    dialog.dismiss()
                    val choices = listOf(BoxSlotStatus.NORMAL, BoxSlotStatus.SHADOW, BoxSlotStatus.PURIFIED, BoxSlotStatus.UNKNOWN)
                    val pick = AlertDialog.Builder(context)
                        .setTitle("CP$currentCp の区分")
                        .setItems(choices.map { it.label }.toTypedArray()) { _, which ->
                            onDecision(BoxReverseAutoScan.BoxCpDecision.SetStatus(index, choices[which]))
                        }
                        .setNegativeButton("閉じる", null).create()
                    pick.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                    slotActionDialog = pick
                    pick.setOnDismissListener { if (slotActionDialog === pick) slotActionDialog = null }
                    pick.show()
                },
            ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(8) })
        }
        if (ref != null) {
            body.addView(
                roundedButton(
                    label = "この枠の画像を確認",
                    color = Color.rgb(88, 114, 148),
                    onClick = {
                        dialog.dismiss()
                        showReferenceScreenshot(ref)
                    },
                ),
                LinearLayout.LayoutParams(-1, -2),
            )
        }

        val cpSuffix = currentCp?.let { "・現在 CP$it" }.orEmpty()
        dialog = AlertDialog.Builder(context)
            .setTitle("${rowNum}行目 ${colName}（${index + 1}枠目$cpSuffix）")
            .setView(android.widget.ScrollView(context).apply { addView(body) })
            .setNegativeButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnDismissListener { if (slotActionDialog === dialog) slotActionDialog = null }
        slotActionDialog = dialog
        dialog.show()
    }

    private fun showReferenceScreenshot(reference: BoxReverseAutoScan.BoxSlotReference) {
        referenceDialog?.dismiss()
        val bitmap = runCatching { BitmapFactory.decodeFile(reference.imagePath) }.getOrNull()
        if (bitmap == null) {
            return
        }
        val ts = SimpleDateFormat("MM/dd HH:mm:ss", Locale.ROOT).format(Date(reference.capturedAtMs))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        body.addView(
            wrappedText(
                sizeSp = 12f,
                color = Color.rgb(176, 36, 36),
                bold = true,
                initialText = "撮影時点の参考画像（$ts）\n※スクロール後の現在位置を保証しません。端末内のみ保存。",
            ),
        )
        val status = reference.statusHint
        body.addView(wrappedText(
            sizeSp = 12f,
            color = Color.DKGRAY,
            initialText = "BOX状態候補：${status.label}",
        ))
        val previewContainer = FrameLayout(context).apply {
            setBackgroundColor(Color.rgb(28, 36, 32))
        }
        val imageView = ImageView(context).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val overlay = object : View(context) {
            private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.RED
                style = Paint.Style.STROKE
                strokeWidth = dp(3).toFloat()
            }
            private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(72, 255, 48, 48)
                style = Paint.Style.FILL
            }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val w = width.toFloat()
                val h = height.toFloat()
                if (w <= 0f || h <= 0f) return
                val t = reference.targetRect
                val l = reference.labelRect
                canvas.drawRect(RectF(l[0] * w, l[1] * h, l[2] * w, l[3] * h), labelPaint)
                canvas.drawRect(RectF(t[0] * w, t[1] * h, t[2] * w, t[3] * h), cardPaint)
            }
        }
        previewContainer.addView(imageView, FrameLayout.LayoutParams(-1, -2))
        previewContainer.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        body.addView(previewContainer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val dialog = AlertDialog.Builder(context)
            .setTitle("収集時の参考画像（赤枠が対象位置）")
            .setView(body)
            .setPositiveButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnDismissListener {
            if (referenceDialog === dialog) referenceDialog = null
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        referenceDialog = dialog
        dialog.show()
    }

    private fun showCpInput(
        slots: List<BoxReverseAutoScan.MissingCp>,
        preferredIndex: Int?,
        onDecision: (BoxReverseAutoScan.BoxCpDecision) -> Unit,
        initialCp: Int? = null,
        isExistingEdit: (Int) -> Boolean = { false },
    ) {
        val duplicateLabels = slots.groupBy { it.label }.filterValues { it.size > 1 }.keys
        val labels = slots.map { slot ->
            if (slot.label in duplicateLabels) "${slot.index + 1}枠目: ${slot.label}" else slot.label
        }
        val targets = android.widget.Spinner(context).apply {
            adapter = android.widget.ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, labels)
            val preselected = slots.indexOfFirst { it.index == preferredIndex }
            if (preselected >= 0) setSelection(preselected)
        }
        val input = android.widget.EditText(context).apply {
            hint = "CP"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(5))
            if (initialCp != null && initialCp in 10..99999) {
                setText(initialCp.toString())
                setSelection(text.length)
            }
        }
        val fields = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(targets)
            addView(input)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(if (initialCp != null) "CPを手入力・修正する" else "CPを手入力する")
            .setView(fields)
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnDismissListener { if (cpInput === dialog) cpInput = null }
        cpInput = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val cp = input.text.toString().toIntOrNull()
            if (cp == null || cp !in 10..99999) {
                input.error = "CPは10〜99999で入力してください"
            } else {
                val index = slots[targets.selectedItemPosition].index
                dialog.dismiss()
                onDecision(
                    if (isExistingEdit(index)) BoxReverseAutoScan.BoxCpDecision.EditCp(index, cp)
                    else BoxReverseAutoScan.BoxCpDecision.EnterCp(index, cp)
                )
            }
        }
    }

    fun showBoxCompleted(
        savedCount: Int,
        collectedCount: Int,
        reasonDetail: String,
        cpReport: String? = null,
        showContinueButton: Boolean = true,
        onContinueRemaining: (() -> Unit)? = null,
        onReviewStatuses: (() -> Unit)? = null,
    ) {
        if (!Settings.canDrawOverlays(context)) return
        dismiss()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.argb(238, 34, 49, 42), 16)
        }
        val titleView = wrappedText(13f, Color.WHITE, bold = true,
            initialText = "ボックス読取 完了（保存 ${savedCount}体 / 収集CP ${collectedCount}件）")
        val guideView = wrappedText(12f, Color.rgb(214, 232, 222), initialText = buildString {
            append(reasonDetail)
            if (showContinueButton && onContinueRemaining != null) {
                append("\nまだ上に個体が残っている場合は、GOの詳細/評価画面で「残りを先頭まで続ける」を押してください。")
            }
        })
        container.addView(titleView)
        container.addView(guideView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })

        if (showContinueButton && onContinueRemaining != null) {
            val continueBtn = TextView(context).apply {
                text = "残りを先頭まで続ける（右スワイプ）"
                textSize = 12.5f
                gravity = Gravity.CENTER
                minHeight = dp(40)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = rounded(Color.rgb(46, 139, 87), 12)
                setOnClickListener {
                    dismiss()
                    onContinueRemaining()
                }
            }
            container.addView(continueBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        if (onReviewStatuses != null) {
            container.addView(roundedButton(label = "保存済み区分を確認・訂正", color = Color.rgb(66, 98, 128),
                onClick = { dismiss(); onReviewStatuses() }),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }

        if (boxPreviewResults?.invoke()?.cards?.isNotEmpty() == true) {
            container.addView(
                roundedButton("この回の試算", Color.rgb(66, 98, 128), minHeightDp = 48) {
                    showBoxSettings(initialPage = BoxSettingsPage.PREVIEW_RESULTS)
                },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
            )
        }

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        if (!cpReport.isNullOrBlank()) {
            actions.addView(copyCpReportButton(cpReport), LinearLayout.LayoutParams(0, -2, 1f))
        }
        val closeBtn = TextView(context).apply {
            text = "閉じる"
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setTextColor(Color.rgb(200, 214, 206))
            background = rounded(Color.rgb(58, 76, 68), 12)
            setOnClickListener { dismiss() }
        }
        actions.addView(closeBtn, LinearLayout.LayoutParams(-2, -2).apply {
            if (actions.childCount > 0) marginStart = dp(6)
        })
        container.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        attachBottom(container)
    }

    fun showAutoScanResume(
        savedCount: Int,
        stopMessage: String,
        stopLog: String? = null,
        onResume: () -> Unit,
    ) {
        if (!Settings.canDrawOverlays(context)) return
        dismiss()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.argb(238, 34, 49, 42), 16)
        }
        val titleView = wrappedText(13f, Color.WHITE, bold = true, initialText = "自動読取 停止（保存 ${savedCount}体）")
        val guideView = wrappedText(
            12f,
            Color.rgb(214, 232, 222),
            initialText = "止まった個体の詳細/評価画面を開いて「評価を開いて再開」\n($stopMessage)",
        )
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val resumeBtn = TextView(context).apply {
            text = "評価を開いて再開"
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = rounded(Color.rgb(46, 139, 87), 12)
            setOnClickListener {
                dismiss()
                onResume()
            }
        }
        val copyBtn = if (!stopLog.isNullOrBlank()) copyLogButton(stopLog) else null
        val closeBtn = TextView(context).apply {
            text = "閉じる"
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setTextColor(Color.rgb(200, 214, 206))
            background = rounded(Color.rgb(58, 76, 68), 12)
            setOnClickListener { dismiss() }
        }
        actions.addView(resumeBtn, LinearLayout.LayoutParams(0, -2, 1f))
        if (copyBtn != null) actions.addView(copyBtn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        actions.addView(closeBtn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        container.addView(titleView)
        container.addView(guideView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        container.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        attachBottom(container)
    }

    fun showStopLogOnly(
        title: String,
        message: String,
        stopLog: String,
        cpReport: String? = null,
        onOpenLogs: (() -> Unit)? = null,
    ) {
        if (!Settings.canDrawOverlays(context)) return
        dismiss()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.argb(238, 34, 49, 42), 16)
        }
        val titleView = wrappedText(13f, Color.WHITE, bold = true, initialText = title)
        val guideView = wrappedText(12f, Color.rgb(214, 232, 222), initialText = message)
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val copyBtn = copyLogButton(stopLog)
        val cpCopyBtn = if (!cpReport.isNullOrBlank()) copyCpReportButton(cpReport) else null
        val logsBtn = if (onOpenLogs != null) {
            roundedButton(
                label = "ログ一覧",
                color = Color.rgb(66, 98, 128),
                description = "停止ログ・BOX認識工程ログを新しい順で確認・コピーします。",
                onClick = { dismiss(); onOpenLogs() },
            )
        } else null
        val closeBtn = TextView(context).apply {
            text = "閉じる"
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextColor(Color.rgb(200, 214, 206))
            background = rounded(Color.rgb(58, 76, 68), 12)
            setOnClickListener { dismiss() }
        }
        actions.addView(copyBtn, LinearLayout.LayoutParams(0, -2, 1f))
        if (cpCopyBtn != null) actions.addView(cpCopyBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        if (logsBtn != null) actions.addView(logsBtn, LinearLayout.LayoutParams(0, -2, 0.9f).apply { marginStart = dp(6) })
        actions.addView(closeBtn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        container.addView(titleView)
        container.addView(guideView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        container.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        attachBottom(container)
    }

    private fun boxSettingsButton(open: () -> Unit) = roundedButton(
        label = "設定",
        color = Color.rgb(66, 98, 128),
        description = "BOX読み取りの表示・CPリストの管理・ログを開きます。",
        minHeightDp = 48,
        onClick = open,
    ).apply { contentDescription = "BOX読み取りの設定" }

    /** Initial/idle BOX settings never start OCR. */
    fun showIdleBoxSettings() {
        if (purifiedEvaluation != null) showBoxSettings()
    }

    private fun showBoxSettings(
        initialPage: BoxSettingsPage = BoxSettingsPage.ROOT,
        resize: (() -> Unit)? = null,
        reset: (() -> Unit)? = null,
        openLogs: (() -> Unit)? = null,
        stopLog: String? = null,
        cpReport: String? = null,
        logClipboardLabel: String = "読み取り停止ログ",
    ) {
        if (boxSettingsDialog?.isShowing == true || !Settings.canDrawOverlays(context)) return
        help.dismiss()
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(10))
        }
        val scroll = android.widget.ScrollView(context).apply { addView(body) }
        val dialog = AlertDialog.Builder(context)
            .setTitle("BOX読み取りの設定")
            .setView(scroll)
            .setNegativeButton("閉じる", null)
            .create()
        var page = BoxSettingsPage.ROOT
        var renderGeneration = 0L
        fun add(view: View) {
            body.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        fun action(label: String, description: String? = null, destructive: Boolean = false, run: () -> Unit) {
            add(roundedButton(
                label = label,
                color = if (destructive) Color.rgb(122, 60, 60) else Color.rgb(66, 98, 128),
                description = description,
                sizeSp = 14f,
                minHeightDp = 48,
                onClick = run,
            ))
        }
        fun perform(run: () -> Unit) {
            if (boxSettingsDialog !== dialog || !dialog.isShowing) return
            dialog.dismiss()
            run()
        }
        fun render(next: BoxSettingsPage) {
            page = next
            val thisRender = ++renderGeneration
            help.dismiss()
            body.removeAllViews()
            scroll.scrollTo(0, 0)
            dialog.setTitle(when (page) {
                BoxSettingsPage.ROOT -> "BOX読み取りの設定"
                BoxSettingsPage.DISPLAY -> "表示"
                BoxSettingsPage.COLLECTION -> "収集計画"
                BoxSettingsPage.LOGS -> "診断ログ"
                BoxSettingsPage.EVALUATION -> "評価方法"
                BoxSettingsPage.PREVIEW_RESULTS -> "この回の試算"
            })
            if (page != BoxSettingsPage.ROOT) action("戻る") { render(BoxSettingsPage.ROOT) }
            when (page) {
                BoxSettingsPage.ROOT -> {
                    if (resize != null) action("表示") { render(BoxSettingsPage.DISPLAY) }
                    if (reset != null) action("収集計画") { render(BoxSettingsPage.COLLECTION) }
                    if (openLogs != null || !stopLog.isNullOrBlank() || !cpReport.isNullOrBlank()) {
                        action("診断ログ") { render(BoxSettingsPage.LOGS) }
                    }
                    if (purifiedEvaluation != null) action("評価方法") { render(BoxSettingsPage.EVALUATION) }
                    if (boxPreviewResults?.invoke()?.cards?.isNotEmpty() == true) {
                        action("この回の試算") { render(BoxSettingsPage.PREVIEW_RESULTS) }
                    }
                }
                BoxSettingsPage.DISPLAY -> {
                    resize?.let { run ->
                        val size = if (floatingSize == FloatingSize.STANDARD) "拡大" else "標準"
                        action("表示サイズ：$size") { perform(run) }
                    }
                }
                BoxSettingsPage.COLLECTION -> reset?.let { run ->
                    action(
                        "CPリストをリセット",
                        "この回のCP収集計画だけをリセットします。個体値履歴・学習・設定は保持します。",
                        destructive = true,
                    ) { perform(run) }
                }
                BoxSettingsPage.LOGS -> {
                    openLogs?.let { run -> action("ログ一覧") { perform(run) } }
                    if (!stopLog.isNullOrBlank()) add(copyLogButton(stopLog, logClipboardLabel))
                    if (!cpReport.isNullOrBlank()) add(copyCpReportButton(cpReport))
                }
                BoxSettingsPage.EVALUATION -> purifiedEvaluation?.let { setting ->
                    val explanation = "TL25以上・相棒CPブーストなしとしてBOXの参考試算を表示します。実測CP・元の個体値・シャドウ記録は変更しません。この表示から厳選本体・検索・送信・整理は変更しません。"
                    add(TextView(dialog.context).apply { text = explanation; textSize = 13f })
                    val feedback = TextView(dialog.context).apply { textSize = 13f }
                    add(feedback)
                    val choices = android.widget.RadioGroup(dialog.context).apply { orientation = LinearLayout.VERTICAL }
                    val own = android.widget.RadioButton(dialog.context).apply {
                        id = View.generateViewId()
                        text = "検出どおり"
                        minHeight = dp(48)
                    }
                    val preview = android.widget.RadioButton(dialog.context).apply {
                        id = View.generateViewId()
                        text = "リトレーン後として試算"
                        minHeight = dp(48)
                    }
                    choices.addView(own)
                    choices.addView(preview)
                    fun bindOptions(confirmed: Boolean?, requested: Boolean? = confirmed) {
                        if (confirmed == null) choices.clearCheck()
                        else choices.check(if (confirmed) preview.id else own.id)
                        own.isEnabled = confirmed != null
                        preview.isEnabled = confirmed != null
                        feedback.text = if (confirmed == null || confirmed != requested) {
                            "評価設定を確認できません。"
                        } else ""
                    }
                    bindOptions(runCatching { setting.isEnabled() }.getOrNull())
                    fun select(requested: Boolean) {
                        if (boxSettingsDialog !== dialog || !dialog.isShowing || page != BoxSettingsPage.EVALUATION) return
                        val confirmed = runCatching {
                            setting.setEnabled(requested)
                            setting.isEnabled()
                        }.getOrElse { runCatching { setting.isEnabled() }.getOrNull() }
                        bindOptions(confirmed, requested)
                    }
                    own.setOnClickListener { select(false) }
                    preview.setOnClickListener { select(true) }
                    add(choices)
                }
                BoxSettingsPage.PREVIEW_RESULTS -> {
                    val snapshot = boxPreviewResults?.invoke()
                    fun note(text: String, heading: Boolean = false) {
                        add(TextView(dialog.context).apply {
                            this.text = text
                            textSize = if (heading) 15f else 13f
                            if (heading) setTypeface(typeface, android.graphics.Typeface.BOLD)
                            maxLines = Int.MAX_VALUE
                            ellipsize = null
                            setHorizontallyScrolling(false)
                        })
                    }
                    if (snapshot == null || snapshot.cards.isEmpty()) {
                        note("表示できる試算がありません。")
                    } else {
                        note("読み取り時点の参考試算です。通常の厳選結果・検索式・GO整理は変更しません。")
                        if (snapshot.limited) note("この回の最新" + snapshot.cards.size + "件を表示しています。")
                        sendBoxPreview?.let { send ->
                            if (snapshot.held > 0) note("情報を確定できなかった${snapshot.held}体は送信対象外です。")
                            val status = TextView(dialog.context).apply { textSize = 13f }
                            action("リトレーン後で厳選を試算", "元の個体値とシャドウ区分を使い、ブラウザで別に試算します。") {
                                fun requested() = boxSettingsDialog === dialog && dialog.isShowing &&
                                    page == BoxSettingsPage.PREVIEW_RESULTS && thisRender == renderGeneration
                                if (requested()) {
                                    status.text = "この回の実測データを確認しています。"
                                    send(::requested) { message -> if (requested()) status.text = message }
                                }
                            }
                            add(status)
                        }
                        for (card in snapshot.cards) {
                            note(card.title, heading = true)
                            note(card.lines.joinToString("\n"))
                        }
                    }
                }
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && page != BoxSettingsPage.ROOT) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) render(BoxSettingsPage.ROOT)
                true
            } else false
        }
        dialog.setOnDismissListener {
            if (boxSettingsDialog === dialog) {
                boxSettingsDialog = null
                help.dismiss()
            }
        }
        render(initialPage)
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        boxSettingsDialog = dialog
        if (runCatching { dialog.show() }.isFailure) {
            if (boxSettingsDialog === dialog) boxSettingsDialog = null
        }
    }

    private fun copyLogButton(stopLog: String, clipboardLabel: String = "読み取り停止ログ") = TextView(context).apply {
        text = "ログコピー"
        textSize = 12f
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        setTextColor(Color.WHITE)
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
        background = rounded(Color.rgb(66, 98, 128), 12)
        setOnClickListener {
            runCatching {
                ClipboardCopy.write(context, clipboardLabel, stopLog)
                text = "コピー済み"
            }
        }
        help.attachLongPress(this, "停止時の診断ログをクリップボードへコピーします。")
    }

    private fun copyCpReportButton(cpReport: String) = TextView(context).apply {
        text = "CPリストコピー"
        textSize = 12f
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        setTextColor(Color.WHITE)
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
        background = rounded(Color.rgb(88, 114, 148), 12)
        setOnClickListener {
            runCatching {
                ClipboardCopy.write(context, "ボックスCP読み取りリスト", cpReport)
                text = "CPコピー済み"
            }
        }
        help.attachLongPress(this, "収集済みCPリストをクリップボードへコピーします。")
    }

    private fun attachDraggableWindow(
        panel: View,
        width: Int,
        height: Int,
        measuredHeight: Int,
        dragView: View,
        defaultOrigin: Pair<Int, Int>,
        savedOrigin: Pair<Int, Int>?,
        onOriginChange: (Pair<Int, Int>) -> Unit,
        onAttached: (View, WindowManager.LayoutParams) -> Unit,
    ) {
        val metrics = context.resources.displayMetrics
        val screenW = metrics.widthPixels.coerceAtLeast(width)
        val screenH = metrics.heightPixels.coerceAtLeast(dp(120))
        val margin = dp(8)
        val startX = (savedOrigin?.first ?: defaultOrigin.first).coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
        val startY = (savedOrigin?.second ?: defaultOrigin.second).coerceIn(margin, (screenH - measuredHeight - margin).coerceAtLeast(margin))
        onOriginChange(startX to startY)
        val params = WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }
        var downRawX = 0f
        var downRawY = 0f
        var originX = startX
        var originY = startY
        var dragging = false
        val slop = dp(6)
        dragView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    originX = params.x
                    originY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        val h = (panel.height.takeIf { it > 0 } ?: measuredHeight)
                        params.x = (originX + dx).coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
                        params.y = (originY + dy).coerceIn(margin, (screenH - h - margin).coerceAtLeast(margin))
                        onOriginChange(params.x to params.y)
                        runCatching { wm.updateViewLayout(panel, params) }
                    }
                    true
                }
                else -> dragging
            }
        }
        runCatching {
            wm.addView(panel, params)
            onAttached(panel, params)
        }
    }

    private fun attachBottom(view: View) {
        val screenWidth = context.resources.displayMetrics.widthPixels
        val width = (screenWidth - dp(24)).coerceAtMost(dp(380))
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(20)
        }
        val available = (context.resources.displayMetrics.heightPixels - dp(72)).coerceAtLeast(1)
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val panel = if (view.measuredHeight > available) android.widget.ScrollView(context).apply {
            addView(view)
            params.height = available
        } else view
        runCatching {
            wm.addView(panel, params)
            root = panel
            rootParams = params
        }
    }

    private fun dismissWindowOnly() {
        help.dismiss()
        boxSettingsDialog?.dismiss()
        boxSettingsDialog = null
        slotActionDialog?.dismiss()
        slotActionDialog = null
        cpInput?.dismiss()
        cpInput = null
        referenceDialog?.dismiss()
        referenceDialog = null
        mapRoot?.let { view ->
            mapRoot = null
            mapParams = null
            runCatching { wm.removeViewImmediate(view) }
        }
        val view = root ?: return
        root = null
        rootParams = null
        runCatching { wm.removeViewImmediate(view) }
    }

    fun dismiss() {
        floatingOrigin = null
        mapOrigin = null
        mapExpanded = true
        dismissWindowOnly()
    }
}
