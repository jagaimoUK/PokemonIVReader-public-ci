package com.example.pokemonivreader.overlayqueue

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import android.provider.Settings
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.pokemonivreader.LowScoreWebShortcut
import com.example.pokemonivreader.readerquickmenu.ReaderCleanupStore
import android.graphics.drawable.GradientDrawable

/** Import via Android Sharesheet, or paste while this Activity is foreground.
 * Never attempts to read the clipboard from an overlay/background Service.
 */
class OverlayCopyQueueImportActivity : Activity() {
    internal companion object {
        fun isDirectImportIntent(intent: Intent?): Boolean {
            if (intent == null) return false
            return (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) ||
                (intent.action == Intent.ACTION_VIEW &&
                    intent.data?.scheme == "pokemonivreader" && intent.data?.host == "import")
        }
    }

    private var entry: EditText? = null
    private var submit: Button? = null
    private var manualUiBuilt = false
    private val store by lazy { OverlayQueueStore(this) }
    private var pendingOverlayPermission: Boolean? = null
    private var pendingExternalHandoff = false
    private var importing = false
    private var importGeneration = 0
    private var queuedExternalRaw: String? = null
    @Volatile private var activeImportThread: Thread? = null

    internal fun awaitImportForTest(timeoutMs: Long = 5_000L) {
        activeImportThread?.join(timeoutMs)
    }

    override fun onDestroy() {
        if (!importing) runCatching { store.close() }
        super.onDestroy()
    }
    private fun dp(n: Int): Int = (resources.displayMetrics.density * n + .5f).toInt()
    private fun notifyUser(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun ensureManualUi() {
        if (manualUiBuilt) return
        manualUiBuilt = true
        title = "厳選リスト取り込み"
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        body.addView(TextView(this).apply {
            text = "Webの「オーバーレイ用にコピー」または「Androidへ送る」を使うと、個体値とCPも引き継げます。従来の検索式・名前の2行ペアも取り込めます。"
            textSize = 15f
        })
        val edit = EditText(this).apply {
            hint = "検索式\nニックネーム\n検索式\nニックネーム…"
            minLines = 9
            maxLines = 16
            isSingleLine = false
            setTextIsSelectable(true)
            gravity = Gravity.TOP or Gravity.START
            setHorizontallyScrolling(false)
        }
        entry = edit
        body.addView(edit, LinearLayout.LayoutParams(-1, dp(255)))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val paste = Button(this).apply {
            text = "貼り付け"
            setOnClickListener {
                try {
                    val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = manager.primaryClip
                    val data = clip?.getItemAt(0)?.coerceToText(this@OverlayCopyQueueImportActivity)?.toString()
                    if (data.isNullOrEmpty()) notifyUser("クリップボードが空です") else edit.setText(data)
                } catch (e: Exception) { notifyUser("貼り付けに失敗しました: ${e.localizedMessage}") }
            }
        }
        buttons.addView(paste, LinearLayout.LayoutParams(0, dp(52), 1f))
        val importButton = Button(this).apply {
            text = "取り込む"
            setOnClickListener { import() }
        }
        submit = importButton
        buttons.addView(importButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        body.addView(buttons)
        body.addView(Button(this).apply {
            text = "オーバーレイを表示"
            setOnClickListener { showOrRequestOverlay() }
        })
        body.addView(Button(this).apply {
            text = "低スコア個体を検索（Web）"
            setTextColor(Color.rgb(234, 243, 235))
            background = GradientDrawable().apply {
                setColor(Color.rgb(81, 108, 93))
                cornerRadius = dp(24).toFloat()
            }
            setOnClickListener {
                if (!LowScoreWebShortcut.open(this@OverlayCopyQueueImportActivity)) {
                    notifyUser("ブラウザを開けませんでした。厳選Webアプリを直接開いてください。")
                }
            }
        })
        body.addView(Button(this).apply {
            text = "履歴から選ぶ"
            setOnClickListener {
                val sessions = store.sessions()
                if (sessions.isEmpty()) notifyUser("履歴がありません") else {
                    val labels = sessions.map { session ->
                        val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.createdAt))
                        "$date / ${session.count}件"
                    }.toTypedArray()
                    AlertDialog.Builder(this@OverlayCopyQueueImportActivity).setTitle("取り込み履歴")
                        .setItems(labels) { _, index -> store.currentSessionId = sessions[index].id; showOrRequestOverlay() }
                        .setNegativeButton("戻る", null).show()
                }
            }
        })
        body.addView(Button(this).apply {
            text = "Androidの履歴・検索キューをバックアップ"
            setOnClickListener {
                startActivity(Intent(this@OverlayCopyQueueImportActivity,
                    com.example.pokemonivreader.ReaderBackupActivity::class.java))
            }
        })
        val closeButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        closeButtons.addView(Button(this).apply {
            text = "画面を閉じる"
            setOnClickListener { returnToGame() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        closeButtons.addView(Button(this).apply {
            text = "オーバーレイ終了"
            setOnClickListener { OverlayCopyQueueController.get(this@OverlayCopyQueueImportActivity).hide(); returnToGame() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        body.addView(closeButtons)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.WHITE) }
        scroll.addView(body)
        setContentView(scroll)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val direct = isDirectImportIntent(intent)
        if (!direct) {
            ensureManualUi()
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        if (savedInstanceState?.containsKey("overlay_cleanup") == true) {
            pendingOverlayPermission = savedInstanceState.getBoolean("overlay_cleanup")
            pendingExternalHandoff = savedInstanceState.getBoolean("overlay_external_handoff")
        }
        if (savedInstanceState == null) applyIncoming(intent)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncoming(intent)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        pendingOverlayPermission?.let { outState.putBoolean("overlay_cleanup", it) }
        outState.putBoolean("overlay_external_handoff", pendingExternalHandoff)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        val cleanup = pendingOverlayPermission ?: return
        if (Settings.canDrawOverlays(this)) {
            pendingOverlayPermission = null
            val external = pendingExternalHandoff
            pendingExternalHandoff = false
            showOrRequestOverlay(cleanup, fromExternalHandoff = external)
        } else if (!manualUiBuilt) {
            ensureManualUi()
        }
    }
    // Only an explicit Web share/deep link automatically imports. Manual paste stays manual.
    private fun applyIncoming(intent: Intent?) {
        if (intent == null) return
        val incoming = when {
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true ->
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            intent.action == Intent.ACTION_VIEW &&
                intent.data?.scheme == "pokemonivreader" && intent.data?.host == "import" -> {
                try {
                    val encoded = intent.data?.getQueryParameter("payload") ?: ""
                    require(encoded.length in 1..240000)
                    val decoded = Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP)
                    require(decoded.size in 1..180000)
                    String(decoded, Charsets.UTF_8)
                } catch (_: Exception) {
                    notifyUser("送信データを読み取れません。共有メニューから送り直してください。")
                    null
                }
            }
            else -> null
        }
        if (!incoming.isNullOrBlank()) {
            ReaderOverlayVisibility.hideForWebSelection()
            if (manualUiBuilt && !ReaderCleanupStore.isCleanupPayload(incoming)) entry?.setText(incoming)
            importRaw(incoming, fromExternalHandoff = true)
        } else if (isDirectImportIntent(intent)) {
            ensureManualUi()
        }
    }
    private fun showOrRequestOverlay(cleanup: Boolean = false, fromExternalHandoff: Boolean = false) {
        if (!Settings.canDrawOverlays(this)) {
            pendingOverlayPermission = cleanup
            pendingExternalHandoff = fromExternalHandoff
            notifyUser("保存済みのリストを表示するには「他のアプリの上に表示」を許可してください")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        ReaderOverlayVisibility.hideForWebSelection()
        val controller = OverlayCopyQueueController.get(this)
        if (fromExternalHandoff) {
            var gameLaunched = false
            val displayedOrScheduled = controller.showAfterGameForeground(cleanup) {
                GoGameLaunch.open(this).also { gameLaunched = it }
            }
            if (!gameLaunched) {
                notifyUser("保存済みのリストを使うには、ホーム画面からPokémon GOを開いてください")
            }
            if (!displayedOrScheduled) {
                notifyUser("GOの全画面を確認できません。検索リストは保存済みです。")
            }
            finishAndRemoveTask()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        val displayed = if (cleanup) controller.showReaderCleanup() else controller.onImported()
        if (displayed) returnToGame() else ensureManualUi()
    }

    private fun returnToGame() {
        if (!GoGameLaunch.open(this)) {
            notifyUser("保存済みのリストを使うには、ホーム画面からPokémon GOを開いてください")
        }
        finishAndRemoveTask()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
    private fun import() = importRaw(entry?.text?.toString().orEmpty(), fromExternalHandoff = false)
    private fun drainQueuedExternalImport(): Boolean {
        val next = queuedExternalRaw ?: return false
        queuedExternalRaw = null
        importRaw(next, fromExternalHandoff = true)
        return true
    }
    private fun importRaw(raw: String, fromExternalHandoff: Boolean = false) {
        if (importing) {
            if (fromExternalHandoff) {
                queuedExternalRaw = raw
            } else {
                notifyUser("前の取り込みを保存中です")
            }
            return
        }
        if (raw.length > 2_000_000) {
            if (fromExternalHandoff) ensureManualUi()
            notifyUser("入力が大きすぎます。分けて取り込んでください")
            return
        }
        // Non-selected search-only data goes directly to the READER overlay,
        // never to the nickname queue or its SQLite copy/check history.
        if (ReaderCleanupStore.isCleanupPayload(raw)) {
            val gen = ++importGeneration
            importing = true
            submit?.isEnabled = false
            activeImportThread = Thread {
                try {
                    val count = ReaderCleanupStore(this).importPayload(raw)
                    runOnUiThread {
                        if (gen != importGeneration || isFinishing || isDestroyed) return@runOnUiThread
                        importing = false
                        submit?.isEnabled = true
                        if (drainQueuedExternalImport()) return@runOnUiThread
                        notifyUser("非厳選検索式を" + count + "件保存しました")
                        showOrRequestOverlay(cleanup = true, fromExternalHandoff = fromExternalHandoff)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (gen != importGeneration || isFinishing || isDestroyed) return@runOnUiThread
                        importing = false
                        submit?.isEnabled = true
                        if (drainQueuedExternalImport()) return@runOnUiThread
                        ensureManualUi()
                        entry?.setText(raw)
                        notifyUser("非厳選検索式を保存できませんでした: " + e.localizedMessage)
                    }
                } finally {
                    activeImportThread = null
                }
            }.also { it.start() }
            return
        }
        val parsed = try { OverlayPairParser.parse(raw) }
        catch (e: Exception) {
            ensureManualUi()
            entry?.setText(raw)
            entry?.error = e.message
            notifyUser(e.message ?: "入力形式に問題があります")
            return
        }
        if (parsed.size > 10_000) {
            if (fromExternalHandoff) ensureManualUi()
            notifyUser("1回の取り込み上限は10,000件です")
            return
        }
        val gen = ++importGeneration
        importing = true
        submit?.isEnabled = false
        activeImportThread = Thread {
            try {
                store.importPairs(parsed)
                runOnUiThread {
                    if (gen != importGeneration || isFinishing || isDestroyed) return@runOnUiThread
                    importing = false
                    submit?.isEnabled = true
                    if (drainQueuedExternalImport()) return@runOnUiThread
                    showOrRequestOverlay(cleanup = false, fromExternalHandoff = fromExternalHandoff)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (gen != importGeneration || isFinishing || isDestroyed) return@runOnUiThread
                    importing = false
                    submit?.isEnabled = true
                    if (drainQueuedExternalImport()) return@runOnUiThread
                    ensureManualUi()
                    entry?.setText(raw)
                    notifyUser("保存に失敗しました: " + e.localizedMessage)
                }
            } finally {
                activeImportThread = null
            }
        }.also { it.start() }
    }

}
