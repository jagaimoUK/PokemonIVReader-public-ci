package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import com.example.pokemonivreader.overlayqueue.GoAutomationMetrics

/** One immutable report for display/copy. Copying remains an explicit local action. */
internal object DiagnosticLogDialog {
    fun show(context:Context,title:String,report:String,export:(()->Unit)? = null):AlertDialog {
        val padding=(16*context.resources.displayMetrics.density).toInt()
        val text=TextView(context).apply {
            this.text=report
            textSize=14f
            setPadding(padding,padding,padding,padding)
            setTextIsSelectable(true)
            contentDescription="ログ本文。長押しで範囲を選択してコピーできます"
        }
        val scroll=ScrollView(context).apply { addView(text) }
        val builder=AlertDialog.Builder(context).setTitle(title)
            .setView(scroll).setPositiveButton("閉じる",null)
            .setNegativeButton("全体をコピー",null)
        if (export != null) builder.setNeutralButton("ログを出力"){_,_->export()}
        val dialog=builder.create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            ClipboardCopy.write(context,title,report)
            android.widget.Toast.makeText(context,"${title}をコピーしました",android.widget.Toast.LENGTH_SHORT).show()
        }
        return dialog
    }

    fun showAutomationTabs(context: Context, automation: String, goWindow: String,
        export: () -> Unit): AlertDialog = showAutomationTabs(
        context, emptyList(), emptyList(), automation, goWindow, null, export,
    )

    fun showAutomationTabs(
        context: Context,
        automationItems: List<GoAutomationMetrics.StopLogItem>,
        windowItems: List<GoAutomationMetrics.StopLogItem>,
        automationFallback: String,
        windowFallback: String,
        starredReport: String?,
        export: () -> Unit,
    ): AlertDialog {
        val autoStars = automationItems.count { it.starred }
        val winStars = windowItems.count { it.starred }
        val titles = listOf(
            if (autoStars > 0) "自動入力（★$autoStars）" else "自動入力",
            if (winStars > 0) "GO単体撮影（★$winStars）" else "GO単体撮影",
        )
        val itemTabs = listOf(automationItems, windowItems)
        val fullReports = listOf(
            if (automationItems.isNotEmpty()) automationItems.joinToString("\n\n") { it.detail } else automationFallback,
            if (windowItems.isNotEmpty()) windowItems.joinToString("\n\n") { it.detail } else windowFallback,
        )
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val tabs = LinearLayout(context)
        val contentContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply { addView(contentContainer) }
        var selected = 0
        val buttons = titles.map { title -> Button(context).apply { this.text = title; isAllCaps = false } }
        fun renderFallbackText(report: String): TextView = TextView(context).apply {
            text = report
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        fun select(index: Int) {
            selected = index
            contentContainer.removeAllViews()
            val items = itemTabs[index]
            if (items.isNotEmpty()) {
                val hint = if (starredReport != null) {
                    "★ が付いた行すべてが最新エラーの解決に必要です。上の「★ 解決に必要なログをすべてコピー」で一括コピーするか、各行をタップして1件コピーできます（最新が上）"
                } else {
                    "行をタップすると詳細を展開し、その1件分をコピーします（最新が上）"
                }
                contentContainer.addView(buildEntryList(context, items, hint))
            } else {
                contentContainer.addView(renderFallbackText(fullReports[index]))
            }
            buttons.forEachIndexed { i, button ->
                button.isSelected = i == index
                button.isEnabled = i != index
            }
            scroll.scrollTo(0, 0)
        }
        buttons.forEachIndexed { i, button ->
            button.setOnClickListener { select(i) }
            tabs.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val toolbar = LinearLayout(context)
        fun copyButton(label: String, report: () -> Pair<String, String>) = Button(context).apply {
            this.text = label
            isAllCaps = false
            setOnClickListener {
                val (title, content) = report()
                ClipboardCopy.write(context, title, content)
                android.widget.Toast.makeText(context, "ログをコピーしました", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        toolbar.addView(copyButton("表示中をコピー") { titles[selected] to fullReports[selected] },
            LinearLayout.LayoutParams(0, -2, 1f))
        toolbar.addView(copyButton("両方をコピー") {
            "自動入力とGO単体撮影" to titles.indices.joinToString("\n\n") { "${titles[it]}\n${fullReports[it]}" }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(tabs)
            if (!starredReport.isNullOrEmpty()) {
                addView(copyButton("★ 解決に必要なログをすべてコピー") {
                    "★ 最新エラー解決ログ" to starredReport
                }, LinearLayout.LayoutParams(-1, -2))
            }
            addView(toolbar)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        select(0)
        return AlertDialog.Builder(context).setTitle("自動入力の停止ログ・実行履歴")
            .setView(body).setPositiveButton("閉じる", null)
            .setNeutralButton("ログを出力") { _, _ -> export() }.create().also {
                it.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                it.show()
            }
    }

    fun buildStopGuidanceDialog(
        context: Context,
        reasonMessage: String,
        starredBundleReport: String?,
        onOpenLogs: () -> Unit,
    ): AlertDialog {
        val guidance = buildString {
            appendLine(reasonMessage)
            appendLine()
            append("【共有するログの案内】\n")
            if (!starredBundleReport.isNullOrEmpty()) {
                append("下の「★ 解決に必要なログをすべてコピー」を押すと、自動入力・GO単体撮影の該当ログをまとめてコピーできます。\n")
                append("あとから「その他 → 診断・履歴 → 自動入力の停止ログ」を開く場合も、★ が付いた行をすべてコピーしてください。")
            } else {
                append("「その他 → 診断・履歴 → 自動入力の停止ログ」を開いて最新の記録を確認・コピーしてください。")
            }
        }
        val builder = AlertDialog.Builder(context)
            .setTitle("自動入力が停止しました")
            .setMessage(guidance)
            .setNegativeButton("閉じる", null)
            .setNeutralButton("停止ログ一覧を開く") { _, _ -> onOpenLogs() }
        if (!starredBundleReport.isNullOrEmpty()) {
            builder.setPositiveButton("★ 解決に必要なログをすべてコピー") { _, _ ->
                ClipboardCopy.write(context, "★ 最新エラー解決ログ", starredBundleReport)
                android.widget.Toast.makeText(
                    context,
                    "★ 解決に必要なログをすべてコピーしました",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        return builder.create()
    }

    private fun buildEntryList(
        context: Context,
        items: List<GoAutomationMetrics.StopLogItem>,
        hintText: String = "行をタップすると詳細を展開し、その1件分をコピーします（最新が上）",
    ): LinearLayout {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        list.addView(TextView(context).apply {
            text = hintText
            textSize = 12f
            setTextColor(Color.rgb(95, 110, 102))
            setPadding(dp(4), 0, dp(4), dp(8))
        })
        for (item in items) {
            val prefix = if (item.starred) "★ " else ""
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(if (item.starred) Color.rgb(253, 244, 244) else Color.rgb(245, 248, 246))
                    setStroke(dp(1), if (item.starred) Color.rgb(198, 72, 72) else Color.rgb(210, 222, 215))
                    cornerRadius = dp(8).toFloat()
                }
            }
            val headerView = TextView(context).apply {
                text = "▶ $prefix${item.header}"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (item.starred) Color.rgb(156, 36, 36) else Color.rgb(30, 48, 40))
            }
            val summaryView = TextView(context).apply {
                text = item.summary
                textSize = 12f
                setTextColor(Color.rgb(75, 92, 84))
                setPadding(0, dp(2), 0, 0)
            }
            val detailView = TextView(context).apply {
                text = item.detail
                textSize = 12f
                setTextColor(Color.rgb(40, 52, 46))
                setTextIsSelectable(true)
                visibility = View.GONE
                setPadding(dp(6), dp(6), dp(6), dp(4))
                setBackgroundColor(Color.rgb(235, 242, 238))
            }
            card.addView(headerView)
            card.addView(summaryView)
            card.addView(detailView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            card.setOnClickListener {
                val expand = detailView.visibility != View.VISIBLE
                detailView.visibility = if (expand) View.VISIBLE else View.GONE
                headerView.text = "${if (expand) "▼" else "▶"} $prefix${item.header}"
                ClipboardCopy.write(context, "${prefix}${item.relativeTime}のログ", item.detail)
                android.widget.Toast.makeText(
                    context,
                    "${prefix}${item.relativeTime}の詳細ログをコピーしました",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        return list
    }

    fun showEntries(
        context: Context,
        title: String,
        items: List<GoAutomationMetrics.StopLogItem>,
        fullReport: String,
        export: (() -> Unit)? = null,
    ): AlertDialog {
        val scroll = ScrollView(context).apply { addView(buildEntryList(context, items)) }
        val builder = AlertDialog.Builder(context).setTitle(title)
            .setView(scroll).setPositiveButton("閉じる", null)
            .setNegativeButton("全体をコピー", null)
        if (export != null) builder.setNeutralButton("ログを出力") { _, _ -> export() }
        val dialog = builder.create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            ClipboardCopy.write(context, title, fullReport)
            android.widget.Toast.makeText(context, "${title}をコピーしました", android.widget.Toast.LENGTH_SHORT).show()
        }
        return dialog
    }

    fun showReaderAndBoxLogs(
        context: Context,
        diagnostics: ReaderDiagnostics,
        lastScanReport: String?,
        export: () -> Unit,
    ): AlertDialog {
        val allItems = diagnostics.itemsForFilter(ReaderDiagnostics.LogFilter.ALL, lastScanReport)
        val stopItems = diagnostics.itemsForFilter(ReaderDiagnostics.LogFilter.STOP, lastScanReport)
        val boxItems = diagnostics.itemsForFilter(ReaderDiagnostics.LogFilter.BOX, lastScanReport)
        val bundleReport = diagnostics.latestRelatedBundleReport(lastScanReport)

        fun tabTitle(base: String, items: List<GoAutomationMetrics.StopLogItem>): String {
            val stars = items.count { it.starred }
            return if (stars > 0) "$base（★$stars）" else base
        }

        val filters = listOf(
            tabTitle("すべて", allItems) to allItems,
            tabTitle("停止", stopItems) to stopItems,
            tabTitle("BOX", boxItems) to boxItems,
        )
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val tabs = LinearLayout(context)
        val contentContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply { addView(contentContainer) }
        var selected = 0
        val buttons = filters.map { (title, _) -> Button(context).apply { text = title; isAllCaps = false } }

        fun fullTextFor(index: Int): String {
            val items = filters[index].second
            return if (items.isNotEmpty()) items.joinToString("\n\n") { it.detail }
            else "該当するログはありません"
        }

        fun select(index: Int) {
            selected = index
            contentContainer.removeAllViews()
            val items = filters[index].second
            if (items.isNotEmpty()) {
                val hint = if (bundleReport != null) {
                    "★ が付いた行すべてが最新停止・BOX工程の調査に関連します。上の「★ 最新関連ログをすべてコピー」で一括コピー、各行タップで1件コピーできます（新しい順）"
                } else {
                    "行をタップすると詳細を展開し、その1件分をコピーします（新しい順）"
                }
                contentContainer.addView(buildEntryList(context, items, hint))
            } else {
                contentContainer.addView(TextView(context).apply {
                    text = "該当するログはありません"
                    textSize = 13f
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                })
            }
            buttons.forEachIndexed { i, button ->
                button.isSelected = i == index
                button.isEnabled = i != index
            }
            scroll.scrollTo(0, 0)
        }

        buttons.forEachIndexed { i, button ->
            button.setOnClickListener { select(i) }
            tabs.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }

        fun copyButton(label: String, report: () -> Pair<String, String>) = Button(context).apply {
            text = label
            isAllCaps = false
            setOnClickListener {
                val (title, content) = report()
                ClipboardCopy.write(context, title, content)
                android.widget.Toast.makeText(context, "ログをコピーしました", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        val toolbar = LinearLayout(context)
        toolbar.addView(
            copyButton("表示中をコピー") { filters[selected].first to fullTextFor(selected) },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        if (!lastScanReport.isNullOrBlank()) {
            toolbar.addView(
                copyButton("BOXリストをコピー") { "ボックスCP読み取りリスト" to lastScanReport },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
        }

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(tabs)
            if (!bundleReport.isNullOrEmpty()) {
                addView(
                    copyButton("★ 最新関連ログをすべてコピー") { "★ 最新読み取り・BOX関連ログ" to bundleReport },
                    LinearLayout.LayoutParams(-1, -2),
                )
            }
            addView(toolbar)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        select(0)
        return AlertDialog.Builder(context)
            .setTitle("読み取り停止・BOXログ")
            .setView(body)
            .setPositiveButton("閉じる", null)
            .setNeutralButton("ログを出力") { _, _ -> export() }
            .create()
            .also {
                it.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                it.show()
            }
    }
}
