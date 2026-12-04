package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Compact bottom overlay shown when auto/box scan stops prematurely,
 * guiding the user to the exact individual and letting them open appraisal & resume in one tap.
 */
internal class ReaderResumePopup(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: View? = null
    private var cpInput: AlertDialog? = null
    private val help = ReaderActionHelp(context)

    val isShowing: Boolean get() = root != null

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    private fun rounded(color: Int, radiusDp: Int = 14) = GradientDrawable().apply {
        setColor(color)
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
        onClick: () -> Unit,
    ) = TextView(context).apply {
        text = label
        textSize = sizeSp
        gravity = Gravity.CENTER
        minHeight = dp(42)
        setPadding(dp(10), dp(6), dp(10), dp(6))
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

        if (!stopLog.isNullOrBlank() || !cpReport.isNullOrBlank()) {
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
        dismiss()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.argb(245, 34, 49, 42), 16)
        }
        container.addView(wrappedText(
            sizeSp = 14f,
            color = Color.WHITE,
            bold = true,
            initialText = review.title ?: "ボックスCP未認識 ${review.missing.size}件",
        ))
        review.message?.let { message ->
            container.addView(wrappedText(
                sizeSp = 12f,
                color = Color.rgb(214, 232, 222),
                initialText = message,
            ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        if (review.missing.isNotEmpty()) {
            container.addView(wrappedText(
                sizeSp = 12f,
                color = Color.WHITE,
                initialText = review.missing.joinToString("\n") { it.label },
            ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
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
                    enabled = enabled,
                    onClick = run,
                ),
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (marginStartDp > 0) marginStart = dp(marginStartDp)
                },
            )
        }
        val primary = LinearLayout(context)
        val secondary = LinearLayout(context)
        val reset = LinearLayout(context)
        addAction(
            primary,
            "この画面を収集",
            "Pokémon GOに表示されている一覧から未認識のCPを補います。",
            Color.rgb(46, 139, 87),
        ) {
            onDecision(BoxReverseAutoScan.BoxCpDecision.Recollect)
        }
        addAction(
            primary,
            "操作を続ける",
            "取得済みCPを保持して、確認済みの位置からCP収集を再開します。",
            Color.rgb(66, 98, 128),
            review.canContinueCollection,
            marginStartDp = 6,
        ) {
            onDecision(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
        }
        addAction(
            secondary,
            "個体値へ",
            "表示中のBOXから個体値読み取りを始めます。",
            Color.rgb(73, 99, 86),
        ) {
            onDecision(BoxReverseAutoScan.BoxCpDecision.StartIv)
        }
        val identifiable = review.missing.groupBy { it.label }.values.mapNotNull { it.singleOrNull() }
        addAction(
            secondary,
            "CP手入力",
            "周囲のCPで対象を選び、表示されているCPを入力します。",
            Color.rgb(88, 114, 148),
            identifiable.isNotEmpty(),
            marginStartDp = 6,
        ) {
            showCpInput(identifiable, onDecision)
        }
        addAction(
            reset,
            "CPリストをリセット",
            "今回のCP収集計画を消して停止します。個体値履歴・学習・設定は保持します。",
            Color.rgb(122, 60, 60),
        ) {
            onDecision(BoxReverseAutoScan.BoxCpDecision.Reset)
        }
        container.addView(primary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        container.addView(secondary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        container.addView(reset, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        attachBottom(container)
        return isShowing
    }

    private fun showCpInput(
        slots: List<BoxReverseAutoScan.MissingCp>,
        onDecision: (BoxReverseAutoScan.BoxCpDecision) -> Unit,
    ) {
        val targets = android.widget.Spinner(context).apply {
            adapter = android.widget.ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
                slots.map { it.label })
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
        }
    }

    fun dismiss() {
        help.dismiss()
        cpInput?.dismiss()
        cpInput = null
        val view = root ?: return
        root = null
        runCatching { wm.removeViewImmediate(view) }
    }
}
