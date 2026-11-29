package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * Overlay popup launched from the reading menu ("⋯ → ポケモンの見本を登録")
 * so users can teach/correct Pokémon visual form samples without returning to the main app.
 */
internal object VisualSampleOverlayDialog {
    private val ui = Handler(Looper.getMainLooper())

    fun show(context: Context) {
        val themed = ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert)
        OverlayIvProcessor.worker.execute {
            val store = VisualFormMemory.store(context)
            val rows = AutoIvRecords.load(context)
                .asReversed()
                .filter { it.recordId.isNotBlank() && store.feature(it.recordId) != null }
                .sortedBy { it.ready && it.manualFormId.isNotBlank() }
                .take(40)
            ui.post {
                if (rows.isEmpty()) {
                    val empty = AlertDialog.Builder(themed)
                        .setTitle("ポケモンの見本を登録")
                        .setMessage("見本に登録できる画像付きの読み取り履歴がありません。\n先に個体の評価画面を1回読み取ってから開いてください。")
                        .setPositiveButton("閉じる", null)
                        .create()
                    empty.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                    empty.show()
                    return@post
                }
                showRecordPicker(context, themed, rows)
            }
        }
    }

    private fun showRecordPicker(
        context: Context,
        themed: ContextThemeWrapper,
        rows: List<AutoIvRecords.Row>,
    ) {
        val labels = rows.map { row ->
            val state = when {
                !row.ready -> "【要確認】"
                row.manualFormId.isNotBlank() -> "【見本登録済】"
                else -> "【自動判定】"
            }
            val cpLabel = if (row.cp > 0) "CP${row.cp}" else "CP?"
            val nameLabel = row.source.ifBlank { row.nameCandidate.ifBlank { "未認識" } }
            "$state $nameLabel ($cpLabel / IV ${row.iv})"
        }.toTypedArray()

        val dialog = AlertDialog.Builder(themed)
            .setTitle("見本に登録する履歴を選択")
            .setItems(labels) { _, which ->
                showTeachDialog(context, themed, rows[which])
            }
            .setNegativeButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    internal fun showTeachDialog(
        context: Context,
        themed: ContextThemeWrapper,
        row: AutoIvRecords.Row,
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        val catalog = PokemonCatalog.get(context)
        val initialCandidates = catalog.visualCandidates(row.nameCandidate)

        val container = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(8))
        }

        val infoText = TextView(themed).apply {
            val cpLabel = if (row.cp > 0) "CP${row.cp}" else "CP?"
            val ocrLabel = row.nameCandidate.ifBlank { row.source.ifBlank { "未認識" } }
            text = "OCR: $ocrLabel / $cpLabel / IV ${row.iv}\n選んだ姿で履歴を訂正し、この画像を見本に追加します。"
            textSize = 12.5f
        }
        container.addView(infoText)

        val previewView = ImageView(themed).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val thumbFile = VisualFormMemory.store(context).thumbnail(row.recordId)
        val thumbBitmap = thumbFile?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
        if (thumbBitmap != null) {
            previewView.setImageBitmap(thumbBitmap)
            container.addView(
                previewView,
                LinearLayout.LayoutParams(dp(140), dp(140)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(8)
                },
            )
        }

        val retryBtn = Button(themed).apply {
            text = "既存の見本で再判定"
            isAllCaps = false
            textSize = 12.5f
        }
        if (row.manualFormId.isBlank()) {
            container.addView(retryBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }

        val searchBox = EditText(themed).apply {
            hint = "正しいポケモン名（日本語・英語）"
            isSingleLine = true
            textSize = 14f
        }
        container.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        var displayedSpecies = initialCandidates
        val adapter = ArrayAdapter<String>(
            themed,
            android.R.layout.simple_list_item_1,
            displayedSpecies.map { it.displayName }.toMutableList(),
        )
        val listView = ListView(themed).apply {
            this.adapter = adapter
        }
        container.addView(listView, LinearLayout.LayoutParams(-1, dp(220)).apply { topMargin = dp(4) })

        fun updateChoices(q: String) {
            displayedSpecies = if (q.isBlank()) initialCandidates else catalog.searchSpecies(q)
            adapter.clear()
            adapter.addAll(displayedSpecies.map { it.displayName })
            adapter.notifyDataSetChanged()
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateChoices(s?.toString()?.take(80).orEmpty())
            }
        })

        val dialog = AlertDialog.Builder(themed)
            .setTitle("画像の正しい名前・姿を教える")
            .setView(container)
            .setNegativeButton("閉じる", null)
            .create()

        var busy = false
        listView.setOnItemClickListener { _, _, position, _ ->
            if (busy) return@setOnItemClickListener
            val species = displayedSpecies.getOrNull(position) ?: return@setOnItemClickListener
            busy = true
            OverlayIvProcessor.worker.execute {
                val msg = runCatching { AutoIvRecords.selectForm(context, row, species.id) }
                    .getOrElse { "見本の登録に失敗しました" }
                ui.post {
                    busy = false
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
        }

        retryBtn.setOnClickListener {
            if (busy) return@setOnClickListener
            busy = true
            OverlayIvProcessor.worker.execute {
                val msg = runCatching { AutoIvRecords.retryVisual(context, row) }
                    .getOrElse { "見本での再判定に失敗しました" }
                ui.post {
                    busy = false
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
        }

        dialog.setOnDismissListener {
            thumbBitmap?.takeIf { !it.isRecycled }?.recycle()
        }
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }
}
