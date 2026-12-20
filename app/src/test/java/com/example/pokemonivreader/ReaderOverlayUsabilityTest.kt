package com.example.pokemonivreader

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=android.app.Application::class)
class ReaderOverlayUsabilityTest {
    private lateinit var activity: Activity
    private val prefs get() = activity.getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
    @Before fun setup() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        prefs.edit().clear().commit()
        PokemonCatalog.invalidate(); RankingEligibility.invalidate()
    }
    private fun record(id: String, species: String = "quagsire", cp: Int = 500) = JSONObject()
        .put("recordId",id).put("sourceId",species).put("source",species)
        .put("cp",cp).put("attack",0).put("defense",11).put("hp",12)
        .put("ivReliable",true).put("shadowState","NORMAL")

    @Test fun deleteCancelUndoAndLateOcrKeepOtherDataIntact() {
        assertTrue(AutoIvRecords.save(activity,"old",record("old"),insert=true))
        val queue = com.example.pokemonivreader.overlayqueue.OverlayQueueStore(activity)
        queue.importPairs(listOf(com.example.pokemonivreader.overlayqueue.OverlayPair("Mew","AMew")))
        ReaderHistoryDialog.show(activity)
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1,AutoIvRecords.count(activity))
        ReaderHistoryDialog.show(activity)
        // New captures after confirmation opened are outside the deletion snapshot.
        assertTrue(AutoIvRecords.save(activity,"new",record("new"),insert=true))
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("new"),AutoIvRecords.load(activity).map { it.recordId })
        assertFalse(AutoIvRecords.save(activity,"old",record("old")))
        assertEquals(1,queue.items(filter=com.example.pokemonivreader.overlayqueue.OverlayQueueStore.Filter.ALL).size)
        // Successful deletion closes quietly; Undo is reached by reopening the menu.
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing)
        ReaderHistoryDialog.show(activity)
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(setOf("old","new"),AutoIvRecords.load(activity).map { it.recordId }.toSet())
        queue.close()
    }

    @Test fun cpExclusionAndEvolutionsRemainDifferentInActualHistory() {
        assertTrue(AutoIvRecords.save(activity,"cp",record("cp",cp=2000),insert=true))
        assertTrue(AutoIvRecords.save(activity,"evolution",record("evolution",species="wooper",cp=100),insert=true))
        val rows=AutoIvRecords.load(activity).associateBy { it.recordId }
        assertTrue(rows.getValue("cp").eligibilityLabel.contains("CP1500超過"))
        assertEquals("現在の姿は対象外・進化先は対象",rows.getValue("evolution").eligibilityLabel)
        assertTrue(rows.getValue("evolution").targets.isNotEmpty())
    }

    @Test fun badgeDoesNotDeclareUncertainOrUnknownShadowExcluded() {
        fun classify(eligible: Int=0, borderline: Int=0, known: Boolean=true, cp: Int=0, current: Boolean=true) =
            OverlayEligibilityBadge.classify(true,true,known,eligible,borderline,0,current,cp)
        assertEquals(OverlayEligibilityBadge.Verdict.CP_EXCLUDED,classify(cp=1))
        assertEquals(OverlayEligibilityBadge.Verdict.EXCLUDED,classify())
        assertEquals(OverlayEligibilityBadge.Verdict.REVIEW,classify(cp=1,borderline=1))
        assertEquals(OverlayEligibilityBadge.Verdict.REVIEW,classify(cp=1,known=false))
        assertEquals(OverlayEligibilityBadge.Verdict.EVOLUTION_ONLY,classify(eligible=1,current=false))
    }

    @Test fun wholeReaderUsesMutedPurpleOrGreenAndPreferenceChangesRefreshIt() {
        prefs.edit().putString(ShadowRecognizer.MODE_KEY,ShadowRecognizer.Mode.NORMAL_ONLY.name).commit()
        val capture=TextView(activity)
        val root=ReaderShadowControls.wrap(activity,capture)
        activity.setContentView(root)
        val toggle=root.getChildAt(1) as Switch
        val green=(root.background as GradientDrawable).color!!.defaultColor
        assertEquals(Color.rgb(66,84,76),green)
        toggle.isChecked=true
        assertEquals(ShadowRecognizer.Mode.SHADOW_ONLY,ReaderShadowControls.mode(activity))
        assertEquals(Color.rgb(83,72,99),(root.background as GradientDrawable).color!!.defaultColor)
        assertEquals((root.background as GradientDrawable).color!!.defaultColor,(capture.background as GradientDrawable).color!!.defaultColor)
        toggle.isChecked=false
        assertEquals(green,(root.background as GradientDrawable).color!!.defaultColor)
    }

    @Test fun quickMenuExposesButtonLearningFromReadingOverlay() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val anchor = TextView(activity)
        activity.setContentView(anchor)
        var clickedAnchor: android.view.View? = null
        val popup = com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup(
            activity,
            learnButtons = { clickedAnchor = it },
        )
        try {
            popup.toggle(anchor)
            assertTrue(popup.isShowing)
            val contentField = popup.javaClass.getDeclaredField("content").apply { isAccessible = true }
            val menuView = contentField.get(popup) as android.view.ViewGroup
            fun findTextViews(v: android.view.View): List<TextView> =
                (if (v is TextView) listOf(v) else emptyList()) +
                    if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { findTextViews(v.getChildAt(it)) } else emptyList()
            val learnButton = findTextViews(menuView).single { it.text.toString() == "ボタンを学習" }
            learnButton.performClick()
            assertFalse(popup.isShowing)
            assertSame(anchor, clickedAnchor)
        } finally {
            popup.destroy()
        }
    }

    @Test fun quickMenuMergesAutoReadWithPersistentAutoSelectionToggle() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val anchor = TextView(activity)
        activity.setContentView(anchor)
        var startedWithSelection: Boolean? = null
        val popup = com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup(
            activity,
            autoRead = { startedWithSelection = com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup.isAutoSelectionEnabled(activity) },
            resumeAutoRead = {},
        )
        try {
            assertFalse(com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup.isAutoSelectionEnabled(activity))
            popup.toggle(anchor)
            assertTrue(popup.isShowing)
            val contentField = popup.javaClass.getDeclaredField("content").apply { isAccessible = true }
            val menuView = contentField.get(popup) as android.view.ViewGroup
            fun findTextViews(v: android.view.View): List<TextView> =
                (if (v is TextView) listOf(v) else emptyList()) +
                    if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { findTextViews(v.getChildAt(it)) } else emptyList()

            val texts = findTextViews(menuView).map { it.text.toString() }
            assertFalse(texts.any { it.contains("おまかせ読取") })
            assertTrue(texts.contains("✓ 読取のみ"))
            assertTrue(texts.contains("読取＋厳選"))

            val withSelBtn = findTextViews(menuView).single { it.text.toString() == "読取＋厳選" }
            withSelBtn.performClick()
            assertTrue(popup.isShowing)
            assertTrue(com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup.isAutoSelectionEnabled(activity))
            assertEquals("✓ 読取＋厳選", withSelBtn.text.toString())

            val startBtn = findTextViews(menuView).single { it.text.toString() == "自動読み取りを開始 ←" }
            startBtn.performClick()
            assertFalse(popup.isShowing)
            assertEquals(true, startedWithSelection)
        } finally {
            popup.destroy()
        }
    }

    @Test fun quickMenuOpensLatestBoxCpReportAndCompletionPopupCopiesCpList() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val cpReport = "=== ボックスCP読み取り検証リスト ===\n1: CP1500\n2: CP1400"
        BoxReverseCheckpoint(activity).saveLastScanReport(cpReport)

        val clipboard = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val popup = ReaderResumePopup(activity)
        var continued = false
        try {
            popup.showBoxCompleted(
                savedCount = 2,
                collectedCount = 2,
                reasonDetail = "収集したCP 2件の先頭（1/2）まで読み取りを完了しました。",
                cpReport = cpReport,
                onContinueRemaining = { continued = true },
            )
            assertTrue(popup.isShowing)
            val rootField = popup.javaClass.getDeclaredField("root").apply { isAccessible = true }
            val rootView = rootField.get(popup) as android.view.ViewGroup
            fun findTextViews(v: android.view.View): List<TextView> =
                (if (v is TextView) listOf(v) else emptyList()) +
                    if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { findTextViews(v.getChildAt(it)) } else emptyList()
            val copyBtn = findTextViews(rootView).single { it.text.toString() == "CPリストコピー" }
            copyBtn.performClick()
            assertEquals(cpReport, clipboard.primaryClip!!.getItemAt(0).text.toString())

            val continueBtn = findTextViews(rootView).single { it.text.toString().startsWith("残りを先頭まで続ける") }
            continueBtn.performClick()
            assertTrue(continued)
            assertFalse(popup.isShowing)
        } finally {
            popup.dismiss()
        }
    }

    @Test fun quickMenuExposesVisualSampleRegistrationButton() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val anchor = TextView(activity)
        activity.setContentView(anchor)
        val popup = com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup(activity)
        try {
            popup.toggle(anchor)
            assertTrue(popup.isShowing)
            val contentField = popup.javaClass.getDeclaredField("content").apply { isAccessible = true }
            val menuView = contentField.get(popup) as android.view.ViewGroup
            fun findTextViews(v: android.view.View): List<TextView> =
                (if (v is TextView) listOf(v) else emptyList()) +
                    if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { findTextViews(v.getChildAt(it)) } else emptyList()
            val sampleBtn = findTextViews(menuView).single { it.text.toString() == "ポケモンの見本を登録" }
            assertNotNull(sampleBtn)
        } finally {
            popup.destroy()
        }
    }
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun runningStatusWrapsAndBoxAndStopHaveIndependentActions() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        var stopped = 0
        var returned = 0
        val message = "現在の処理状況を表示します。".repeat(14)
        val controls = ReaderRunningControls(context, message, { returned++ }, { stopped++ })
        val box = checkNotNull(controls.box)
        box.visibility = android.view.View.VISIBLE
        controls.root.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(260, android.view.View.MeasureSpec.AT_MOST),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
        )
        controls.root.layout(0, 0, controls.root.measuredWidth, controls.root.measuredHeight)
        assertSame(controls.stop.parent, box.parent)
        assertEquals("BOX", box.text)
        assertEquals("停止", controls.stop.text)
        assertEquals(message, controls.status.text)
        assertTrue(controls.status.lineCount > 1)
        box.performClick()
        controls.stop.performClick()
        assertEquals(1, returned)
        assertEquals(1, stopped)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun boxGapPopupAndRunningControlsRemoveInfoIconsUseRoundedStyleAndWrapFullText() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        fun collectViews(v: android.view.View): List<android.view.View> =
            listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { collectViews(v.getChildAt(it)) } else emptyList()

        var stopped = 0
        var returned = 0
        val controls = ReaderRunningControls(activity, "ステータス\n2行目".repeat(4), { returned++ }, { stopped++ })
        val controlViews = collectViews(controls.root)
        assertTrue(controlViews.filterIsInstance<TextView>().none { it.text.toString() == "ⓘ" })
        assertTrue((controls.status.background as GradientDrawable).cornerRadius > 0f)
        assertTrue((controls.stop.background as GradientDrawable).cornerRadius > 0f)
        assertNull(controls.status.ellipsize)
        assertEquals(Int.MAX_VALUE, controls.status.maxLines)
        assertTrue(controls.stop.performLongClick())
        assertEquals(0, stopped)
        controls.box!!.visibility = android.view.View.VISIBLE
        assertTrue(controls.box!!.performLongClick())
        assertEquals(0, returned)

        val popup = ReaderResumePopup(activity)
        val decisions = mutableListOf<BoxReverseAutoScan.BoxCpDecision>()
        try {
            val review = BoxReverseAutoScan.BoxCpReview(
                missing = (1..5).map { BoxReverseAutoScan.MissingCp(it, "位置 $it / 前後CPを表示") },
                message = "案内の全文を省略せず表示します。".repeat(3),
                canContinueCollection = true,
                title = "ボックスの位置確認（未認識 0件）",
            )
            assertTrue(popup.showBoxCpGaps(review) { decisions += it })
            val rootField = popup.javaClass.getDeclaredField("root").apply { isAccessible = true }
            val rootView = rootField.get(popup) as android.view.View
            val allViews = collectViews(rootView)
            val textViews = allViews.filterIsInstance<TextView>()
            assertTrue(textViews.any { it.text.toString() == "ボックスの位置確認（未認識 0件）" })
            assertTrue(textViews.none { it.text.toString() == "ⓘ" })
            assertTrue(allViews.none { it is android.widget.ScrollView })
            assertTrue((rootView.background as GradientDrawable).cornerRadius > 0f)
            val missingView = textViews.single { it.text.toString().contains("位置 5 / 前後CPを表示") }
            assertNull(missingView.ellipsize)
            assertEquals(Int.MAX_VALUE, missingView.maxLines)

            val continueBtn = textViews.single { it.text.toString() == "操作を続ける" }
            assertTrue((continueBtn.background as GradientDrawable).cornerRadius > 0f)
            assertTrue(continueBtn.performLongClick())
            assertTrue(decisions.isEmpty())
            val helpField = popup.javaClass.getDeclaredField("help").apply { isAccessible = true }
            val help = helpField.get(popup) as ReaderActionHelp
            assertTrue(help.lastShownText!!.contains("取得済みCPを保持"))
            continueBtn.performClick()
            assertEquals(listOf(BoxReverseAutoScan.BoxCpDecision.ContinueCollection), decisions)
        } finally {
            popup.dismiss()
        }
    }

    @Test fun separatedReaderControlsKeepStopBoxTouchableAndStatusPassthroughUnderApi31Limit() {
        var returned = 0
        var stopped = 0
        val controls = ReaderRunningControls(
            activity,
            "長い進捗ステータス".repeat(5),
            onReturnToBox = { returned++ },
            onStop = { stopped++ },
            separateStatusWindow = true,
        )
        assertNull(controls.status.parent)
        assertNull(controls.actionsView.parent)
        assertEquals(0, controls.root.childCount)
        assertSame(controls.stop.parent, controls.actionsView)
        assertSame(controls.box?.parent, controls.actionsView)
        controls.box?.visibility = android.view.View.VISIBLE

        val touchParams = com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement.touchableLayoutParams(
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            12,
            36,
        )
        val passParams = com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement.passthroughLayoutParams(
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            12,
            100,
            maxObscuringOpacity = 0.8f,
        )
        assertEquals(0, touchParams.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertNotEquals(0, passParams.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertTrue(passParams.alpha < 0.8f)

        // Underlying activity target covered conceptually by passthrough status remains clickable, while Stop/BOX work.
        controls.stop.performClick()
        controls.box!!.performClick()
        assertEquals(1, stopped)
        assertEquals(1, returned)

        // Bridge handles overlap registration cleanly.
        val sampleRect = android.graphics.Rect(10, 10, 80, 80)
        assertEquals(false, ReaderStopOverlayBridge.avoidTapOverlap(sampleRect))
        ReaderStopOverlayBridge.register { rect, _ -> rect == sampleRect }
        try {
            assertEquals(true, ReaderStopOverlayBridge.avoidTapOverlap(sampleRect))
        } finally {
            ReaderStopOverlayBridge.register(null)
        }
        assertEquals(false, ReaderStopOverlayBridge.avoidTapOverlap(sampleRect))
    }

    @Test fun boxGapSeparatedMinimapAllRowsSupportExcludeXAndReferenceScreenshot() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        fun collectViews(v: android.view.View): List<android.view.View> =
            listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { collectViews(v.getChildAt(it)) } else emptyList()

        val tempImage = java.io.File.createTempFile("box_ref_test", ".jpg", activity.cacheDir)
        val bmp = android.graphics.Bitmap.createBitmap(120, 120, android.graphics.Bitmap.Config.ARGB_8888)
        java.io.FileOutputStream(tempImage).use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        bmp.recycle()

        val popup = ReaderResumePopup(activity)
        val decisions = mutableListOf<BoxReverseAutoScan.BoxCpDecision>()
        try {
            val review = BoxReverseAutoScan.BoxCpReview(
                missing = listOf(
                    BoxReverseAutoScan.MissingCp(4, "中列（省略されない）"),
                    BoxReverseAutoScan.MissingCp(5, "右列（上 左CP547／中CP530／右CP496）"),
                ),
                message = null,
                canContinueCollection = true,
                title = "ボックスCP未認識 2件",
                collectedCps = listOf(547, 530, 496, 492, null, null),
                savedCount = 0,
                focusIndex = 5,
                referenceForIndex = { idx ->
                    if (idx == 5) BoxReverseAutoScan.BoxSlotReference(
                        imagePath = tempImage.absolutePath,
                        targetRect = floatArrayOf(0.66f, 0.45f, 1f, 0.95f),
                        labelRect = floatArrayOf(0.66f, 0.45f, 1f, 0.58f),
                        capturedAtMs = 1700000000000L,
                    ) else null
                },
            )
            assertTrue(popup.showBoxCpGaps(review) { decisions += it })
            val rootField = popup.javaClass.getDeclaredField("root").apply { isAccessible = true }
            val mapField = popup.javaClass.getDeclaredField("mapRoot").apply { isAccessible = true }
            fun actionTexts(): List<TextView> = collectViews(rootField.get(popup) as android.view.View).filterIsInstance<TextView>()
            fun mapTexts(): List<TextView> = collectViews(mapField.get(popup) as android.view.View).filterIsInstance<TextView>()

            // Action bar and minimap live in separate WindowManager views.
            assertNotNull(rootField.get(popup))
            assertNotNull(mapField.get(popup))
            assertNotSame(rootField.get(popup), mapField.get(popup))

            val mTexts = mapTexts().map { it.text.toString() }
            assertTrue(mTexts.contains("547"))
            assertTrue(mTexts.contains("530"))
            assertTrue(mTexts.contains("496"))
            assertTrue(mTexts.contains("492"))
            assertEquals(2, mTexts.count { it == "🔴 ?" })
            // No arrow navigation (< / >) and no prose guide in minimap.
            assertTrue(mTexts.none { it == "<" || it == ">" })
            assertTrue(mTexts.none { it.contains("上 左CP547") })

            // Tapping a red missing slot opens action menu with × exclude, CP input, and reference image.
            val missingCells = mapTexts().filter { it.text.toString() == "🔴 ?" }
            missingCells.last().performClick()
            val slotDlgField = popup.javaClass.getDeclaredField("slotActionDialog").apply { isAccessible = true }
            val slotDlg = slotDlgField.get(popup) as android.app.AlertDialog
            assertTrue(slotDlg.isShowing)
            val slotDlgTexts = collectViews(slotDlg.window!!.decorView).filterIsInstance<TextView>()
            assertTrue(slotDlgTexts.any { it.text.toString().contains("空き枠") })
            assertTrue(slotDlgTexts.any { it.text.toString() == "CPを手入力する" })

            // Open reference screenshot from the slot menu.
            slotDlgTexts.single { it.text.toString() == "この枠の画像を確認" }.performClick()
            assertFalse(slotDlg.isShowing)
            val refField = popup.javaClass.getDeclaredField("referenceDialog").apply { isAccessible = true }
            val refDialog = refField.get(popup) as android.app.AlertDialog
            assertTrue(refDialog.isShowing)
            val refTexts = collectViews(refDialog.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(refTexts.any { it.contains("撮影時点の参考画像") && it.contains("現在位置を保証しません") })

            // Tap red slot again and choose × 空き枠（個体なし）にする.
            mapTexts().filter { it.text.toString() == "🔴 ?" }.last().performClick()
            val slotDlg2 = slotDlgField.get(popup) as android.app.AlertDialog
            collectViews(slotDlg2.window!!.decorView).filterIsInstance<TextView>()
                .single { it.text.toString().contains("空き枠（個体なし）にする") }.performClick()
            assertEquals(listOf(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(5, true)), decisions)

            // Toggle map hide/show from action bar and resize from minimap.
            actionTexts().single { it.text.toString() == "マップ隠す" }.performClick()
            assertFalse(refDialog.isShowing)
            assertNull(mapField.get(popup))
            assertTrue(actionTexts().any { it.text.toString() == "マップ表示" })
            actionTexts().single { it.text.toString() == "マップ表示" }.performClick()
            assertNotNull(mapField.get(popup))

            mapTexts().single { it.text.toString() == "拡大" }.performClick()
            assertTrue(mapTexts().any { it.text.toString() == "標準" })

            actionTexts().single { it.text.toString() == "この画面を再読み取り" }.performClick()
            assertEquals(
                listOf(
                    BoxReverseAutoScan.BoxCpDecision.ToggleExclude(5, true),
                    BoxReverseAutoScan.BoxCpDecision.Recollect,
                ),
                decisions,
            )
        } finally {
            popup.dismiss()
            tempImage.delete()
        }
    }

    @Test fun boxGapAllowsEditingExistingUnreadCpProtectsReadSlotsAndExposesRestartButton() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        fun collectViews(v: android.view.View): List<android.view.View> =
            listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { collectViews(v.getChildAt(it)) } else emptyList()

        val popup = ReaderResumePopup(activity)
        val decisions = mutableListOf<BoxReverseAutoScan.BoxCpDecision>()
        try {
            val review = BoxReverseAutoScan.BoxCpReview(
                missing = emptyList(),
                message = "取得済みCPのみの状態",
                canContinueCollection = true,
                title = "ボックスCP収集の再開（未認識 0件）",
                collectedCps = listOf(547, 713, 496),
                savedCount = 1,
                focusIndex = 1,
                readSlots = setOf(2),
            )
            assertTrue(popup.showBoxCpGaps(review) { decisions += it })
            val rootField = popup.javaClass.getDeclaredField("root").apply { isAccessible = true }
            val mapField = popup.javaClass.getDeclaredField("mapRoot").apply { isAccessible = true }
            val slotDlgField = popup.javaClass.getDeclaredField("slotActionDialog").apply { isAccessible = true }
            val cpInputField = popup.javaClass.getDeclaredField("cpInput").apply { isAccessible = true }
            fun actionTexts(): List<TextView> = collectViews(rootField.get(popup) as android.view.View).filterIsInstance<TextView>()
            fun mapTexts(): List<TextView> = collectViews(mapField.get(popup) as android.view.View).filterIsInstance<TextView>()

            // Even with missing=0, CP手入力 is enabled because unread slots (0, 1) are editable.
            val manualBtn = actionTexts().single { it.text.toString() == "CP手入力" }
            assertTrue(manualBtn.isEnabled)

            // Read slot (index 2 = "496") is protected and does not open edit dialog.
            mapTexts().single { it.text.toString() == "496" }.performClick()
            assertNull(slotDlgField.get(popup))

            // Unread slot (index 1 = "713") opens edit dialog with CPを修正する & 未認識（?）に戻す.
            mapTexts().single { it.text.toString() == "713" }.performClick()
            val slotDlg = slotDlgField.get(popup) as android.app.AlertDialog
            assertTrue(slotDlg.isShowing)
            val dlgTexts = collectViews(slotDlg.window!!.decorView).filterIsInstance<TextView>()
            assertTrue(dlgTexts.any { it.text.toString() == "未認識（?）に戻す" })
            dlgTexts.single { it.text.toString() == "CPを修正する" }.performClick()

            val inputDlg = cpInputField.get(popup) as android.app.AlertDialog
            assertTrue(inputDlg.isShowing)
            val editText = collectViews(inputDlg.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
            assertEquals("713", editText.text.toString())
            editText.setText("715")
            inputDlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(listOf(BoxReverseAutoScan.BoxCpDecision.EditCp(1, 715)), decisions)

            // Action bar exposes 最初から読み直す button.
            actionTexts().single { it.text.toString() == "最初から読み直す" }.performClick()
            assertEquals(
                listOf(
                    BoxReverseAutoScan.BoxCpDecision.EditCp(1, 715),
                    BoxReverseAutoScan.BoxCpDecision.RestartFromBeginning,
                ),
                decisions,
            )
        } finally {
            popup.dismiss()
        }
    }

    @Test fun reviewCountReplacementRetainsEligibilityColorAndDoesNotChangeIv() {
        val base = "CP 1499\nIV 0/14/15\nCPで対象外"
        val start = base.lastIndexOf('\n') + 1
        val color = OverlayEligibilityBadge.status(OverlayEligibilityBadge.Verdict.CP_EXCLUDED, true)!!.color!!
        var label: CharSequence = SpannableStringBuilder(base).apply {
            setSpan(ForegroundColorSpan(color), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (count in listOf(2, 5, 0)) {
            label = OverlayEligibilityBadge.withReviewCount(label, count)
            assertEquals(base + if (count > 0) "\n要確認発生 ${count}件" else "", label.toString())
            val formatted = label as Spanned
            val span = formatted.getSpans(0, formatted.length, ForegroundColorSpan::class.java).single()
            assertEquals(start, formatted.getSpanStart(span))
            assertEquals(base.length, formatted.getSpanEnd(span))
            assertEquals(color, span.foregroundColor)
        }
    }

    @Test fun overlayEligibilityColorsOnlyConfirmedExclusions() {
        val cp = OverlayEligibilityBadge.Verdict.CP_EXCLUDED
        val other = OverlayEligibilityBadge.Verdict.EXCLUDED
        val pending = OverlayEligibilityBadge.Verdict.REVIEW
        val evolution = OverlayEligibilityBadge.Verdict.EVOLUTION_ONLY
        assertNull(OverlayEligibilityBadge.status(cp, false))
        assertNull(OverlayEligibilityBadge.status(other, false))
        assertNull(OverlayEligibilityBadge.status(null, true))
        assertNull(OverlayEligibilityBadge.status(pending, true)?.color)
        assertNull(OverlayEligibilityBadge.status(evolution, true)?.color)
        assertEquals("CPで対象外", OverlayEligibilityBadge.status(cp, true)?.label)
        assertEquals("進化先も対象外", OverlayEligibilityBadge.status(other, true)?.label)
        assertNotNull(OverlayEligibilityBadge.status(cp, true)?.color)
        assertNotNull(OverlayEligibilityBadge.status(other, true)?.color)
        assertNotEquals(OverlayEligibilityBadge.status(cp, true)?.color, OverlayEligibilityBadge.status(other, true)?.color)
    }
}

