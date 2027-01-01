package com.example.pokemonivreader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Private, excluded from Android auto backup; never media/SAF/shared storage. */
private object BattleDiagnosticDisk {
    private val lock = Any()
    private val revision = MutableStateFlow(0L)
    val updates = revision
    private fun file(context: Context) = AtomicFile(File(context.applicationContext.noBackupFilesDir, "battle_recording_diagnostic_v1.tsv"))

    data class Read(val entries: List<BattleLocalDiagnosticLog.Entry>, val available: Boolean)
    private fun readLocked(context: Context): Read {
        val a = file(context)
        return try {
            val bytes = a.openRead().use { input ->
                // Bounded even if the private file was corrupted.
                val buffer = ByteArray(BattleLocalDiagnosticLog.MAX_BYTES + 1)
                var count = 0
                while (count < buffer.size) {
                    val n = input.read(buffer, count, buffer.size - count)
                    if (n <= 0) break
                    count += n
                }
                if (count > BattleLocalDiagnosticLog.MAX_BYTES) null else buffer.copyOf(count)
            }
            if (bytes == null) Read(emptyList(), false)
            else {
                val text = bytes.toString(Charsets.UTF_8)
                val entries = BattleLocalDiagnosticLog.decode(text)
                // Do not silently replace a corrupted nonempty log.
                Read(entries, text.isEmpty() || entries.isNotEmpty())
            }
        } catch (_: FileNotFoundException) {
            Read(emptyList(), !a.baseFile.exists())
        } catch (_: Exception) {
            Read(emptyList(), false)
        }
    }
    fun read(context: Context): Read = synchronized(lock) {
        try { readLocked(context) } catch (_: Exception) { Read(emptyList(), false) }
    }
    fun append(context: Context, entry: BattleLocalDiagnosticLog.Entry) = synchronized(lock) {
        try {
            val old = readLocked(context)
            if (!old.available) return@synchronized
            val bytes = BattleLocalDiagnosticLog.encode(BattleLocalDiagnosticLog.append(old.entries, entry)).toByteArray(Charsets.UTF_8)
            check(bytes.size <= BattleLocalDiagnosticLog.MAX_BYTES)
            val a = file(context)
            val out = a.startWrite()
            try {
                out.write(bytes)
                a.finishWrite(out)
            } catch (_: Exception) {
                a.failWrite(out)
                return@synchronized
            }
            revision.value += 1L
        } catch (_: Exception) {
            // Diagnostics cannot prevent analysis/save/cancel nor leak exception text.
        }
    }
}

/** Start and terminal logging are intended for operation-level transitions, never per frame. */
internal fun BattleLocalDiagnosticLog.start(
    context: Context, stage: BattleLocalDiagnosticLog.Stage,
    runStartedElapsedMs: Long = SystemClock.elapsedRealtime(), durationMs: Long? = null
): BattleLocalDiagnosticLog.Token {
    val now = SystemClock.elapsedRealtime()
    return startToken(stage, now, runStartedElapsedMs, durationMs).also {
        BattleDiagnosticDisk.append(context, entry(System.currentTimeMillis(), now, runStartedElapsedMs, stage, BattleLocalDiagnosticLog.Result.STARTED, BattleLocalDiagnosticLog.Reason.NONE, video = detail(durationMs)))
    }
}

internal fun BattleLocalDiagnosticLog.finish(
    context: Context, token: BattleLocalDiagnosticLog.Token,
    result: BattleLocalDiagnosticLog.Result, reason: BattleLocalDiagnosticLog.Reason = BattleLocalDiagnosticLog.Reason.NONE,
    durationMs: Long? = null, windowStartMs: Long? = null, windowEndMs: Long? = null,
    scanned: Int? = null, resultCount: Int? = null
) {
    finishEntry(token, System.currentTimeMillis(), SystemClock.elapsedRealtime(), result, reason, durationMs, windowStartMs, windowEndMs, scanned, resultCount)?.let {
        BattleDiagnosticDisk.append(context, it)
    }
}

internal fun BattleLocalDiagnosticLog.event(
    context: Context, stage: BattleLocalDiagnosticLog.Stage, result: BattleLocalDiagnosticLog.Result,
    reason: BattleLocalDiagnosticLog.Reason = BattleLocalDiagnosticLog.Reason.NONE,
    runStartedElapsedMs: Long = SystemClock.elapsedRealtime(), durationMs: Long? = null,
    windowStartMs: Long? = null, windowEndMs: Long? = null, scanned: Int? = null, resultCount: Int? = null
) {
    BattleDiagnosticDisk.append(context, entry(System.currentTimeMillis(), SystemClock.elapsedRealtime(), runStartedElapsedMs, stage, result, reason, video = detail(durationMs, windowStartMs, windowEndMs, scanned, resultCount)))
}

/** Embed inside existing vertical scroll; no nested scrolling, no permissions or sharing. */
@Composable
internal fun BattleLocalDiagnosticLogPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val revision by BattleDiagnosticDisk.updates.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state by produceState(BattleDiagnosticDisk.Read(emptyList(), true), context, revision, expanded) {
        if (expanded) value = withContext(Dispatchers.IO) { BattleDiagnosticDisk.read(context) }
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "処理ログを閉じる" else "処理ログを表示（最新50件）")
        }
        if (expanded) {
            if (!state.available) Text("ログを読み取れません。録画や分析結果には影響しません。")
            else if (state.entries.isEmpty()) Text("処理ログはまだありません。")
            else state.entries.asReversed().forEach { item ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.copyText(), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        try {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("録画処理ログ", item.copyText()))
                            Toast.makeText(context, "このログをコピーしました", Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {
                            Toast.makeText(context, "コピーできませんでした", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("コピー") }
                }
            }
        }
    }
}
