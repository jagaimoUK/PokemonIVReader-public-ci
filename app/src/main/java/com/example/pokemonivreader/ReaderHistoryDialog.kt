package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.widget.Toast

/** Reuse the existing atomic delete/undo store without leaving the game. */
internal object ReaderHistoryDialog {
    fun show(context: Context) {
        val groups = AutoIvRecords.speciesGroups(context)
        val total = groups.sumOf { it.count }
        val checked = BooleanArray(groups.size) { true }
        val labels = groups.map { "${it.species}（${it.count}件）" }.toTypedArray()
        val builder = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
            .setTitle("履歴管理（全 ${total}件）")
            .setNegativeButton("キャンセル", null)
        if (groups.isNotEmpty()) {
            builder.setMultiChoiceItems(labels, checked) { dialog, which, isChecked ->
                checked[which] = isChecked
                val selected = groups.indices.sumOf { if (checked[it]) groups[it].count else 0 }
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    text = "$selected 件を削除"
                    isEnabled = selected > 0
                }
            }
            builder.setPositiveButton("$total 件を削除") { _, _ ->
                val keys = groups.indices.filter { checked[it] }.flatMap { groups[it].keys }.toSet()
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

