package com.example.pokemonivreader

import android.net.Uri
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.sp

@Composable
internal fun BattleRecordingAnalysisPanel(
    session: BattleRecordingSession,
    source: Uri,
    info: BattleClipSource,
    startUs: Long?,
    endUs: Long?,
    ready: Boolean,
    busy: Boolean,
    partialKind: BattlePartialReviewEnvelope.EndKind? = null,
    onSave: (BattleRecordingReview) -> Unit,
    onSelect: (Long, Long) -> Unit,
    onJump: (Long) -> Unit,
) {
    Text("分析のHP・ゲージは画面上の候補です。", fontSize = 12.sp)
    if (partialKind != null) Text("部分録画：初手・選出順・勝敗は未確定。正式試合の統計には登録しません。", fontSize = 12.sp)
    RecordingAction("選択試合を分析", ready && !busy && startUs != null && endUs != null && startUs < endUs, primary = true, onClick = {
        if (startUs != null && endUs != null) session.analyze(source, info, startUs, endUs, partialKind)
    })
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
        RecordingAction(if (partialKind != null) "部分分析JSONを端末に保存" else "分析JSONを保存", !busy, primary = true, onClick = { onSave(result) })
    }
}

@Composable
internal fun BattleRecordingCandidateList(session: BattleRecordingSession, ready: Boolean, busy: Boolean, onSelect: (Long, Long, BattlePartialReviewEnvelope.EndKind?) -> Unit) {
    val model=session.saveList()
    val allCount=model?.count ?: (session.matches.orEmpty().size+session.reviewMatches.size)
    if(allCount==0)return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val complete=model?.groups?.sumOf{it.complete} ?: session.matches.orEmpty().size
    val partial=model?.groups?.sumOf{it.partial} ?: session.reviewMatches.size
    val pending=model?.groups?.sumOf{it.duplicatePending} ?: session.replayClockReviewCount
    // Today native-verified opponent introduction names are not available;
    // one unknown section is a display grouping, never a trainer identity.
    val label=model?.groups?.singleOrNull()?.displayName ?: "トレーナー不明"
    TextButton(enabled=!busy,onClick={expanded=!expanded}) {
        Text("$label ${allCount}試合候補（完全$complete・部分/要確認$partial）" + if(expanded)" ▲" else " ▼")
    }
    Text("未分類：同一人物とは推測しません。重複保留 ${pending}件。",fontSize=12.sp)
    if(!expanded)return
    val pendingIds=model?.groups?.flatMap{it.rows}?.filter{it.duplicatePending}?.map{it.id}?.toSet().orEmpty()
    session.matches.orEmpty().forEachIndexed { index, match ->
        val from = match.startMs * 1000
        val to = match.endMs * 1000
        TextButton(enabled = ready && !busy, onClick = { onSelect(from, to, null) }) {
            Text("自動確定 ${index + 1}　${clipTime(from)} ～ ${clipTime(to)}"+if("${match.startMs}:${match.endMs}" in pendingIds) "　重複要確認" else "")
        }
    }
    session.reviewMatches.forEachIndexed { index, match ->
        val from = match.startMs * 1000L
        val to = match.endMs * 1000L
        TextButton(enabled = ready && !busy, onClick = { onSelect(from, to, BattlePartialReviewEnvelope.kindFor(match)) }) {
            Text("${if (match.autoSelectable) "部分区間" else "要確認"} ${index + 1}　${clipTime(from)} ～ ${clipTime(to)}\n${match.reason}・選出順は不明（正式試合・統計の対象外）"+if("${match.startMs}:${match.endMs}" in pendingIds) "　重複要確認" else "")
        }
    }
}
