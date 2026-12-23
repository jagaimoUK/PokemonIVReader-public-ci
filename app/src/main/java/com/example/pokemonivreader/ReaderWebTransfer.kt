package com.example.pokemonivreader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.example.pokemonivreader.overlayqueue.ReaderOverlayVisibility
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One explicit tap exports a fresh snapshot. No clipboard monitoring or auto battle. */
internal object ReaderWebTransfer {
    const val MAX_BYTES = 384000
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)

    fun uri(text: String): Uri {
        require(Regex("(?m)^#\\s+\\S").containsMatchIn(text))
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "件数が多いため直接送れません。コピー内容を貼り付けてください。" }
        val payload = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return Uri.parse("${ReaderWebEndpoints.APP}#ivdata=$payload")
    }

    /** Preserve the existing browser-return correlation on the new Web origin. */
    fun automationUri(text: String, nonce: String, digest: String): Uri {
        require(Regex("[0-9a-f]{64}").matches(nonce) && Regex("[0-9a-f]{64}").matches(digest))
        val link = uri(text)
        return link.buildUpon()
            .encodedFragment("${link.encodedFragment}&automation=$nonce&digest=$digest")
            .build()
    }

    fun automate(context: Context, resume: Boolean = false) {
        if (!busy.compareAndSet(false,true)) return
        val app=context.applicationContext
        worker.execute {
            val attempt=runCatching {
                val store=ReaderAutomationStore(app)
                val text=if(resume && store.pending()!=null) store.snapshot() else {
                    val ids=store.records().toSet()
                    require(ids.isNotEmpty()) { "今回の自動読み取りで保存した個体がありません" }
                    AutoIvRecords.prompt(AutoIvRecords.load(app).filter { it.recordId in ids })
                }
                require(text.isNotBlank()) { "計算できる個体がありません。読み取り履歴を確認してください" }
                val request=if(resume)store.pending() ?: store.prepare(text) else store.prepare(text)
                automationUri(text, request.first, request.second)
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    val uri=attempt.getOrThrow()
                    app.startActivity(Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    runCatching { ReaderOverlayVisibility.hideForWebSelection() }.onFailure {
                        android.util.Log.w("ReaderWebTransfer", "automation Web overlay hide failed")
                    }
                } catch (_:Exception) {
                    android.util.Log.w("ReaderWebTransfer", "automation transfer failed")
                } finally {busy.set(false)}
            }
        }
    }

    /** A separate user tap opens the read-only preview. Never call the ordinary/auto fallback. */
    fun openPurificationPreview(
        context: Context,
        snapshot: BoxPurificationPreviewSession.TransferSnapshot,
        stillCurrent: () -> Boolean,
        report: (String) -> Unit,
    ) {
        if (!busy.compareAndSet(false, true)) return report("別の厳選画面を開いています。")
        val app = context.applicationContext
        worker.execute {
            val proof = runCatching { AutoIvRecords.revalidateBoxPurificationPreview(app, snapshot.evidence) }
                .getOrNull()
            val attempt = if (proof == null) null else runCatching {
                BoxPurificationPreviewPacket.fragment(snapshot.evidence.map { it.measured })
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    if (!stillCurrent()) return@post report("読み取り回または設定が変わったため、試算を送っていません。")
                    if (attempt == null || proof == null || !AutoIvRecords.isBoxPurificationProofCurrent(app, proof)) {
                        return@post report("保存済みの実測データが変わったため、試算を送っていません。")
                    }
                    val fragment = attempt.getOrElse { error ->
                        return@post report((error as? IllegalArgumentException)?.message ?: "試算を準備できませんでした。")
                    }
                    val target = Uri.parse("${ReaderWebEndpoints.APP}#$fragment")
                    app.startActivity(Intent(Intent.ACTION_VIEW, target).addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    ReaderOverlayVisibility.hideForWebSelection()
                } catch (_: Exception) {
                    report("ブラウザを開けませんでした。")
                } finally { busy.set(false) }
            }
        }
    }

    fun send(context: Context, report: (String?) -> Unit) {
        if (!busy.compareAndSet(false, true)) {
            report("別の厳選画面を開いています。")
            return
        }
        val app = context.applicationContext
        worker.execute {
            val snapshot = runCatching { AutoIvRecords.prompt(AutoIvRecords.load(app)) }
            Handler(Looper.getMainLooper()).post {
                val issue = try {
                    manualSendIssue(app, snapshot.getOrNull())
                } finally {
                    busy.set(false)
                }
                report(issue)
            }
        }
    }

    private fun manualSendIssue(app: Context, text: String?): String? {
        if (text == null) return "読み取り済みの個体を取得できませんでした。"
        if (text.isBlank()) return "送れる個体がありません。読み取り履歴を確認してください。"
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            return "件数が多いため直接送れません。コピーして厳選画面に貼り付けてください。"
        }
        try {
            val target = uri(text)
            app.startActivity(Intent(Intent.ACTION_VIEW, target)
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            android.util.Log.w("ReaderWebTransfer", "manual Web transfer failed")
            return "厳選画面を開けませんでした。ブラウザを確認してください。"
        }
        runCatching { ReaderOverlayVisibility.hideForWebSelection() }.onFailure {
            android.util.Log.w("ReaderWebTransfer", "manual Web overlay hide failed")
        }
        return null
    }
}
