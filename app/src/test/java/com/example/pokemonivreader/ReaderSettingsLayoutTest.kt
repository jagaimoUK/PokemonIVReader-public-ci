package com.example.pokemonivreader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w320dp-h640dp-night")
class ReaderSettingsLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ReaderSettingsActivity>()

    @Test fun missingShizukuShowsOnlySetupAndCanReturnWithoutChangingDevice() {
        compose.onNodeWithText("表示・通知").assertIsDisplayed()
        compose.onNodeWithTag("reader-toast-settings").performClick()
        compose.onNodeWithTag("reader-toast-panel").assertIsDisplayed()
        compose.onNodeWithText("現在の設定：未確認").assertIsDisplayed()
        compose.onNodeWithText("Shizukuをインストール").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("導入手順を見る").performScrollTo().performClick()
        compose.onNodeWithText("端末別の公式手順を開く").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("通知を減らす", substring = false).assertDoesNotExist()
        compose.onNodeWithText("戻る").performClick()
        compose.onNodeWithText("表示・通知").assertIsDisplayed()
        compose.onNodeWithText("履歴・検索キューのバックアップ").performScrollTo().assertIsDisplayed()
    }
}
