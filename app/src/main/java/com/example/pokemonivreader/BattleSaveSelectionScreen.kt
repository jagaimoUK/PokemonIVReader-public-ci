package com.example.pokemonivreader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Astra6.3 High compact save screen. Selection is not export; every save is
 * the explicit bottom action. Top/bottom remain fixed while groups scroll.
 */
@Composable
internal fun BattleSaveSelectionScreen(session:BattleRecordingSession,onBack:()->Unit,onSave:()->Unit) {
    val rows=session.selectionRows()
    val model=session.saveList()
    val byId=rows.associateBy{it.id}
    val groups=model?.groups?.map{group->group.displayName to group.rows.mapNotNull{byId[it.id]}}
        ?: listOf("トレーナー不明" to rows)
    val eligible=rows.filter{it.eligible}.map{it.id}.toSet()
    val checked=session.selectedIds.intersect(eligible)
    val all=eligible.isNotEmpty()&&checked==eligible
    val processing=session.busy
    val status=session.selectionSaveStatus
    val savedCount=session.selectedSavedCount // receipt updates recompose rows and footer
    Column(Modifier.fillMaxSize().background(Color(0xFF697260)).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            RecordingAction("← 戻る",!processing,onClick=onBack)
            Text("保存する対戦",color=Color(0xFFEBE7D6),fontSize=18.sp,fontWeight=FontWeight.Bold)
            RecordingAction(if(all)"全解除" else "全選択",
                !processing && eligible.isNotEmpty() && (!session.restoredExportUnknown || all),
                onClick={if(all)session.clearSaveSelection() else session.selectAllForSave()})
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(session.restoredExportUnknown)RecordingCard{
                Text("以前の別保存結果を照合できません。保存済みを確認した後、個別保存のみ可能です。",fontSize=12.sp)
                if(!session.permitReviewedIndividual)RecordingAction("保存済みを確認した",!processing,onClick=session::acknowledgePriorSaves)
            }
            groups.forEach{(label,groupRows)->
                val selectable=groupRows.filter{it.eligible}
                val ids=selectable.map{it.id}.toSet()
                val groupChecked=checked.intersect(ids).size
                val state=when {
                    ids.isEmpty()||groupChecked==0 -> ToggleableState.Off
                    groupChecked==ids.size -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                }
                RecordingCard {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        TriStateCheckbox(state=state,onClick={session.toggleSaveGroup(ids)},
                            enabled=!processing && ids.isNotEmpty() && !session.restoredExportUnknown)
                        Text("$label（${ids.size}件）",fontSize=16.sp,fontWeight=FontWeight.Bold)
                    }
                    if(label=="トレーナー不明")Text("未分類・同一人物と判断しません。",fontSize=12.sp)
                    selectable.forEach { row->
                        val saved=session.isClipAlreadySaved(row)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(checked=row.id in checked,onCheckedChange={session.toggleSaveSelection(row.id)},
                                enabled=!processing)
                            Column(Modifier.weight(1f)) {
                                Text(clipTime(row.fromUs)+" ～ "+clipTime(row.toUs))
                                val tags=buildList {
                                    if(row.kind==BattleTrainerSaveList.Kind.PARTIAL)add("一部のみ")
                                    if(row.duplicatePending)add("重複の可能性")
                                    if(saved)add("保存済み")
                                    if(isEmpty())add("完全")
                                }
                                Text(tags.joinToString("・"),fontSize=12.sp)
                                if(row.kind==BattleTrainerSaveList.Kind.PARTIAL)Text("正式試合の統計には登録しません。",fontSize=12.sp)
                            }
                        }
                    }
                    val resultCount=groupRows.count{it.kind==BattleTrainerSaveList.Kind.RESULT_ONLY}
                    if(resultCount>0)Text("結果のみ ${resultCount}件（動画保存対象外）",fontSize=12.sp)
                    val skipped=groupRows.count{it.excluded}
                    if(skipped>0)Text("確定重複 ${skipped}件（保存対象外）",fontSize=12.sp)
                }
            }
            model?.excluded?.takeIf{it.isNotEmpty()}?.let{RecordingCard{Text("確定重複 ${it.size}件（保存対象外）",fontSize=12.sp)}}
        }
        RecordingCard {
            Text("${checked.size}件選択　${if(savedCount>0)"保存確認 $savedCount 件" else ""}",fontSize=14.sp)
            when(status){
                BattleRecordingSession.SelectionSaveStatus.FAILED -> Text("保存に失敗しました。保存済みの動画は残ります。",fontSize=12.sp)
                BattleRecordingSession.SelectionSaveStatus.CANCELED -> Text("中止しました。選択と保存済みの動画は残ります。",fontSize=12.sp)
                BattleRecordingSession.SelectionSaveStatus.SUCCESS -> Text(session.message,fontSize=12.sp)
                BattleRecordingSession.SelectionSaveStatus.SAVING -> Text(session.message,fontSize=12.sp)
                else -> Unit
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                RecordingAction(if(processing)"保存を中止" else "キャンセル",true,Modifier.weight(1f),
                    onClick={if(processing)session.cancel() else onBack()})
                val allowed=!processing&&checked.isNotEmpty()&&
                    (!session.restoredExportUnknown||(session.permitReviewedIndividual&&checked.size==1))
                RecordingAction(if(processing)"保存中…" else if(status==BattleRecordingSession.SelectionSaveStatus.FAILED)"再試行" else "選択した${checked.size}件を保存",
                    allowed,Modifier.weight(1.6f),primary=true,onClick=onSave)
            }
        }
    }
}
