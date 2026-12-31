package com.example.pokemonivreader

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/** Debug-only entry. Permission is requested anew for each capture. */
class BattleLiveCaptureConsentActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT < 35 ||
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ||
            ScreenCaptureService.isSessionActive || BattleLiveCaptureService.running) {
            Toast.makeText(this, "録画するにはAndroid 15以降・通知の許可・読み取りの停止が必要です。", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        if (state == null) {
            val manager = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice()), 16240)
        }
    }

    @Deprecated("A single platform result is sufficient, with no saved or replayable consent token.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 16240) return
        if (resultCode == RESULT_OK && data != null && !ScreenCaptureService.isSessionActive) {
            try {
                startForegroundService(Intent(this, BattleLiveCaptureService::class.java)
                    .setAction(BattleLiveCaptureService.BEGIN)
                    .putExtra(BattleLiveCaptureService.CONSENT, data))
            } catch (_: RuntimeException) {
                Toast.makeText(this, "自動録画を開始できませんでした。通常の録画を使用できます。", Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }
}
