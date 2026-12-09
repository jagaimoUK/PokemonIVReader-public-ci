package com.example.pokemonivreader

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
class ManualSpeciesTeachingTest {
 private val context:Context get()=RuntimeEnvironment.getApplication()
 private val jpeg=byteArrayOf(0xff.toByte(),0xd8.toByte(),1)
 private fun vector(n:Int)=FloatArray(1024){if(it==n)1f else 0f}
 private fun pending(id:String="misread")=JSONObject().put("recordId",id).put("source","要確認")
  .put("nameCandidate","Nidoran早").put("formMethod","catalog_types_v3")
  .put("cp",131).put("attack",1).put("defense",12).put("hp",15).put("ivReliable",true)
  .put("shadowState","NORMAL").put("gender","UNKNOWN")
 @Before fun clear(){
  context.getSharedPreferences("pokemon_iv_reader",0).edit().clear().commit()
  PokemonCatalog.invalidate();RankingEligibility.invalidate();VisualFormMemory.store(context).clear()
 }
 @Test fun unknownOcrImageCanBeTaughtAndSurvivesLateOcrAndReprojection(){
  assertTrue(AutoIvRecords.save(context,"misread",pending(),true))
  assertTrue(AutoIvRecords.attachVisual(context,"misread",vector(0),jpeg,null))
  val row=AutoIvRecords.load(context).single()
  assertTrue(AutoIvRecords.selectForm(context,row,"nidoran_female").contains("見本に追加"))
  assertTrue(AutoIvRecords.save(context,"misread",pending())) // late OCR cannot undo the correction
  PokemonCatalog.invalidate()
  val corrected=AutoIvRecords.load(context).single()
  assertEquals("nidoran_female",corrected.sourceId)
  assertEquals(GenderRecognizer.Gender.FEMALE,corrected.gender)
  assertEquals("Nidoran早",corrected.nameCandidate)
  assertEquals(131,corrected.cp)
  val sample=VisualFormMemory.store(context).read().samples.single()
  assertEquals("nidoran_female",sample.speciesId);assertEquals("manual",sample.origin)
  assertEquals(VisualMemoryIndex.ocrKey("Nidoran早"),sample.ocrKey)
 }
 @Test fun taughtTypoOpensOnlyRelatedCandidatesAndSingleFormNeedsHighConfidence(){
  val m=VisualFormMemory.store(context);val c=PokemonCatalog.get(context)
  m.capture("female",vector(0),jpeg);m.teach("female","nidoran_female","manual","Nidoran早")
  val candidates=VisualFormMemory.candidates(context,c,"Nidoran早")
  assertEquals(setOf("nidoran_female","nidoran_male"),candidates.map{it.id}.toSet())
  val moderate=FloatArray(1024).apply { this[0]=0.93f; this[2]=kotlin.math.sqrt((1.0 - 0.93 * 0.93)).toFloat() }
  assertNull(VisualFormMemory.match(context,"Nidoran早",moderate,candidates).speciesId)
  assertEquals("nidoran_female",VisualFormMemory.match(context,"Nidoran早",vector(0),candidates).speciesId)
  m.capture("male",vector(1),jpeg);m.teach("male","nidoran_male","manual")
  assertEquals("nidoran_female",VisualFormMemory.match(context,"Nidoran早",moderate,candidates).speciesId)
  assertTrue(VisualFormMemory.candidates(context,c,"unrelated typo").isEmpty())
 }
 @Test fun missingImageStillAllowsCorrectionButCannotClaimTeaching(){
  AutoIvRecords.save(context,"misread",pending(),true)
  val result=AutoIvRecords.selectForm(context,AutoIvRecords.load(context).single(),"nidoran_female")
  assertTrue(result.contains("再読み取り"));assertFalse(result.contains("見本に追加しました"))
  assertEquals("nidoran_female",AutoIvRecords.load(context).single().sourceId)
  assertTrue(VisualFormMemory.store(context).read().samples.isEmpty())
 }
 @Test fun deletedHistoryCannotBeRecreatedByAnOpenCorrectionDialog(){
  AutoIvRecords.save(context,"misread",pending(),true)
  val row=AutoIvRecords.load(context).single()
  context.getSharedPreferences("pokemon_iv_reader",0).edit().putString("auto_iv_records_v1","[]").commit()
  assertTrue(AutoIvRecords.selectForm(context,row,"nidoran_female").contains("履歴が変更"))
  assertTrue(AutoIvRecords.load(context).isEmpty())
 }
 @Test fun globalSearchAndSingleFamilyCorrectionNeedExplicitTeacherAndSimilarImage(){
  val c=PokemonCatalog.get(context);val m=VisualFormMemory.store(context)
  assertTrue(c.searchSpecies("ニドラン").any{it.id=="nidoran_female"})
  assertTrue(c.searchSpecies("Nidoran").any{it.id=="nidoran_male"})
  m.capture("quag",vector(0),jpeg);m.teach("quag","quagsire","manual","Qvagsire")
  val candidates=VisualFormMemory.candidates(context,c,"Qvagsire")
  assertEquals(listOf("quagsire"),candidates.map{it.id})
  assertEquals("quagsire",VisualFormMemory.match(context,"Qvagsire",vector(0),candidates).speciesId)
  assertNull(VisualFormMemory.match(context,"Qvagsire",vector(1),candidates).speciesId)
 }

 @Test fun boxDetailReviewPopupSelectsCandidateAndSavesVisualSample() {
  assertTrue(AutoIvRecords.save(context, "box-nidoran", pending("box-nidoran"), true))
  assertTrue(AutoIvRecords.attachVisual(context, "box-nidoran", vector(0), jpeg, null))
  val decisions = mutableListOf<BoxReverseAutoScan.DetailReviewDecision>()
  val handle = VisualSampleOverlayDialog.showBoxDetailReview(
   context = context,
   request = BoxReverseAutoScan.DetailReviewRequest(
    recordId = "box-nidoran",
    diagnosticText = "1,12,15 / 図鑑の名前と一致しません：要確認として仮保存",
    displayIv = "1,12,15",
    displayCp = 131,
    ordinal = 1,
    totalCount = 5,
    formCandidates = listOf("nidoran_male" to "ニドラン♂", "nidoran_female" to "ニドラン♀"),
   ),
   onDecision = { decisions += it },
  )
  val deadline = System.currentTimeMillis() + 5_000L
  while (org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() == null &&
   System.currentTimeMillis() < deadline
  ) {
   org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
   Thread.sleep(20)
  }
  val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
  assertNotNull(dialog)
  assertTrue(handle.isShowing)

  val buttons = mutableListOf<android.widget.Button>()
  fun collectButtons(v: android.view.View) {
   if (v is android.widget.Button) buttons += v
   if (v is android.view.ViewGroup) {
    for (i in 0 until v.childCount) collectButtons(v.getChildAt(i))
   }
  }
  dialog.window?.decorView?.let(::collectButtons)
  fun findListView(v: android.view.View): android.widget.ListView? = when {
   v is android.widget.ListView -> v
   v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findListView(v.getChildAt(it)) }
   else -> null
  }
  val searchList = checkNotNull(dialog.window?.decorView?.let(::findListView))
  assertEquals(android.view.View.GONE, searchList.visibility)
  assertEquals(0, searchList.adapter.count)
  org.robolectric.shadows.ShadowToast.reset()
  val femaleBtn = buttons.first { it.text.toString().contains("ニドラン♀") }
  assertTrue(femaleBtn.performClick())

  val saveDeadline = System.currentTimeMillis() + 5_000L
  while (decisions.isEmpty() && System.currentTimeMillis() < saveDeadline) {
   org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
   Thread.sleep(20)
  }
  assertEquals(0, org.robolectric.shadows.ShadowToast.shownToastCount())
  assertEquals(
   listOf(BoxReverseAutoScan.DetailReviewDecision.Resolved("ニドラン♀", 131)),
   decisions,
  )
  val corrected = AutoIvRecords.load(context).single()
  assertEquals("nidoran_female", corrected.sourceId)
  assertTrue(corrected.ready)
  assertEquals("nidoran_female", VisualFormMemory.store(context).read().samples.single().speciesId)
 }

 @Test fun looseVisualCandidatesMatchesNoisyNidoranAndBlankOcrShowsStoredImageCandidatesWithNonFocusablePopup() {
  val c = PokemonCatalog.get(context)
  for (noisy in listOf("ニドラン8", "ニドラン早", "Nidoran8", "Nidoran?")) {
   assertEquals(setOf("nidoran_male", "nidoran_female"), c.looseVisualCandidates(noisy).map { it.id }.toSet())
  }
  assertEquals(setOf("raichu", "raichu_alolan"), c.looseVisualCandidates("アローラ ライチュウ2").map { it.id }.toSet())

  // Teach one Nidoran male sample first, then open popup for a record with completely blank name OCR.
  val m = VisualFormMemory.store(context)
  m.capture("prior-male", vector(0), jpeg)
  assertTrue(m.teach("prior-male", "nidoran_male", "manual"))
  val blankNamePending = pending("blank-name").put("nameCandidate", "")
  assertTrue(AutoIvRecords.save(context, "blank-name", blankNamePending, true))
  assertTrue(AutoIvRecords.attachVisual(context, "blank-name", vector(0), jpeg, null))

  val decisions = mutableListOf<BoxReverseAutoScan.DetailReviewDecision>()
  val handle = VisualSampleOverlayDialog.showBoxDetailReview(
   context = context,
   request = BoxReverseAutoScan.DetailReviewRequest(
    recordId = "blank-name",
    diagnosticText = "1,12,15 / 下側の捕獲文から名前を抽出できません：要確認として仮保存",
    displayIv = "1,12,15",
    displayCp = 131,
    ordinal = 1,
    totalCount = 5,
    formCandidates = emptyList(),
   ),
   onDecision = { decisions += it },
  )
  val deadline = System.currentTimeMillis() + 5_000L
  while (org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() == null &&
   System.currentTimeMillis() < deadline
  ) {
   org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
   Thread.sleep(20)
  }
  val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
  assertNotNull(dialog)
  assertTrue(handle.isShowing)
  assertTrue(
   "Popup must keep FLAG_NOT_FOCUSABLE initially so GO foreground check is not tripped",
   (dialog.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0,
  )

  val buttonTexts = mutableListOf<String>()
  fun collect(v: android.view.View) {
   if (v is android.widget.Button) buttonTexts += v.text.toString()
   if (v is android.view.ViewGroup) {
    for (i in 0 until v.childCount) collect(v.getChildAt(i))
   }
  }
  dialog.window?.decorView?.let(::collect)
  assertTrue(buttonTexts.any { it.contains("ニドラン♂") })
  assertTrue(buttonTexts.any { it.contains("ニドラン♀") })
  fun findSearchBox(v: android.view.View): android.widget.EditText? = when {
   v is android.widget.EditText -> v
   v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findSearchBox(v.getChildAt(it)) }
   else -> null
  }
  fun findListView(v: android.view.View): android.widget.ListView? = when {
   v is android.widget.ListView -> v
   v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findListView(v.getChildAt(it)) }
   else -> null
  }
  val listBefore = checkNotNull(dialog.window?.decorView?.let(::findListView))
  assertEquals(android.view.View.GONE, listBefore.visibility)
  checkNotNull(dialog.window?.decorView?.let(::findSearchBox)).setText("ライチュウ")
  assertEquals(android.view.View.VISIBLE, listBefore.visibility)
  assertTrue(listBefore.adapter.count >= 2)
  handle.dismiss()
 }

 @Test fun cosmeticCostumeFormsAutoResolveWithoutVisualPromptWhileBattleFormsRequireReview() {
  val c = PokemonCatalog.get(context)
  val pikachu = c.recognize("ピカチュウ", setOf("electric"), observedTypesComplete = true)
  assertEquals("pikachu", pikachu.species?.id)
  val tatsugiri = c.recognize("シャリタツ", setOf("dragon", "water"), observedTypesComplete = true)
  assertEquals("tatsugiri_curly", tatsugiri.species?.id)

  // Battle/regional forms with different stats or second types must remain unresolved when ambiguous.
  val raichuAmbig = c.recognize("ライチュウ", setOf("electric"), observedTypesComplete = false)
  assertNull(raichuAmbig.species)
  val giratinaAmbig = c.recognize("ギラティナ", setOf("ghost", "dragon"), observedTypesComplete = true)
  assertNull(giratinaAmbig.species)
 }
}
