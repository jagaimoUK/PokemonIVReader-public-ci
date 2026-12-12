package com.example.pokemonivreader

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxReverseCheckpointTest {
    private lateinit var checkpoint: BoxReverseCheckpoint

    @Before fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("reader_box_reverse_v1", Context.MODE_PRIVATE).edit().clear().commit()
        checkpoint = BoxReverseCheckpoint(context)
    }

    @Test fun sameCpBadgeEvidenceRoundTripsWithoutBorrowingAcrossSlotsOrPlans() {
        val shadow = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW))
        val purified = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.PURIFIED))
        val conflict = shadow.withEarlier(purified)
        val state = BoxReverseCheckpoint.State(listOf(500, 500, 500, 150), 2, 0,
            slotStatuses = mapOf(0 to shadow, 1 to purified, 2 to conflict, 3 to shadow, 100 to purified))
        assertTrue(checkpoint.save(state))
        val restored = checkpoint.load()!!.toResumeState()
        assertEquals(mapOf(0 to shadow, 1 to purified, 2 to conflict), restored.slotStatuses)
        assertTrue(checkpoint.archive(state))
        assertEquals(restored.slotStatuses, checkpoint.restoreArchived(0)!!.slotStatuses)
        assertTrue(checkpoint.save(state.copy(slotStatuses = emptyMap())))
        assertTrue(checkpoint.load()!!.slotStatuses.isEmpty())
    }

    @Test fun manuallyConfirmedNormalAndShadowRoundTrip() {
        val normal = BoxSlotStatus.Observation(500, emptySet(), BoxSlotStatus.NORMAL)
        val shadow = BoxSlotStatus.Observation(400, emptySet(), BoxSlotStatus.SHADOW)
        val state = BoxReverseCheckpoint.State(listOf(500, 400), 1, 0,
            slotStatuses = mapOf(0 to normal, 1 to shadow))
        assertTrue(checkpoint.save(state))
        assertEquals(state.slotStatuses, checkpoint.load()!!.slotStatuses)
        assertEquals(ShadowRecognizer.BoxEvidence.MANUAL_NORMAL, normal.badge())
        assertEquals(ShadowRecognizer.BoxEvidence.SHADOW, shadow.badge())
        assertNull(BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.NORMAL)).badge())
    }

    @Test fun completedReviewKeepsExactLinksWithoutEvictingRecoveryArchives() {
        val archived = BoxReverseCheckpoint.State(listOf(200, 300), 1, 0)
        assertTrue(checkpoint.archive(archived))
        val link = BoxReverseAutoScan.SavedSlotRecord(500, "record-500")
        val state = BoxReverseCheckpoint.State(listOf(500, 400, 400), -1, 3,
            collectingCps = true, readSlots = setOf(0, 1, 2),
            savedRecords = mapOf(0 to link, 1 to BoxReverseAutoScan.SavedSlotRecord(400, "duplicate-cp")))
        assertTrue(checkpoint.saveCompletedReview(state))
        val loaded = checkpoint.loadCompletedReview()!!
        assertEquals(mapOf(0 to link), loaded.savedRecords)
        assertEquals(loaded.savedRecords, loaded.toResumeState().savedRecords)
        assertEquals(archived, checkpoint.loadArchived())
        assertTrue(checkpoint.clear())
        assertEquals(loaded, checkpoint.loadCompletedReview())
        assertTrue(BoxReverseAutoScan.validateSavedRecords(listOf(500, 600), setOf(0, 1),
            mapOf(0 to link, 1 to BoxReverseAutoScan.SavedSlotRecord(600, "record-500"))).isEmpty())
    }

    @Test fun roundTripsNullableCpsAndTapPoint() {
        val state = BoxReverseCheckpoint.State(
            collectedCps = listOf(1500, null, 400),
            cpIndex = 1,
            saved = 1,
            lastTapPoint = 720f to 310f,
        )
        assertTrue(checkpoint.save(state))
        val loaded = checkpoint.load()
        assertNotNull(loaded)
        assertEquals(listOf(1500, null, 400), loaded!!.collectedCps)
        assertEquals(1, loaded.cpIndex)
        assertEquals(1, loaded.saved)
        assertEquals(720f to 310f, loaded.lastTapPoint)
        assertEquals(2, loaded.remaining)
        assertEquals(2, loaded.currentOrdinal)
        assertNull(loaded.nextCp)
        assertEquals("2/3体目（一覧でCP未認識・中央列（同じ行 左CP1500／右CP400））", loaded.nextTargetLabel())
    }

    @Test fun skippedMovesToPreviousIndividualAndClearsAtHead() {
        val state = BoxReverseCheckpoint.State(
            collectedCps = listOf(1500, 400),
            cpIndex = 1,
            saved = 0,
        )
        val skipped = state.skipped()
        assertNotNull(skipped)
        assertEquals(0, skipped!!.cpIndex)
        assertEquals(1500, skipped.nextCp)
        assertNull(skipped.skipped())
    }

    @Test fun clearRemovesSavedStateButKeepsLastScanReport() {
        checkpoint.save(BoxReverseCheckpoint.State(listOf(500, 400), 1, 0))
        checkpoint.saveLastScanReport("=== CP LIST ===\n500, 400")
        assertNotNull(checkpoint.load())
        assertTrue(checkpoint.clear())
        assertNull(checkpoint.load())
        assertEquals("=== CP LIST ===\n500, 400", checkpoint.loadLastScanReport())
    }

    @Test fun persistsLastSavedLabelAndBuildsNextResumeHint() {
        val state = BoxReverseCheckpoint.State(
            collectedCps = listOf(1500, null, 400),
            cpIndex = 1,
            saved = 1,
            lastSavedLabel = "1体目 (CP400)",
        )
        assertTrue(checkpoint.save(state))
        val loaded = checkpoint.load()!!
        assertEquals("1体目 (CP400)", loaded.lastSavedLabel)
        val hint = loaded.nextResumeHint()!!
        assertTrue(hint.contains("直前保存: 1体目 (CP400)"))
        assertTrue(hint.contains("その先の目印（一覧CP） 3体目・CP1500"))
    }
    @Test fun missingCpUsesSurroundingCpsWithoutAnOrdinalRow() {
        val cps = listOf(300, 301, 302, 400, 401, 402, 500, null, 502)
        assertEquals("中央列（上 左CP400／中CP401／右CP402、同じ行 左CP500／右CP502）",
            BoxReverseCheckpoint.missingCpPosition(cps, 7))
    }

    @Test fun persistsPartialCollectionAndSavedIvSlotsAndReadsOldJson() {
        val partial = BoxReverseCheckpoint.State(listOf(1500, null, 400), 1, 1,
            collectingCps = true, collectionComplete = false, readSlots = setOf(2), pendingPage = true)
        assertTrue(checkpoint.save(partial))
        assertEquals(partial, checkpoint.load())
        assertTrue(checkpoint.load()!!.progressSummary().contains("未認識 1件・未収集あり"))

        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("reader_box_reverse_v1", Context.MODE_PRIVATE).edit()
            .putString("box_reverse_checkpoint_v1", """{"cps":[1500,null,400],"cpIndex":1,"saved":1}""").commit()
        val old = checkpoint.load()!!
        assertEquals(listOf(1500, null, 400), old.collectedCps)
        assertFalse(old.collectingCps)
        assertTrue(old.collectionComplete)
        assertNull(old.readSlots)
    }

    @Test fun archiveActiveAndClearKeepsInvalidActivePlanAndArchivesValidPlan() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("reader_box_reverse_v1", android.content.Context.MODE_PRIVATE)
        val key = "box_reverse_checkpoint_v1"
        assertTrue(prefs.edit().putString(key, "invalid").commit())
        assertFalse(checkpoint.archiveActiveAndClear())
        assertEquals("invalid", prefs.getString(key, null))
        val badge = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.PURIFIED))
        val active = BoxReverseCheckpoint.State(listOf(500, null, 300), 1, 1,
            collectingCps = true, readSlots = setOf(2), slotStatuses = mapOf(0 to badge))
        assertTrue(checkpoint.save(active))
        assertTrue(checkpoint.archiveActiveAndClear())
        assertNull(checkpoint.load())
        assertEquals(active, checkpoint.loadArchived())
    }

    @Test fun restoringArchivedPlanPreservesPreviousActivePlanAndItsStatus() {
        val badge = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW))
        val active = BoxReverseCheckpoint.State(listOf(500, null, 300), 1, 1,
            collectingCps = true, readSlots = setOf(2), slotStatuses = mapOf(0 to badge))
        val older = BoxReverseCheckpoint.State(listOf(800, 700, 600), 2, 0)
        assertTrue(checkpoint.archive(older))
        assertTrue(checkpoint.save(active))
        assertEquals(older, checkpoint.restoreArchived(0))
        assertEquals(older, checkpoint.load())
        assertEquals(active, checkpoint.loadArchived())
    }

    @Test fun archivePreservesPreviousPlanIndependentlyFromClear() {
        val state = BoxReverseCheckpoint.State(
            collectedCps = listOf(1500, 1200, 900),
            cpIndex = 1,
            saved = 1,
            collectingCps = false,
            collectionComplete = true,
            readSlots = setOf(2),
        )
        assertTrue(checkpoint.archive(state))
        assertTrue(checkpoint.clear())
        assertEquals(state, checkpoint.loadArchived())
    }

    @Test fun archiveHistoryRetainsTwoEntriesDeduplicatesAndRestoresCleanly() {
        val first = BoxReverseCheckpoint.State(listOf(1000, 900), cpIndex = 1, saved = 0)
        val second = BoxReverseCheckpoint.State(listOf(1500, 1200, 900), cpIndex = 1, saved = 1)
        val third = BoxReverseCheckpoint.State(listOf(2000, 1800, 1600, 1400), cpIndex = 2, saved = 1)
        assertTrue(checkpoint.archive(first))
        // Archiving duplicate snapshot keeps existing slot without crowding history.
        assertTrue(checkpoint.archive(first))
        assertEquals(1, checkpoint.loadArchivedHistory().size)

        assertTrue(checkpoint.archive(second))
        assertTrue(checkpoint.archive(third))
        val history = checkpoint.loadArchivedHistory()
        assertEquals(2, history.size)
        assertEquals(third, history[0].state)
        assertEquals(second, history[1].state)

        val restored = checkpoint.restoreArchived(1)
        assertEquals(second, restored)
        assertEquals(second, checkpoint.load())
        val remainingHistory = checkpoint.loadArchivedHistory()
        assertEquals(1, remainingHistory.size)
        assertEquals(third, remainingHistory[0].state)
    }
}
