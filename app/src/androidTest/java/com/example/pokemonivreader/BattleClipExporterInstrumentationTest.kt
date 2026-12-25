package com.example.pokemonivreader

import android.content.ContentValues
import android.app.UiAutomation
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BattleClipExporterInstrumentationTest {
    @Test fun analyzesAndSplitsSyntheticMediaWithoutChangingOriginal() = runBlocking<Unit> {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        // Run bash tools/generate_battle_clip_fixture.sh before assembling the test APK.
        val original = instrumentation.context.assets.open("battle-clip-synthetic.mp4").use { it.readBytes() }
        val input = requireNotNull(resolver.insert(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "BattleClipTest-" + java.util.UUID.randomUUID() + ".mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            },
        ))
        try {
            requireNotNull(resolver.openOutputStream(input)).use { it.write(original) }
            val info = BattleClipExporter.inspect(context, input)
            assertTrue(info.hasAudio)
            val observations = BattleRecordingAnalyzer.analyze(context, input, info, 1_105_000, 2_800_000, false) { }
            assertEquals(listOf(1_200_000L, 1_700_000L, 2_200_000L, 2_700_000L), observations.points.map { it.ptsUs })
            assertEquals(listOf(12, 17, 22, 27), observations.points.map { it.frame })
            // The painted bars fill 78 and 50 of their 98 pixels. Allow ±30‰ after decoding.
            assertTrue(observations.points.all { (it.reading?.ownHp ?: 0) in 766..825 })
            assertTrue(observations.points.all { (it.reading?.opponentHp ?: 0) in 481..540 })
            val digest = MessageDigest.getInstance("SHA-256").digest(original)
            val salt = observations.asset.take(32).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            assertEquals(BattleRecordingReview.asset(salt, digest), observations.asset)
            val resumed = coroutineScope {
                val pause = BattleRecordingPause()
                val worker = async(Dispatchers.IO) {
                    var requested = false
                    BattleRecordingAnalyzer.analyze(context, input, info, 1_105_000, 2_800_000, false, pause) {
                        if (!requested && it > 5) {
                            requested = true
                            pause.pause()
                        }
                    }
                }
                withTimeout(60_000) { pause.state.first { it == BattleRecordingPause.State.PAUSED } }
                assertFalse(worker.isCompleted)
                pause.resume()
                worker.await()
            }
            assertEquals(observations.points, resumed.points)
            if (InstrumentationRegistry.getArguments().getString("emitWebFixture") == "true") {
                context.cacheDir.resolve("battle-recording-review-synthetic.json").writeText(observations.toJson())
            }
            // Neither direct source reuse nor an invalid SAF result can open the original for writing.
            val rejected = runCatching {
                BattleReviewExport.save(resolver, input, input, observations.toJson().toByteArray())
            }.exceptionOrNull()
            assertTrue(rejected is RecordingInputError)
            val plan = BattleClipExporter.boundaries(context, input, info, 1_100_000, 2_800_000)
            assertEquals(1_000_000L, plan.startUs)
            assertEquals(3_000_000L, plan.endUs)
            val result = BattleClipExporter.export(context, input, info, plan)
            try {
                assertNotEquals(input, result)
                val clip = BattleClipExporter.inspect(context, result)
                assertTrue(clip.hasAudio)
                assertTrue(clip.durationUs in 1_900_000L..2_100_000L)
                val saved = BattleClipExporter.savedClips(context).single { it.uri == result }
                assertArrayEquals(original, requireNotNull(resolver.openInputStream(input)).use { it.readBytes() })
                val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(saved.createdMs))
                val item = "$date　${clipTime(saved.durationMs * 1000)}"
                ActivityScenario.launch(BattleClipActivity::class.java).use {
                    val ui = instrumentation.uiAutomation
                    assertTrue(click(findText(ui, "保存済みの試合を開く")))
                    assertTrue(click(findText(ui, item)))
                    val range = "開始 ${clipTime(0)}　終了 ${clipTime(clip.durationUs)}"
                    assertTrue(findText(ui, range, scroll = true).isVisibleToUser)
                    val scenario = it
                    lateinit var session: BattleRecordingSession
                    scenario.onActivity { activity ->
                        session = ViewModelProvider(activity)[BattleRecordingSession::class.java]
                        session.analyze(result, clip, 0, clip.durationUs)
                        session.stop()
                    }
                    withTimeout(60_000) {
                        requireNotNull(session.controller).state.first { state -> state == BattleRecordingPause.State.PAUSED }
                    }
                    scenario.recreate()
                    scenario.onActivity { activity ->
                        assertTrue(session === ViewModelProvider(activity)[BattleRecordingSession::class.java])
                        requireNotNull(session.controller).resume()
                    }
                    withTimeout(120_000) { while (session.busy) delay(100) }
                    val retained = requireNotNull(session.review)
                    suspend fun awaitPreview() = withTimeout(30_000) {
                        var ready = false
                        while (!ready) {
                            scenario.onActivity { ready = it.preview.ready }
                            if (!ready) delay(100)
                        }
                    }
                    awaitPreview()
                    lateinit var beforeStop: BattleClipActivity
                    scenario.onActivity {
                        beforeStop = it
                        assertFalse(session.prepare(input, retained))
                        assertTrue(session.prepare(result, retained))
                        session.reset(newSource = true)
                        assertTrue(session.busy)
                        assertFalse(session.prepare(result, retained))
                    }
                    // Model the external picker stopping the same activity, then returning a cancellation.
                    scenario.moveToState(Lifecycle.State.CREATED)
                    scenario.onActivity {
                        assertFalse(it.preview.ready)
                        assertFalse(it.preview.playing)
                        assertFalse(it.preview.seek(500_000))
                    }
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    scenario.onActivity {
                        assertTrue(it === beforeStop)
                        assertEquals(BattleRecordingSession.Phase.PICK_FOLDER, session.phase)
                        session.folder(null)
                        assertFalse(session.busy)
                    }
                    awaitPreview()
                    scenario.onActivity {
                        assertTrue(it.preview.seek(500_000))
                        assertTrue(session.prepare(result, retained))
                    }
                    scenario.recreate()
                    scenario.onActivity { activity ->
                        val restored = ViewModelProvider(activity)[BattleRecordingSession::class.java]
                        assertEquals(BattleRecordingSession.Phase.PICK_FOLDER, restored.phase)
                        restored.folder(null)
                        assertFalse(restored.busy)
                        assertEquals(retained, restored.review)
                        restored.reset(newSource = true)
                        assertTrue(restored.review == null)
                    }
                    assertArrayEquals(original, requireNotNull(resolver.openInputStream(input)).use { it.readBytes() })
                }
            } finally {
                resolver.delete(result, null, null)
            }
        } finally {
            resolver.delete(input, null, null)
        }
    }

    private fun click(node: AccessibilityNodeInfo): Boolean = when {
        node.isClickable -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        else -> node.parent?.let(::click) == true
    }

    private fun visibleText(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && listOf(node.text, node.contentDescription).any { it?.toString() == text }) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            visibleText(child, text)?.let { return it }
        }
        return null
    }

    private fun scrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            scrollable(child)?.let { return it }
        }
        return null
    }

    private suspend fun findText(ui: UiAutomation, text: String, scroll: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < deadline) {
            ui.rootInActiveWindow?.let { root ->
                visibleText(root, text)?.let { return it }
                if (scroll) scrollable(root)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            delay(250)
        }
        error("Missing visible recording control: $text")
    }
}
