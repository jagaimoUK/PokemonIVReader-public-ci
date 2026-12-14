package com.example.pokemonivreader.overlayqueue
import android.app.Application
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
class GoAutomationMetricsTest {
 @Test fun aggregatesPersistClampAndRejectSensitiveLabels(){
  val c=RuntimeEnvironment.getApplication() as Context
  val m=GoAutomationMetrics(c);m.clear()
  m.record("ocr",100);m.record("ocr",300,false);m.record("a-private-search-query",999)
  val report=GoAutomationMetrics(c).report()
  assertTrue(report.contains("通常OCR：2回／失敗1回／平均200ms"))
  assertFalse(report.contains("a-private-search-query"))
  m.record("capture",-100);assertTrue(m.report().contains("画面取得：1回／失敗0回／平均0ms"))
  assertEquals("reason_cp",GoAutomationMetrics.failureEvent("CP不一致：private"))
  assertEquals("reason_cancel",GoAutomationMetrics.failureEvent("停止しました"))
  m.clear();assertTrue(m.report().contains("まだ計測データがありません"))
 }
 @Test fun stopLogPersistsIsBoundedAndContainsOnlyStructuredEvidence(){
  val c=RuntimeEnvironment.getApplication() as Context
  val m=GoAutomationMetrics(c);m.clear()
  val scene=GoWorkflowPolicy.Scene(list=true,count=1,keyboard=true,
   lines=listOf(GoWorkflowPolicy.Line("secret nickname",GoWorkflowPolicy.Box(1,1,2,2))),diagnostic="private OCR")
  repeat(55){m.recordStop("SEARCH","RESULTS","reason_timeout",scene)}
  m.recordStop("private query","RESULTS","reason_timeout",scene)
  val report=GoAutomationMetrics(c).exportReport()
  assertEquals(50,report.lines().count{it.contains(" / SEARCH / RESULTS / reason_timeout")})
  assertTrue(report.contains("キーボード=true 件数=1"))
  assertFalse(report.contains("secret nickname"));assertFalse(report.contains("private"))
  m.clear();assertTrue(m.stopReport().contains("停止記録はありません"))
 }

 @Test fun detailedStopShowsObservationAndInputSequenceWithoutRawValues() {
  val c = RuntimeEnvironment.getApplication() as Context
  val metrics = GoAutomationMetrics(c)
  metrics.clear()
  val trace = GoAutomationTrace("INDIVIDUAL_SEQUENCE", 100, expectedCp = 1499)
  val box = GoWorkflowPolicy.Box(1, 1, 2, 2)
  val scene = GoWorkflowPolicy.Scene(
   list = true, count = 1, keyboard = true,
   cards = listOf(GoWorkflowPolicy.Card(1499, box, "secret nickname")),
   lines = listOf(GoWorkflowPolicy.Line("secret query", box)), diagnostic = "secret OCR",
  )
  trace.add(110, "INPUT_SEARCH", "WRITE_INPUT_CONNECTION")
  trace.observe(210, "RESULTS", scene, "source=DISPLAY")
  trace.observe(310, "RESULTS", scene, "source=DISPLAY")
  val reason = GoAutomationMetrics.failureDetail("画面が変わったため停止しました secret message")
  metrics.recordStop("SEARCH", "RESULTS", "reason_other", scene, trace, reason)

  val report = GoAutomationMetrics(c).exportReport()
  assertTrue(report.contains("schema=2"))
  assertTrue(report.contains("detail=screen_changed"))
  assertTrue(report.contains("+10ms INPUT_SEARCH WRITE_INPUT_CONNECTION"))
  assertTrue(report.contains("+110ms RESULTS OBSERVED source=DISPLAY"))
  assertTrue(report.contains("matchingCards=1"))
  assertTrue(report.contains("x2, last=+210ms"))
  assertFalse(report.contains("secret"))
  assertFalse(report.contains("1499"))
 }

 @Test fun prevResetDiagnosticsKeepOnlyTheRecentEvents() {
  val c = RuntimeEnvironment.getApplication() as Context
  val metrics = GoAutomationMetrics(c)
  metrics.clear()
  val trace = GoAutomationTrace("PREV_RESET", 100)
  repeat(28) { trace.add(100L + it, "PREV_SELECT", "HOLD", "attempt=$it") }
  metrics.recordStop("BULK", "PREV_SELECT", "reason_tap", trace = trace, detail = "selection_not_verified")
  val report = GoAutomationMetrics(c).exportReport()
  assertTrue(report.contains("stage=PREV_SELECT"))
  assertTrue(report.contains("omittedEvents=4"))
  assertFalse(report.contains("+3ms PREV_SELECT"))
  assertTrue(report.contains("+27ms PREV_SELECT"))
 }

 @Test fun failureClassificationDistinguishesAllErrorTypes() {
  val cases = listOf(
   "停止しました" to ("reason_cancel" to "cancelled"),
   "停止しました。Pokémon GO で名前が保存されたか確認できていません" to ("reason_cancel" to "cancelled"),
   "図鑑番号をポケモン名に変換できないため、検索入力を停止しました" to ("reason_input" to "invalid_input"),
   "図鑑番号をポケモン名に変換できないため、検索自動入力を停止しました" to ("reason_input" to "invalid_input"),
   "Pokémon GOが前面にあることを確認できないため停止しました" to ("reason_other" to "screen_recognition_failed"),
   "prev一括解除を停止しました" to ("reason_cancel" to "cancelled"),
   "画面下の白いOKによる検索確定を確認できず停止しました" to ("reason_input" to "search_submit_failed"),
   "検索が確定する前に入力欄が閉じたため、整理を停止しました" to ("reason_input" to "search_submit_failed"),
   "キーボードが閉じません。GOのキーボードを閉じてからprev解除を再開してください" to ("reason_input" to "keyboard_dismiss_failed"),
   "キーボードの非表示キーを検出できませんでした" to ("reason_input" to "keyboard_dismiss_failed"),
   "検索条件が消失し、再入力後も維持されなかったため、別の個体のタグを変更しないよう停止しました" to ("reason_input" to "lost_search_filter"),
   "検索した種名と #prev を確認できません。別の個体のタグを変更しないため停止しました" to ("reason_other" to "search_verify_failed"),
   "Pokémon GOが前面と認識されません。GOのポケモン一覧へ戻り、Androidの「厳選テキスト入力」を確認してください" to ("reason_other" to "screen_recognition_failed"),
   "prev一括解除を確認できませんでした。表示と選択件数を確認してください" to ("reason_timeout" to "timeout"),
   "キーボード操作中に画面が切り替わったため、整理を停止しました" to ("reason_other" to "async_conflict"),
   "Pokémon GOの表示言語を確認できないため、prev一括解除を停止しました" to ("reason_other" to "go_language_unconfirmed"),
  )
  for ((message, expected) in cases) {
   assertEquals("event for $message", expected.first, GoAutomationMetrics.failureEvent(message))
   assertEquals("detail for $message", expected.second, GoAutomationMetrics.failureDetail(message))
  }
 }

 @Test fun resultStopsKeepSpecificAnonymizedDetailCodes() {
  val cases = mapOf(
   "検索候補画面の閉じる×を確認中" to "search_suggestions_close_missing",
   "検索候補画面の閉じる×をタップできませんでした" to "search_suggestions_close_rejected",
   "検索候補画面の閉じる×の後も結果一覧に切り替わりません" to "search_suggestions_still_visible",
   "検索結果の候補数と位置を確認中" to "results_candidate_geometry",
   "Pokémon GOの検索結果一覧を確認中" to "results_list_missing",
   "その他の理由" to "results_unclassified",
  )
  for ((message, code) in cases) {
   assertEquals(code, GoAutomationMetrics.failureDetail("確認できず停止：$message", GoIndividualWorkflow.Stage.RESULTS))
   assertEquals(code, GoAutomationMetrics.windowPilotEndReason(false, null, "確認できず停止：$message",
    GoIndividualWorkflow.Stage.RESULTS))
  }
  assertEquals("foreground_unconfirmed", GoAutomationMetrics.windowPilotEndReason(false, "foreground_unconfirmed",
   "その他の理由", GoIndividualWorkflow.Stage.RESULTS))
  assertEquals("verified", GoAutomationMetrics.windowPilotEndReason(true, null, "", GoIndividualWorkflow.Stage.RESULTS))
 }

 @Test fun stopLogItemsReturnsNewestFirstWithRelativeTimes() {
  val c = RuntimeEnvironment.getApplication()
  val metrics = GoAutomationMetrics(c)
  metrics.clear()
  metrics.recordStop("SEARCH", "PREPARE", "reason_timeout", null, detail = "search_verify_failed")
  metrics.recordStop("NICKNAME", "SAVE", "reason_input", null, detail = "text_readback_failed")
  val items = metrics.stopLogItems()
  assertEquals(2, items.size)
  assertTrue(items[0].header.contains("名前変更の保存確認で停止"))
  assertTrue(items[0].summary.contains("名前が保存されたか"))
  assertTrue(items[0].detail.contains("stage=SAVE"))
  assertTrue(items[1].header.contains("SEARCH"))
  assertEquals("たった今", GoAutomationMetrics.formatRelativeTime(1000L, 1000L))
  assertEquals("5分前", GoAutomationMetrics.formatRelativeTime(10_000L, 10_000L + 5 * 60_000L))
  assertEquals("2時間前", GoAutomationMetrics.formatRelativeTime(10_000L, 10_000L + 2 * 3_600_000L))
  assertEquals("3日前", GoAutomationMetrics.formatRelativeTime(10_000L, 10_000L + 3 * 86_400_000L))
 }

 @Test fun saveTraceKeepsFirstOkAndCombinesInterleavedObservations() {
  val trace = GoAutomationTrace("INDIVIDUAL_SEQUENCE", 0)
  trace.add(10, "NAME_CONFIRM", "NAME_OK_TOUCH", "retry=false queued=true")
  trace.add(60, "NAME_CONFIRM", "NAME_OK_GESTURE", "android_completed=true")
  repeat(30) { index ->
   trace.add(100L + index * 400, "SAVE", "BUTTON_RECOGNITION", "role=NAME_OK method=ocr found=true")
   trace.observe(101L + index * 400, "SAVE", GoWorkflowPolicy.Scene(rename = true), "source=GO_WINDOW")
  }
  repeat(28) { index -> trace.add(15_000L + index, "SAVE", "TAP_BLOCKED", "test=$index") }
  assertTrue(trace.report().contains("NAME_OK_TOUCH retry=false queued=true"))
  assertTrue(trace.report().contains("NAME_OK_GESTURE android_completed=true"))

  val repeated = GoAutomationTrace("INDIVIDUAL_SEQUENCE", 0)
  repeat(30) { index ->
   repeated.add(index * 400L, "SAVE", "BUTTON_RECOGNITION", "role=NAME_OK method=ocr found=true")
   repeated.observe(index * 400L + 1, "SAVE", GoWorkflowPolicy.Scene(rename = true), "source=GO_WINDOW")
  }
  assertTrue(repeated.report().contains("omittedEvents=0"))
  assertEquals(2, repeated.report().lines().count { it.contains("x30, last=") })
 }
 @Test fun successfulPilotHistorySharesIdAndAggregatesInterleavedObservations() {
  val context = RuntimeEnvironment.getApplication()
  val metrics = GoAutomationMetrics(context)
  metrics.clear()
  val trace = GoAutomationTrace("INDIVIDUAL", 100L)
  trace.add(110L, "INPUT", "WRITE_INPUT_CONNECTION")
  repeat(100) { i ->
   trace.add(120L + i, "RESULTS", "CAPTURED", "source=GO_WINDOW")
   trace.add(120L + i, "RESULTS", "OBSERVED", "list=true")
  }
  metrics.recordIndividualRun(trace, ok = true, pilot = true)
  val automated = GoAutomationMetrics(context).individualRunReport(false)
  val pilot = GoAutomationMetrics(context).individualRunReport(true)
  for (report in listOf(automated, pilot)) {
   assertTrue(report.contains("成功"))
   assertTrue(report.contains("id=" + trace.operationId))
   assertTrue(report.contains("x100"))
  }
  assertTrue(pilot.contains("WRITE_INPUT_CONNECTION"))
 }

 @Test fun starredErrorBundleMarksBothTabsAndIgnoresSubsequentSuccess() {
  val context = RuntimeEnvironment.getApplication()
  val metrics = GoAutomationMetrics(context)
  metrics.clear()
  val errTrace = GoAutomationTrace("INDIVIDUAL_SEQUENCE", 100L)
  errTrace.add(120L, "TAG_EXISTING_RETURN", "RUN_END", "ok=false reason=timeout")
  errTrace.add(121L, "TAG_EXISTING_RETURN", "WINDOW_PILOT_END", "ok=false reason=timeout")
  metrics.recordIndividualRun(errTrace, ok = false, pilot = true)

  val okTrace = GoAutomationTrace("SEARCH_COMMAND", 200L)
  okTrace.add(210L, "INPUT", "WINDOW_PILOT_END", "ok=true reason=verified")
  metrics.recordIndividualRun(okTrace, ok = true, pilot = true)

  val autoItems = metrics.automationTabItems()
  val winItems = metrics.individualRunItems(pilot = true)
  assertEquals(2, autoItems.size)
  assertEquals(2, winItems.size)
  assertFalse(autoItems[0].starred)
  assertTrue(autoItems[1].starred)
  assertFalse(winItems[0].starred)
  assertTrue(winItems[1].starred)

  val bundle = metrics.latestErrorBundleReport()!!
  assertTrue(bundle.contains("【★ 自動入力】"))
  assertTrue(bundle.contains("【★ GO単体撮影】"))
  assertTrue(bundle.contains("id=${errTrace.operationId}"))
  assertFalse(bundle.contains("id=${okTrace.operationId}"))
 }

 @Test fun newCleanupRejectionIsStarredEvenNearAnEarlierIndividualFailure() {
  val metrics = GoAutomationMetrics(RuntimeEnvironment.getApplication())
  metrics.clear()
  val old = GoAutomationTrace("OLD_INDIVIDUAL", 100L)
  old.add(120L, "PREPARE", "RUN_END", "ok=false reason=timeout")
  metrics.recordStop("SEARCH", "PREPARE", "reason_timeout", trace = old)
  metrics.recordIndividualRun(old, ok = false, pilot = false)
  metrics.recordCleanupPreSearch("OVERLAY_CLEANUP", "cleanup_protection_unavailable")
  val entries = metrics.automationTabItems()
  assertEquals(2, entries.size)
  assertTrue(entries.single { it.starred }.detail.contains("stage=CLEANUP_PRE_SEARCH"))
  val report = metrics.latestErrorBundleReport()!!
  assertTrue(report.contains("operation=OVERLAY_CLEANUP id="))
  assertTrue(report.contains("cleanup_protection_unavailable"))
  assertFalse(report.contains(old.operationId))
 }
}
