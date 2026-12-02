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
        export: () -> Unit): AlertDialog {
        val titles = listOf("自動入力", "GO単体撮影")
        val reports = listOf(automation, goWindow)
        val tabs = LinearLayout(context)
        val text = TextView(context).apply {
            textSize = 13f
            setTextIsSelectable(true)
            val padding = (12 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        val scroll = ScrollView(context).apply { addView(text) }
        var selected = 0
        val buttons = titles.map { title -> Button(context).apply { this.text = title; isAllCaps = false } }
        fun select(index: Int) {
            selected = index
            text.text = reports[index]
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
        toolbar.addView(copyButton("表示中をコピー") { titles[selected] to reports[selected] },
            LinearLayout.LayoutParams(0, -2, 1f))
        toolbar.addView(copyButton("両方をコピー") {
            "自動入力とGO単体撮影" to titles.indices.joinToString("\n\n") { "${titles[it]}\n${reports[it]}" }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(tabs)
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

    fun showEntries(
        context: Context,
        title: String,
        items: List<GoAutomationMetrics.StopLogItem>,
        fullReport: String,
        export: (() -> Unit)? = null,
    ): AlertDialog {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        list.addView(TextView(context).apply {
            text = "行をタップすると詳細を展開し、その1件分をコピーします（最新が上）"
            textSize = 12f
            setTextColor(Color.rgb(95, 110, 102))
            setPadding(dp(4), 0, dp(4), dp(8))
        })
        for (item in items) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(245, 248, 246))
                    setStroke(dp(1), Color.rgb(210, 222, 215))
                    cornerRadius = dp(8).toFloat()
                }
            }
            val headerView = TextView(context).apply {
                text = "▶ ${item.header}"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.rgb(30, 48, 40))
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
                headerView.text = "${if (expand) "▼" else "▶"} ${item.header}"
                ClipboardCopy.write(context, "${item.relativeTime}のログ", item.detail)
                android.widget.Toast.makeText(
                    context,
                    "${item.relativeTime}の詳細ログをコピーしました",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        val scroll = ScrollView(context).apply { addView(list) }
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
}
