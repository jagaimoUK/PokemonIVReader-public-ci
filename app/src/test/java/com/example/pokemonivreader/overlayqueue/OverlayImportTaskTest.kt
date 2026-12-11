package com.example.pokemonivreader.overlayqueue

import android.content.ComponentName
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import com.example.pokemonivreader.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

        val view = Intent(Intent.ACTION_VIEW, Uri.parse("pokemonivreader://import?payload=dGVzdA"))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName)
        for (incoming in listOf(view, share)) {
            assertTrue(pm.queryIntentActivities(incoming, 0).any { it.activityInfo.name == imported.name })
        }
    }
}
