package com.example.pokemonivreader
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId

/** Compact A-style confirmation: source facts only once, then preview. */
@Composable
internal fun BattleOutputNamingDialog(
    draft:BattleOutputNamingDraft,targets:List<BattleOutputNamingDraft.Target>,
    evidence:List<BattleOutputNameCandidate.TimeEvidence>,onDraft:(BattleOutputNamingDraft)->Unit,
    onCancel:()->Unit,onConfirm:(Map<String,BattleOutputNameCandidate.Result.Ready>)->Unit
) {
    val previews=draft.preview(targets)
    val confirmed=draft.confirmed(targets)
    val fresh=targets.filterNot{it.alreadySaved||it.priorApprovedName!=null}
    val nameRows=fresh.distinctBy{it.nameKey}
    val pageSize=12
    var namePage by remember(targets.map{it.id}){mutableStateOf(0)}
    var previewPage by remember(targets.map{it.id}){mutableStateOf(0)}
    AlertDialog(onDismissRequest=onCancel,containerColor=Color(0xFFDBD9C8),title={Text("保存名を確認")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=480.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(fresh.isNotEmpty()){
                Text("元録画の保存日時（日本時間）",fontSize=14.sp)
                evidence.distinctBy{it.kind to it.instant}.take(3).forEach { item->
                    val t=item.instant.atZone(ZoneId.of("Asia/Tokyo"))
                    val label=when(item.kind){
                        BattleOutputNameCandidate.TimeEvidenceKind.ORIGINAL_FILENAME_SUGGESTION -> "元ファイル名"
                        BattleOutputNameCandidate.TimeEvidenceKind.CAPTURE_START_SUGGESTION -> "撮影時刻"
                        BattleOutputNameCandidate.TimeEvidenceKind.MEDIASTORE_ADDED_SUGGESTION -> "端末への追加時刻"
                        else -> "時刻候補"
                    }
                    TextButton(onClick={onDraft(draft.copy(date=t.toLocalDate().toString(),hour=t.hour.toString(),timeUnknown=false))}){
                        Text("$label ${t.toLocalDate()} ${t.hour}時（元保存時刻は未確認）")
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    OutlinedTextField(draft.date,{onDraft(draft.copy(date=it.take(10),timeUnknown=false))},label={Text("年月日 yyyy-mm-dd")},
                        singleLine=true,modifier=Modifier.weight(1.7f), enabled=!draft.timeUnknown)
                    OutlinedTextField(draft.hour,{onDraft(draft.copy(hour=it.take(2),timeUnknown=false))},label={Text("時")},
                        singleLine=true,modifier=Modifier.weight(1f), enabled=!draft.timeUnknown)
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(draft.timeUnknown,{onDraft(draft.copy(timeUnknown=it))});Text("日時未確認のまま")
                }
                Text("対戦種別",fontSize=14.sp)
                listOf(BattleOutputNameCandidate.Mode.GBL to "GBL",BattleOutputNameCandidate.Mode.TOURNAMENT to "大会",
                    BattleOutputNameCandidate.Mode.SCRIM to "スクリム",BattleOutputNameCandidate.Mode.UNCLASSIFIED to "未分類").chunked(2).forEach { pair->
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        pair.forEach{(mode,label)->RecordingAction(label,true,Modifier.weight(1f),primary=draft.mode==mode,onClick={onDraft(draft.copy(mode=mode))})}
                    }
                }
                if(draft.mode==BattleOutputNameCandidate.Mode.TOURNAMENT) {
                    OutlinedTextField(draft.tournament,{onDraft(draft.copy(tournament=it,tournamentUnknown=false))},label={Text("大会名")},
                        singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!draft.tournamentUnknown)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(draft.tournamentUnknown,{onDraft(draft.copy(tournamentUnknown=it))});Text("大会名未確認")
                    }
                }
                Text("相手トレーナー（${nameRows.size}件）",fontSize=14.sp)
                if(fresh.size>1)TextButton(onClick={
                    val unknown=fresh.filter{draft.nameFor(it)==BattleOutputNameCandidate.Field.NeedsChoice}.map{it.nameKey}
                    onDraft(draft.copy(unknownNames=draft.unknownNames+unknown))
                }){Text("未入力の相手を未確認にする")}
                nameRows.drop(namePage*pageSize).take(pageSize).forEach{t->
                    OutlinedTextField(draft.names[t.nameKey]?:t.verifiedName.orEmpty(),
                        {onDraft(draft.copy(names=draft.names+(t.nameKey to it),unknownNames=draft.unknownNames-t.nameKey))},
                        label={Text(clipTime(t.fromUs)+" の相手")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=t.nameKey !in draft.unknownNames)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(t.nameKey in draft.unknownNames,{yes->onDraft(draft.copy(unknownNames=if(yes)draft.unknownNames+t.nameKey else draft.unknownNames-t.nameKey))})
                        Text("相手未確認")
                    }
                }
                if(nameRows.size>pageSize)Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    TextButton(enabled=namePage>0,onClick={namePage--}){Text("前へ")}
                    Text("${namePage*pageSize+1}〜${minOf((namePage+1)*pageSize,nameRows.size)}/${nameRows.size}",fontSize=12.sp)
                    TextButton(enabled=(namePage+1)*pageSize<nameRows.size,onClick={namePage++}){Text("次へ")}
                }
            }
            Text("保存名（${targets.size}件）",fontSize=14.sp)
            previews.drop(previewPage*pageSize).take(pageSize).forEach{p->
                if(p.target.alreadySaved)Text("保存済み：既存ファイルを確認します",fontSize=12.sp)
                else when(val r=p.result){
                    is BattleOutputNameCandidate.Result.Ready -> {
                        Text(r.stem+"~識別子."+r.extension,fontSize=12.sp)
                        if(p.target.priorApprovedName!=null)Text("前回の保存名で再試行",fontSize=12.sp)
                        if(r.changedComponents.isNotEmpty())Text("禁止記号などを安全な表記に変更しました。",fontSize=12.sp)
                    }
                    is BattleOutputNameCandidate.Result.NeedsChoice -> Text(r.reason,color=Color(0xFF803E29),fontSize=12.sp)
                    else -> Text("個別出力を確認してください。",fontSize=12.sp)
                }
            }
            if(previews.size>pageSize)Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(enabled=previewPage>0,onClick={previewPage--}){Text("前の保存名")}
                Text("${previewPage*pageSize+1}〜${minOf((previewPage+1)*pageSize,previews.size)}/${previews.size}",fontSize=12.sp)
                TextButton(enabled=(previewPage+1)*pageSize<previews.size,onClick={previewPage++}){Text("次の保存名")}
            }
            Text("既存保存は改名せず、重複保存しません。",fontSize=12.sp)
        }
    },confirmButton={RecordingAction("確認して保存",confirmed!=null,primary=true,onClick={confirmed?.let(onConfirm)})},
       dismissButton={RecordingAction("キャンセル",true,onClick=onCancel)})
}
