package com.example.pokemonivreader
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test
class BattleOutputNameCandidateTest {
    private val knownTime=BattleOutputNameCandidate.TimeDecision.Known(LocalDate.of(2027,1,1),18)
    private val a=BattleOutputNameCandidate.Match("A",BattleOutputNameCandidate.Field.Known("対戦者A"),"group-a")
    private val b=BattleOutputNameCandidate.Match("B",BattleOutputNameCandidate.Field.Known("対戦者B"),"group-b")
    private val gbl=BattleOutputNameCandidate.Request(knownTime,BattleOutputNameCandidate.Mode.GBL,matches=listOf(a),output=BattleOutputNameCandidate.OutputKind.VIDEO)
    private fun ready(r:BattleOutputNameCandidate.Request)=BattleOutputNameCandidate.plan(r) as BattleOutputNameCandidate.Result.Ready
    @Test fun verifiedSourceTimeUsesJstNotCurrentClock(){
        val e=BattleOutputNameCandidate.TimeEvidence(Instant.parse("2026-12-31T15:30:00Z"),BattleOutputNameCandidate.TimeEvidenceKind.VERIFIED_ORIGINAL_SAVE)
        assertEquals(BattleOutputNameCandidate.TimeDecision.Known(LocalDate.of(2027,1,1),0),BattleOutputNameCandidate.sourceTime(listOf(e)))
    }
    @Test fun copyAddedFilenameCaptureStartOrCurrentClockAreSuggestionOnly(){
        val t=Instant.parse("2027-01-01T09:00:00Z")
        val e=BattleOutputNameCandidate.TimeEvidenceKind.entries.filter{it!=BattleOutputNameCandidate.TimeEvidenceKind.VERIFIED_ORIGINAL_SAVE}.map{BattleOutputNameCandidate.TimeEvidence(t,it)}
        assertEquals(BattleOutputNameCandidate.TimeDecision.NeedsChoice,BattleOutputNameCandidate.sourceTime(e))
        assertEquals(knownTime,BattleOutputNameCandidate.sourceTime(e,knownTime))
        assertEquals(BattleOutputNameCandidate.TimeDecision.ExplicitUnknown,BattleOutputNameCandidate.sourceTime(e,BattleOutputNameCandidate.TimeDecision.ExplicitUnknown))
    }
    @Test fun conflictingVerifiedTimeDoesNotChooseOne(){
        val e=listOf("2027-01-01T03:00:00Z","2027-01-01T09:00:00Z").map{BattleOutputNameCandidate.TimeEvidence(Instant.parse(it),BattleOutputNameCandidate.TimeEvidenceKind.VERIFIED_ORIGINAL_SAVE)}
        assertEquals(BattleOutputNameCandidate.TimeDecision.NeedsChoice,BattleOutputNameCandidate.sourceTime(e))
    }
    @Test fun gblSingleUsesOpponentNameAndMultiplePhysicalMatchesOmitNames(){
        assertEquals("20270101_18時_gbl_対戦者A",ready(gbl).stem)
        assertEquals("20270101_18時_gbl_2試合",ready(gbl.copy(matches=listOf(a,b))).stem)
    }
    @Test fun gblSingleUnknownMustBeExplicit(){
        val missing=a.copy(opponent=BattleOutputNameCandidate.Field.NeedsChoice)
        assertTrue(BattleOutputNameCandidate.plan(gbl.copy(matches=listOf(missing))) is BattleOutputNameCandidate.Result.NeedsChoice)
        assertEquals("20270101_18時_gbl_相手未確認",ready(gbl.copy(matches=listOf(missing.copy(opponent=BattleOutputNameCandidate.Field.ExplicitUnknown)))).stem)
    }
    @Test fun tournamentAndScrimAlwaysKeepName(){
        assertEquals("20270101_18時_例示杯_対戦者A",ready(gbl.copy(mode=BattleOutputNameCandidate.Mode.TOURNAMENT,tournament=BattleOutputNameCandidate.Field.Known("例示杯"))).stem)
        assertEquals("20270101_18時_scrim_対戦者A",ready(gbl.copy(mode=BattleOutputNameCandidate.Mode.SCRIM)).stem)
        assertTrue(BattleOutputNameCandidate.plan(gbl.copy(mode=BattleOutputNameCandidate.Mode.TOURNAMENT)) is BattleOutputNameCandidate.Result.NeedsChoice)
    }
    @Test fun tournamentsSameConfirmedGroupRetainNameAndCount(){
        val r=gbl.copy(mode=BattleOutputNameCandidate.Mode.TOURNAMENT,tournament=BattleOutputNameCandidate.Field.Known("例示杯"),matches=listOf(a,a.copy(id="A2")))
        assertEquals("20270101_18時_例示杯_対戦者A_2試合",ready(r).stem)
    }
    @Test fun mixedContestDefaultsToSplitAndExplicitSingleBundleKeepsEveryName(){
        val r=gbl.copy(mode=BattleOutputNameCandidate.Mode.SCRIM,matches=listOf(a,b))
        val split=BattleOutputNameCandidate.plan(r) as BattleOutputNameCandidate.Result.SplitRequired
        assertEquals(listOf(listOf("A"),listOf("B")),split.groups)
        assertEquals("20270101_18時_scrim_対戦者A＋対戦者B_2試合",ready(r.copy(allowMixedNamedBundle=true)).stem)
    }
    @Test fun sameDisplayNameWithoutVerifiedOrUserGroupNeverMeansSameTrainer(){
        val r=gbl.copy(mode=BattleOutputNameCandidate.Mode.SCRIM,matches=listOf(a.copy(confirmedGroupKey=null),a.copy(id="other",confirmedGroupKey=null)))
        assertTrue(BattleOutputNameCandidate.plan(r) is BattleOutputNameCandidate.Result.SplitRequired)
    }
    @Test fun unknownTournamentAndTimeExplicitAndUnclassified(){
        assertTrue(BattleOutputNameCandidate.plan(gbl.copy(sourceTime=BattleOutputNameCandidate.TimeDecision.NeedsChoice)) is BattleOutputNameCandidate.Result.NeedsChoice)
        val r=gbl.copy(sourceTime=BattleOutputNameCandidate.TimeDecision.ExplicitUnknown,mode=BattleOutputNameCandidate.Mode.TOURNAMENT,tournament=BattleOutputNameCandidate.Field.ExplicitUnknown,matches=listOf(a.copy(opponent=BattleOutputNameCandidate.Field.ExplicitUnknown)))
        assertEquals("保存日時未確認_大会名未確認_相手未確認",ready(r).stem)
        assertEquals("20270101_18時_未分類_対戦者A",ready(gbl.copy(mode=BattleOutputNameCandidate.Mode.UNCLASSIFIED)).stem)
    }
    @Test fun pathControlsAndUnicodeBidiAreReplacedWithVisiblePreview(){
        val r=ready(gbl.copy(matches=listOf(a.copy(opponent=BattleOutputNameCandidate.Field.Known("../悪\\名:★\u202E")))))
        assertTrue(r.changedComponents.isNotEmpty())
        val file=BattleOutputNameCandidate.allocate(r,UUID(0L,1L),true)
        assertFalse(file.finalName.contains('/'));assertFalse(file.finalName.contains('\\'))
        assertFalse(file.finalName.contains('\u202E'));assertTrue(file.finalName.contains('悪'))
        assertTrue(BattleOutputNameCandidate.isGeneratedName(file.finalName,"mp4"))
        assertFalse(BattleOutputNameCandidate.isGeneratedName("../"+file.finalName,"mp4"))
    }
    @Test fun tooLongNeverSilentlyTruncatesRequiredNames(){
        val name="長".repeat(60)
        val r=gbl.copy(mode=BattleOutputNameCandidate.Mode.TOURNAMENT,tournament=BattleOutputNameCandidate.Field.Known(name),matches=listOf(a.copy(opponent=BattleOutputNameCandidate.Field.Known(name))))
        assertTrue(BattleOutputNameCandidate.plan(r) is BattleOutputNameCandidate.Result.NeedsChoice)
    }
    @Test fun partialJsonNameHasStagingAndRetainsKind(){
        val r=ready(gbl.copy(output=BattleOutputNameCandidate.OutputKind.PARTIAL_REVIEW))
        assertTrue(r.stem.endsWith("_部分_分析"))
        val file=BattleOutputNameCandidate.allocate(r,UUID(0,1),true)
        assertTrue(file.finalName.endsWith(".json"));assertTrue(file.pendingName!!.endsWith(".pending.json"))
        assertFalse(BattleOutputNameCandidate.isGeneratedName(file.pendingName,"json"))
    }
    @Test fun sameHumanNameDifferentFilesNeedUniqueNonceAndCollisionNeverOverwrite(){
        val r=ready(gbl);val reservation=BattleOutputNameCandidate.Reservation()
        val nonce=UUID(1,2)
        val first=reservation.claim(r,emptySet(),true){nonce}!!
        assertNull(reservation.claim(r,emptySet(),true){nonce})
        val other=reservation.claim(r,setOf(first.finalName.uppercase()),true){UUID(1,3)}!!
        assertNotEquals(first.finalName,other.finalName)
    }
    @Test fun concurrentClaimCannotReserveSameNameTwice(){
        val r=ready(gbl);val reservation=BattleOutputNameCandidate.Reservation();val pool=Executors.newFixedThreadPool(2)
        try{val tasks=(1..2).map{pool.submit<BattleOutputNameCandidate.Allocated?>{reservation.claim(r,emptySet(),true){UUID(8,9)}}}
            assertEquals(1,tasks.map{it.get()}.count{it!=null})
        }finally{pool.shutdownNow()}
    }
    @Test fun sourceHourStaysSameForAllLongRecordingCuts(){
        // No selected PTS participates in the time prefix. One source's late
        // cut after midnight retains the verified original save date/hour.
        val first=ready(gbl)
        val late=ready(gbl.copy(matches=listOf(b)))
        assertTrue(first.stem.startsWith("20270101_18時_"));assertTrue(late.stem.startsWith("20270101_18時_"))
    }
    @Test fun allocationRequiresExplicitNamingPreviewAndStrictDateTime(){
        val r=ready(gbl)
        assertThrows(IllegalArgumentException::class.java){BattleOutputNameCandidate.allocate(r,UUID(0,1),false)}
        val good=BattleOutputNameCandidate.allocate(r,UUID(0,1),true).finalName
        assertFalse(BattleOutputNameCandidate.isGeneratedName(good.replace("18時","28時"),"mp4"))
        assertFalse(BattleOutputNameCandidate.isGeneratedName(good.replace("20270101","20270230"),"mp4"))
    }
    @Test fun originalScreenNameSuggestsJstButNeverConfirmsSaveInstant(){
        val s=BattleOutputNameCandidate.suggestScreenFilename("screen-20270102-183012")!!
        assertEquals(Instant.parse("2027-01-02T09:30:12Z"),s.instant)
        assertEquals(BattleOutputNameCandidate.TimeDecision.NeedsChoice,BattleOutputNameCandidate.sourceTime(listOf(s)))
        assertNull(BattleOutputNameCandidate.suggestScreenFilename("screen-20260230-215948.mp4"))
        assertNull(BattleOutputNameCandidate.suggestScreenFilename("../screen-20270102-183012.mp4"))
    }
    @Test fun sourceTimestampUnitsTakenMillisAddedSecondsDriveCloudCreationAreDistinct(){
        val instant=Instant.parse("2027-01-02T09:30:12Z")
        val taken=BattleOutputNameCandidate.mediaStoreDateTaken(instant.toEpochMilli())!!
        val added=BattleOutputNameCandidate.mediaStoreDateAdded(instant.epochSecond)!!
        val cloud=BattleOutputNameCandidate.driveCreatedTime(instant)!!
        assertEquals(instant,taken.instant);assertEquals(instant,added.instant);assertEquals(instant,cloud.instant)
        assertEquals(BattleOutputNameCandidate.TimeEvidenceKind.CAPTURE_START_SUGGESTION,taken.kind)
        assertEquals(BattleOutputNameCandidate.TimeEvidenceKind.MEDIASTORE_ADDED_SUGGESTION,added.kind)
        assertEquals(BattleOutputNameCandidate.TimeEvidenceKind.CLOUD_CREATED_SUGGESTION,cloud.kind)
        assertEquals(BattleOutputNameCandidate.TimeDecision.NeedsChoice,BattleOutputNameCandidate.sourceTime(listOf(taken,added,cloud)))
        assertNull(BattleOutputNameCandidate.mediaStoreDateAdded(instant.toEpochMilli()))
        assertNull(BattleOutputNameCandidate.mediaStoreDateTaken(0))
    }
}
