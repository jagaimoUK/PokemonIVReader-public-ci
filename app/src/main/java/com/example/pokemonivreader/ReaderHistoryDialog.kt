package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.widget.Toast

/** Reuse the existing atomic delete/undo store without leaving the game. */
internal object ReaderHistoryDialog {
    fun show(context: Context) {
        val rows = AutoIvRecords.load(context)
        val entries = rows.groupBy { it.selectionKey }.values.toList()
        val checked = BooleanArray(entries.size) { true }
        val labels = entries.map { records ->
            val row = records.first()
            val cp = if (row.cp > 0) "CP${row.cp}" else "CP未認識"
            val count = if (records.size > 1) "（同じ記録 ${records.size}件）" else ""
            "${row.source.ifBlank { "未認識" }}  $cp  IV ${row.iv}$count"
        }.toTypedArray()
        val builder = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
            .setTitle("履歴管理（全 ${rows.size}件）")
            .setNegativeButton("キャンセル", null)
        if (entries.isNotEmpty()) {
            builder.setMultiChoiceItems(labels, checked) { dialog, which, isChecked ->
                checked[which] = isChecked
                val selected = entries.indices.sumOf { if (checked[it]) entries[it].size else 0 }
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    text = "$selected 件を削除"
                    isEnabled = selected > 0
                }
            }
            builder.setPositiveButton("${rows.size} 件を削除") { _, _ ->
                val keys = entries.indices.filter { checked[it] }.map { entries[it].first().selectionKey }.toSet()
                if (AutoIvRecords.deleteMany(context, keys) < 0) toast(context, "履歴を削除できませんでした")
            }
        } else {
            builder.setMessage("削除できる読み取り履歴はありません。")
        }
        if (AutoIvRecords.canUndo(context)) builder.setNeutralButton("削除を元に戻す") { _, _ ->
            val restored = AutoIvRecords.undoDelete(context)
            toast(context, if (restored < 0) "復元できませんでした" else "${restored}件を元に戻しました")
        }
        val dialog = builder.create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
        dialog.listView?.let { list ->
            checked.indices.forEach { list.setItemChecked(it, checked[it]) }
        }
    }
    private fun toast(context: Context, message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

