package com.example.pokemonivreader

import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BattleClipExporterInstrumentationTest {
    @Test fun splitsSyntheticMediaIntoANewPlayableEntryWithoutChangingOriginal() = runBlocking {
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
            val plan = BattleClipExporter.boundaries(context, input, info, 1_100_000, 2_800_000)
            assertEquals(1_000_000L, plan.startUs)
            assertEquals(3_000_000L, plan.endUs)
            val result = BattleClipExporter.export(context, input, info, plan)
            try {
                assertNotEquals(input, result)
                val clip = BattleClipExporter.inspect(context, result)
                assertTrue(clip.hasAudio)
                assertTrue(clip.durationUs in 1_900_000L..2_100_000L)
                assertArrayEquals(original, requireNotNull(resolver.openInputStream(input)).use { it.readBytes() })
            } finally {
                resolver.delete(result, null, null)
            }
        } finally {
            resolver.delete(input, null, null)
        }
    }
}
