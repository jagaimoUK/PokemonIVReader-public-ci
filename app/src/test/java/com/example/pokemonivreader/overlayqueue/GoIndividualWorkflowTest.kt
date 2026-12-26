package com.example.pokemonivreader.overlayqueue
import android.app.Application
import android.os.Handler
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
class GoIndividualWorkflowTest {
 private val search=GoTextInputAccessibilityService.Target.SEARCH
 private val name=GoTextInputAccessibilityService.Target.NICKNAME
 private val item=OverlayQueueStore.Item(1,1,"Stunky&cp131","ASku>Dew11",false,false,0,0)
 private val card=GoWorkflowPolicy.Box(100,600,320,950)
 private val ok=GoWorkflowPolicy.Box(400,1500,800,1590)
 private val close=GoWorkflowPolicy.Box(535,2475,685,2625)
 private fun list(count:Int=1)=GoWorkflowPolicy.Scene(list=true,count=count,cards=List(count){
  GoWorkflowPolicy.Card(131,card.copy(left=card.left+it*350,right=card.right+it*350))},width=1220,height=2712)
 private fun detail(cp:Int=131,nick:String=item.nickname)=GoWorkflowPolicy.Scene(detail=true,cp=cp,
  lines=listOf(GoWorkflowPolicy.Line(nick,GoWorkflowPolicy.Box(350,1080,860,1150))),close=close,width=1220,height=2712)
 private fun dialog(keyboard:Boolean=false,nick:String=item.nickname)=GoWorkflowPolicy.Scene(rename=true,cp=131,keyboard=keyboard,
  lines=listOf(GoWorkflowPolicy.Line(nick,GoWorkflowPolicy.Box(200,1100,900,1200))),ok=if(keyboard)null else ok,width=1220,height=2712)
 private class Port(var scene:GoWorkflowPolicy.Scene?):GoIndividualWorkflow.Port {
  val stops=mutableListOf<Pair<GoIndividualWorkflow.Stage,GoWorkflowPolicy.Scene?>>()
  override fun stopped(stage:GoIndividualWorkflow.Stage,reason:String,scene:GoWorkflowPolicy.Scene?){stops+=stage to scene}
  var chained=false
  var sequence=false
  override fun continuingSequence()=sequence
  var keepTagEvidence = false
  var keepTagEvidenceWrites = 0
  override fun recordKeepTagCompletion(): Boolean {
   keepTagEvidenceWrites++
   keepTagEvidence = true
   return true
  }
  override fun keepTagPreviouslyCompleted() = keepTagEvidence
  override fun chainName()=chained
  var manualName = false
  var skipCp = false
  override fun finishAfterName() = manualName
  override fun skipUnreadableCp() = skipCp
  var tagging=false
  override fun taggingEnabled()=tagging
  var strictMutation = false
  var preset: GoIndividualChecks? = null
  var manualTags = false
  var resumeTags = false
  var checkpointed = false
  override fun individualChecks() = preset
  override fun manualTagging() = manualTags
  override fun resumeSavedName() = resumeTags
  override fun checkpointNameSaved(): Boolean { checkpointed = true; return true }
  var activeQuery = ""
  override fun requireMutationProof() = strictMutation
  override fun searchStillActive(scene: GoWorkflowPolicy.Scene) =
   GoWorkflowPolicy.showsIndividualSearch(scene, activeQuery)
  var allowKeepTagReservation = true
  var keepTagReservations = 0
  override fun reserveKeepTag(): Boolean {
   keepTagReservations++
   return allowKeepTagReservation
  }
  var foreground=true;var resumes=0;var observations=0;var deferred:((GoWorkflowPolicy.Scene?)->Unit)?=null;var delayObservation=false;var submits=0;var hides=0;var dismissed=0;var fast=false;var learned=0;var failed=0
  var select:((GoWorkflowPolicy.Choice?)->Unit)?=null
  var afterTap:((GoWorkflowPolicy.Box)->Unit)?=null
  var loseFocusOnTap=false
  val entered=mutableListOf<Pair<GoTextInputAccessibilityService.Target,String>>()
  val taps=mutableListOf<GoWorkflowPolicy.Box>();val hints=mutableListOf<String>()
  var renameTransition = false
  var pendingName: ((Boolean, String) -> Unit)? = null
  var holdNameEditor = false
  override fun nameEditorOpeningOnSameGameWindow() = renameTransition
  override fun foreground()=foreground
  override fun requestForeground(){resumes++}
  override fun observe(result:(GoWorkflowPolicy.Scene?)->Unit){observations++;if(delayObservation)deferred=result else result(scene)}
  override fun enter(target:GoTextInputAccessibilityService.Target,text:String,result:(Boolean,String)->Unit){entered+=target to text;result(true,"verified")}
  val nicknameHints = mutableListOf<GoNicknameTrigger.Hint?>()
  override fun enterName(text: String, hint: GoNicknameTrigger.Hint?, result: (Boolean, String) -> Unit) {
   nicknameHints += hint
   if (holdNameEditor) pendingName = result
   else enter(GoTextInputAccessibilityService.Target.NICKNAME, text, result)
  }
  override fun submitSearch(){submits++}
  var pendingSearchConfirmation: String? = null
  override fun searchConfirmationPending(scene: GoWorkflowPolicy.Scene) = pendingSearchConfirmation
  var imeVisibility: (() -> Boolean?)? = null
  override fun nameKeyboardVisible(): Boolean? {
   val visibility = imeVisibility
   return if (visibility == null) scene?.keyboard == true else visibility()
  }
  override fun closeNameKeyboard(imeVisible: Boolean){hides++; imeVisibilityAtClose += imeVisible}
  val imeVisibilityAtClose = mutableListOf<Boolean>()
  var editorMatches = false
  var nameWriteVerified = false
  val nameOkBlockedReasons = mutableListOf<String>()
  var interruptedNameEdit = false
  val recoveredNameEdits = mutableListOf<GoWorkflowPolicy.Box?>()
  var savedNames = 0
  override fun canRecoverNameEdit() = interruptedNameEdit
  override fun recoverNameEdit(cancel: GoWorkflowPolicy.Box): Boolean {
   recoveredNameEdits += cancel
   return true
  }
  override fun nameEditClosed() { interruptedNameEdit = false }
  override fun nameSaved() { savedNames++ }
  var nameOkResult: ((Boolean) -> Unit)? = null
  var acceptNameOkNode = false
  val nameOkNodeAllowed = mutableListOf<Boolean>()
  override fun verifiedNameEditor() = editorMatches
  override fun verifiedNameWrite() = nameWriteVerified
  override fun nameOkBlocked(reason: String) { nameOkBlockedReasons += reason }
  override fun tapNameOk(box: GoWorkflowPolicy.Box, allowNode: Boolean, completed: (Boolean) -> Unit): GoIndividualWorkflow.NameOkAction {
   nameOkResult = completed
   nameOkNodeAllowed += allowNode
   if (!tap(box)) return GoIndividualWorkflow.NameOkAction.REJECTED
   return if (allowNode && acceptNameOkNode) GoIndividualWorkflow.NameOkAction.NODE else GoIndividualWorkflow.NameOkAction.TOUCH
  }
  override fun tap(box:GoWorkflowPolicy.Box):Boolean{if(loseFocusOnTap){foreground=false;return false};taps+=box;afterTap?.invoke(box);return true}
  override fun choose(scene:GoWorkflowPolicy.Scene,result:(GoWorkflowPolicy.Choice?)->Unit){select=result}
  override fun dismissChoice(){dismissed++}
  override fun fastResult(scene:GoWorkflowPolicy.Scene)=fast
 override fun verifiedResult(scene:GoWorkflowPolicy.Scene){learned++}
 override fun failedResult(scene:GoWorkflowPolicy.Scene){failed++}
  override fun openAppraisal(scene: GoWorkflowPolicy.Scene) = (scene.appraisal ?: scene.menu)?.let(::tap) == true
  override fun hint(message:String,confirm:(()->Unit)?){assertNull(confirm);hints+=message}
 }
 private fun tick(n:Int=1){repeat(n){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(286))}}
 private fun run(p:Port,t:GoTextInputAccessibilityService.Target,r:MutableList<Boolean> = mutableListOf())=
  GoIndividualWorkflow(Handler(Looper.getMainLooper()),item,t,p){success,_->r+=success}.also{it.start()}

 @Test fun searchEntryClosesAnOpenAppraisalBeforeUsingTheDetailCloseControl() {
  val bubble = GoWorkflowPolicy.Box(600, 2500, 602, 2502)
  val p = Port(detail().copy(appraisalDismiss = bubble))
  val workflow = run(p, search)
  tick(3)
  assertEquals(listOf(bubble), p.taps)
  assertTrue(p.entered.isEmpty())
  p.scene = detail()
  tick(3)
  assertEquals(listOf(bubble), p.taps)
  p.scene = detail().copy(menu = detailMenu)
  tick(2)
  assertEquals(listOf(bubble, close), p.taps)
  assertTrue(p.entered.isEmpty())
  p.scene = list()
  tick(2)
  assertEquals(listOf(search to item.search), p.entered)
  workflow.cancel()
 }

 @Test fun rejectedInitialAppraisalDismissalDoesNotReissueOrTapDetail() {
  val bubble = GoWorkflowPolicy.Box(600, 2500, 602, 2502)
  val port = Port(detail().copy(appraisalDismiss = bubble)).apply { loseFocusOnTap = true }
  val outcome = mutableListOf<Boolean>()
  run(port, search, outcome)
  tick(3)
  port.foreground = true
  port.loseFocusOnTap = false
  port.scene = detail().copy(menu = detailMenu)
  tick(3)
  assertEquals(listOf(false), outcome)
  assertTrue(port.taps.isEmpty())
  assertTrue(port.entered.isEmpty())
 }

 @Test fun relaxedTagEvidenceSurvivesListReturnFailureAndSkipsSecondTagWrite() {
  val bubble = GoWorkflowPolicy.Box(600, 2500, 602, 2502)
  val port = Port(detail().copy(appraisalDismiss = bubble)).apply {
   preset = GoIndividualChecks.RELAXED
   sequence = true
   chained = true
   tagging = true
  }
  val outcome = mutableListOf<Boolean>()
  val first = run(port, search, outcome)
  tick(2)
  port.scene = detail().copy(menu = detailMenu); tick(2)
  assertEquals(listOf(bubble, close), port.taps)
  port.scene = scopedList()
  tick(3)
  port.scene = detail().copy(menu = detailMenu); tick(2)
  port.scene = detail().copy(tag = menuTag); tick(2)
  port.scene = picker(false); tick(2)
  port.scene = picker(true); tick(2)
  assertEquals(0, port.keepTagEvidenceWrites)
  port.scene = detail(); tick(2)
  assertEquals(GoIndividualWorkflow.Stage.RETURN, first.stage)
  assertEquals(1, port.keepTagEvidenceWrites)
  shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
  assertEquals(listOf(false), outcome)

  port.scene = scopedList()
  val second = run(port, search, outcome); tick(3)
  port.scene = detail().copy(menu = detailMenu); tick(2)
  port.scene = scopedList(); tick(2)
  assertEquals(GoIndividualWorkflow.Stage.DONE, second.stage)
  assertEquals(listOf(false, true), outcome)
  assertEquals(1, port.keepTagEvidenceWrites)
  assertEquals(1, port.taps.count { it == prevRow })
 }
 private val detailMenu = GoWorkflowPolicy.Box(980,2480,1140,2640)
 private val menuTag = GoWorkflowPolicy.Box(800,1600,1000,1720)
 private val prevRow = GoWorkflowPolicy.Box(180,1820,330,1890)
 private val tagCancel = GoWorkflowPolicy.Box(90,2260,270,2410)
 private val tagDone = GoWorkflowPolicy.Box(300,2260,930,2410)
 private val prevChip = GoWorkflowPolicy.Line("prev",GoWorkflowPolicy.Box(500,1320,700,1400))

 private fun scopedList(label: String = "Stunky", count: Int = 1, query: String = item.search) =
  list(count).let { scene ->
   scene.copy(lines=listOf(GoWorkflowPolicy.Line(query,GoWorkflowPolicy.Box(90,200,880,260))),
    cards=scene.cards.map { it.copy(label=label) })
  }

 private fun picker(checked: Boolean, count: Int = 1) = GoWorkflowPolicy.Scene(
  tagList=true, tagPickerCount=count, prev=prevRow, prevSelected=checked, tagDone=tagDone, tagCancel=tagCancel,
  lines=listOf(GoWorkflowPolicy.Line("prev",prevRow)))

 private fun strictPort(scene: GoWorkflowPolicy.Scene) = Port(scene).apply {
  strictMutation=true; chained=true; tagging=true; sequence=true
 }

 @Test fun onlyAutomaticNameEntryReceivesTheVerifiedDetailHint() {
  val hint = GoNicknameTrigger.Hint(
   GoNicknameTrigger.Frame(7, GoWorkflowPolicy.Box(0, 0, 1220, 2712), 1220, 2712, 0),
   GoButtonMatcher.Box(350, 1080, 860, 1150))
  val manual = Port(detail(nick = "Stunky").copy(nicknameHint = hint))
  val manualRun = run(manual, name)
  assertEquals(listOf<GoNicknameTrigger.Hint?>(null), manual.nicknameHints)
  manualRun.cancel()

  val automatic = strictPort(scopedList())
  val automaticRun = run(automatic, search)
  tick(3)
  automatic.scene = detail(nick = "Stunky").copy(nicknameHint = hint)
  tick(2)
  assertEquals(listOf(hint), automatic.nicknameHints)
  automaticRun.cancel()
 }

 @Test fun interruptedAfterNameSaveResumesOnlyMissingTag() {
  val before=strictPort(scopedList()).apply { acceptNameOkNode=true }
  val first=run(before,search)
  tick(3)
  before.scene=detail(nick="Stunky");tick(2)
  before.scene=dialog();tick(5)
  assertEquals(1,before.taps.count { it==ok })
  assertEquals(listOf(false),before.nameOkNodeAllowed)
  first.cancel() // GO has applied the name; the job did not receive its saved-detail observation.

  val after=strictPort(scopedList(item.nickname))
  val result=mutableListOf<Boolean>()
  run(after,search,result);tick(3)
  after.scene=detail().copy(menu=detailMenu);tick(2)
  assertEquals(listOf(search to item.search),after.entered)
  assertEquals(1,after.taps.count { it==detailMenu })
  after.scene=GoWorkflowPolicy.Scene(tag=menuTag);tick()
  after.scene=picker(false);tick(2)
  assertEquals(1,after.taps.count { it==prevRow })
  after.scene=picker(true);tick()
  assertEquals(1,after.taps.count { it==tagDone })
  after.scene=detail().copy(lines=detail().lines+prevChip);tick()
  after.scene=list();tick()
  assertEquals(listOf(true),result)
  assertFalse(after.taps.contains(ok))
 }

 @Test fun automaticNameSaveRetriesOneCompletedTapOnlyOnTheSameNameDialog() {
  val port = strictPort(scopedList())
  val workflow = run(port, search)
  tick(3)
  port.scene = detail(nick = "Stunky")
  tick(2)
  port.scene = dialog()
  tick(5)
  assertEquals(listOf(false), port.nameOkNodeAllowed)
  assertEquals(1, port.taps.count { it == ok })

  port.nameOkResult!!(true)
  port.scene = dialog(nick = "Other")
  tick(3)
  assertEquals(1, port.taps.count { it == ok })
  port.scene = dialog()
  tick(4)
  assertEquals(2, port.taps.count { it == ok })
  port.nameOkResult!!(true)
  tick(4)
  assertEquals(2, port.taps.count { it == ok })
  port.scene = detail().copy(menu = detailMenu)
  tick(2)
  assertEquals(1, port.savedNames)
  assertEquals(1, port.taps.count { it == detailMenu })
  workflow.cancel()
 }

 @Test fun automaticNameSaveCanRetryImmediatelyAfterAnInterruptedTap() {
  val port = strictPort(scopedList())
  val workflow = run(port, search)
  tick(3)
  port.scene = detail(nick = "Stunky")
  tick(2)
  port.scene = dialog()
  tick()
  assertEquals(1, port.taps.count { it == ok })
  port.nameOkResult!!(false)
  tick()
  assertEquals(2, port.taps.count { it == ok })
  workflow.cancel()
 }

 @Test fun automaticNameSaveAcceptsTheNicknameRowDespiteOtherOcrText() {
  val port = strictPort(scopedList())
  val workflow = run(port, search)
  tick(3)
  port.scene = detail(nick = "Stunky")
  tick(2)
  port.scene = dialog()
  tick(2)
  assertEquals(1, port.taps.count { it == ok })

  val namedDetail = detail().copy(menu = detailMenu)
  val name = namedDetail.lines.single()
  port.scene = namedDetail.copy(lines = listOf(name.copy(box = name.box.copy(top = 1450, bottom = 1510))))
  tick(2)
  assertEquals(0, port.savedNames)
  port.scene = namedDetail.copy(lines = listOf(
   name,
   name.copy(box = name.box.copy(left = name.box.left + 6, right = name.box.right - 6)),
   GoWorkflowPolicy.Line("Lucky Pokémon", GoWorkflowPolicy.Box(370, 940, 850, 1000)),
  ))
  tick(2)
  assertEquals(1, port.savedNames)
  assertEquals(1, port.taps.count { it == detailMenu })
  workflow.cancel()
 }

 @Test fun restartClosesKnownInterruptedEditorAndSearchesBeforeSendingOk() {
  val cancelButton = GoWorkflowPolicy.Box(200, 1500, 380, 1590)
  val editor = dialog().let { it.copy(lines = it.lines + GoWorkflowPolicy.Line("キャンセル", cancelButton)) }
  val port = strictPort(editor).apply { interruptedNameEdit = true; sequence = false }
  val workflow = run(port, search)
  tick(3)
  assertEquals(listOf<GoWorkflowPolicy.Box?>(cancelButton), port.recoveredNameEdits)
  assertTrue(port.entered.isEmpty())
  assertFalse(port.taps.contains(ok))
  port.scene = detail(nick = "Stunky")
  tick()
  assertTrue(port.taps.contains(close))
  port.scene = scopedList()
  tick(3)
  port.scene = detail(nick = "Stunky")
  tick(2)
  port.scene = dialog()
  tick(2)
  assertEquals(listOf(search to item.search, name to item.nickname), port.entered)
  assertEquals(1, port.taps.count { it == ok })
  workflow.cancel()
 }

 @Test fun restartLeavesAnUnverifiedNameDialogUntouched() {
  val unknown = strictPort(dialog())
  val differentCp = strictPort(dialog().copy(cp = 132)).apply { interruptedNameEdit = true }
  for (port in listOf(unknown, differentCp)) {
   val result = mutableListOf<Boolean>()
   run(port, search, result)
   tick()
   assertEquals(listOf(false), result)
   assertTrue(port.entered.isEmpty())
   assertTrue(port.recoveredNameEdits.isEmpty())
   assertTrue(port.taps.isEmpty())
  }
 }

 @Test fun interruptedAfterTagDoneDoesNotRepeatSelectionOrSave() {
  val before=strictPort(scopedList(item.nickname))
  val first=run(before,search);tick(3)
  before.scene=detail().copy(menu=detailMenu);tick(2)
  before.scene=GoWorkflowPolicy.Scene(tag=menuTag);tick()
  before.scene=picker(false);tick()
  before.scene=picker(true);tick()
  assertEquals(1,before.taps.count { it==tagDone })
  first.cancel() // GO saved the tag before Android could verify return or record completion.

  for (chipVisible in listOf(true,false)) {
   val after=strictPort(scopedList(item.nickname))
   val result=mutableListOf<Boolean>()
   run(after,search,result);tick(3)
   val saved=detail().copy(menu=detailMenu)
   after.scene=if (chipVisible) saved.copy(lines=saved.lines+prevChip) else saved
   tick(2)
   if (!chipVisible) {
    after.scene=GoWorkflowPolicy.Scene(tag=menuTag);tick()
    after.scene=picker(true);tick(2)
    assertEquals(1,after.taps.count { it == tagCancel })
    after.scene=saved;tick()
   } else assertFalse(after.taps.contains(detailMenu))
   after.scene=list();tick()
   assertEquals(listOf(true),result)
   assertEquals(listOf(search to item.search), after.entered)
   assertTrue(after.taps.none { it in listOf(prevRow,tagDone,ok) })
  }
 }

 @Test fun strictAutomaticMutationStopsOnAmbiguityAndRejectsWrongScope() {
  val noIvItem = item.copy(ivs = null)
  val multiple=strictPort(scopedList(count=2))
  val multipleResult=mutableListOf<Boolean>()
  val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), noIvItem, search, multiple) { ok, _ ->
   multipleResult += ok
  }.also { it.start() }
  tick(3)
  assertEquals(listOf(false),multipleResult)
  assertEquals(listOf(search to noIvItem.search),multiple.entered)
  assertTrue(multiple.taps.isEmpty())
  assertNull(multiple.select)
  wf.cancel()

  val wrongCpList = strictPort(scopedList(query=item.search, count=1).copy(
   cards = listOf(GoWorkflowPolicy.Card(999, card, "Stunky"))
  ))
  val wrongCpResult = mutableListOf<Boolean>()
  val wrongCpRun = run(wrongCpList, search, wrongCpResult); tick(3)
  assertTrue(wrongCpList.taps.isEmpty())
  wrongCpRun.cancel()

  val ivItem = item.copy(ivs = "12/12/2")
  val targetCp = requireNotNull(GoWorkflowPolicy.expectedCp(ivItem.search))
  val secondCard = GoWorkflowPolicy.Box(200, 100, 300, 200)
  val twoCards = listOf(
   GoWorkflowPolicy.Card(targetCp, card, "Stunky"),
   GoWorkflowPolicy.Card(targetCp, secondCard, "Stunky"),
  )
  val multiWithIvs = strictPort(scopedList(count=2).copy(cards = twoCards))
  val ivRun = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, search, multiWithIvs) { _, _ -> }.also { it.start() }
  tick(3)
  assertEquals(listOf(card), multiWithIvs.taps)
  val appraisalClose = close.copy(top = close.top - 200, bottom = close.bottom - 200)
  multiWithIvs.scene = detail().copy(observedIvs = "1/1/1", close = appraisalClose)
  tick(4)
  assertEquals(listOf(card, appraisalClose), multiWithIvs.taps)
  multiWithIvs.scene = detail().copy(menu = detailMenu)
  tick(4)
  assertEquals(listOf(card, appraisalClose, close), multiWithIvs.taps)
  multiWithIvs.scene = scopedList(count=2).copy(cards = twoCards)
  tick(3)
  assertEquals(listOf(card, appraisalClose, close, secondCard), multiWithIvs.taps)
  ivRun.cancel()
 }

 @Test fun strictMutationStopsBeforeEditingMultipleSelectedInTagPicker() {
  val port=strictPort(scopedList(item.nickname))
  val result=mutableListOf<Boolean>()
  run(port,search,result);tick(3)
  port.scene=detail().copy(menu=detailMenu);tick(2)
  port.scene=GoWorkflowPolicy.Scene(tag=menuTag);tick()
  port.scene=picker(false,count=2);tick()
  assertEquals(listOf(false),result)
  assertEquals(0,port.keepTagReservations)
  assertTrue(port.taps.none { it in listOf(prevRow,tagDone,ok) })
 }
 @Test fun combinedSearchEntersNameInsteadOfFinishingOnDetail(){
  val p=Port(list());p.chained=true;val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(2)
  p.scene=detail();tick(2);assertTrue(r.isEmpty());assertEquals(listOf(search to item.search,name to item.nickname),p.entered)
  p.scene=dialog();tick();p.scene=detail();tick();p.scene=list();tick();assertEquals(listOf(true),r)
 }
 @Test fun exactCpAndTargetLabelCanOpenOnFirstResultFrame(){
  val p=Port(list().copy(cards=listOf(GoWorkflowPolicy.Card(131,card,"Stunky"))))
  val w=run(p,search);tick();assertEquals(listOf(card),p.taps);w.cancel()
  val stale=Port(list().copy(cards=listOf(GoWorkflowPolicy.Card(131,card,"Other"))))
  val other=run(stale,search);tick();assertTrue(stale.taps.isEmpty());other.cancel()
 }
 @Test fun tagFlowSelectsPrevOnceAndUsesDoneBeforeClosingDetail(){
  for(already in listOf(false,true)){
   val menu=GoWorkflowPolicy.Box(980,2480,1140,2640);val tag=GoWorkflowPolicy.Box(800,1600,1000,1720)
   val prev=GoWorkflowPolicy.Box(180,1820,330,1890);val done=GoWorkflowPolicy.Box(300,2260,930,2410)
   val p=Port(dialog());p.tagging=true
   p.afterTap = { box -> if (box == prev || box == done) assertEquals(1, p.keepTagReservations) }
   val r=mutableListOf<Boolean>();run(p,name,r);tick()
   p.scene=detail().copy(menu=menu);tick();assertEquals(listOf(ok,menu),p.taps)
   p.scene=GoWorkflowPolicy.Scene(tag=tag);tick();assertEquals(tag,p.taps.last())
   p.scene=GoWorkflowPolicy.Scene(tagList=true,prev=prev,prevSelected=already,tagDone=done);tick()
   if(!already){assertEquals(prev,p.taps.last());tick(2);assertEquals(1,p.taps.count{it==prev})
    p.scene=p.scene!!.copy(prevSelected=true);tick()}
   assertEquals(done,p.taps.last());assertFalse(p.taps.contains(close))
   p.scene=detail().copy(lines=detail().lines+GoWorkflowPolicy.Line("prev",GoWorkflowPolicy.Box(500,1320,700,1400)))
   tick();assertEquals(close,p.taps.last());p.scene=list();tick();assertEquals(listOf(true),r)
  }
 }
 @Test fun failedKeepTagReservationStopsBeforeAnyTagMutation() {
  val menu=GoWorkflowPolicy.Box(980,2480,1140,2640);val tag=GoWorkflowPolicy.Box(800,1600,1000,1720)
  val prev=GoWorkflowPolicy.Box(180,1820,330,1890);val done=GoWorkflowPolicy.Box(300,2260,930,2410)
  val p=Port(dialog()).apply { tagging=true; allowKeepTagReservation=false }
  val result=mutableListOf<Boolean>()
  run(p,name,result);tick()
  p.scene=detail().copy(menu=menu);tick()
  p.scene=GoWorkflowPolicy.Scene(tag=tag);tick()
  p.scene=GoWorkflowPolicy.Scene(tagList=true,prev=prev,prevSelected=false,tagDone=done);tick()
  assertEquals(listOf(false),result)
  assertEquals(listOf(ok,menu,tag),p.taps)
  assertEquals(1,p.keepTagReservations)
 }
 @Test fun savedDetailWithExistingPrevClosesWithoutOpeningTagMenu(){
  val p=Port(dialog()).apply { tagging=true }
  val result=mutableListOf<Boolean>()
  val run=run(p,name,result);tick()
  val detail=detail()
  p.scene=detail.copy(menu=GoWorkflowPolicy.Box(980,2480,1140,2640),
   lines=detail.lines+GoWorkflowPolicy.Line("prev",GoWorkflowPolicy.Box(500,1320,700,1400)))
  tick()
  assertEquals(listOf(ok,close),p.taps)
  assertEquals(GoIndividualWorkflow.Stage.RETURN,run.stage)
  p.scene=list();tick()
  assertEquals(listOf(true),result)
 }
 @Test fun sequenceAfterPrevWaitsForVisibleCloseOrManualReturn() {
  val menu=GoWorkflowPolicy.Box(980,2480,1140,2640);val tag=GoWorkflowPolicy.Box(800,1600,1000,1720)
  val prev=GoWorkflowPolicy.Box(180,1820,330,1890);val done=GoWorkflowPolicy.Box(300,2260,930,2410)
  val p=Port(list()).apply { sequence=true; chained=true; tagging=true }
  val result=mutableListOf<Boolean>()
  val w=run(p,search,result);tick(2)
  p.scene=detail();tick(2)
  p.scene=dialog();tick()
  p.scene=detail().copy(menu=menu);tick()
  p.scene=GoWorkflowPolicy.Scene(tag=tag);tick()
  p.scene=GoWorkflowPolicy.Scene(tagList=true,prev=prev,prevSelected=true,tagDone=done);tick()
  val savedDetail=detail().copy(close=null)
  p.scene=savedDetail.copy(lines=savedDetail.lines+GoWorkflowPolicy.Line("prev",GoWorkflowPolicy.Box(500,1320,700,1400)))
  tick()
  assertEquals(GoIndividualWorkflow.Stage.RETURN,w.stage)
  assertEquals(listOf(card,ok,menu,tag,done),p.taps)
  p.scene=savedDetail.copy(cp=null);tick(3)
  p.scene=savedDetail;tick(3)
  assertTrue(result.isEmpty())
  p.scene=list().copy(tagList=true);tick(3)
  assertTrue(result.isEmpty())
  p.scene=savedDetail;tick(8)
  p.scene=list();tick()
  assertEquals(listOf(true),result)
  assertFalse(p.taps.contains(close))
 }

 @Test fun returnRejectsDifferentCpAndNonDetailModes() {
  val p=Port(dialog())
  val w=run(p,name);tick()
  p.scene=detail().copy(close=null);tick()
  assertEquals(GoIndividualWorkflow.Stage.RETURN,w.stage)
  for(scene in listOf(detail(cp=999),detail(nick="Other"),detail().copy(keyboard=true),detail().copy(tagList=true),
   detail().copy(selectAll=card),detail().copy(searchSuggestions=true))){
   p.scene=scene;tick(4)
   assertEquals(listOf(ok),p.taps)
   }
  assertEquals(listOf(ok),p.taps)
  w.cancel()
 }

 @Test fun unknownPrevStateNeverTogglesOrCloses(){
  val p=Port(dialog());p.tagging=true;val w=run(p,name);tick()
  p.scene=detail().copy(menu=close);tick();p.scene=GoWorkflowPolicy.Scene(tag=ok);tick()
  val before=p.taps.size;p.scene=GoWorkflowPolicy.Scene(tagList=true,prev=card,prevSelected=null);tick(3)
  assertEquals(before,p.taps.size);w.cancel()
 }
 @Test fun manualNameReturnsAfterSaveWithoutReadingCpOrOpeningTagMenu() {
  val p = Port(dialog()); p.tagging = true; p.manualName = true
  val r = mutableListOf<Boolean>()
  run(p, name, r); tick()
  val menu = GoWorkflowPolicy.Box(980, 2480, 1140, 2640)
  p.scene = detail().copy(cp = null, menu = menu); tick(4)
  assertEquals(listOf(true), r)
  assertEquals(listOf(name to item.nickname), p.entered)
  assertEquals(listOf(ok), p.taps)
 }

 @Test fun unreadableCpOptionContinuesOnlyFromSingleSearchResult() {
  for (skip in listOf(false, true)) {
   val p = Port(list().copy(cards = listOf(GoWorkflowPolicy.Card(null, card))))
   p.skipCp = skip
   val r = mutableListOf<Boolean>(); val w = run(p, search, r); tick(3)
   assertEquals(listOf(card), p.taps)
   p.scene = detail().copy(cp = null); tick(3)
   assertEquals(if (skip) listOf(true) else emptyList<Boolean>(), r)
   assertEquals(0, p.learned)
   w.cancel()
  }
  val p = Port(list(2)); p.skipCp = true
  val r = mutableListOf<Boolean>(); val w = run(p, search, r); tick(3)
  p.select!!(GoWorkflowPolicy.Choice(0)); tick(3)
  assertEquals(listOf(card), p.taps)
  p.scene = detail().copy(cp = null); tick(4)
  assertTrue(r.isEmpty()); w.cancel()
 }

 @Test fun unreadableCpOptionNeverAllowsADifferentReadableCp() {
  val p = Port(list()); p.skipCp = true; p.chained = true
  val r = mutableListOf<Boolean>(); run(p, search, r); tick(3)
  p.scene = detail(cp = 132); tick(3)
  assertEquals(listOf(false), r)
  assertEquals(listOf(search to item.search), p.entered)
 }
 @Test fun staleCardsAfterClearingSearchWithImeDoNotStopOrTap() {
  val stale = list().copy(keyboard = true, cards = listOf(GoWorkflowPolicy.Card(600, card)))
  val p = Port(stale); val results = mutableListOf<Boolean>(); val w = run(p, search, results)
  tick(8)
  assertTrue(p.taps.isEmpty()); assertTrue(results.isEmpty()); assertTrue(p.submits > 0)
  p.scene = list().copy(keyboard = true)
  tick(3)
  assertEquals(listOf(card), p.taps)
  w.cancel()
 }
 @Test fun searchOpensVisibleResultAndNeverClosesDetail(){
  val p=Port(list());val r=mutableListOf<Boolean>();run(p,search,r);tick(3)
  assertEquals(0,p.submits);assertEquals(listOf(card),p.taps)
  p.scene=detail();tick(2);assertEquals(listOf(true),r);assertFalse(p.taps.contains(close))
 }
 @Test fun keyboardOpenStillAllowsResultTapWithoutBack(){
  val p=Port(list().copy(keyboard=true));val r=mutableListOf<Boolean>();run(p,search,r);tick(3)
  assertEquals(0,p.submits);assertEquals(listOf(card),p.taps)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun zeroUnderKeyboardAfterPrevCleanupWaitsThenOpensFreshResult(){
  val p=Port(list(0).copy(keyboard=true));val r=mutableListOf<Boolean>();run(p,search,r);tick(8)
  assertTrue(r.isEmpty());assertTrue(p.taps.isEmpty());assertTrue(p.submits>1)
  val submits=p.submits
  p.scene=list().copy(keyboard=true);tick(3)
  assertEquals(listOf(card),p.taps)
  assertEquals("A card tap must not compete with an IME gesture",submits,p.submits)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun transientClosedKeyboardZeroWaitsForFreshSearchResult(){
  val p=Port(list(0));val r=mutableListOf<Boolean>();run(p,search,r);tick()
  assertTrue(r.isEmpty());p.scene=list();tick(3)
  assertEquals(listOf(card),p.taps);p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun genuineStableEmptyResultsStillStopWithoutAnyCardTap(){
  val p=Port(list(0));val r=mutableListOf<Boolean>();run(p,search,r);tick(8)
  assertEquals(listOf(false),r);assertTrue(p.taps.isEmpty())
  assertEquals(GoIndividualWorkflow.Stage.RESULTS,p.stops.single().first)
 }
 @Test fun zeroContradictedByCardsOrHpBarsNeverMeansEmpty(){
  for(scene in listOf(list(0).copy(cards=list().cards),list(0).copy(visualCount=4))){
   val p=Port(scene);val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(8)
   assertTrue(r.isEmpty());assertTrue(p.taps.isEmpty());w.cancel()
  }
 }
 @Test fun missingFramesResetTheStableEmptyConfirmation(){
  val p=Port(list(0));val r=mutableListOf<Boolean>();val w=run(p,search,r);tick()
  p.scene=null;tick(3);p.scene=list(0);tick()
  assertTrue(r.isEmpty());tick(6);assertEquals(listOf(false),r)
 }
 @Test fun lowerDialogOkIsPressedOnceThenActualSaveAndReturnAreVerified(){
  fun line(text:String,y:Int)=GoWorkflowPolicy.Line(text,GoWorkflowPolicy.Box(400,y,800,y+60))
  val scene=GoWorkflowPolicy.observe(listOf(line("Set Nickname",950),
   line(item.nickname,1200),line("OK",2050)),1220,2712,false,null)
  assertNotNull(scene.ok)
  val p=Port(scene);val r=mutableListOf<Boolean>();run(p,name,r);tick(8)
  assertEquals(listOf(scene.ok),p.taps);assertTrue(r.isEmpty())
  p.scene=detail();tick();p.scene=list();tick();assertEquals(listOf(true),r)
 }
 @Test fun nameIsIndependentAndCompletesHideOkSaveCloseReturnInOrder(){
  val p=Port(detail(nick="Old"));val r=mutableListOf<Boolean>();run(p,name,r);tick(2)
  assertEquals(listOf(name to item.nickname),p.entered);assertEquals(0,p.submits);assertEquals(0,p.hides)
  assertTrue(p.taps.isEmpty());p.scene=dialog(keyboard=true);tick(3);assertTrue(p.taps.isEmpty())
  p.scene=dialog();tick(2);assertEquals(listOf(ok),p.taps);assertTrue(r.isEmpty())
  p.afterTap = { if (it == close) p.scene = list() }
  p.scene = detail()
  tick(3)
  assertEquals(listOf(ok, close), p.taps)
  assertEquals(listOf(true), r)
 }
 @Test fun nameStartsWithoutAnyPreflightObservationOrCp(){
  for(scene in listOf<GoWorkflowPolicy.Scene?>(null,detail(cp=110),dialog().copy(cp=null))){
   val p=Port(scene);val w=run(p,name)
   assertEquals(listOf(name to item.nickname),p.entered);assertEquals(0,p.submits);w.cancel()
  }
 }
 @Test fun directSearchFromDetailUsesOneGoCloseBeforeTyping(){
  val p=Port(detail());val r=mutableListOf<Boolean>();val run=run(p,search,r);tick(4)
  assertEquals(listOf(close),p.taps);assertTrue(p.entered.isEmpty())
  p.scene=list();tick()
  assertEquals(listOf(search to item.search),p.entered)
  run.cancel()
 }
 @Test fun wrongDialogTextAndMissingOkCannotSave(){
  val p=Port(detail(nick="Old"));val w=run(p,name);tick(2);p.scene=dialog(nick="Wrong");tick(3)
  assertTrue(p.taps.isEmpty());p.scene=dialog().copy(ok=null);tick(3);assertTrue(p.taps.isEmpty());w.cancel()
 }
 @Test fun manualWaitsForImeClosureBeforeOcrAndIgnoresAnOkSeenWithTheIme() {
  val p = Port(dialog(keyboard = true, nick = "Unreadable").copy(rename = false, ok = ok))
  val w = run(p, name)
  tick(3)
  assertTrue(p.hides > 0)
  assertEquals(0, p.observations)
  assertTrue(p.taps.isEmpty())

  p.scene = dialog(nick = "Unreadable")
  tick(2)
  assertTrue(p.taps.isEmpty())
  val hideChecks = p.hides
  p.scene = dialog(keyboard = true).copy(ok = ok)
  tick(3)
  assertTrue(p.hides > hideChecks)
  assertTrue(p.taps.isEmpty())
  p.scene = dialog()
  tick(2)
  assertEquals(listOf(ok), p.taps)
  w.cancel()
 }

 @Test fun automaticWaitsForImeAndCannotStartTagsWithoutSavedNickname() {
  val p = strictPort(scopedList())
  val w = run(p, search)
  tick(3)
  p.imeVisibility = { true }
  p.scene = detail(nick = "Stunky")
  tick(2)
  val observations = p.observations
  p.scene = dialog(keyboard = true).copy(rename = false, ok = ok)
  tick(3)
  assertEquals(observations, p.observations)
  assertTrue(p.hides > 0)
  assertFalse(p.taps.contains(ok))

  p.imeVisibility = { false }
  p.scene = dialog()
  tick(2)
  assertEquals(1, p.taps.count { it == ok })
  p.scene = detail(nick = "OldName").copy(menu = detailMenu)
  tick(3)
  assertFalse(p.taps.contains(detailMenu))
  assertEquals(0, p.savedNames)
  p.scene = detail().copy(menu = detailMenu)
  tick(3)
  assertEquals(1, p.savedNames)
  assertEquals(1, p.taps.count { it == detailMenu })
  w.cancel()
 }

 @Test fun exactNicknameCannotBeTakenFromAWordInsideOtherDialogText() {
  val good = dialog().lines.single()
  val p = Port(dialog().copy(lines = listOf(good, good.copy(text = "Other ${item.nickname}",
   box = good.box.copy(left = good.box.left - 80)))))
  val w = run(p, name)
  tick(3)
  assertTrue(p.taps.isEmpty())
  w.cancel()
 }

 @Test fun cancelledNameOkWaitsForFreshMatchingDialogBeforeRetrying() {
  val p = Port(dialog())
  val results = mutableListOf<Boolean>()
  run(p, name, results); tick()
  assertEquals(listOf(ok), p.taps)
  val first = p.nameOkResult!!
  p.scene = dialog(nick = "Wrong")
  first(false); tick(2)
  assertEquals(listOf(ok), p.taps)
  p.scene = dialog(); tick()
  assertEquals(listOf(ok, ok), p.taps)
  first(false); tick(2)
  assertEquals(listOf(ok, ok), p.taps)
  p.scene = detail(); tick()
  p.scene = list(); tick()
  assertEquals(listOf(true), results)
 }
 @Test fun whenNativeOkClosesAndSavesDirectlyNoGameOkIsSent() {
  val p = Port(dialog(keyboard = true).copy(rename = false)).apply { manualName = true }
  val results = mutableListOf<Boolean>()
  run(p, name, results); tick(2)
  assertTrue(p.hides > 0)
  assertTrue(p.taps.isEmpty())
  p.scene = detail()
  tick(6)
  assertEquals(1, p.savedNames)
  assertEquals(listOf(true), results)
  assertTrue(p.taps.isEmpty())
 }

 @Test fun openingImeDuringAnOkObservationInvalidatesThatFrame() {
  val p = Port(dialog()).apply { delayObservation = true; manualName = true }
  val w = run(p, name); tick()
  val observation = p.deferred!!
  p.imeVisibility = { true }
  observation(dialog())
  tick(2)
  assertTrue(p.taps.isEmpty())
  assertTrue(p.hides > 0)
  w.cancel()
 }

 @Test fun successfulNodeDoesNotSendAnotherOk() {
  val p = Port(dialog()).apply { acceptNameOkNode = true; manualName = true }
  val results = mutableListOf<Boolean>()
  run(p, name, results); tick()
  p.scene = detail(); tick(6)
  assertEquals(listOf(ok), p.taps)
  assertEquals(listOf(true), results)
 }

 @Test fun overlappingOcrBoxesAreOneOkButTwoDistinctButtonsAreAmbiguous() {
  val title = GoWorkflowPolicy.Line("Set Nickname", GoWorkflowPolicy.Box(350, 950, 800, 1020))
  val word = GoWorkflowPolicy.Line("OK", GoWorkflowPolicy.Box(500, 1550, 580, 1600))
  val line = word.copy(box = GoWorkflowPolicy.Box(496, 1547, 585, 1604))
  fun detect(lines: List<GoWorkflowPolicy.Line>) =
   GoWorkflowPolicy.observe(lines, 1220, 2712, false, null).ok
  assertEquals(word.box, detect(listOf(title, word, line)))
  assertNull(detect(listOf(title, word, line.copy(box = line.box.copy(left = 700, right = 795)))))
 }
 @Test fun okIsNotRepeatedAndUnconfirmedSaveCannotClose(){
  val p=Port(detail(nick="Old"));val w=run(p,name);tick(2);p.scene=dialog();tick(8)
  assertEquals(listOf(ok),p.taps);p.scene=detail(nick="Old");tick(3);assertEquals(listOf(ok),p.taps);w.cancel()
 }
 @Test fun multipleSelectionStillTapsChosenCard(){
  val p=Port(list(2));val r=mutableListOf<Boolean>();run(p,search,r);tick(3)
  assertNotNull(p.select);assertTrue(p.taps.isEmpty());p.select!!(GoWorkflowPolicy.Choice(1));tick(2)
  assertEquals(1,p.taps.size);assertEquals(450,p.taps.single().left)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun cancellationCannotTapLateSelection(){
  val p=Port(list(2));val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(3)
  val callback=p.select!!;w.cancel();callback(GoWorkflowPolicy.Choice(0));tick(3)
  assertEquals(listOf(false),r);assertTrue(p.taps.isEmpty())
 }
 @Test fun foregroundLossKeepsRequestAndBudgetThenResumesWithoutForeignActions(){
  for(target in listOf(name,search)){
   val p=Port(if(target==name)dialog() else list());p.foreground=false
   val r=mutableListOf<Boolean>();val w=run(p,target,r);tick(160)
   assertTrue(r.isEmpty());assertTrue(p.resumes>0);assertEquals(0,p.observations)
   assertTrue(p.entered.isEmpty());assertTrue(p.taps.isEmpty())
   p.foreground=true;w.wake();tick(3)
   assertEquals(1,p.entered.size);assertTrue(p.taps.isNotEmpty());w.cancel()
  }
 }
 @Test fun chainWaitsForSameGameRenameTransitionWithoutForeignActions(){
  val p=strictPort(scopedList()).apply { holdNameEditor=true }
  val r=mutableListOf<Boolean>(); val w=run(p,search,r); tick(3)
  p.scene=detail(nick="Stunky"); tick(2)
  assertEquals(GoIndividualWorkflow.Stage.NAME_INPUT,w.stage)
  val taps=p.taps.toList(); val entered=p.entered.toList()
  p.foreground=false; p.renameTransition=true; w.wake(); tick()
  assertTrue(r.isEmpty()); assertEquals(taps,p.taps); assertEquals(entered,p.entered)
  assertEquals(0,p.resumes)
  p.foreground=true; p.renameTransition=false; w.wake(); tick()
  assertEquals(GoIndividualWorkflow.Stage.NAME_INPUT,w.stage)
  p.pendingName!!(true,"verified")
  assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM,w.stage)
  w.cancel()
 }
 @Test fun chainStopsAtNameInputIfWindowCannotBeReconfirmed(){
  for (briefTransition in listOf(false,true)) {
   val p=strictPort(scopedList()).apply { holdNameEditor=true }
   val r=mutableListOf<Boolean>(); val w=run(p,search,r); tick(3)
   p.scene=detail(nick="Stunky"); tick(2)
   assertEquals(GoIndividualWorkflow.Stage.NAME_INPUT,w.stage)
   val taps=p.taps.toList()
   p.foreground=false; p.renameTransition=briefTransition; w.wake(); tick()
   if(briefTransition){
    assertTrue(r.isEmpty())
    p.renameTransition=false; w.wake(); tick()
   }
   assertEquals(listOf(false),r); assertEquals(taps,p.taps); assertEquals(0,p.resumes)
   p.pendingName!!(true,"stale")
   assertEquals(listOf(false),r)
  }
 }
 @Test fun nameButtonsAndReturnActOnFirstFreshVerifiedFrame(){
  val p=Port(dialog());val r=mutableListOf<Boolean>();run(p,name,r)
  tick();assertEquals(listOf(ok),p.taps)
  p.scene=detail();tick();assertEquals(listOf(ok,close),p.taps)
  p.scene=list();tick();assertEquals(listOf(true),r)
 }
 @Test fun focusLossDuringSavePausesDeadlineAndCannotPressCloseOnForeignApp(){
  val p=Port(dialog());val r=mutableListOf<Boolean>();val w=run(p,name,r);tick()
  assertEquals(listOf(ok),p.taps)
  p.foreground=false;w.wake();p.scene=detail();tick(160)
  assertTrue(r.isEmpty());assertEquals(listOf(ok),p.taps)
  p.foreground=true;w.wake();tick();assertEquals(listOf(ok,close),p.taps)
  p.scene=list();tick();assertEquals(listOf(true),r)
 }
 @Test fun captureFromBeforeFocusLossIsDiscardedEvenIfGameAlreadyReturned(){
  val p=Port(dialog());p.delayObservation=true
  val w=run(p,name);tick();val old=p.deferred!!
  p.foreground=false;w.wake();p.foreground=true;w.wake()
  p.delayObservation=false;p.scene=dialog(nick="Other");old(dialog());tick()
  assertTrue(p.taps.isEmpty());w.cancel()
 }
 @Test fun explicitStopWhileAwayStillCancelsPendingResume(){
  val p=Port(dialog());val r=mutableListOf<Boolean>();val w=run(p,name,r)
  p.foreground=false;w.wake();tick();w.cancel();p.foreground=true;tick(4)
  assertEquals(listOf(false),r);assertTrue(p.taps.isEmpty())
 }
 @Test fun immediateGameTransitionsCompleteIn520MsOfObservationSpacing(){
  val p=Port(dialog());val r=mutableListOf<Boolean>()
  p.afterTap={box->p.scene=if(box==ok)detail() else list()}
  val start=android.os.SystemClock.uptimeMillis();run(p,name,r)
  shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(519));assertTrue(r.isEmpty())
  shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));assertEquals(listOf(true),r)
  assertEquals(520L,android.os.SystemClock.uptimeMillis()-start)
  assertEquals(3,p.observations);assertEquals(listOf(ok,close),p.taps)
  println("PERF instant-transition rename verification: 520ms vs prior 800ms scheduled spacing; 3 frames retained (OCR/device latency excluded)")
 }
 @Test fun focusLossBetweenObservationAndTapPausesThenReobserves(){
  val p=Port(dialog());p.loseFocusOnTap=true;val r=mutableListOf<Boolean>();val w=run(p,name,r)
  tick();assertTrue(r.isEmpty());assertTrue(p.taps.isEmpty())
  p.loseFocusOnTap=false;p.foreground=true;w.wake();tick()
  assertEquals(listOf(ok),p.taps);w.cancel()
 }
 @Test fun namesDoNotRequestListGeometryAndCloseRequiresSavedName(){
  val p=Port(dialog());val w=run(p,name)
  assertFalse(w.needsResultGeometry());assertFalse(w.needsResultRecovery())
  assertFalse(w.needsClose(detail(nick="Old")));assertTrue(w.needsClose(detail()))
  w.cancel()
 }
 @Test fun choiceCaptureInterruptedByFocusLossCanBePresentedAgain(){
  val p=Port(list(2));val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(3)
  val callback=p.select!!;p.foreground=false;w.wake();callback(null);tick(80)
  assertTrue(r.isEmpty());assertTrue(p.taps.isEmpty())
  p.foreground=true;w.wake();tick(3);assertEquals(GoIndividualWorkflow.Stage.CHOICE,w.stage);w.cancel()
 }
 @Test fun missingCloseIsRetriedOnFreshSavedDetailInsteadOfStalling(){
  val p=Port(dialog());val w=run(p,name);tick()
  p.scene=detail().copy(close=null);tick();assertEquals(listOf(ok),p.taps)
  p.scene=detail();tick();assertEquals(listOf(ok,close),p.taps);w.cancel()
 }
 @Test fun emptyResultsStopWithoutTap(){
  val p=Port(list(0));val r=mutableListOf<Boolean>();run(p,search,r);tick(2)
  assertTrue("A transient zero must remain pending before the confirmation window",r.isEmpty())
  assertTrue(p.taps.isEmpty());tick(3)
  assertEquals(listOf(false),r);assertTrue(p.taps.isEmpty())
 }
 @Test fun invalidSearchOrNicknameNeverStartsAnEditor(){
  for(source in listOf(item.copy(search="Stunky&cp100-200"),item.copy(nickname="ThisNameIsTooLong"))){
   val p=Port(detail());val r=mutableListOf<Boolean>()
   GoIndividualWorkflow(Handler(Looper.getMainLooper()),source,if(source.nickname.length>12)name else search,p){success,_->r+=success}.start()
   assertEquals(listOf(false),r);assertTrue(p.entered.isEmpty())
  }
 }
 @Test fun unknownCaptureTimesOutWithoutMutating(){
  val p=Port(null);val r=mutableListOf<Boolean>();run(p,name,r);tick(94)
  assertEquals(listOf(false),r);assertEquals(listOf(name to item.nickname),p.entered);assertTrue(p.taps.isEmpty())
 }
 @Test fun cpNoLongerBlocksNameInputOrVerifiedOk(){
  val p=Port(detail(nick="Old"));val w=run(p,name)
  p.scene=dialog().copy(cp=110);tick(2)
  assertEquals(listOf(ok),p.taps);w.cancel()
 }
 @Test fun chosenResultsChangingBeforeTapStops(){
  val p=Port(list(2));val r=mutableListOf<Boolean>();run(p,search,r);tick(3)
  p.select!!(GoWorkflowPolicy.Choice(1));p.scene=list();tick(3)
  assertEquals(listOf(false),r);assertTrue(p.taps.isEmpty())
 }
 @Test fun keyboardAndLayoutChangesDoNotRepeatAnAcceptedCardTap(){
  val p=Port(list().copy(keyboard=true));val r=mutableListOf<Boolean>();run(p,search,r);tick(2)
  assertEquals(listOf(card),p.taps)
  val moved=GoWorkflowPolicy.Box(65,470,285,810)
  p.scene=list().copy(width=1080,height=2400,cards=listOf(GoWorkflowPolicy.Card(131,moved)))
  tick(3);assertTrue(r.isEmpty());assertEquals(listOf(card),p.taps)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun transientMissingCpAfterTapDoesNotStopAndLateDetailContinues(){
  val p=Port(list());val r=mutableListOf<Boolean>();run(p,search,r);tick(2)
  p.scene=list().copy(keyboard=true,cards=listOf(GoWorkflowPolicy.Card(null,card)));tick(3)
  assertTrue(r.isEmpty());assertEquals(1,p.taps.size)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun selectedCardMovingAfterTapDoesNotSendAnotherTap(){
  val first=GoWorkflowPolicy.Card(131,card,"First")
  val second=GoWorkflowPolicy.Card(131,card.copy(left=450,right=670),"Second")
  val p=Port(list(2).copy(cards=listOf(first,second)));val r=mutableListOf<Boolean>();run(p,search,r);tick(3)
  p.select!!(GoWorkflowPolicy.Choice(1));tick(2);assertEquals(second.box,p.taps.single())
  val moved=second.copy(box=card.copy(top=700,bottom=1050),anchor=card.copy(top=700,bottom=1050))
  p.scene=list(2).copy(keyboard=true,cards=listOf(moved,first));tick(3)
  assertTrue(r.isEmpty());assertEquals(listOf(second.box),p.taps)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun ambiguousCandidatesAfterAcceptedTapRemainInTransitionWait(){
  val p=Port(list(2));val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(3)
  p.select!!(GoWorkflowPolicy.Choice(1));tick(2)
  p.scene=list(2).copy(keyboard=true,cards=list(2).cards.map{it.copy(box=it.box.copy(top=800,bottom=1150),anchor=it.anchor.copy(top=800,bottom=1150))});tick(3)
  assertTrue(r.isEmpty());assertEquals(GoIndividualWorkflow.Stage.DETAIL,w.stage)
  assertEquals(1,p.taps.size)
  w.cancel()
 }
 @Test fun keyboardFlagAloneKeepsExplicitChoiceEvenForIdenticalCandidates(){
  val p=Port(list(2));val r=mutableListOf<Boolean>();run(p,search,r);tick(3)
  p.select!!(GoWorkflowPolicy.Choice(1));tick(2)
  p.scene=list(2).copy(keyboard=true);tick(3)
  assertTrue(r.isEmpty());assertEquals(1,p.taps.size);assertEquals(450,p.taps.last().left)
  p.scene=detail();tick(2);assertEquals(listOf(true),r)
 }
 @Test fun conflictingCpAfterLayoutChangeCannotBeRetapped(){
  val p=Port(list());val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(2)
  p.scene=list().copy(keyboard=true,cards=listOf(GoWorkflowPolicy.Card(999,card)));tick(4)
  assertTrue(r.isEmpty());assertEquals(1,p.taps.size)
  w.cancel();tick(2);assertEquals(listOf(false),r);assertEquals(1,p.taps.size)
 }
 @Test fun acceptedCardTapThatDoesNotChangeScreensTimesOutWithoutRepeating(){
  val p=Port(list());val r=mutableListOf<Boolean>();run(p,search,r);tick(95)
  assertEquals(listOf(card),p.taps);assertEquals(listOf(false),r);assertEquals(0,p.submits)
 }
 @Test fun stableVisibleSearchResultNeedsAtMost572MsOfScheduledWaiting(){
  val p=Port(list().copy(keyboard=true));val w=run(p,search);tick(2)
  assertEquals(listOf(card),p.taps);assertEquals(0,p.submits);w.cancel()
 }
 @Test fun keyboardDoesNotPreventVerifyingTheOpenedDetail(){
  val p=Port(list().copy(keyboard=true));val r=mutableListOf<Boolean>();run(p,search,r);tick(2)
  p.scene=detail().copy(keyboard=true);tick(2);assertEquals(listOf(true),r)
 }
 @Test fun nameWithNoIndividualSearchDataCanStillEnter(){
  val p=Port(null);val source=item.copy(search="")
  val w=GoIndividualWorkflow(Handler(Looper.getMainLooper()),source,name,p){_,_->};w.start()
  assertEquals(listOf(name to item.nickname),p.entered);w.cancel()
 }
 @Test fun successfulSearchLearnsWithoutManualChoiceAndFastProfileSkipsOnlyExtraListFrame(){
  val p=Port(list());p.fast=true;val r=mutableListOf<Boolean>();run(p,search,r);tick()
  assertEquals(listOf(card),p.taps);assertEquals(0,p.learned)
  p.scene=detail();tick(2);assertEquals(1,p.learned);assertEquals(listOf(true),r)
 }
 @Test fun failedFastTapDoesNotReinforceLearning(){
  val p=Port(list());p.fast=true;val r=mutableListOf<Boolean>();run(p,search,r);tick()
  p.scene=detail(cp=110);tick();assertEquals(listOf(false),r);assertEquals(0,p.learned);assertEquals(1,p.failed)
 }
 @Test fun okDetectionRequiresRenameDialogEvenWhenKeyboardIsOpen(){
  fun line(t:String,y:Int)=GoWorkflowPolicy.Line(t,GoWorkflowPolicy.Box(200,y,800,y+60))
  val lines=listOf(line("Set Nickname",1000),line("ASku>Dew11",1200),line("OK",1500))
  assertNotNull(GoWorkflowPolicy.observe(lines,1220,2712,false,null).ok)
  assertNotNull(GoWorkflowPolicy.observe(lines,1220,2712,true,null).ok)
  assertNull(GoWorkflowPolicy.observe(listOf(line("OK",1500)),1220,2712,false,null).ok)
 }
 @Test fun renameFailureDoesNotEraseTheVerifiedSearchLayout(){
  val p=Port(list());p.chained=true;val w=run(p,search);tick(2)
  p.scene=detail();tick(2);assertEquals(1,p.learned)
  w.cancel();assertEquals(0,p.failed)
 }
 @Test fun savedNameEvidenceSkipsThePrecisionPass(){
  val p=Port(dialog());val w=run(p,name)
  assertFalse(w.needsTextPrecision(dialog()))
  assertFalse(w.needsTextPrecision(detail()))
  assertTrue(w.needsTextPrecision(detail(nick="Wrong")))
  w.cancel()
 }
 @Test fun keyboardTimeoutLogsOriginalStageAndLastObservationOnce(){
  val p=Port(dialog(keyboard=true));val r=mutableListOf<Boolean>();val w=run(p,name,r)
  shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(26))
  assertEquals(listOf(false),r)
  assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM,p.stops.single().first)
  assertEquals(true,p.stops.single().second?.keyboard)
  w.cancel();assertEquals(1,p.stops.size)
 }

 @Test fun suggestionFramesWithoutKeyboardWaitForTheResultWithoutSubmitting(){
  val p=Port(list().copy(searchSuggestions=true,list=false));val w=run(p,search);tick(3)
  assertEquals(0,p.submits);assertTrue(p.taps.isEmpty())
  p.scene=list();tick(3);assertEquals(listOf(card),p.taps);w.cancel()
 }
 @Test fun verifiedSearchMayBeSubmittedWhileTheKeyboardCoversTheSuggestionSheet(){
  val p=Port(list().copy(searchSuggestions=true,list=false,keyboard=true));val w=run(p,search);tick(3)
  assertTrue(p.submits>0);assertTrue(p.taps.isEmpty())
  val submits=p.submits
  p.scene=list().copy(keyboard=true);tick(3)
  assertEquals(submits,p.submits);assertEquals(listOf(card),p.taps);w.cancel()
 }

 @Test fun closedImeSuggestionSheetUsesOneExitAfterSearchConfirmation(){
  val shiftedClose = close.copy(left = 660, right = 760, top = 2070, bottom = 2170)
  val sheet = list().copy(list = false, searchSuggestions = true, cards = emptyList(),
   searchSuggestionsClose = shiftedClose)
  val p = Port(sheet.copy(keyboard = true)).apply {
   preset = GoIndividualChecks.RELAXED
   pendingSearchConfirmation = "keyboard"
  }
  val workflow = run(p, search)
  tick(3)
  assertTrue(p.taps.isEmpty())
  p.scene = sheet
  tick(3)
  assertTrue(p.taps.isEmpty())
  p.pendingSearchConfirmation = null
  tick(5)
  assertEquals(listOf(shiftedClose), p.taps)
  assertEquals(0, p.submits)
  p.scene = list()
  tick(3)
  assertEquals(listOf(shiftedClose, card), p.taps)
  workflow.cancel()
 }

 @Test fun continuousSearchWaitsThroughThePreviousDetailTransition() {
  val p=Port(detail(cp=999));p.sequence=true
  val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(3)
  assertTrue(r.isEmpty());assertTrue(p.entered.isEmpty());assertEquals(listOf(close),p.taps)
  p.scene=list();tick(3)
  assertEquals(listOf(search to item.search),p.entered);assertTrue(p.taps.contains(card))
  w.cancel()
 }

 @Test fun previousDetailWithNoCloseStopsWithoutWritingOrGuessing() {
  val p = strictPort(detail(cp = 999).copy(close = null))
  val result = mutableListOf<Boolean>()
  run(p, search, result); tick(33)
  assertEquals(listOf(false), result)
  assertTrue(p.entered.isEmpty())
  assertTrue(p.taps.isEmpty())
  assertTrue(p.hints.any { it.contains("詳細画面の×") })
 }

 @Test fun anUnverifiedDetailWithTheExpectedCpDoesNotAuthorizeRename() {
  val p = strictPort(detail(nick = "Other"))
  val run = run(p, search); tick(3)
  assertEquals(listOf(close), p.taps)
  assertTrue(p.entered.isEmpty())
  run.cancel()
 }

 @Test fun stableExactSingletonSearchIsReusedBeforeAutomaticNameInput() {
  val p = strictPort(scopedList()).apply { activeQuery = item.search }
  val run = run(p, search); tick(3)
  assertEquals(listOf(card), p.taps)
  assertTrue(p.entered.isEmpty())
  p.scene = detail(nick = "Stunky"); tick(3)
  assertEquals(listOf(name to item.nickname), p.entered)
  run.cancel()
 }

 @Test fun waitsForSearchConfirmationBeforeOpeningEvenASingleResult() {
  val p = strictPort(scopedList()).apply { pendingSearchConfirmation = "確定待ち" }
  val run = run(p, search); tick(6)
  assertTrue(p.taps.isEmpty())
  assertEquals(GoIndividualWorkflow.Stage.RESULTS, run.stage)
  p.pendingSearchConfirmation = null
  tick(3)
  assertEquals(listOf(card), p.taps)
  run.cancel()
 }

 @Test fun changedQueryBeforeReusingAResultRequiresFreshSearch() {
  val p = strictPort(scopedList()).apply { activeQuery = item.search }
  val run = run(p, search)
  shadowOf(Looper.getMainLooper()).idle()
  assertEquals(GoIndividualWorkflow.Stage.RESULTS, run.stage)
  p.scene = scopedList(query = "Other&cp131"); tick()
  assertTrue(p.taps.isEmpty())
  assertEquals(listOf(search to item.search), p.entered)
  run.cancel()
 }

 @Test fun pickerCancelRequiresOneExplicitControlOnARecognizedPicker() {
  val cancel = GoWorkflowPolicy.Line("キャンセル", tagCancel)
  val s = picker(true).copy(lines = listOf(cancel), height = 2712)
  assertEquals(tagCancel, GoWorkflowPolicy.tagPickerCancel(s))
  assertNull(GoWorkflowPolicy.tagPickerCancel(s.copy(tagList = false)))
  assertNull(GoWorkflowPolicy.tagPickerCancel(s.copy(keyboard = true)))
  val other = GoWorkflowPolicy.Line("×", tagCancel.copy(top = 10, bottom = 60))
  assertNull(GoWorkflowPolicy.tagPickerCancel(s.copy(lines = listOf(cancel, other))))
 }

 @Test fun searchOnlySequenceWaitsForListWithoutRepeatingTheClose() {
  val p=Port(list());p.sequence=true;p.chained=true
  val r=mutableListOf<Boolean>()
  val w=GoIndividualWorkflow(Handler(Looper.getMainLooper()),item.copy(nickname=""),search,p){ok,_->r+=ok}
  w.start();tick(2);p.scene=detail();tick(2)
  assertEquals(listOf(card,close),p.taps);assertTrue(r.isEmpty())
  tick(2);assertEquals(listOf(card,close),p.taps)
  p.scene=list().copy(keyboard=true);tick()
  assertEquals(listOf(true),r)
 }

 @Test fun continuousSearchRetriesAStableEmptyListOnceBeforeGivingUp() {
  val p=Port(list(0));p.sequence=true
  val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(5)
  assertEquals(2,p.entered.size);assertTrue(p.taps.isEmpty());assertTrue(r.isEmpty())
  p.scene=list();tick(3)
  assertEquals(listOf(card),p.taps);assertEquals(2,p.entered.size)
  w.cancel()
 }

 @Test fun unknownHeaderCountWithSingleMatchingCardProceedsAboveIme() {
  val p=Port(list().copy(count=null,keyboard=true,visualCount=1))
  val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(3)
  assertEquals(listOf(card),p.taps)
  assertEquals(GoIndividualWorkflow.Stage.DETAIL,w.stage)
  assertTrue(r.isEmpty())
  w.cancel()
 }

 @Test fun unknownHeaderCountWithMultipleCardsEntersMultiCandidateChoice() {
  val p=Port(list(2).copy(count=null,visualCount=2))
  val r=mutableListOf<Boolean>();val w=run(p,search,r);tick(3)
  assertEquals(GoIndividualWorkflow.Stage.CHOICE,w.stage)
  assertTrue(p.taps.isEmpty())
  assertTrue(r.isEmpty())
  w.cancel()
 }
 @Test fun relaxedAcceptsUnknownSingletonAndNeverUsesDetailCp() {
  val p = strictPort(list().copy(cards = listOf(GoWorkflowPolicy.Card(null, card)))).apply {
   preset = GoIndividualChecks.RELAXED
  }
  val wf = run(p, search)
  tick(3)
  assertEquals(listOf(card), p.taps)
  p.scene = detail(cp = 999, nick = "Old")
  tick()
  assertEquals(listOf(search to item.search, name to item.nickname), p.entered)
  wf.cancel()
 }

 @Test fun presetDifferenceForKnownMismatchAndMissingCp() {
  for (policy in GoIndividualChecks.entries) {
   val p = Port(list().copy(cards = listOf(GoWorkflowPolicy.Card(999, card)))).apply { preset = policy }
   val result = mutableListOf<Boolean>()
   run(p, search, result)
   tick(3)
   if (policy == GoIndividualChecks.NONE) assertEquals(listOf(card), p.taps)
   else { assertTrue(p.taps.isEmpty()); assertEquals(listOf(false), result) }
  }
  val p = Port(list().copy(cards = listOf(GoWorkflowPolicy.Card(null, card)))).apply {
   preset = GoIndividualChecks.STRICT
  }
  val wf = run(p, search)
  tick(4)
  assertTrue(p.taps.isEmpty())
  assertTrue(p.hints.any { it.contains("一覧CP") })
  wf.cancel()
 }

 @Test fun relaxedUsesCpToPickUniqueCandidateAndNoneNeverGuesses() {
  val wrong = card.copy(left = 520, right = 710)
  val scene = list(2).copy(cards = listOf(GoWorkflowPolicy.Card(999, wrong), GoWorkflowPolicy.Card(131, card)))
  val relaxed = Port(scene).apply { preset = GoIndividualChecks.RELAXED }
  val wf = run(relaxed, search)
  tick(3)
  assertEquals(listOf(card), relaxed.taps)
  relaxed.scene = detail()
  tick()
  assertEquals(GoIndividualWorkflow.Stage.DONE, wf.stage)
  val none = Port(scene).apply { preset = GoIndividualChecks.NONE }
  val result = mutableListOf<Boolean>()
  run(none, search, result)
  tick(3)
  assertEquals(listOf(false), result)
  assertTrue(none.taps.isEmpty())
 }

 @Test fun strictRequiresIvsEvenForOneResultAndDoesNotCheckDetailCp() {
  val p = Port(list()).apply { preset = GoIndividualChecks.STRICT }
  val ivItem = item.copy(ivs = "12/12/2")
  val result = mutableListOf<Boolean>()
  val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, search, p) { ok, _ -> result += ok }
  wf.start(); tick(3)
  p.scene = detail(cp = 999).copy(menu = detailMenu)
  tick()
  assertTrue(result.isEmpty())
  assertTrue(p.taps.contains(detailMenu))
  p.scene = detail(cp = 999).copy(observedIvs = "12/12/2")
  tick()
  p.scene = detail(cp = 999).copy(menu = detailMenu)
  tick()
  assertEquals(listOf(true), result)
 }

 @Test fun manualResumesOnlyTagAndReturnsToSameDetailWithoutRecheckingItsNameOrTag() {
  val p = Port(dialog(nick = "Different OCR")).apply {
   preset = GoIndividualChecks.RELAXED; tagging = true; manualTags = true
  }
  val first = run(p, name)
  tick(2)
  assertEquals(listOf(ok), p.taps)
  p.scene = detail(cp = 999).copy(lines = emptyList(), menu = detailMenu)
  tick()
  assertTrue(p.checkpointed)
  assertEquals(listOf(ok, detailMenu), p.taps)
  assertEquals(GoIndividualWorkflow.Stage.TAG_MENU, first.stage)
  first.cancel()
  assertEquals(GoIndividualWorkflow.Stage.STOPPED, first.stage)
  assertEquals(GoIndividualWorkflow.Stage.TAG_MENU, first.lastActiveStage)

  val resumed = Port(detail(cp = 999).copy(lines = emptyList(), menu = detailMenu)).apply {
   preset = GoIndividualChecks.RELAXED; tagging = true; manualTags = true; resumeTags = true
  }
  val result = mutableListOf<Boolean>()
  val second = run(resumed, name, result); tick()
  assertTrue(resumed.entered.isEmpty())
  resumed.scene = GoWorkflowPolicy.Scene(tag = menuTag); tick()
  resumed.scene = picker(false); tick()
  resumed.scene = picker(true); tick()
  assertEquals(GoIndividualWorkflow.Stage.TAG_RETURN, second.stage)
  resumed.scene = detail(cp = 999).copy(lines = emptyList()); tick()
  assertEquals(listOf(true), result)
  assertEquals(GoIndividualWorkflow.Stage.DONE, second.stage)
  assertEquals(GoIndividualWorkflow.Stage.TAG_RETURN, second.lastActiveStage)
  assertEquals(listOf(detailMenu, menuTag, prevRow, tagDone), resumed.taps)
  assertEquals(1, resumed.keepTagReservations)
 }

 @Test fun relaxedStopsOnAvailableDifferentSavedNameWithoutRetry() {
  val p = Port(dialog(nick = "Different OCR")).apply { preset = GoIndividualChecks.RELAXED }
  val result = mutableListOf<Boolean>()
  run(p, name, result); tick(2)
  p.scene = detail(nick = "Other")
  tick(2)
  assertEquals(listOf(false), result)
  assertEquals(listOf(ok), p.taps)
 }

 @Test fun strictTagWaitsForPersistedChipAndRejectsMultiSelectInEveryPreset() {
  for (policy in GoIndividualChecks.entries) {
   val p = Port(detail().copy(menu = detailMenu)).apply {
    preset = policy; tagging = true; manualTags = true; resumeTags = true
   }
   val result = mutableListOf<Boolean>()
   run(p, name, result); tick()
   p.scene = GoWorkflowPolicy.Scene(tag = menuTag); tick()
   p.scene = picker(false, count = 2); tick()
   assertEquals(listOf(false), result)
   assertFalse(p.taps.contains(prevRow))
  }
  val p = Port(detail().copy(menu = detailMenu)).apply {
   preset = GoIndividualChecks.STRICT; tagging = true; manualTags = true; resumeTags = true
  }
  val result = mutableListOf<Boolean>()
  run(p, name, result); tick()
  p.scene = GoWorkflowPolicy.Scene(tag = menuTag); tick()
  p.scene = picker(false); tick()
  p.scene = picker(true); tick()
  p.scene = detail(); tick(2)
  assertTrue(result.isEmpty())
  p.scene = detail().copy(lines = detail().lines + prevChip); tick()
  assertEquals(listOf(true), result)
 }
 @Test fun twoEqualIvCandidatesAreNotMutated() {
  val scene = list(2)
  val p = strictPort(scene).apply { preset = GoIndividualChecks.RELAXED }
  val result = mutableListOf<Boolean>()
  val ivItem = item.copy(ivs = "12/12/2")
  val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, search, p) { ok, _ -> result += ok }
  wf.start(); tick(3)
  assertEquals(listOf(card), p.taps)
  p.scene = detail().copy(observedIvs = "12/12/2"); tick()
  p.scene = detail().copy(menu = detailMenu); tick()
  p.scene = scene; tick(2)
  assertTrue(p.taps.contains(scene.cards[1].box))
  p.scene = detail().copy(observedIvs = "12/12/2"); tick()
  p.scene = detail().copy(menu = detailMenu); tick()
  assertEquals(listOf(false), result)
  assertEquals(listOf(search to item.search), p.entered)
 }

 @Test fun explicitSearchAndInputMustCompleteBeforeTakingTheGoWindowSingleton() {
  val p = strictPort(list()).apply {
   preset = GoIndividualChecks.RELAXED
   pendingSearchConfirmation = "IME・下部OKの完了待ち"
  }
  val wf = run(p, search)
  tick(4)
  assertTrue(p.taps.isEmpty())
  p.pendingSearchConfirmation = null
  tick()
  assertEquals(listOf(card), p.taps)
  // No OCR search expression in either observation.
  assertTrue(p.scene!!.lines.isEmpty())
  wf.cancel()
 }

 @Test fun existingPrevPickerFallsBackToCloseOrDoneWhenCancelTextIsMissing() {
  for (withClose in listOf(true, false)) {
   val p = Port(detail().copy(menu = detailMenu)).apply {
    preset = GoIndividualChecks.RELAXED
    tagging = true
    manualTags = true
   }
   val result = mutableListOf<Boolean>()
   run(p, name, result); tick()
   p.scene = GoWorkflowPolicy.Scene(rename = true, ok = ok); tick()
   p.scene = detail().copy(menu = detailMenu); tick()
   p.scene = GoWorkflowPolicy.Scene(tag = menuTag); tick()
   p.scene = picker(true).copy(
    tagCancel = null,
    close = if (withClose) close else null,
    tagDone = tagDone,
   )
   tick(2)
   val expectedExit = if (withClose) close else tagDone
   assertTrue(p.taps.contains(expectedExit))
   p.scene = detail().copy(lines = emptyList()); tick()
   assertEquals(listOf(true), result)
  }
 }

 @Test fun manualNameWrittenBeforeTheImeWindowIsListedStillClosesItAndReturnsToTheSameDetail() {
  // 1.5.1030 manual log: the node write finished before the IME window was listed, so NAME_CONFIRM saw
  // "no IME window" first while the screen already showed the keyboard. That reading latched the keyboard
  // as closed and the later IME window never reached GoNameKeyboard (no NAME_IME_OK/DISMISS, stop at 25 s).
  val p = Port(dialog(keyboard = true)).apply {
   preset = GoIndividualChecks.RELAXED; tagging = true; manualTags = true
   imeVisibility = { false }
  }
  val result = mutableListOf<Boolean>()
  val w = run(p, name, result)
  tick(3)
  assertTrue("on-screen keyboard evidence must enable keyboard OK", p.hides > 0)
  assertTrue(p.taps.isEmpty())

  p.imeVisibility = { true }
  tick(2)
  assertTrue("the keyboard must be asked to close once its window is listed", p.hides >= 2)
  assertTrue(p.taps.isEmpty())
  assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM, w.stage)

  // GO's native OK closes the keyboard. No string comparison, extra capture or retry is involved.
  p.imeVisibility = { false }
  p.scene = dialog(); tick(2)
  assertEquals(listOf(ok), p.taps)
  val hidesAfterClose = p.hides
  p.scene = detail(cp = 999).copy(lines = emptyList(), menu = detailMenu); tick()
  assertTrue(p.checkpointed)
  assertEquals(listOf(ok, detailMenu), p.taps)
  p.scene = GoWorkflowPolicy.Scene(tag = menuTag); tick()
  p.scene = picker(false); tick()
  p.scene = picker(true); tick()
  assertEquals(GoIndividualWorkflow.Stage.TAG_RETURN, w.stage)
  p.scene = detail(cp = 999).copy(lines = emptyList()); tick()
  assertEquals(listOf(true), result)
  assertEquals(listOf(ok, detailMenu, menuTag, prevRow, tagDone), p.taps)
  assertEquals(hidesAfterClose, p.hides)
 }

 @Test fun failedGoWindowCaptureDoesNotBlockDelayedNameKeyboardOkAndTheRestOfTheSequence() {
  for (reportedIme in listOf(true, null)) {
   val p = strictPort(scopedList()).apply { preset = GoIndividualChecks.RELAXED }
   val result = mutableListOf<Boolean>()
   val w = run(p, search, result)
   tick(3)
   p.scene = detail(nick = "Stunky")
   tick(2)
   assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM, w.stage)
   assertEquals(listOf(search to item.search, name to item.nickname), p.entered)

   // The name write beat the IME window listing. Capture started with no IME and was then rejected.
   p.imeVisibility = { false }
   p.scene = null
   p.delayObservation = true
   tick(2)
   val captured = checkNotNull(p.deferred)
   val observations = p.observations
   p.imeVisibility = { reportedIme }
   p.delayObservation = false
   captured(null)
   tick(2)
   assertTrue("The verified editor must be offered keyboard OK with IME=$reportedIme", p.hides > 0)
   assertEquals(setOf(reportedIme == true), p.imeVisibilityAtClose.toSet())
   assertEquals(observations, p.observations)
   assertFalse(p.taps.contains(ok))

   p.imeVisibility = { false }
   p.scene = dialog()
   tick(2)
   assertEquals(1, p.taps.count { it == ok })
   p.nameOkResult!!(true)
   p.scene = detail().copy(menu = detailMenu)
   tick(2)
   assertTrue(p.checkpointed)
   p.scene = GoWorkflowPolicy.Scene(tag = menuTag)
   tick(2)
   p.scene = picker(false)
   tick(2)
   p.scene = picker(true)
   tick(2)
   p.scene = detail().copy(lines = detail().lines + prevChip)
   tick(2)
   p.scene = list()
   tick(2)
   assertEquals(listOf(true), result)
   assertEquals(listOf(card, ok, detailMenu, menuTag, prevRow, tagDone, close), p.taps)
   assertEquals(listOf(search to item.search, name to item.nickname), p.entered)
  }
 }

 @Test fun aKeyboardThatReappearsAfterAClosedReadingIsAskedToCloseButNeverTapsOkWhileShown() {
  val p = Port(dialog(keyboard = true)).apply { imeVisibility = { false }; manualName = true }
  val w = run(p, name)
  tick(3)
  assertTrue(p.hides > 0)
  p.imeVisibility = { true }
  tick(2)
  val first = p.hides
  assertTrue(first > 0)
  // A flicker of the window list and a keyboard that comes back are both bounded by the keyboard state:
  // OK is never tapped while the keyboard is visible on screen or in the window list.
  p.imeVisibility = { false }; tick()
  p.imeVisibility = { true }; tick(2)
  assertTrue(p.hides >= first)
  assertTrue(p.taps.isEmpty())
  w.cancel()
 }

  @Test fun strictManualAppraisalFollowsObservedMenuAndLeaderWithoutRepeatedTaps() {
   val p = Port(detail(cp = 999, nick = "Other").copy(menu = detailMenu)).apply {
    preset = GoIndividualChecks.STRICT; manualTags = true
   }
   val ivItem = item.copy(ivs = "12/12/2")
   val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, name, p) { _, _ -> }
   wf.start(); tick(3)
   assertEquals(listOf(detailMenu), p.taps)
   assertTrue(p.entered.isEmpty())
   val appraisalLabel = GoWorkflowPolicy.Box(800, 1600, 1000, 1720)
   p.scene = GoWorkflowPolicy.Scene(width = 1220, height = 2712,
    lines = listOf(GoWorkflowPolicy.Line("Appraise", appraisalLabel)))
   tick(3)
   assertEquals(listOf(detailMenu, appraisalLabel), p.taps)
   val introduction = GoWorkflowPolicy.Box(220, 2180, 1000, 2360)
   p.scene = GoWorkflowPolicy.Scene(width = 1220, height = 2712,
    lines = listOf(GoWorkflowPolicy.Line("Let's see your Pokémon!", introduction)))
   tick(3)
   assertEquals(listOf(detailMenu, appraisalLabel, introduction), p.taps)
   assertTrue(wf.appraisalPanelExpected())
   val dismiss = checkNotNull(GoAppraisalNavigation.dismissBox(1220, 2712))
   p.scene = GoWorkflowPolicy.Scene(width = 1220, height = 2712, observedIvs = "12/12/2", appraisalDismiss = dismiss)
   tick(3)
   assertEquals(listOf(detailMenu, appraisalLabel, introduction, dismiss), p.taps)
   assertTrue(p.entered.isEmpty())
   p.scene = detail(cp = 999, nick = "Other").copy(menu = detailMenu)
   tick(2)
   assertEquals(listOf(name to item.nickname), p.entered)
   wf.cancel()
  }

  @Test fun strictManualAppraisalMismatchClosesBeforeStoppingAndNeverWrites() {
   val p = Port(detail().copy(menu = detailMenu)).apply { preset = GoIndividualChecks.STRICT }
   val result = mutableListOf<Boolean>()
   val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), item.copy(ivs = "12/12/2"), name, p) { ok, _ -> result += ok }
   wf.start(); tick(2)
   val dismiss = checkNotNull(GoAppraisalNavigation.dismissBox(1220, 2712))
   p.scene = GoWorkflowPolicy.Scene(observedIvs = "1/1/1", appraisalDismiss = dismiss, width = 1220, height = 2712)
   tick(2)
   assertEquals(listOf(detailMenu, dismiss), p.taps)
   assertTrue(result.isEmpty())
   p.scene = detail().copy(menu = detailMenu)
   tick(2)
   assertEquals(listOf(false), result)
   assertTrue(p.entered.isEmpty())
  }

  @Test fun appraisalNavigationRejectsUnscopedAndIncompatibleScreens() {
   val label = GoWorkflowPolicy.Box(800, 1600, 1000, 1720)
   val menuScene = GoWorkflowPolicy.Scene(detail = true, menu = detailMenu, width = 1220, height = 2712)
   val appraiseScene = GoWorkflowPolicy.Scene(lines = listOf(GoWorkflowPolicy.Line("個体値を調べてもらう", label)), width = 1220, height = 2712)
   val progress = GoAppraisalNavigation.Progress()
   assertNull(progress.next(appraiseScene))
   assertNull(progress.next(menuScene.copy(keyboard = true)))
   assertNull(progress.next(menuScene.copy(rename = true)))
   assertNull(progress.next(menuScene.copy(list = true)))
   assertNull(progress.next(menuScene.copy(tagList = true)))
   progress.sent(checkNotNull(progress.next(menuScene)))
   assertNull(progress.next(menuScene))
   assertEquals(label, progress.next(appraiseScene)?.box)
   progress.reset()
   assertNull(progress.next(appraiseScene))
  }

  @Test fun relaxedStopsPromptlyWhenResultsCountIsUnknownAndListIsEmpty() {
   val emptyListUnknownCount = GoWorkflowPolicy.Scene(list = true, width = 1220, height = 2712)
   val p = Port(emptyListUnknownCount).apply { preset = GoIndividualChecks.RELAXED }
   val result = mutableListOf<Boolean>()
   val messages = mutableListOf<String>()
   val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), item, search, p) { ok, msg ->
    result += ok
    messages += msg
   }.also { it.start() }
   tick(3)
   assertTrue(result.isEmpty())
   tick(5)
   assertEquals(listOf(false), result)
   assertEquals(GoIndividualWorkflow.Stage.STOPPED, wf.stage)
   assertTrue(messages.single().contains("0件"))
  }

  @Test fun matchingSingletonContinuesDespiteExtraHpBarDetections() {
   for (bars in 2..3) {
    val p = Port(list().copy(visualCount = bars)).apply { preset = GoIndividualChecks.RELAXED }
    val workflow = run(p, search)
    tick(3)
    assertEquals(listOf(card), p.taps)
    assertEquals(0, p.submits)
    workflow.cancel()
   }
  }

  @Test fun extraHpBarsStillRequireCorroborationForAOneCardResult() {
   val candidate = list().cards.single()
   val ambiguous = listOf(
    list().copy(count = null, visualCount = 2),
    list(2).copy(cards = listOf(candidate), visualCount = 2),
    list(2).copy(count = 1, visualCount = 2),
    list().copy(cards = listOf(candidate.copy(cp = null)), visualCount = 2),
    list().copy(cards = listOf(candidate.copy(cp = 132)), visualCount = 2),
   )
   for (scene in ambiguous) {
    val p = Port(scene).apply { preset = GoIndividualChecks.RELAXED }
    val workflow = run(p, search)
    tick(3)
    assertTrue("unexpected tap for $scene", p.taps.isEmpty())
    workflow.cancel()
   }
  }

  @Test fun relaxedAndNoneSkipTagMenuWhenDetailAlreadyShowsPrevChip() {
   val prevChip = GoWorkflowPolicy.Line("#prev  tallest", GoWorkflowPolicy.Box(120, 1450, 420, 1520))
   val savedDetail = detail().copy(lines = detail().lines + prevChip, menu = detailMenu)
   for (policy in listOf(GoIndividualChecks.NONE, GoIndividualChecks.RELAXED, GoIndividualChecks.STRICT)) {
    val p = Port(savedDetail).apply {
     preset = policy
     tagging = true
     manualTags = true
     resumeTags = true
    }
    val result = mutableListOf<Boolean>()
    val wf = run(p, name, result)
    tick()
    assertEquals(GoIndividualWorkflow.Stage.DONE, wf.stage)
    assertEquals(listOf(true), result)
    assertFalse("Preset $policy must skip TAG_MENU when prev chip is already visible", p.taps.contains(detailMenu))
    assertEquals(1, p.keepTagReservations)
   }
  }

  @Test fun missedTagMenuTagAndDoneEachRetryOnceAndTagVerifyFailsFastWithoutDoubleTap() {
   val savedDetail = detail().copy(menu = detailMenu)
   val p = Port(savedDetail).apply {
    preset = GoIndividualChecks.RELAXED
    tagging = true
    manualTags = true
    resumeTags = true
   }
   val result = mutableListOf<Boolean>()
   val wf = run(p, name, result)
   // Menu stays on detail -> retries detailMenu once
   tick(9)
   assertEquals(2, p.taps.count { it == detailMenu })
   assertEquals(GoIndividualWorkflow.Stage.TAG_MENU, wf.stage)

   // TAG menu stays open -> retries menuTag once
   p.scene = GoWorkflowPolicy.Scene(detail = true, tag = menuTag)
   tick(9)
   assertEquals(2, p.taps.count { it == menuTag })
   assertEquals(GoIndividualWorkflow.Stage.TAG_PICK, wf.stage)

   // Picker row checked -> taps DONE; picker stays open -> retries DONE once then finishes
   p.scene = picker(false)
   tick(1)
   assertEquals(1, p.taps.count { it == prevRow })
   assertEquals(GoIndividualWorkflow.Stage.TAG_VERIFY, wf.stage)
   p.scene = picker(true)
   tick(10)
   assertEquals(2, p.taps.count { it == tagDone })
   assertEquals(GoIndividualWorkflow.Stage.TAG_RETURN, wf.stage)
   p.scene = savedDetail
   tick(2)
   assertEquals(GoIndividualWorkflow.Stage.DONE, wf.stage)
   assertEquals(listOf(true), result)

   // TAG_VERIFY must NEVER double-tap prevRow and still fails fast well before 25s
   val stuckPort = Port(savedDetail).apply {
    preset = GoIndividualChecks.RELAXED
    tagging = true
    manualTags = true
    resumeTags = true
   }
   val stuckResult = mutableListOf<Boolean>()
   val stuckMessages = mutableListOf<String>()
   val stuckWf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), item, name, stuckPort) { ok, msg ->
    stuckResult += ok
    stuckMessages += msg
   }.also { it.start() }
   tick(1)
   stuckPort.scene = GoWorkflowPolicy.Scene(detail = true, tag = menuTag); tick(1)
   stuckPort.scene = picker(false); tick(16)
   assertEquals(1, stuckPort.taps.count { it == prevRow })
   assertEquals(GoIndividualWorkflow.Stage.STOPPED, stuckWf.stage)
   assertEquals(listOf(false), stuckResult)
   assertTrue(stuckMessages.single().contains("二重タップはしていません"))
  }

  @Test fun verifiedNameWriteAllowsSaveDialogOkTapWhenOcrMisreadsModalAndDetailCpIsUnknown() {
   val titleLine = GoWorkflowPolicy.Line("ニックネームの変更", GoWorkflowPolicy.Box(260, 920, 960, 1000))
   val port = strictPort(scopedList()).apply { nameWriteVerified = true }
   val workflow = run(port, search)
   tick(3)
   port.scene = detail(nick = "Stunky")
   tick(2)
   assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM, workflow.stage)

   // Exact v1075/v1066 failure shape: IME closed, rename=true, ok found, detailCpMatch=unknown (cp=null),
   // and modal OCR misread the written nickname even though WRITE_INPUT_CONNECTION verified it.
   port.scene = GoWorkflowPolicy.Scene(
    rename = true,
    cp = null,
    keyboard = false,
    lines = listOf(titleLine, GoWorkflowPolicy.Line("ASku>Dewll", GoWorkflowPolicy.Box(200, 1100, 900, 1200))),
    ok = ok,
    width = 1220,
    height = 2712,
   )
   tick(2)
   assertEquals(1, port.taps.count { it == ok })
   assertEquals(GoIndividualWorkflow.Stage.SAVE, workflow.stage)
   // Recognition + tap must NOT claim saved before GO actually transitions back to the detail screen.
   assertEquals(0, port.savedNames)
   assertTrue(port.nameOkBlockedReasons.isEmpty())

   port.nameOkResult!!(true)
   tick(1)
   assertEquals(0, port.savedNames)
   assertEquals(GoIndividualWorkflow.Stage.SAVE, workflow.stage)

   // Only after GO actually returns to detail with matching CP and nickname does save complete.
   port.scene = detail().copy(menu = detailMenu)
   tick(2)
   assertEquals(1, port.savedNames)
   assertEquals(GoIndividualWorkflow.Stage.TAG_MENU, workflow.stage)
   workflow.cancel()
  }

  @Test fun verifiedNameWriteRejectsUnverifiedWriteWrongScreenCpMismatchAndInvalidOkPosition() {
   val titleLine = GoWorkflowPolicy.Line("ニックネームの変更", GoWorkflowPolicy.Box(260, 920, 960, 1000))

   // 1. Without verified write proof, OCR mismatch must still be blocked and traced.
   val unverified = strictPort(scopedList()).apply { nameWriteVerified = false }
   val wf1 = run(unverified, search)
   tick(3)
   unverified.scene = detail(nick = "Stunky")
   tick(2)
   unverified.scene = GoWorkflowPolicy.Scene(
    rename = true, cp = null, keyboard = false,
    lines = listOf(titleLine, GoWorkflowPolicy.Line("Unreadable", GoWorkflowPolicy.Box(200, 1100, 900, 1200))),
    ok = ok, width = 1220, height = 2712,
   )
   tick(2)
   assertEquals(0, unverified.taps.count { it == ok })
   assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM, wf1.stage)
   assertTrue(unverified.nameOkBlockedReasons.contains("dialog_text_mismatch"))
   wf1.cancel()

   // 2. With verified write proof, wrong screens, IME open, and out-of-dialog OK bounds must never tap.
   val guarded = strictPort(scopedList()).apply { nameWriteVerified = true }
   val wf2 = run(guarded, search)
   tick(3)
   guarded.scene = detail(nick = "Stunky")
   tick(2)
   val unsafeScenes = listOf(
    // Non-rename screen carrying a stray ok box
    GoWorkflowPolicy.Scene(rename = false, detail = true, cp = 131, ok = ok, width = 1220, height = 2712),
    // List screen carrying a stray ok box
    GoWorkflowPolicy.Scene(rename = true, list = true, cp = 131, ok = ok, width = 1220, height = 2712),
    // IME still open (IME OK must stay distinct from GO final confirmation OK)
    GoWorkflowPolicy.Scene(rename = true, keyboard = true, cp = null, ok = ok, width = 1220, height = 2712),
    // OK positioned above dialog title
    GoWorkflowPolicy.Scene(
     rename = true, cp = null, lines = listOf(titleLine),
     ok = GoWorkflowPolicy.Box(400, 700, 800, 790), width = 1220, height = 2712,
    ),
    // OK outside dialog horizontal band
    GoWorkflowPolicy.Scene(
     rename = true, cp = null, lines = listOf(titleLine),
     ok = GoWorkflowPolicy.Box(10, 1500, 120, 1590), width = 1220, height = 2712,
    ),
   )
   for (unsafe in unsafeScenes) {
    guarded.scene = unsafe
    tick(2)
   }
   assertEquals(0, guarded.taps.count { it == ok })
   assertEquals(GoIndividualWorkflow.Stage.NAME_CONFIRM, wf2.stage)

   // 3. Visible CP mismatch must abort rather than tap OK.
   val result = mutableListOf<Boolean>()
   val cpMismatch = strictPort(scopedList()).apply { nameWriteVerified = true }
   run(cpMismatch, search, result)
   tick(3)
   cpMismatch.scene = detail(nick = "Stunky")
   tick(2)
   cpMismatch.scene = GoWorkflowPolicy.Scene(
    rename = true, cp = 999, keyboard = false,
    lines = listOf(titleLine, GoWorkflowPolicy.Line("ASku>Dewll", GoWorkflowPolicy.Box(200, 1100, 900, 1200))),
    ok = ok, width = 1220, height = 2712,
   )
   tick(2)
   assertEquals(0, cpMismatch.taps.count { it == ok })
   assertEquals(listOf(false), result)
   wf2.cancel()
  }

  @Test fun nameOkTapGuardDistinguishesEmptyNativeControlsFromUnobservableAndChecksAllRejectionReasons() {
   val goDialogOk = GoWorkflowPolicy.Box(400, 1500, 800, 1590)
   val nativeImeOk = GoNameKeyboard.Control("ime_ok_node", 7, GoWorkflowPolicy.Box(900, 1400, 1180, 1500))
   val overlappingNativeOk = GoNameKeyboard.Control("ime_ok_node", 7, GoWorkflowPolicy.Box(380, 1490, 820, 1600))

   // 1. Observable native controls with NO native OK remaining (emptyList) MUST allow GO dialog OK tap.
   assertNull(
    GoNameKeyboard.nameOkRejectionReason(
     workflowActive = true,
     gameInForeground = true,
     imeVisible = false,
     writeProofRequired = true,
     writeProofValid = true,
     nativeButtons = { emptyList<GoNameKeyboard.Control<String>>() },
     provenNativeOk = nativeImeOk,
     targetBox = goDialogOk,
    )
   )

   // 2. Unobservable native controls (null) MUST reject with native_controls_unknown.
   assertEquals(
    "native_controls_unknown",
    GoNameKeyboard.nameOkRejectionReason(
     workflowActive = true,
     gameInForeground = true,
     imeVisible = false,
     writeProofRequired = true,
     writeProofValid = true,
     nativeButtons = { null },
     provenNativeOk = nativeImeOk,
     targetBox = goDialogOk,
    )
   )

   // 3. Remaining proven native IME OK overlapping targetBox rejects; non-overlapping native OK allows GO dialog OK.
   assertEquals(
    "verified_native_ok_still_visible",
    GoNameKeyboard.nameOkRejectionReason(
     workflowActive = true,
     gameInForeground = true,
     imeVisible = false,
     writeProofRequired = true,
     writeProofValid = true,
     nativeButtons = { listOf(overlappingNativeOk) },
     provenNativeOk = overlappingNativeOk,
     targetBox = goDialogOk,
    )
   )
   assertNull(
    GoNameKeyboard.nameOkRejectionReason(
     workflowActive = true,
     gameInForeground = true,
     imeVisible = false,
     writeProofRequired = true,
     writeProofValid = true,
     nativeButtons = { listOf(nativeImeOk) },
     provenNativeOk = nativeImeOk,
     targetBox = goDialogOk,
    )
   )

   // 4. Earlier guards short-circuit without walking native controls, returning anonymous reason codes only.
   var nativeWalks = 0
   val countWalk: () -> List<GoNameKeyboard.Control<String>>? = { nativeWalks++; emptyList() }
   assertEquals(
    "workflow_or_foreground_changed",
    GoNameKeyboard.nameOkRejectionReason(false, true, false, true, true, countWalk, null, goDialogOk)
   )
   assertEquals(
    "workflow_or_foreground_changed",
    GoNameKeyboard.nameOkRejectionReason(true, false, false, true, true, countWalk, null, goDialogOk)
   )
   assertEquals(
    "ime_open_or_unknown",
    GoNameKeyboard.nameOkRejectionReason(true, true, true, true, true, countWalk, null, goDialogOk)
   )
   assertEquals(
    "ime_open_or_unknown",
    GoNameKeyboard.nameOkRejectionReason(true, true, null, true, true, countWalk, null, goDialogOk)
   )
   assertEquals(
    "write_proof_stale",
    GoNameKeyboard.nameOkRejectionReason(true, true, false, true, false, countWalk, null, goDialogOk)
   )
   assertEquals(0, nativeWalks)
  }

  @Test fun allCheckPresetsPreventDoubleTapAndBlockTaggingUntilRenameDialogCloses() {
   for (policy in listOf(null, GoIndividualChecks.NONE, GoIndividualChecks.RELAXED, GoIndividualChecks.STRICT)) {
    val p = strictPort(scopedList()).apply {
     preset = policy
     strictMutation = policy == null
     nameWriteVerified = true
    }
    val targetItem = if (policy == GoIndividualChecks.STRICT) item.copy(ivs = "12/12/2") else item
    val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), targetItem, search, p) { _, _ -> }.also { it.start() }
    tick(3)
    if (policy == GoIndividualChecks.STRICT) {
     p.scene = detail(nick = "Stunky").copy(observedIvs = "12/12/2")
     tick()
    }
    p.scene = detail(nick = "Stunky").copy(menu = detailMenu)
    tick(2)
    assertEquals("policy=$policy", GoIndividualWorkflow.Stage.NAME_CONFIRM, wf.stage)

    p.scene = dialog(nick = "Different OCR").copy(cp = null)
    tick(2)
    // Exactly one NAME_OK tap sent; while gesture hasn't completed and dialog stays open, no double-tap and no tagging.
    assertEquals("policy=$policy", 1, p.taps.count { it == ok })
    assertEquals("policy=$policy", GoIndividualWorkflow.Stage.SAVE, wf.stage)
    assertEquals("policy=$policy", 0, p.keepTagReservations)
    assertEquals("policy=$policy", 0, p.savedNames)
    tick(4)
    assertEquals("policy=$policy", 1, p.taps.count { it == ok })
    assertEquals("policy=$policy", GoIndividualWorkflow.Stage.SAVE, wf.stage)
    assertEquals("policy=$policy", 0, p.keepTagReservations)
    wf.cancel()
   }
  }

 @Test fun knownSearchCollisionNeverTakesRelaxedSingletonShortcut() {
  for (policy in listOf(GoIndividualChecks.RELAXED, GoIndividualChecks.NONE)) {
   val p = strictPort(list()).apply { preset = policy; chained = true }
   val result = mutableListOf<Boolean>()
   val ivItem = item.copy(ivs = "12/12/2", requireUniqueIvMatch = true)
   val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, search, p) { ok, _ -> result += ok }
   wf.start(); tick(3)
   assertEquals(listOf(false), result)
   assertTrue(p.taps.isEmpty())
   assertTrue(p.entered.none { it.first == name })
   assertEquals(0, p.keepTagReservations)
  }
 }

 @Test fun confirmedAppraisalExitDoesNotCutOffNextCandidateAtOldExitDeadline() {
  val scene = list(2)
  val p = strictPort(scene).apply { preset = GoIndividualChecks.RELAXED }
  val result = mutableListOf<Boolean>()
  val ivItem = item.copy(ivs = "12/12/2", requireUniqueIvMatch = true)
  val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, search, p) { ok, _ -> result += ok }
  wf.start(); tick(3)
  p.scene = detail().copy(observedIvs = "12/11/2"); tick()
  p.scene = detail().copy(menu = detailMenu); tick()
  p.scene = scene; tick(2)
  assertEquals(scene.cards[1].box, p.taps.last())
  // The next appraisal may take long enough to cross the previous close budget.
  p.scene = detail().copy(menu = detailMenu)
  repeat(32) { tick() }
  assertTrue(result.isEmpty())
  assertTrue(p.entered.none { it.first == name })
  p.scene = detail().copy(observedIvs = "12/12/2"); tick()
  p.scene = detail().copy(menu = detailMenu); tick()
  p.scene = scene; tick(2)
  assertEquals(2, p.taps.count { it == scene.cards[1].box })
  p.scene = detail(nick = "Other").copy(menu = detailMenu); tick()
  assertEquals(listOf(search to item.search, name to item.nickname), p.entered)
  wf.cancel()
 }

 @Test fun knownCollisionUsesUniqueLiveIvMatchBeforeOpeningForName() {
  val scene = list(2)
  val p = strictPort(scene).apply { preset = GoIndividualChecks.RELAXED }
  val result = mutableListOf<Boolean>()
  val ivItem = item.copy(ivs = "12/12/2", requireUniqueIvMatch = true)
  val wf = GoIndividualWorkflow(Handler(Looper.getMainLooper()), ivItem, search, p) { ok, _ -> result += ok }
  wf.start(); tick(3)
  for (ivs in listOf("12/11/2", "12/12/2")) {
   p.scene = detail().copy(observedIvs = ivs); tick()
   p.scene = detail().copy(menu = detailMenu); tick()
   p.scene = scene; tick(2)
  }
  assertEquals(scene.cards[1].box, p.taps.last())
  assertEquals(2, p.taps.count { it == scene.cards[1].box })
  assertTrue(p.entered.none { it.first == name })
  p.scene = detail(nick = "Other").copy(menu = detailMenu); tick()
  assertEquals(listOf(search to item.search, name to item.nickname), p.entered)
  assertTrue(result.isEmpty())
  wf.cancel()
 }
}


