package com.example.pokemonivreader

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast

/** First opt-in and scoped enrollment only; never displays a saved bearer credential. */
class DiagnosticUploadSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val fields=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            val margin=(18*resources.displayMetrics.density).toInt()
            setPadding(margin,0,margin,0)
        }
        val origin=EditText(this).apply {
            hint="https://…run.app"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine=true
        }
        val token=EditText(this).apply {
            hint="端末専用の送信キー"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine=true
            importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        fields.addView(origin); fields.addView(token)
        val dialog=AlertDialog.Builder(this)
            .setTitle("診断ログの自動送信")
            .setMessage("状態："+(if (DiagnosticUpload.needsCredentials) "認証またはURLの再設定が必要" else if (DiagnosticUpload.enabled) "有効" else "無効")+
                "\n設定後のエラーだけを送ります。画像・名前・検索式・CP・個体値は含めません。手動共有はこれまでどおり使えます。未送信分は最大40件・7日です。変更・無効化すると未送信分だけ消去します。")
            .setView(fields).setPositiveButton("保存して有効化",null)
            .setNeutralButton("無効化",null).setNegativeButton("閉じる") { _,_ -> finish() }
            .setOnCancelListener { finish() }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        fun applyConfig(newOrigin: String?, newToken: String?) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=false
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=false
            DiagnosticUpload.configure(applicationContext,newOrigin,newToken) { ok ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (ok) {
                        token.text.clear()
                        dialog.dismiss()
                        Toast.makeText(this,if (newOrigin==null) "自動送信を無効にしました" else "自動送信を有効にしました",Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        Toast.makeText(this,"設定できませんでした。承認済みCloud Run URLと端末専用キーを確認してください。",Toast.LENGTH_LONG).show()
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=true
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=true
                    }
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { applyConfig(origin.text.toString(),token.text.toString()) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { applyConfig(null,null) }
    }
}
