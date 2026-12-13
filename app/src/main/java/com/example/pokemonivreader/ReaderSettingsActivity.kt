package com.example.pokemonivreader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.pokemonivreader.overlayqueue.GoAutomationLogActivity
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class ReaderSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { SettingsScreen() }
            }
        }
    }

    @Composable
    private fun SettingsScreen() {
        var notifications by rememberSaveable { mutableStateOf(false) }
        BackHandler(notifications) { notifications = false }
        val client = remember { SystemToastClient(applicationContext) }
        var toastSummary by remember { mutableStateOf("任意。スクショなどのシステムトーストを対象") }
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            TextButton(onClick = { if (notifications) notifications = false else finish() }) { Text("戻る") }
            if (notifications) {
                ToastNotificationsScreen(client) { toastSummary = it }
            } else Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("設定", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                SettingsHeading("表示・通知")
                SettingsLink("画面下部の通知を減らす", toastSummary, "reader-toast-settings") { notifications = true }
                HorizontalDivider()
                SettingsHeading("データ管理")
                SettingsLink("履歴・検索キューのバックアップ", "保存データをエクスポート・復元") { open(ReaderBackupActivity::class.java) }
                SettingsLink("確認済み個体の同期", "個体の同期内容を確認") { open(ReaderIndividualSyncActivity::class.java) }
                HorizontalDivider()
                SettingsHeading("ヘルプ・診断")
                SettingsLink("読み取りの停止ログ", "BOXや読み取りのトラブルを確認") { open(ReaderDiagnosticExportActivity::class.java) }
                SettingsLink("自動入力の停止ログ", "検索や自動入力のトラブルを確認") { open(GoAutomationLogActivity::class.java) }
            }
        }
    }

    @Composable
    private fun ToastNotificationsScreen(client: SystemToastClient, reportSummary: (String) -> Unit) {
        val scope = rememberCoroutineScope()
        var availability by remember { mutableStateOf(client.connection()) }
        var last by remember { mutableStateOf(client.lastVerified()) }
        var current by remember { mutableStateOf<ToastMode?>(null) }
        var restorable by remember { mutableStateOf(client.canRestore()) }
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        var detail by rememberSaveable { mutableStateOf(false) }
        var confirm by remember { mutableStateOf<ToastAction?>(null) }

        fun perform(action: ToastAction) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    val result = client.perform(action)
                    current = result.mode
                    if (result.mode != null) {
                        val checked = SystemToastObservation(result.mode, System.currentTimeMillis())
                        last = checked
                        client.rememberVerified(checked)
                        reportSummary(if (result.mode == ToastMode.IGNORE) "最終確認：非表示" else "最終確認：非表示ではありません")
                    }
                    if (result.result.isNotEmpty() || action != ToastAction.READ) message = result.result
                    restorable = client.canRestore()
                    availability = client.connection()
                } finally { busy = false }
            }
        }
        fun refresh() {
            availability = client.connection()
            if (availability == ToastConnection.READY) perform(ToastAction.READ) else current = null
        }
        DisposableEffect(client) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
            val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
                if (code == TOAST_REQUEST_CODE) {
                    if (result != android.content.pm.PackageManager.PERMISSION_GRANTED) message = "許可されませんでした。通常機能はそのまま使えます。"
                    refresh()
                }
            }
            val received = Shizuku.OnBinderReceivedListener { refresh() }
            val died = Shizuku.OnBinderDeadListener { current = null; refresh() }
            lifecycle.addObserver(observer)
            Shizuku.addRequestPermissionResultListener(permission)
            Shizuku.addBinderReceivedListener(received)
            Shizuku.addBinderDeadListener(died)
            onDispose {
                lifecycle.removeObserver(observer)
                Shizuku.removeRequestPermissionResultListener(permission)
                Shizuku.removeBinderReceivedListener(received)
                Shizuku.removeBinderDeadListener(died)
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("reader-toast-panel"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("画面下部の通知を減らす", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text("任意の機能です。スクショなど、Androidシステムが画面下部に短く出す表示を減らします。通知欄やすべてのアプリの通知を消す機能ではありません。")
            if (busy) Text("確認・処理中…")
            val mode = current
            if (mode != null) {
                Text(if (mode == ToastMode.IGNORE) "現在：非表示" else "現在：非表示ではありません")
            } else {
                Text("現在の設定：未確認")
                last?.let {
                    val value = if (it.mode == ToastMode.IGNORE) "非表示" else "非表示ではありません"
                    Text("最終確認：$value（${DateFormat.getDateTimeInstance().format(Date(it.time))}）")
                }
            }
            if (message.isNotBlank()) Text(message)
            when (availability) {
                ToastConnection.MISSING -> {
                    Text("無料の補助アプリ Shizuku が必要です。対応するAndroidではPC・rootは不要です。")
                    Button(onClick = { openUri("https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api") }) { Text("Shizukuをインストール") }
                    TextButton(onClick = { detail = !detail }) { Text(if (detail) "導入手順を閉じる" else "導入手順を見る") }
                }
                ToastConnection.STOPPED -> {
                    Text(if (restorable) "元に戻すにはShizukuをもう一度起動してください。" else "Shizukuが起動していません。")
                    Button(onClick = { openShizuku() }) { Text("Shizukuを開く") }
                    TextButton(onClick = { detail = !detail }) { Text(if (detail) "起動手順を閉じる" else "起動手順を見る") }
                }
                ToastConnection.UNSUPPORTED -> Text("この接続方式またはShizukuのバージョンは未対応です。通常機能には影響しません。")
                ToastConnection.PERMISSION -> {
                    Text("通知の状態確認・変更のため、Shizukuで読み取りアプリを許可してください。")
                    Button(onClick = {
                        runCatching { client.request() }.onFailure {
                            message = "許可の画面を開けません。Shizuku側で起動状況や許可を確認してください。"
                        }
                    }) { Text("許可する") }
                    if (message.isNotBlank()) TextButton(onClick = { openShizuku() }) { Text("Shizukuを開く") }
                }
                ToastConnection.READY -> {
                    if (mode != null && mode != ToastMode.IGNORE && !restorable) {
                        Text("スクショ以外のシステムトーストも非表示になることがあります。")
                        Button(enabled = !busy, onClick = { confirm = ToastAction.SUPPRESS }) { Text("通知を減らす") }
                    }
                    if (restorable) {
                        Button(enabled = !busy, onClick = { confirm = ToastAction.RESTORE }) { Text("元の設定に戻す") }
                    } else if (mode == ToastMode.IGNORE) {
                        Text("このアプリには元の設定が記録されていません。")
                        TextButton(enabled = !busy, onClick = { confirm = ToastAction.ALLOW }) { Text("表示を許可する") }
                    }
                    if (mode == null || message.isNotBlank()) {
                        TextButton(enabled = !busy, onClick = { perform(ToastAction.READ) }) { Text("状態を確認") }
                    }
                    if (mode == ToastMode.IGNORE) {
                        Text("Shizukuを停止しても設定は通常維持されます。ほかのアプリで使っていなければ、Shizukuの右上のメニューで「Shizukuを停止する」を選べます。表示はバージョンで異なります。")
                        TextButton(onClick = { openShizuku() }) { Text("Shizukuを開く") }
                        TextButton(onClick = { finish() }) { Text("このまま利用する") }
                    }
                }
            }
            if (detail && availability in listOf(ToastConnection.MISSING, ToastConnection.STOPPED)) {
                Text("1. Androidの設定で開発者向けオプションとワイヤレスデバッグを有効にする。\n2. Shizukuでペアリングを選び、Androidに表示されたコードで接続。\n3. Shizukuを起動し、読み取りアプリのこの画面に戻って許可する。")
                TextButton(onClick = { openUri("https://shizuku.rikka.app/guide/setup/") }) { Text("端末別の公式手順を開く") }
            }
        }
        confirm?.let { action ->
            val label = when (action) {
                ToastAction.SUPPRESS -> "通知を減らす"
                ToastAction.RESTORE -> "元に戻す"
                ToastAction.ALLOW -> "表示を許可する"
                ToastAction.READ -> "確認"
            }
            val note = when(action) {
                ToastAction.SUPPRESS -> "スクショ以外のシステムトーストにも影響します。変更前の設定を記録し、ここから戻せます。"
                ToastAction.ALLOW -> "元の状態への復元ではなく、システムトーストを表示できる設定に変更します。"
                else -> "記録した元の設定を確認して戻します。他の方法で変更されていた場合は上書きしません。"
            }
            AlertDialog(onDismissRequest = { confirm = null }, title = { Text(label) }, text = { Text(note) },
                confirmButton = { TextButton(onClick = { confirm = null; perform(action) }) { Text(label) } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("キャンセル") } })
        }
    }

    private fun open(type: Class<*>) { startActivity(Intent(this, type)) }
    private fun openUri(uri: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
    }
    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage(SHIZUKU_MANAGER)
        if (launch != null) runCatching { startActivity(launch) }
        else openUri("https://shizuku.rikka.app/guide/setup/")
    }
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SettingsLink(title: String, summary: String, tag: String = "reader-settings-row", open: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(summary) },
        modifier = Modifier.fillMaxWidth().testTag(tag).clickable(onClick = open))
}
