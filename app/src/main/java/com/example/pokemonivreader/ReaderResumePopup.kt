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
internal class ReaderResumePopup(private val context: Context) {
    private enum class FloatingSize { MINI, STANDARD, EXPANDED }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: View? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private var cpInput: AlertDialog? = null
    private var referenceDialog: AlertDialog? = null
    private val help = ReaderActionHelp(context)
    private var floatingSize = FloatingSize.STANDARD
    private var floatingOrigin: Pair<Int, Int>? = null

    val isShowing: Boolean get() = root != null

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

        if (onReset != null) {
            container.addView(
                roundedButton(
                    label = "CPリストをリセット",
                    color = Color.rgb(122, 60, 60),
                    description = "今回のCP収集計画を消して停止します。個体値履歴・学習・設定は保持します。",
                    onClick = { dismiss(); onReset() },
                ),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
            )
        }

        if (!stopLog.isNullOrBlank() || !cpReport.isNullOrBlank() || onOpenLogs != null) {
            val diagActions = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (!stopLog.isNullOrBlank()) {
                diagActions.addView(copyLogButton(stopLog), LinearLayout.LayoutParams(0, -2, 1f))
            }
            if (!cpReport.isNullOrBlank()) {
                diagActions.addView(copyCpReportButton(cpReport), LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (diagActions.childCount > 0) marginStart = dp(6)
                })
            }
            if (onOpenLogs != null) {
                diagActions.addView(
                    roundedButton(
                        label = "ログ一覧",
                        color = Color.rgb(66, 98, 128),
                        description = "停止ログ・BOX認識工程ログを新しい順で確認・コピーします。",
                        onClick = { dismiss(); onOpenLogs() },
                    ),
                    LinearLayout.LayoutParams(0, -2, 0.9f).apply {
                        if (diagActions.childCount > 0) marginStart = dp(6)
                    },
                )
            }
            container.addView(diagActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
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
        var selectedFocus = review.focusIndex
            ?: missingIndices.lastOrNull()
            ?: (review.collectedCps.lastIndex.takeIf { it >= 0 })

        fun renderCurrent() {
            dismissWindowOnly()
            val width = when (floatingSize) {
                FloatingSize.MINI -> dp(200)
                FloatingSize.STANDARD -> dp(268)
                FloatingSize.EXPANDED -> dp(360)
            }.coerceAtMost((context.resources.displayMetrics.widthPixels - dp(16)).coerceAtLeast(dp(160)))

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val pad = if (floatingSize == FloatingSize.MINI) dp(8) else dp(10)
                setPadding(pad, pad, pad, pad)
                background = rounded(Color.argb(245, 34, 49, 42), 16)
            }

            // Header bar (draggable handle + title + size controls)
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val dragHandle = wrappedText(12f, Color.rgb(176, 206, 190), bold = true, initialText = "⋮⋮ ").apply {
                setPadding(dp(2), dp(2), dp(4), dp(2))
            }
            val titleText = review.title ?: "ボックスCP未認識 ${review.missing.size}件"
            val titleView = wrappedText(
                sizeSp = if (floatingSize == FloatingSize.MINI) 11.5f else 13f,
                color = Color.WHITE,
                bold = true,
                initialText = titleText,
            )
            header.addView(dragHandle)
            header.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

            if (floatingSize == FloatingSize.MINI) {
                header.addView(
                    roundedButton(
                        label = "拡大",
                        color = Color.rgb(66, 98, 128),
                        sizeSp = 11f,
                        minHeightDp = 30,
                        onClick = { floatingSize = FloatingSize.STANDARD; renderCurrent() },
                    ),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                )
            } else {
                val nextSizeLabel = if (floatingSize == FloatingSize.STANDARD) "拡大" else "標準"
                val nextSize = if (floatingSize == FloatingSize.STANDARD) FloatingSize.EXPANDED else FloatingSize.STANDARD
                header.addView(
                    roundedButton(
                        label = "縮小",
                        color = Color.rgb(58, 76, 68),
                        sizeSp = 11f,
                        minHeightDp = 30,
                        onClick = { floatingSize = FloatingSize.MINI; renderCurrent() },
                    ),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                )
                header.addView(
                    roundedButton(
                        label = nextSizeLabel,
                        color = Color.rgb(66, 98, 128),
                        sizeSp = 11f,
                        minHeightDp = 30,
                        onClick = { floatingSize = nextSize; renderCurrent() },
                    ),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                )
            }
            container.addView(header)

            if (floatingSize == FloatingSize.MINI) {
                val total = review.collectedCps.size
                val summaryLine = if (total > 0) {
                    val colText = selectedFocus?.let { listOf("左列", "中列", "右列")[it % 3] } ?: ""
                    "${review.savedCount} / $total  未認識 ${review.missing.size}件 $colText".trim()
                } else {
                    "未認識 ${review.missing.size}件"
                }
                container.addView(
                    wrappedText(11f, Color.rgb(214, 232, 222), initialText = summaryLine),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
                )
                val miniRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                miniRow.addView(
                    roundedButton(
                        label = "この画面を再読み取り",
                        color = Color.rgb(46, 139, 87),
                        description = "Pokémon GOに表示されている一覧から未認識のCPを補います。",
                        sizeSp = 11f,
                        minHeightDp = 34,
                        onClick = { onDecision(BoxReverseAutoScan.BoxCpDecision.Recollect) },
                    ),
                    LinearLayout.LayoutParams(0, -2, 1f),
                )
                val ref = selectedFocus?.let { review.referenceForIndex?.invoke(it) }
                if (ref != null) {
                    miniRow.addView(
                        roundedButton(
                            label = "画像確認",
                            color = Color.rgb(88, 114, 148),
                            sizeSp = 11f,
                            minHeightDp = 34,
                            onClick = { showReferenceScreenshot(ref) },
                        ),
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                    )
                }
                container.addView(miniRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                attachFloatingCorner(container, width, dragView = header)
                return
            }

            // 3-column minimap (or legacy missing text fallback if collectedCps is empty in synthetic unit tests)
            val total = review.collectedCps.size
            if (total > 0) {
                val focus = (selectedFocus ?: 0).coerceIn(0, total - 1)
                val headerRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val caption = if (review.missing.isNotEmpty()) {
                    "${review.savedCount} / $total  未認識位置"
                } else {
                    "${review.savedCount} / $total  目印位置"
                }
                headerRow.addView(
                    wrappedText(11.5f, Color.rgb(220, 245, 230), bold = true, initialText = caption),
                    LinearLayout.LayoutParams(0, -2, 1f),
                )
                if (missingIndices.size > 1) {
                    val pos = missingIndices.indexOf(focus).coerceAtLeast(0)
                    headerRow.addView(
                        roundedButton(
                            label = "<",
                            color = Color.rgb(58, 76, 68),
                            sizeSp = 11f,
                            minHeightDp = 26,
                            onClick = {
                                val nextPos = (pos - 1 + missingIndices.size) % missingIndices.size
                                selectedFocus = missingIndices[nextPos]
                                renderCurrent()
                            },
                        ),
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
                    )
                    headerRow.addView(
                        wrappedText(11f, Color.rgb(214, 232, 222), initialText = "${pos + 1}/${missingIndices.size}"),
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4); marginEnd = dp(4) },
                    )
                    headerRow.addView(
                        roundedButton(
                            label = ">",
                            color = Color.rgb(58, 76, 68),
                            sizeSp = 11f,
                            minHeightDp = 26,
                            onClick = {
                                val nextPos = (pos + 1) % missingIndices.size
                                selectedFocus = missingIndices[nextPos]
                                renderCurrent()
                            },
                        ),
                    )
                }
                container.addView(headerRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

                val maxRow = (total - 1) / 3
                val focusRow = focus / 3
                val radiusRows = if (floatingSize == FloatingSize.EXPANDED) 2 else 1
                val startRow = (focusRow - radiusRows).coerceAtLeast(0)
                val endRow = (focusRow + radiusRows).coerceAtMost(maxRow)

                val gridView = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    background = cellBackground(Color.rgb(24, 36, 30), Color.rgb(73, 99, 86), 1, 10)
                }
                for (r in startRow..endRow) {
                    val rowView = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (c in 0..2) {
                        val idx = r * 3 + c
                        val inRange = idx in review.collectedCps.indices
                        val cp = review.collectedCps.getOrNull(idx)
                        val isTarget = idx == focus
                        val isMissingTarget = isTarget && inRange && cp == null
                        val isMissingOther = !isTarget && inRange && cp == null
                        val cellText = when {
                            !inRange -> "—"
                            cp != null -> "$cp"
                            isTarget -> "🔴 ?"
                            else -> "—"
                        }
                        val bg = when {
                            isMissingTarget -> cellBackground(Color.rgb(102, 34, 34), Color.rgb(235, 76, 76), 2, 8)
                            isTarget && cp != null -> cellBackground(Color.rgb(42, 88, 64), Color.rgb(106, 214, 148), 2, 8)
                            isMissingOther -> cellBackground(Color.rgb(52, 46, 46), Color.rgb(138, 92, 92), 1, 8)
                            cp != null -> cellBackground(Color.rgb(46, 68, 57), Color.rgb(80, 110, 95), 1, 8)
                            else -> cellBackground(Color.rgb(32, 44, 38), Color.rgb(62, 78, 70), 1, 8)
                        }
                        val cell = TextView(context).apply {
                            text = cellText
                            textSize = if (floatingSize == FloatingSize.EXPANDED) 13f else 11.5f
                            gravity = Gravity.CENTER
                            minHeight = dp(if (floatingSize == FloatingSize.EXPANDED) 36 else 28)
                            setPadding(dp(4), dp(3), dp(4), dp(3))
                            setTextColor(if (isMissingTarget) Color.WHITE else Color.rgb(228, 242, 234))
                            if (isTarget || cp != null) setTypeface(typeface, android.graphics.Typeface.BOLD)
                            background = bg
                            if (isMissingTarget) {
                                setOnClickListener {
                                    val targetMissing = review.missing.firstOrNull { it.index == idx }
                                    if (targetMissing != null) showCpInput(review.missing, idx, onDecision)
                                }
                            } else if (isMissingOther) {
                                setOnClickListener {
                                    selectedFocus = idx
                                    renderCurrent()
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
                    gridView.addView(
                        rowView,
                        LinearLayout.LayoutParams(-1, -2).apply {
                            if (r > startRow) topMargin = dp(4)
                        },
                    )
                }
                container.addView(gridView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            } else if (review.missing.isNotEmpty()) {
                container.addView(
                    wrappedText(
                        sizeSp = 12f,
                        color = Color.WHITE,
                        initialText = review.missing.joinToString("\n") { it.label },
                    ),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
                )
            }

            review.message?.takeIf { it.isNotBlank() }?.let { message ->
                container.addView(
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
                        minHeightDp = if (floatingSize == FloatingSize.EXPANDED) 42 else 36,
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
            val currentRef = selectedFocus?.let { review.referenceForIndex?.invoke(it) }
            addAction(
                primary,
                "画像確認",
                "収集時のスクリーンショットで対象枠の位置を赤枠で確認します（撮影時点の参考画像）。",
                Color.rgb(88, 114, 148),
                enabled = currentRef != null,
                marginStartDp = 6,
            ) {
                if (currentRef != null) showReferenceScreenshot(currentRef)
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
            addAction(
                secondary,
                "個体値へ",
                "表示中のBOXから個体値読み取りを始めます。",
                Color.rgb(73, 99, 86),
                marginStartDp = 6,
            ) {
                onDecision(BoxReverseAutoScan.BoxCpDecision.StartIv)
            }
            addAction(
                secondary,
                "CP手入力",
                "対象の未認識枠を選び、表示されているCPを手入力します。",
                Color.rgb(88, 114, 148),
                review.missing.isNotEmpty(),
                marginStartDp = 6,
            ) {
                showCpInput(review.missing, selectedFocus, onDecision)
            }

            addAction(
                footer,
                "CPリストをリセット",
                "今回のCP収集計画を消して停止します。個体値履歴・学習・設定は保持します。",
                Color.rgb(122, 60, 60),
            ) {
                onDecision(BoxReverseAutoScan.BoxCpDecision.Reset)
            }
            if (review.onOpenLogs != null || !review.diagnosticLog.isNullOrBlank()) {
                addAction(
                    footer,
                    "ログ",
                    "停止・BOX認識工程ログを確認・コピーします。",
                    Color.rgb(66, 98, 128),
                    marginStartDp = 6,
                ) {
                    val opener = review.onOpenLogs
                    if (opener != null) opener()
                    else if (!review.diagnosticLog.isNullOrBlank()) {
                        ClipboardCopy.write(context, "BOX診断ログ", review.diagnosticLog)
                        android.widget.Toast.makeText(context, "診断ログをコピーしました", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }

            container.addView(primary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            container.addView(secondary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
            container.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
            attachFloatingCorner(container, width, dragView = header)
        }

        renderCurrent()
        return isShowing
    }

    private fun showReferenceScreenshot(reference: BoxReverseAutoScan.BoxSlotReference) {
        referenceDialog?.dismiss()
        val bitmap = runCatching { BitmapFactory.decodeFile(reference.imagePath) }.getOrNull()
        if (bitmap == null) {
            android.widget.Toast.makeText(context, "撮影時点の参考画像を読み込めませんでした", android.widget.Toast.LENGTH_SHORT).show()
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
        }
        val fields = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(targets)
            addView(input)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("CPを手入力する")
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
                onDecision(BoxReverseAutoScan.BoxCpDecision.EnterCp(index, cp))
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

    private fun copyLogButton(stopLog: String) = TextView(context).apply {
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
                ClipboardCopy.write(context, "読み取り停止ログ", stopLog)
                android.widget.Toast.makeText(context, "停止ログをコピーしました", android.widget.Toast.LENGTH_SHORT).show()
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
                android.widget.Toast.makeText(context, "読み取ったCPリストをコピーしました", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        help.attachLongPress(this, "収集済みCPリストをクリップボードへコピーします。")
    }

    private fun attachFloatingCorner(view: View, width: Int, dragView: View) {
        val metrics = context.resources.displayMetrics
        val screenW = metrics.widthPixels.coerceAtLeast(width)
        val screenH = metrics.heightPixels.coerceAtLeast(dp(120))
        val available = (screenH - dp(72)).coerceAtLeast(1)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val panelHeight = view.measuredHeight.coerceAtMost(available)
        val panel = if (view.measuredHeight > available) {
            android.widget.ScrollView(context).apply { addView(view) }
        } else view
        val margin = dp(8)
        val defaultX = (screenW - width - margin).coerceAtLeast(margin)
        val defaultY = (screenH - panelHeight - dp(20)).coerceAtLeast(margin)
        val startX = (floatingOrigin?.first ?: defaultX).coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
        val startY = (floatingOrigin?.second ?: defaultY).coerceIn(margin, (screenH - panelHeight - margin).coerceAtLeast(margin))
        floatingOrigin = startX to startY
        val params = WindowManager.LayoutParams(
            width,
            if (view.measuredHeight > available) available else WindowManager.LayoutParams.WRAP_CONTENT,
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
                        val h = (panel.height.takeIf { it > 0 } ?: panelHeight)
                        params.x = (originX + dx).coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
                        params.y = (originY + dy).coerceIn(margin, (screenH - h - margin).coerceAtLeast(margin))
                        floatingOrigin = params.x to params.y
                        runCatching { wm.updateViewLayout(panel, params) }
                    }
                    true
                }
                else -> dragging
            }
        }
        runCatching {
            wm.addView(panel, params)
            root = panel
            rootParams = params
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
        cpInput?.dismiss()
        cpInput = null
        referenceDialog?.dismiss()
        referenceDialog = null
        val view = root ?: return
        root = null
        rootParams = null
        runCatching { wm.removeViewImmediate(view) }
    }

    fun dismiss() {
        floatingOrigin = null
        dismissWindowOnly()
    }
}
