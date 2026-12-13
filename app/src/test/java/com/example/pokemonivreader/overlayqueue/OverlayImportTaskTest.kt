package com.example.pokemonivreader.overlayqueue

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.view.ViewGroup
import com.example.pokemonivreader.MainActivity
import com.example.pokemonivreader.R
import com.example.pokemonivreader.ReaderAutomationResultActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OverlayImportTaskTest {
    @Test fun webReceiverUsesItsOwnTaskRatherThanBringingTheReaderMainScreenForward() {
        val context = RuntimeEnvironment.getApplication()
        val pm = context.packageManager
        val imported = pm.getActivityInfo(ComponentName(context, OverlayCopyQueueImportActivity::class.java), 0)
        val main = pm.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, imported.launchMode)
        assertEquals(context.packageName + ".overlayImport", imported.taskAffinity)
        assertNotEquals(main.taskAffinity, imported.taskAffinity)
        assertEquals(R.style.Theme_PokemonIVReader_AutomationReturn, imported.theme)
        assertTrue(imported.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)

        val automation = pm.getActivityInfo(ComponentName(context, ReaderAutomationResultActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, automation.launchMode)
        assertEquals(context.packageName + ".automationReturn", automation.taskAffinity)
        assertNotEquals(main.taskAffinity, automation.taskAffinity)
        assertEquals(R.style.Theme_PokemonIVReader_AutomationReturn, automation.theme)
        assertTrue(automation.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)

        val view = Intent(Intent.ACTION_VIEW, Uri.parse("pokemonivreader://import?payload=dGVzdA"))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName)
        for (incoming in listOf(view, share)) {
            assertTrue(pm.queryIntentActivities(incoming, 0).any { it.activityInfo.name == imported.name })
        }
    }

    @Test fun directImportIntentsStayTranslucentAndHideReaderOverlayWithoutBuildingManualUi() {
        val viewImport = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                "pokemonivreader://import?payload=" + Base64.encodeToString(
                    "Stunky&cp131\nASku>Dew11".toByteArray(Charsets.UTF_8),
                    Base64.URL_SAFE or Base64.NO_WRAP,
                )
            )
        )
        val shareImport = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Stunky&cp131\nASku>Dew11")
        assertTrue(OverlayCopyQueueImportActivity.isDirectImportIntent(viewImport))
        assertTrue(OverlayCopyQueueImportActivity.isDirectImportIntent(shareImport))
        assertFalse(OverlayCopyQueueImportActivity.isDirectImportIntent(Intent(Intent.ACTION_MAIN)))
        assertFalse(OverlayCopyQueueImportActivity.isDirectImportIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))))
        assertFalse(OverlayCopyQueueImportActivity.isDirectImportIntent(Intent(Intent.ACTION_SEND).setType("image/png")))
        assertFalse(OverlayCopyQueueImportActivity.isDirectImportIntent(null))

        var hiddenForWeb = 0
        ReaderOverlayVisibility.registerWebHider { hiddenForWeb++ }
        try {
            val directController = Robolectric.buildActivity(OverlayCopyQueueImportActivity::class.java, viewImport).create()
            val directActivity = directController.get()
            assertEquals(1, hiddenForWeb)
            val directContent = directActivity.findViewById<ViewGroup>(android.R.id.content)
            assertEquals(0, directContent.childCount)
            directActivity.awaitImportForTest()
            shadowOf(Looper.getMainLooper()).idle()
            // Without OS overlay permission, Android permission Settings is requested (never bypassed).
            val nextIntent = shadowOf(directActivity).nextStartedActivity
            assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, nextIntent?.action)
            directController.destroy()

            val manualController = Robolectric.buildActivity(OverlayCopyQueueImportActivity::class.java, Intent(Intent.ACTION_MAIN)).create()
            val manualActivity = manualController.get()
            val manualContent = manualActivity.findViewById<ViewGroup>(android.R.id.content)
            assertTrue(manualContent.childCount > 0)
            manualController.destroy()
        } finally {
            ReaderOverlayVisibility.registerWebHider(null)
        }
    }

    @Test fun fullscreenEvidenceRejectsSmallSplitPipAndUnknownWindows() {
        val display = android.graphics.Rect(0, 0, 1200, 2700)
        assertTrue(GoGameLaunch.isFullscreen(android.graphics.Rect(0, 48, 1200, 2635), display, false))
        assertFalse(GoGameLaunch.isFullscreen(android.graphics.Rect(0, 48, 560, 2640), display, false))
        assertFalse(GoGameLaunch.isFullscreen(android.graphics.Rect(0, 48, 1200, 1500), display, false))
        assertFalse(GoGameLaunch.isFullscreen(android.graphics.Rect(120, 270, 1080, 2400), display, false))
        assertFalse(GoGameLaunch.isFullscreen(display, display, true))
        assertFalse(GoGameLaunch.isFullscreen(android.graphics.Rect(), display, false))
    }

    @Test fun fullSizeGoWithCoveringApplicationIsNotACompletedWebHandoff() {
        val display = android.graphics.Rect(0, 0, 1200, 2700)
        val fullscreen = android.graphics.Rect(0, 48, 1200, 2640)
        val coveringWeb = android.graphics.Rect(140, 250, 1040, 1000)
        assertFalse(GoGameLaunch.isFullscreen(fullscreen, display, false, sequenceOf(coveringWeb)))
        assertFalse(GoGameLaunch.isFullscreen(android.graphics.Rect(30, 100, 1170, 2550), display, false))
        assertTrue(GoGameLaunch.isFullscreen(fullscreen, display, false))
    }

    @Test fun externalHandoffDoesNotOpenSearchOverlayWithoutFullscreenObserver() {
        val context = RuntimeEnvironment.getApplication()
        val controller = OverlayCopyQueueController.get(context)
        try {
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
            controller.foregroundRevealScheduler = { false }
            assertFalse(controller.showAfterGameForeground { true })
        } finally {
            controller.destroy()
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test fun foregroundRevealDefersUntilGameForegroundAndCancelsOnHide() {
        val context = RuntimeEnvironment.getApplication()
        val controller = OverlayCopyQueueController.get(context)
        try {
            // Without OS overlay permission, showAfterGameForeground must never bypass Settings.canDrawOverlays.
            assertFalse(controller.showAfterGameForeground(cleanup = false) { true })

            // Grant overlay permission via Robolectric shadow to test event-driven reveal scheduling.
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
            var pendingAction: (() -> Unit)? = null
            var clearCalls = 0
            controller.foregroundRevealScheduler = { action ->
                pendingAction = action
                true
            }
            controller.clearForegroundReveal = {
                clearCalls++
                pendingAction = null
            }

            assertFalse(controller.showAfterGameForeground { false })
            assertNull("A rejected launch cannot leave a request queued", pendingAction)

            var launched = 0
            assertTrue(controller.showAfterGameForeground(cleanup = false) { launched++; true })
            assertEquals(1, launched)
            assertNotNull("Overlay reveal must wait for GO foreground event", pendingAction)

            // Hiding cancels any pending deferred reveal so stale reveals never pop up later.
            controller.hide()
            assertNull(pendingAction)
            assertTrue(clearCalls >= 2)
        } finally {
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
            controller.destroy()
        }
    }

    @Test fun rapidSecondDirectImportReplacesQueuedExternalPayloadWithoutRacing() {
        fun importIntent(raw: String) = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                "pokemonivreader://import?payload=" + Base64.encodeToString(
                    raw.toByteArray(Charsets.UTF_8),
                    Base64.URL_SAFE or Base64.NO_WRAP,
                )
            )
        )
        val first = importIntent("Stunky&cp131\nFirstNick")
        val second = importIntent("Stunky&cp222\nSecondNick")
        val controller = Robolectric.buildActivity(OverlayCopyQueueImportActivity::class.java, first).create()
        val activity = controller.get()
        controller.newIntent(second)
        activity.awaitImportForTest()
        shadowOf(Looper.getMainLooper()).idle()
        activity.awaitImportForTest()
        shadowOf(Looper.getMainLooper()).idle()
        val store = OverlayQueueStore(RuntimeEnvironment.getApplication())
        try {
            val latestItems = store.items()
            assertEquals(1, latestItems.size)
            assertEquals("SecondNick", latestItems.single().nickname)
        } finally {
            store.close()
            controller.destroy()
        }
    }
}
