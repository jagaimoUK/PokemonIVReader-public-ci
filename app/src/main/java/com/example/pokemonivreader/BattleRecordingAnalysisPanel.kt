package com.example.pokemonivreader

import android.net.Uri
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState

@Composable
internal fun BattleRecordingAnalysisPanel(
    session: BattleRecordingSession,
    source: Uri,
    info: BattleClipSource,
    startUs: Long?,
    endUs: Long?,
    ready: Boolean,
    busy: Boolean,
    onSave: (BattleRecordingReview) -> Unit,
    onSelect: (Long, Long) -> Unit,
    onJump: (Long) -> Unit,
) {
    Text("試験版です。HPとゲージは画面の塗りから推定した候補です。精度は未検証で、技やエネルギーは確定しません。")
    Button(enabled = !busy, onClick = { session.detect(source, info) }) { Text("対戦区間を見つける") }
    session.matches.orEmpty().forEachIndexed { index, match ->
        val from = match.startMs * 1000
        val to = match.endMs * 1000
        TextButton(enabled = ready && !busy, onClick = { onSelect(from, to) }) {
            Text("試合候補 ${index + 1}　${clipTime(from)} ～ ${clipTime(to)}")
        }
    }
    Button(enabled = ready && !busy && startUs != null && endUs != null && startUs < endUs, onClick = {
        if (startUs != null && endUs != null) session.analyze(source, info, startUs, endUs)
    }) { Text("選んだ範囲を分析") }
    session.controller?.let { pause ->
        when (pause.state.collectAsState().value) {
            BattleRecordingPause.State.RUNNING -> TextButton(onClick = pause::pause) { Text("分析を一時停止") }
            BattleRecordingPause.State.PAUSING -> Text("一時停止しています…")
            BattleRecordingPause.State.PAUSED -> TextButton(onClick = pause::resume) { Text("分析を再開") }
        }
    }
    session.review?.takeIf { it.startUs == startUs && it.endUs == endUs }?.let { result ->
        Text("分析した範囲　${clipTime(result.startUs)} ～ ${clipTime(result.endUs)}")
        Text("観測 ${result.points.size}件　重要場面から元の録画位置を確認")
        result.scenes.forEach { frame ->
            val label = when (frame) {
                result.points.first() -> "最初の観測"
                result.points.last() -> "最後の観測"
                else -> "HP表示の変化"
            }
            val hp = frame.reading
            fun percent(value: Int?) = value?.let { "${it / 10.0}%" } ?: "不明"
            TextButton(enabled = ready && !busy, onClick = { onJump(frame.ptsUs) }) {
                Text("${clipTime(frame.ptsUs)}　$label\nHP 自分 ${percent(hp?.ownHp)}　相手 ${percent(hp?.opponentHp)}" +
                    "\nゲージ 1 ${percent(hp?.leftGauge)}　2 ${percent(hp?.rightGauge)}")
            }
        }
        Button(enabled = !busy, onClick = { onSave(result) }) { Text("厳選アプリ用の分析ファイルを保存") }
    }
}
