package com.example.pokemonivreader.readerquickmenu

import android.content.Context
import android.content.Intent
import android.app.AlertDialog
import com.example.pokemonivreader.ReaderDiagnostics
import com.example.pokemonivreader.ReaderDiagnosticExportActivity
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.pokemonivreader.RankingEligibility
import com.example.pokemonivreader.ClipboardCopy
import com.example.pokemonivreader.AutoIvRecords
import com.example.pokemonivreader.PokemonCatalog
import com.example.pokemonivreader.ReaderTallest
import com.example.pokemonivreader.ShadowRecognizer
import com.example.pokemonivreader.overlayqueue.GoTextInputAccessibilityService
import com.example.pokemonivreader.overlayqueue.GoIndividualChecks
import com.example.pokemonivreader.overlayqueue.OverlayCopyQueueController
import com.example.pokemonivreader.overlayqueue.OverlayQueueStore
import com.example.pokemonivreader.overlayqueue.SelectionTagPolicy

/**
 * Transient menu beside the EXISTING IV bubble.
 * The only always-visible addition is "⋯". Never adds a full-screen touch surface.
 */
internal class ReaderQuickMenuPopup(
    private val context: Context,
    private val autoRead: (() -> Unit)? = null,
    private val resumeAutoRead: (() -> Unit)? = null,
    private val boxRead: (() -> Unit)? = null,
    private val restoreBoxHistory: (() -> Unit)? = null,
    private val manageDifficultSpecies: (() -> Unit)? = null,
    private val setCatchEnabled: ((Boolean) -> Unit)? = null,
    private val teachCatchSample: (() -> Unit)? = null,
    private val liveThrow: (() -> Pair<String, () -> Unit>)? = null,
    private val learnButtons: ((View) -> Unit)? = null,
) {
    companion object {
        const val AUTO_SELECTION_KEY = "auto_scan_with_selection"
        fun isAutoSelectionEnabled(context: Context): Boolean =
            context.getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
                .getBoolean(AUTO_SELECTION_KEY, false)
    }
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val cleanup = ReaderCleanupStore(context)
    private var content: View? = null
    val isShowing: Boolean get() = content != null
    private var busy = false
    private var statusView: TextView? = null
    @Volatile private var destroyed = false
    private val ui = Handler(Looper.getMainLooper())

    /** First press downloads every safe group, saves it, and copies immediately. */
    private fun fetchAndCopy() {
        if (busy || destroyed) return
        busy = true
        toast("非厳選検索式を取得中…")
        Thread {
            var error: String? = null
            try {
                // Validate the full response BEFORE overwriting old searches.
                val payload = ReaderCleanupClient.download()
                cleanup.importPayload(payload)
            } catch (e: Exception) {
                error = e.localizedMessage ?: "通信に失敗しました"
            }
            ui.post {
                busy = false
                if (destroyed) return@post
                if (error == null) {
                    copyCurrent(stale = false)
                } else if (cleanup.items().isNotEmpty()) {
                    copyCurrent(stale = true)
                } else {
                    toast("検索式を取得できませんでした: " + error)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Copy the largest safe search, then show remaining searches as a list. */
    private fun copyCurrent(stale: Boolean = false) {
        val items = cleanup.items()
        val item = items.firstOrNull() ?: run {
            toast("コピーできる非厳選検索式がありません")
            return
        }
        try {
            ClipboardCopy.write(context, "非厳選個体検索式", item.search)
            dismiss()
            // With more than one distinct AND suffix, use the existing
            // searchable GO overlay list instead of repeated arrow taps.
            if (items.size > 1) {
                OverlayCopyQueueController.get(context).showReaderCleanup()
            }
            val warning = when (item.confidence) {
                "unranked_review" -> "未掲載の要確認候補。削除せず個別に確認してください"
                "legacy" -> "旧形式の検索式。網羅性と対象を確認してください"
                else -> "ゲーム内の対象を確認してください"
            }
            if (stale) toast("通信失敗のため前回保存分を使用。$warning")
            else if (item.confidence == "unranked_review" || item.confidence == "legacy") toast(warning)
        } catch (_: Exception) {
            toast("検索式をコピーできませんでした")
        }
    }

    private data class TallestCandidate(val row: AutoIvRecords.Row, val search: String, val autoScoped: Boolean)
    private data class TallestCommand(val search: String, val ivs: String?)

    private fun showTallestSearch() {
        val catalog = PokemonCatalog.get(context)
        val candidates = AutoIvRecords.load(context).asSequence()
            .filter { it.tallest && it.ready && ReaderTallest.hasMarker(it.heightOcr) }
            .mapNotNull { row ->
                val species = catalog.findById(row.sourceId) ?: return@mapNotNull null
                val dex = catalog.goSearchDexNumber(species.id) ?: return@mapNotNull null
                val shadow = when (row.shadow) {
                    ShadowRecognizer.State.SHADOW -> true
                    ShadowRecognizer.State.NORMAL, ShadowRecognizer.State.NORMAL_CONFIRMED,
                    ShadowRecognizer.State.PURIFIED -> false
                    else -> return@mapNotNull null
                }
                val query = ReaderTallest.candidateSearch(dex, row.cp, row.a, row.d, row.h,
                    shadow, catalog.goRegionalFiltersForSpecies(species), row.shadow.transferStatus)
                    ?: return@mapNotNull null
                TallestCandidate(row, query, catalog.hasUniqueTallestSearchForm(species))
            }.distinctBy { it.row.sourceId to (it.search to it.row.iv) }.toList()
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "タグ済みの検索式をコピー" to { ClipboardCopy.write(context, "TALLEST 検索式", ReaderTallest.TAGGED) },
        )
        for (candidate in candidates) {
            val label = "${candidate.row.source} CP${candidate.row.cp}"
            if (candidate.autoScoped) {
                actions += "tallest を更新 · $label" to {
                    val current = TallestCommand(candidate.search.removeSuffix("&!${ReaderTallest.TAGGED}"),
                        candidate.row.iv.replace(',', '/'))
                    val old = TallestCommand(ReaderTallest.previousSearch(candidate.search, candidate.row.cp), null)
                    ReaderTallest.replaceTag(current, listOf(old), ::applyTallestTag) { _, message ->
                        OverlayCopyQueueController.showWorkflowHint(message, null)
                        toast(message)
                    }
                }
            }
            actions += "未タグ候補の検索式をコピー · $label" to {
                ClipboardCopy.write(context, "TALLEST 検索式", candidate.search)
            }
        }
        dismiss()
        val dialog = AlertDialog.Builder(context).setTitle("TALLEST 専用検索")
            .setItems(actions.map { it.first }.toTypedArray()) { _, index ->
                actions[index].second()
            }.setNegativeButton("閉じる", null).create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun applyTallestTag(command: TallestCommand, selected: Boolean, result: (Boolean, String) -> Unit): Boolean =
        GoTextInputAccessibilityService.requestIndividual(
            OverlayQueueStore.Item(-1, 0, command.search, "", false, false, 0, 0, command.ivs,
                SelectionTagPolicy.TALLEST, selected),
            GoTextInputAccessibilityService.Target.SEARCH, checks = GoIndividualChecks.STRICT,
            reserveKeepTag = { true }, result = result,
        )

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    private fun capsule(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(16).toFloat()
    }
    private fun textButton(label: String, action: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setTextColor(Color.rgb(232, 242, 233))
        background = capsule(Color.rgb(73, 99, 86))
        setOnClickListener { action() }
    }
    private fun toast(message: String) {
        statusView?.apply {
            text = message
            visibility = View.VISIBLE
        }
    }

    fun toggle(anchor: View) {
        if (content != null) {
            dismiss()
            return
        }
        if (!Settings.canDrawOverlays(context)) return
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = capsule(Color.rgb(40, 57, 49))
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismiss()
                    true
                } else false
            }
        }

        val modes = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val prefs = context.getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
        val current = RankingEligibility.Mode.fromStored(
            prefs.getString(RankingEligibility.MODE_KEY, null))
        fun switch(mode: RankingEligibility.Mode) {
            if (!prefs.edit().putString(RankingEligibility.MODE_KEY, mode.name).commit()) {
                toast("モードを保存できませんでした")
                return
            }
            dismiss()
        }
        for (mode in RankingEligibility.Mode.entries) {
            val label = if (mode == RankingEligibility.Mode.RANKED_70) "厳選" else "全体"
            val control = textButton((if (mode == current) "✓ " else "") + label) { switch(mode) }
            control.contentDescription = label + "モードに切り替える"
            modes.addView(control, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                if (modes.childCount > 0) marginStart = dp(6)
            })
        }
        root.addView(modes, LinearLayout.LayoutParams(-1, dp(44)))

        if (setCatchEnabled != null) {
            val running = GoTextInputAccessibilityService.isCatchTrialRunning()
            root.addView(textButton(if (running) "クイック捕獲をオフ" else "クイック捕獲をオン") {
                dismiss()
                setCatchEnabled.invoke(!running)
            }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })

        }

        if (teachCatchSample != null) root.addView(textButton("捕獲の見本を教える") {
            dismiss(); teachCatchSample.invoke()
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })


        liveThrow?.invoke()?.let { (label, action) ->
            root.addView(textButton(label) { dismiss(); action() },
                LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })
        }

        if (autoRead != null || resumeAutoRead != null) {
            val autoSelRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            var autoSel = isAutoSelectionEnabled(context)
            lateinit var readOnlyBtn: TextView
            lateinit var withSelectionBtn: TextView
            fun refreshAutoSelButtons() {
                readOnlyBtn.text = (if (!autoSel) "✓ " else "") + "読取のみ"
                withSelectionBtn.text = (if (autoSel) "✓ " else "") + "読取＋厳選"
                readOnlyBtn.background = capsule(if (!autoSel) Color.rgb(88, 128, 108) else Color.rgb(73, 99, 86))
                withSelectionBtn.background = capsule(if (autoSel) Color.rgb(88, 128, 108) else Color.rgb(73, 99, 86))
            }
            fun setAutoSelection(enabled: Boolean) {
                if (!prefs.edit().putBoolean(AUTO_SELECTION_KEY, enabled).commit()) {
                    toast("設定を保存できませんでした")
                    return
                }
                autoSel = enabled
                refreshAutoSelButtons()
            }
            readOnlyBtn = textButton("読取のみ") { setAutoSelection(false) }.apply {
                contentDescription = "読取のみに設定"
            }
            withSelectionBtn = textButton("読取＋厳選") { setAutoSelection(true) }.apply {
                contentDescription = "読取＋厳選に設定"
            }
            refreshAutoSelButtons()
            autoSelRow.addView(readOnlyBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
            autoSelRow.addView(withSelectionBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) })
            root.addView(autoSelRow, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })
        }

        val boxCheckpoint = com.example.pokemonivreader.BoxReverseCheckpoint(context)
        val boxState = boxCheckpoint.load()
        val archivedHistory = boxCheckpoint.loadArchivedHistory()
        if (boxState != null && (autoRead != null || resumeAutoRead != null)) {
            val banner = TextView(context).apply {
                text = "ボックス読取の続き\n${boxState.progressSummary()}\n次は下から ${boxState.nextTargetLabel()}"
                textSize = 11.5f
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), dp(6))
                setTextColor(Color.rgb(220, 245, 230))
                background = capsule(Color.rgb(34, 78, 56))
            }
            root.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }

        if (autoRead != null) root.addView(textButton("自動読み取りを開始 ←") {
            dismiss(); autoRead.invoke()
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })


        if (resumeAutoRead != null) {
            val resumeLabel = if (boxState != null) {
                if (boxState.collectingCps) {
                    "CP収集を再開（取得 ${boxState.collectedCps.size}件）←"
                } else {
                    val cpSuffix = boxState.nextCp?.let { "・CP$it" }.orEmpty()
                    "個体値から再開（${boxState.currentOrdinal}/${boxState.total}体目$cpSuffix）←"
                }
            } else {
                "自動読み取りを再開 ←"
            }
            val resumeBtn = textButton(resumeLabel) {
                dismiss()
                if (boxState != null) {
                    resumeAutoRead.invoke()
                } else if (isAutoSelectionEnabled(context)) {
                    val state = com.example.pokemonivreader.ReaderAutomationStore(context)
                    if (state.state == "ready") OverlayCopyQueueController.get(context).startAutomationBatch()
                    else if (state.pending() != null) com.example.pokemonivreader.ReaderWebTransfer.automate(context, true)
                    else resumeAutoRead.invoke()
                } else {
                    resumeAutoRead.invoke()
                }
            }
            if (boxState != null) {
                resumeBtn.background = capsule(Color.rgb(46, 139, 87))
            }
            root.addView(resumeBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })
        }

        if (boxRead != null) root.addView(textButton("ボックスCP読み取り ←") {
            dismiss(); boxRead.invoke()
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })

        if (restoreBoxHistory != null && archivedHistory.isNotEmpty()) {
            val historyBtn = textButton("CP履歴から復元（${archivedHistory.size}件）") {
                dismiss(); restoreBoxHistory.invoke()
            }
            historyBtn.background = capsule(Color.rgb(58, 86, 112))
            root.addView(historyBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })
        }


        if (manageDifficultSpecies != null) root.addView(textButton("CP困難ポケモン登録") {
            dismiss(); manageDifficultSpecies.invoke()
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })

        root.addView(textButton("ポケモンの見本を登録") {
            dismiss()
            com.example.pokemonivreader.VisualSampleOverlayDialog.show(context)
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })

        if (learnButtons != null) root.addView(textButton("ボタンを学習") {
            dismiss()
            learnButtons.invoke(anchor)
        }.apply {
            contentDescription = "GOのボタンと評価画面のボタンを学習"
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })

        root.addView(textButton("TALLEST 専用検索") { showTallestSearch() },
            LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })

        // Always actionable, including the first use with no imported data.
        val copy = textButton("非厳選を取得・コピー") { fetchAndCopy() }
        root.addView(copy, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })

        root.addView(textButton("読み取りの計測結果") {
            dismiss()
            val metrics=ReaderDiagnostics(context)
            val dialog=AlertDialog.Builder(context).setTitle("読み取りの計測結果")
                .setMessage(metrics.report()).setPositiveButton("閉じる",null)
                .setNeutralButton("集計・停止ログを消去"){_,_->metrics.clear()}.create()
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            dialog.show()
        },LinearLayout.LayoutParams(-1,dp(44)).apply{topMargin=dp(7)})

        root.addView(textButton("読み取りの停止ログ") {
            dismiss()
            val metrics = ReaderDiagnostics(context)
            val lastReport = com.example.pokemonivreader.BoxReverseCheckpoint(context).loadLastScanReport()
            com.example.pokemonivreader.DiagnosticLogDialog.showReaderAndBoxLogs(
                context = context,
                diagnostics = metrics,
                lastScanReport = lastReport,
            ) {
                context.startActivity(
                    Intent(context, ReaderDiagnosticExportActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })

        root.addView(textButton("最新のボックスCPリスト") {
            dismiss()
            val report = com.example.pokemonivreader.BoxReverseCheckpoint(context).loadLastScanReport()
            if (report == null) {
                toast("まだボックスCP読み取りの履歴がありません")
            } else {
                com.example.pokemonivreader.DiagnosticLogDialog.show(context, "ボックスCP読み取りリスト", report)
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })

        root.addView(textButton("履歴管理") {
            dismiss()
            com.example.pokemonivreader.ReaderHistoryDialog.show(context)
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })


        val menuStatus = TextView(context).apply {
            textSize = 11.5f
            setTextColor(Color.rgb(220, 238, 224))
            visibility = View.GONE
            setPadding(dp(4), dp(6), dp(4), dp(2))
        }
        statusView = menuStatus
        root.addView(menuStatus, LinearLayout.LayoutParams(-1, -2))

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val visible = android.graphics.Rect().also(anchor::getWindowVisibleDisplayFrame)
        if (visible.isEmpty) visible.set(0, 0, context.resources.displayMetrics.widthPixels,
            context.resources.displayMetrics.heightPixels)
        val width = dp(224).coerceAtMost(visible.width())
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val height = root.measuredHeight.coerceIn(1, visible.height())
        val x = (location[0] + anchor.width - width).coerceIn(visible.left, visible.right - width)
        val y = menuTop(visible.top, visible.bottom, location[1], location[1] + anchor.height, height, dp(4))
        val menu = ScrollView(context).apply {
            addView(root, android.widget.FrameLayout.LayoutParams(-1, -2))
        }
        val params = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        menu.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { dismiss(); true } else false
        }
        try {
            wm.addView(menu, params)
            content = menu
        } catch (_: Exception) {
            toast("メニューを開けませんでした")
        }
    }

    fun dismiss() {
        content?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        content = null
        statusView = null
    }

    fun destroy() {
        destroyed = true
        dismiss()
    }
}





internal fun menuTop(top: Int, bottom: Int, anchorTop: Int, anchorBottom: Int, height: Int, gap: Int): Int {
    val below = anchorBottom + gap
    val above = anchorTop - gap - height
    return when {
        below + height <= bottom -> below.coerceAtLeast(top)
        above >= top -> above.coerceAtMost(bottom - height)
        else -> (below.coerceIn(top, bottom - height))
    }
}
