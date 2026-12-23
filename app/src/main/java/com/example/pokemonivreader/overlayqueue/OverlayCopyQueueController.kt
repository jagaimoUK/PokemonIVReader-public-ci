package com.example.pokemonivreader.overlayqueue

import android.app.AlertDialog
import android.content.Context
import android.text.TextUtils
import com.example.pokemonivreader.PokemonCatalog
import com.example.pokemonivreader.readerquickmenu.ReaderCleanupStore
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Only the bounded panel receives touches. Outside taps pass through to GO. */
class OverlayCopyQueueController private constructor(private val app: Context) {
    companion object {
        @Volatile private var instance: OverlayCopyQueueController? = null
        private val hiddenLeases = mutableMapOf<View, Int>()
        fun get(context: Context): OverlayCopyQueueController = instance
            ?: synchronized(this) { instance ?: OverlayCopyQueueController(context.applicationContext).also { instance = it } }
        internal fun coveredRects(): List<Rect> = instance?.let { controller ->
            listOfNotNull(controller.panel, controller.bubble).mapNotNull { view ->
                val touchable = (view.layoutParams as? WindowManager.LayoutParams)?.let {
                    it.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0
                } ?: true
                if (!touchable || view.visibility != View.VISIBLE || !view.isAttachedToWindow) null else {
                    val xy = IntArray(2); view.getLocationOnScreen(xy)
                    Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
                }
            }
        } ?: emptyList()
        internal fun isCovered(bounds: Rect): Boolean = coveredRects().any { Rect.intersects(bounds, it) }

        /** Hide only our windows, not GO, for screen capture or a programmatic gesture. */
        internal fun pauseVisualOverlay(persistent: Boolean = false): () -> Unit {
            val controller = instance ?: return {}
            val views = listOfNotNull(controller.panel, controller.bubble, controller.dropTarget, controller.pipGuideView)
                .filter { it.isAttachedToWindow && (it.visibility == View.VISIBLE || hiddenLeases.containsKey(it)) }
            views.forEach { hiddenLeases[it] = (hiddenLeases[it] ?: 0) + 1; it.visibility = View.INVISIBLE }
            var restored = false
            val restore = {
                if (!restored) {
                    restored = true
                    views.forEach { view ->
                        val count = (hiddenLeases[view] ?: 1) - 1
                        if (count > 0) hiddenLeases[view] = count else {
                            hiddenLeases.remove(view)
                            val current = instance
                            val wanted = current?.panel === view ||
                                (current?.bubble === view && current.panel == null) ||
                                current?.dropTarget === view ||
                                current?.pipGuideView === view
                            if (wanted && view.isAttachedToWindow && view.visibility == View.INVISIBLE) view.visibility = View.VISIBLE
                        }
                    }
                }
            }
            // A destroyed accessibility service must never leave the panel invisible.
            val handler = Handler(Looper.getMainLooper())
            val watchdog = Runnable { restore() }
            if (!persistent) handler.postDelayed(watchdog, 2_000L)
            return {
                handler.removeCallbacks(watchdog)
                restore()
            }
        }

        internal fun showInputHint(message: String) { instance?.setInputStatus(message) }
        internal fun showNameOkRecovery(message: String, logExcerpt: String, keyboardBlocked: Boolean = false) {
            instance?.openNameOkRecovery(message, logExcerpt, keyboardBlocked)
        }
        internal fun showLearningResult(message: String) {
            instance?.apply {
                learningResult = message
                renderInputStatus(message)
            }
        }
        internal fun showWorkflowHint(message: String, confirm: (() -> Unit)?) =
            showWorkflowHint(message, "種・姿・IVを照合して続行", confirm)
        internal fun showWorkflowHint(message: String, label: String, confirm: (() -> Unit)?) {
            instance?.apply {
                setInputStatus(message)
                confirmAction = confirm
                confirmButton?.text = label
                confirmButton?.visibility = if (confirm == null) View.GONE else View.VISIBLE
            }
        }
    }
    private val store = OverlayQueueStore(app)
    private val readerCleanupStore = ReaderCleanupStore(app)
    private var readerCleanupMode = false
    private var readerCleanupItems: List<ReaderCleanupStore.SearchItem> = emptyList()
    private val placement = app.getSharedPreferences("overlay_queue_placement", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var bubble: TextView? = null
    private var dropTarget: TextView? = null
    private var dropParams: WindowManager.LayoutParams? = null
    private var pipGuideView: GoPipPlacementGuideView? = null
    private var lastPipGuideEvaluation: GoPipPlacementGuide.Evaluation? = null
    private val pipGuideVisible: Boolean get() = pipGuideView != null
    private var panel: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var list: ListView? = null
    private data class PendingScrollRebase(val view: ListView, val session: Long, val cursor: Int, val headId: Long)
    private var pendingScrollRebase: PendingScrollRebase? = null
    private var adapter: QueueAdapter? = null
    private var rows: List<OverlayQueueStore.Item> = emptyList()
    private var inputPending = false
    private var inputStatus: TextView? = null
    private var recoveryDialog: AlertDialog? = null
    private var learningResult: String? = null
    private var confirmAction: (() -> Unit)? = null
    private var confirmButton: Button? = null
    private var stopButton: Button? = null
    private var handoffModeButton: Button? = null
    private var prevPreparationButton: Button? = null
    // Preference is independent from pending work: ON never resumes a job by itself.
    private var individualChecks = GoIndividualChecks.fromPreference(placement.getString("individual_checks_v1", null))
    private var windowPilot = placement.getBoolean("individual_window_pilot_v1", false)
    private var manualHandoffs = placement.getBoolean("manual_handoffs_v1", false)
    private var showNavigation = placement.getBoolean("show_navigation_v1", true)
    private var continuous = placement.getBoolean("continuous_enabled_v1", true)
    private var sequenceRunning = false
    private var prevSequenceAuthorized = false // Only an explicit prev button may authorize reset continuation.
    private val controlsLocked get() = inputPending
    private var continuousGeneration = 0L
    private fun stopContinuous() {
        sequenceRunning = false
        prevSequenceAuthorized = false
        inputPending = false
        continuousGeneration++ // Invalidate any already-posted next request.
    }
    /** Process only the first result for this specific request, on the UI thread. */
    private fun onceWhileCurrent(
        current: () -> Boolean,
        complete: (Boolean, String) -> Unit,
    ): (Boolean, String) -> Unit {
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        return result@{ ok, message ->
            if (!delivered.compareAndSet(false, true)) return@result
            val handle = Runnable { if (current()) complete(ok, message) }
            if (Looper.myLooper() == Looper.getMainLooper()) handle.run()
            else Handler(Looper.getMainLooper()).post(handle)
        }
    }

    private var retryAction: (() -> Unit)? = null
    private var hasSessionItems = false
    private val defaultInputRequester: (GoTextInputAccessibilityService.Target, String, (Boolean, String) -> Unit) -> Boolean =
        GoTextInputAccessibilityService::request
    internal var inputRequester: (GoTextInputAccessibilityService.Target, String, (Boolean, String) -> Unit) -> Boolean =
        defaultInputRequester
    internal var goLocaleProvider: () -> java.util.Locale? = GoTextInputAccessibilityService::detectedGoLocale
    internal var keepTagReserver: (Long, Long) -> Boolean = store::reserveKeepTag
    internal var individualRequester: (OverlayQueueStore.Item, GoTextInputAccessibilityService.Target, (Boolean, String) -> Unit) -> Boolean =
        { item, target, result ->
            val session = store.currentSessionId
            val checks = individualChecks
            val onOpenDetail = target == GoTextInputAccessibilityService.Target.NICKNAME
            GoTextInputAccessibilityService.requestIndividual(item, target, continuingSequence = sequenceRunning,
                manualTagging = onOpenDetail,
                resumeSavedName = onOpenDetail && store.pendingManualTag(item.id, session),
                checkpointNameSaved = { !onOpenDetail || store.checkpointManualName(item.id, session) },
                windowPilot = windowPilot, checks = checks,
                reserveKeepTag = { keepTagReserver(item.id, session) },
                recordKeepTagCompletion = {
                    checks == GoIndividualChecks.STRICT || store.recordKeepTagCompletion(item.id, session)
                },
                keepTagPreviouslyCompleted = {
                    checks != GoIndividualChecks.STRICT && session == store.currentSessionId && store.keepTagCompleted(item.id)
                },
                result = result)
        }
    private val defaultPrevResetRequester: (String, (Boolean, String) -> Unit) -> Boolean =
        GoTextInputAccessibilityService::requestPrevReset
    internal var prevResetRequester: (String, (Boolean, String) -> Unit) -> Boolean =
        defaultPrevResetRequester
    // Injectable solely to test Android's launcher resolution and already-open GO.
    internal var goForegroundForPrev: () -> Boolean = GoTextInputAccessibilityService::isGameForeground
    internal var goLauncherForPrev: () -> Boolean = { GoGameLaunch.open(app) }
    internal var cleanupRequester: (GoSendWorkflow.Batch, (String) -> Boolean, (Boolean, String) -> Unit) -> Boolean =
        { batch, current, result -> GoTextInputAccessibilityService.requestSend(batch, current, result) }
    internal var automationEntryRequester: (Context, () -> Boolean, (Boolean, String) -> Unit) -> Boolean =
        GoTextInputAccessibilityService::requestAutomationEntry
    internal var sendLandingRequester: ((Boolean, String) -> Unit) -> Boolean =
        GoTextInputAccessibilityService::requestSendLanding
    internal var foreignPipBoundsProvider: () -> List<Rect> =
        GoTextInputAccessibilityService::activeForeignPipBounds
    internal var keyboardBoundsProvider: () -> List<Rect> =
        GoTextInputAccessibilityService::activeKeyboardBounds
    internal var foregroundRevealScheduler: ((() -> Unit) -> Boolean) =
        GoTextInputAccessibilityService::runWhenGameForeground
    internal var clearForegroundReveal: () -> Unit =
        GoTextInputAccessibilityService::clearPendingGameForegroundAction

    private val itemsById = mutableMapOf<Long, OverlayQueueStore.Item>()
    private val itemPositions = mutableMapOf<Long, Int>()
    private var steps: List<OverlayQueuePresentation.Step> = emptyList()
    private var visibleSteps: List<OverlayQueuePresentation.Step> = emptyList()
    private var cursor = OverlayQueueCursor()
    private var readerCursor = OverlayQueueCursor()
    private var flowSession = Long.MIN_VALUE
    private var migrateCleanupCursor = false
    private var recoverLegacyCleanupRows = false
    private var migratePrevGroupCursor = false
    private var flow = OverlayQueueFlow()
    private var previousButton: Button? = null
    private var nextButton: Button? = null
    private fun flowKey(suffix: String) = "flow_${store.currentSessionId}_$suffix"
    private fun overlayCleanupProgress() = CleanupProgress(placement, flowKey("cleanup_v1"))
    private fun loadFlow() {
        if (flowSession == store.currentSessionId) return
        stopContinuous()
        flowSession = store.currentSessionId
        migratePrevGroupCursor = !placement.contains(flowKey("cursor_v7")) &&
            (placement.contains(flowKey("cursor_v6")) || placement.contains(flowKey("cursor_v5")) ||
                placement.contains(flowKey("cursor_v4")) || placement.contains(flowKey("cursor_v3")))
        recoverLegacyCleanupRows = !placement.contains(flowKey("cursor_v7")) &&
            !placement.contains(flowKey("cursor_v6"))
        migrateCleanupCursor = recoverLegacyCleanupRows && !placement.contains(flowKey("cursor_v5"))
        val position = if (placement.contains(flowKey("cursor_v7"))) placement.getInt(flowKey("cursor_v7"), 0)
        else if (!recoverLegacyCleanupRows) placement.getInt(flowKey("cursor_v6"), 0)
        else if (!migrateCleanupCursor) placement.getInt(flowKey("cursor_v5"), 0)
        else if (placement.contains(flowKey("cursor_v4"))) placement.getInt(flowKey("cursor_v4"), 0)
        else {
            val previous = placement.getInt(flowKey("cursor_v3"), 0)
            val oldPrefix = if (previous > 0) OverlayCleanupSearch.prevResetQueries(
                store.items(filter = OverlayQueueStore.Filter.ALL).map { it.search }).size else 0
            previous - oldPrefix
        }
        cursor = OverlayQueueCursor(position)
        flow = OverlayQueueFlow()
    }
    private fun saveFlow() {
        placement.edit().putInt(flowKey("cursor_v7"), cursor.position).apply()
    }
    private fun previousIndividual() {
        if (controlsLocked) return
        stopContinuous()
        if (readerCleanupMode) readerCursor.back() else { cursor.back(); saveFlow() }
        refresh(reload = false); list?.setSelectionFromTop(0, 0)
    }
    private fun nextIndividual() {
        if (inputPending) return
        if (sequenceRunning) return
        stopContinuous()
        if (readerCleanupMode) readerCursor.next(readerCleanupItems.size)
        else { cursor.next(steps.size); saveFlow() }
        refresh(reload = false); list?.setSelectionFromTop(0, 0)
    }

    // Retain the last visible item and exact pixel offset when the panel is collapsed.
    // A different import session starts at the top rather than an unrelated old row.
    private fun saveListScroll() {
        // The non-selection list has a different row basis even in the same SQLite session.
        if (readerCleanupMode) return
        val currentList = list ?: return
        val session = store.currentSessionId
        val headId = visibleSteps.firstOrNull()?.item?.id ?: -1L
        val pending = pendingScrollRebase?.takeIf { it.view === currentList }
        // Do not sample children laid out against an obsolete suffix.
        if (pending != null && (pending.session != session || pending.cursor != cursor.position ||
                pending.headId != headId)) return
        placement.edit()
            .putLong("scroll_session_id", session)
            .putInt("scroll_basis_cursor", pending?.cursor ?: -1)
            .putLong("scroll_basis_head", pending?.headId ?: -1L)
            .putInt("scroll_row", if (pending != null) 0 else currentList.firstVisiblePosition)
            .putInt("scroll_offset", if (pending != null) 0 else currentList.getChildAt(0)?.top ?: 0)
            .apply()
    }

    private fun restoreListScroll() {
        if (readerCleanupMode) return
        val currentList = list ?: return
        if (placement.getLong("scroll_session_id", -1L) != store.currentSessionId) return
        val position = placement.getInt("scroll_row", 0)
        val offset = placement.getInt("scroll_offset", 0)
        val session = store.currentSessionId
        val basis = placement.getInt("scroll_basis_cursor", -1)
        val head = placement.getLong("scroll_basis_head", -1L)
        fun matchesBasis() = basis < 0 || (basis == cursor.position &&
            head == (visibleSteps.firstOrNull()?.item?.id ?: -1L))
        if (!matchesBasis()) return
        currentList.post {
            if (list !== currentList || readerCleanupMode || store.currentSessionId != session || !matchesBasis()) return@post
            val count = currentList.adapter?.count ?: 0
            if (count > 0) currentList.setSelectionFromTop(position.coerceIn(0, count - 1), offset)
        }
    }
    private fun dp(n: Int) = (n * app.resources.displayMetrics.density + .5f).toInt()
    private fun toast(s: String) = setInputStatus(s)
    private fun setInputStatus(message: String?) {
        learningResult = null
        renderInputStatus(message)
    }
    private fun renderInputStatus(message: String?) {
        inputStatus?.apply {
            val active = !message.isNullOrBlank()
            text = if (active) message else "状態：待機中（操作の結果・停止理由はここに表示されます）"
            visibility = View.VISIBLE
            setTextColor(if (active) Color.rgb(225, 244, 232) else Color.rgb(160, 178, 168))
        }
    }
    private fun background(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(24).toFloat() }
    private fun label(s: String, size: Float = 12f) = TextView(app).apply {
        text = s; textSize = size; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(3), dp(2), dp(3), dp(2))
    }
    private fun button(s: String, action: () -> Unit) = Button(app).apply {
        text = s; textSize = 12f; isAllCaps = false
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(3), 0, dp(3), 0); setTextColor(Color.WHITE)
        background = background(Color.rgb(79, 96, 88))
        setOnClickListener { action() }
    }
    private fun params(width: Int, height: Int, x: Int, y: Int) = WindowManager.LayoutParams(
        width, height,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y
        // Android 12+ allows touches through an untrusted overlay at <=0.8 opacity.
        // Only one of bubble/panel is visible, so their opacity never accumulates.
        alpha = .8f
    }
    private fun showDropTarget() {
        if (dropTarget != null) return
        val m = app.resources.displayMetrics
        val size = dp(66)
        val p = params(size, size, ((m.widthPixels - size) / 2).coerceAtLeast(0),
            (m.heightPixels - size - dp(64)).coerceAtLeast(0)).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val view = label("×", 30f).apply {
            gravity = Gravity.CENTER
            contentDescription = "ここへ厳選アイコンを移動すると終了"
            background = background(Color.rgb(117, 38, 51))
        }
        try { manager.addView(view, p); dropTarget = view; dropParams = p }
        catch (_: Exception) { dropTarget = null; dropParams = null }
    }
    private fun isOverDropTarget(b: WindowManager.LayoutParams): Boolean {
        val target = dropParams ?: return false
        val cx = b.x + b.width / 2
        val cy = b.y + b.height / 2
        return cx >= target.x && cx <= target.x + target.width &&
            cy >= target.y && cy <= target.y + target.height
    }
    private fun updateDropTarget(p: WindowManager.LayoutParams) {
        val active = isOverDropTarget(p)
        dropTarget?.background = background(if (active) Color.rgb(188, 51, 67) else Color.rgb(117, 38, 51))
        dropTarget?.text = if (active) "✓" else "×"
    }
    private fun hideDropTarget() {
        dropTarget?.let { try { manager.removeView(it) } catch (_: Exception) {} }
        dropTarget = null; dropParams = null
    }
    fun show(): Boolean {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) return false
        if (bubble != null) return true
        val metrics = app.resources.displayMetrics
        val maxX = (metrics.widthPixels - dp(48)).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - dp(48)).coerceAtLeast(0)
        val x = (placement.getFloat("bubble_x_ratio", 1f).coerceIn(0f, 1f) * maxX).toInt()
        val ratioY = placement.getFloat("bubble_y_ratio", -1f)
        val y = if (ratioY < 0f) dp(150).coerceAtMost(maxY) else (ratioY.coerceIn(0f, 1f) * maxY).toInt()
        val v = label("厳選", 12f).apply {
            gravity = Gravity.CENTER; background = background(Color.rgb(30, 80, 120))
            contentDescription = "厳選リストを開く。長押しでオーバーレイ終了"
        }
        val p = params(dp(48), dp(48), x, y)
        try { manager.addView(v, p) } catch (e: Exception) { toast("表示できません: ${e.localizedMessage}"); return false }
        bubble = v
        v.setOnClickListener { togglePanel() }
        v.setOnLongClickListener { hide(); true }
        v.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragged = false
            val longPress = Runnable { if (!dragged) { v.isPressed = false; v.performLongClick() } }
            override fun onTouch(view: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX; downY = event.rawY; startX = p.x; startY = p.y; dragged = false
                        v.isPressed = true; v.postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX; val dy = event.rawY - downY
                        if (abs(dx) > dp(8) || abs(dy) > dp(8)) { dragged = true; v.removeCallbacks(longPress) }
                        if (dragged) {
                            showDropTarget()
                            p.x = (startX + dx.toInt()).coerceIn(0, maxX); p.y = (startY + dy.toInt()).coerceIn(0, maxY)
                            try { manager.updateViewLayout(v, p) } catch (_: Exception) {}
                            updateDropTarget(p)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.removeCallbacks(longPress)
                        val remove = dragged && isOverDropTarget(p)
                        hideDropTarget()
                        if (remove) { v.isPressed = false; hide(); return true }
                        if (dragged) placement.edit()
                            .putFloat("bubble_x_ratio", if (maxX == 0) 0f else p.x.toFloat() / maxX)
                            .putFloat("bubble_y_ratio", if (maxY == 0) 0f else p.y.toFloat() / maxY).apply()
                        else if (v.isPressed && bubble != null) v.performClick()
                        v.isPressed = false; return true
                    }
                    MotionEvent.ACTION_CANCEL -> { hideDropTarget(); v.removeCallbacks(longPress); v.isPressed = false; return true }
                }
                return false
            }
        })
        return true
    }
    /**
     * Reuse the existing GO search overlay; keep these searches separate from
     * the SQLite nickname/IV session so no history or check marks are lost.
     */
    fun showReaderCleanup(): Boolean {
        clearForegroundReveal()
        if (controlsLocked) return false
        val latest = readerCleanupStore.items()
        if (latest.isEmpty()) {
            toast("非厳選検索式が保存されていません")
            return false
        }
        stopContinuous()
        readerCleanupItems = latest
        readerCursor = OverlayQueueCursor()
        if (panel != null && !readerCleanupMode) saveListScroll()
        readerCleanupMode = true
        if (panel == null) openPanel() else refresh()
        list?.setSelectionFromTop(0, 0)
        return panel != null
    }

    private fun tagPlanSafe(): Boolean {
        if (store.hasTagPlanV2()) return true
        stopContinuous()
        setInputStatus("旧セッションの保護タグ用途を復元できません。誤解除を防ぐため停止しました。厳選結果を新たに取り込んでください")
        return false
    }

    /** Old GO prev labels do not encode whether a Mankey is for Primeape or Annihilape.
     * Only an explicit manual migration acknowledgement permits a first destructive reset. */
    private fun independentTagsReady(items: List<OverlayQueueStore.Item>): Boolean {
        if (items.none { SelectionTagPolicy.isIndependentTarget(it.targetName) ||
                SelectionTagPolicy.ambiguousMankeySource(it.search, it.targetName) }) return true
        if (placement.getBoolean("mankey_subprev_migrated_v1", false)) return true
        stopContinuous()
        setInputStatus("マンキー系統の旧prevは進化先を判別できません。GOで既存タグを確認し、subprevを作成・移行してから「その他→整理→独立タグ移行を確認」を選んでください")
        return false
    }

    private fun prevPlanKey(search: String, targetName: String?): String? {
        val tag = SelectionTagPolicy.tagForTarget(targetName)
        val base = OverlayCleanupSearch.prevReset(search, tag) ?: return null
        val token = base.substringBefore('&')
        val catalog = com.example.pokemonivreader.PokemonCatalog.get(app)
        val familyKey = catalog.goSearchEvolutionFamilyKey(token) ?: return base
        return "$familyKey&${base.substringAfter('&')}"
    }

    private fun cleanupPlanBase(item: OverlayQueueStore.Item): String? {
        val base = OverlayCleanupSearch.base(item.search) ?: return null
        val catalog = PokemonCatalog.get(app)
        val terms = base.split('&')
        val token = terms.first()
        val filters = terms.drop(1)
        val locale = if (token.toIntOrNull() != null) goLocaleProvider() else null
        val familyToken = catalog.goSearchCleanupFamilyToken(token, locale, filters) ?: return base
        val regionFilters = catalog.cleanupFamilyRegionalFilters(token, filters)
        return (listOf(familyToken) + filters + regionFilters)
            .distinctBy { it.lowercase(java.util.Locale.ROOT) }
            .joinToString("&")
    }

    private fun prevPlanKey(item: OverlayQueueStore.Item) = prevPlanKey(item.search, item.targetName)
    private fun taggedSteps(items: List<OverlayQueueStore.Item>) =
        OverlayQueuePresentation.build(items, ::prevPlanKey, ::cleanupPlanBase).map { step ->
            step.expression?.let {
                val scope = cleanupSourceScope(it)
                // Prev-group rows can be regrouped after a catalog update. Their
                // positions must not change which cleanup command was completed.
                val key = com.example.pokemonivreader.ReaderAutomationStore.digest(it)
                step.copy(expression = scope.manual, automaticCleanup = scope.automatic, cleanupProgressKey = key)
            } ?: step
        }

    private fun verifiedPrevQueries(
        searches: List<String>, tagName: String = SelectionTagPolicy.PREV,
        goLocale: java.util.Locale? = goLocaleProvider(),
    ): List<String>? = runCatching {
        val catalog = com.example.pokemonivreader.PokemonCatalog.get(app)
        val verified = OverlayCleanupSearch.verifiedPrevResetQueries(
            searches, catalog::isKnownGoSearchSpecies, tagName) ?: return@runCatching null
        verified.map { query ->
            val parts = query.split('&')
            val token = parts.first()
            val filters = parts.drop(1)
            if (!catalog.hasSafeRegionalResetScope(token, filters)) return@runCatching null
            val familyKey = catalog.goSearchEvolutionFamilyKey(token, filters)
            val resolvedDex = catalog.goSearchDexNumber(token, filters)
            // A numeric/gender-disambiguated evolution root without a confirmed GO language
            // defers language resolution to startPrevReset when using the live requester.
            if (familyKey != null && goLocale == null && token.toIntOrNull() != null &&
                prevResetRequester !== defaultPrevResetRequester) return@runCatching null
            if (familyKey != null && goLocale == null && token.toIntOrNull() == null &&
                resolvedDex != null && prevResetRequester === defaultPrevResetRequester &&
                !catalog.isKnownGoSearchSpecies(token)) {
                return@runCatching null
            }
            val name = if (goLocale == null && familyKey != null && prevResetRequester === defaultPrevResetRequester) null
                else catalog.goSearchEvolutionFamilyToken(token, goLocale, filters) ?:
                    catalog.goSearchSpeciesName(token, goLocale, filters)
            when {
                name != null -> {
                    val exclude = if (name.startsWith('+')) "" else
                        catalog.goSearchPrefixExclusions(name, goLocale, filters).joinToString("") { "&!$it" }
                    "$name&${query.substringAfter('&')}$exclude"
                }
                goLocale == null && resolvedDex != null &&
                    prevResetRequester === defaultPrevResetRequester ->
                    if (token.toIntOrNull() != null) query else "$resolvedDex&${query.substringAfter('&')}"
                else -> return@runCatching null
            }
        }.distinctBy { it.lowercase(java.util.Locale.ROOT) }
    }.getOrNull()

    private fun verifiedPrevCount(searches: List<String>, tagName: String): Int? =
        verifiedPrevQueries(searches, tagName)?.size

    // Same query does not imply the same individual. Never use a CP bucket,
    // a queue position or the intended nickname as proof of its identity.
    private data class SearchConflicts(
        val rows: List<OverlayQueueStore.Item>,
        val canAppraise: Set<Long>,
    ) {
        val ids = rows.mapTo(hashSetOf()) { it.id }
    }

    private fun searchConflicts(items: Collection<OverlayQueueStore.Item>): SearchConflicts {
        val catalog = PokemonCatalog.get(app)
        val groups = items.filter { it.nickname.isNotBlank() }.groupBy { item ->
            val parts = OverlayGoSearch.normalize(item.search).split('&')
            val species = parts.first().trim()
            val identity = catalog.goSearchDexNumber(species, parts.drop(1))?.toString() ?: GoWorkflowPolicy.normalized(species)
            val filters = parts.drop(1).map(GoWorkflowPolicy::normalized).distinct().sorted()
            identity to filters
        }.values
        val conflicts = mutableListOf<OverlayQueueStore.Item>()
        val canAppraise = mutableSetOf<Long>()
        val ivPattern = Regex("[0-9]{1,2}/[0-9]{1,2}/[0-9]{1,2}")
        for (group in groups) {
            if (group.size < 2) continue
            fun intent(item: OverlayQueueStore.Item) = SelectionTagPolicy.tagForTarget(item.targetName) to item.nickname
            if (group.map(::intent).distinct().size == 1) continue
            conflicts += group
            val byIv = group.groupBy { item ->
                item.ivs?.takeIf(ivPattern::matches)?.split('/')?.map { it.toInt() }
                    ?.takeIf { values -> values.all { it in 0..15 } }
            }
            // An unknown IV could be any of the intended individuals.
            if (null in byIv) continue
            for (sameIv in byIv.values) {
                if (sameIv.map(::intent).distinct().size == 1) sameIv.mapTo(canAppraise) { it.id }
            }
        }
        return SearchConflicts(conflicts, canAppraise)
    }

    private fun resetTouchesConflict(
        step: OverlayQueuePresentation.Step,
        conflicts: SearchConflicts,
    ): Boolean {
        if (conflicts.rows.isEmpty()) return false
        // A regional alias or an unresolved localized family must not turn an
        // overlapping reset into a different, apparently safe species.
        val catalog = PokemonCatalog.get(app)
        return step.prevSources.any { search ->
            val query = OverlayCleanupSearch.prevReset(search) ?: return@any true
            val terms = query.split('&')
            val family = catalog.goSearchEvolutionFamilyToken(terms.first(), java.util.Locale.ENGLISH, terms.drop(1))
            val scope = if (family == null) query else (listOf(family) + terms.drop(1)).joinToString("&")
            conflicts.rows.any { cleanupOverlapsImportant(scope, it) }
        }
    }

    private fun groupAlreadyTagged(
        step: OverlayQueuePresentation.Step,
        items: Collection<OverlayQueueStore.Item>,
        olderPending: List<OverlayQueueStore.Item?>,
    ): Boolean {
        val catalog = com.example.pokemonivreader.PokemonCatalog.get(app)
        fun scope(search: String): Pair<String, Boolean?>? {
            val base = OverlayCleanupSearch.base(search)?.split('&') ?: return null
            val species = base.first()
            val identity = catalog.goSearchEvolutionFamilyKey(species)
                ?: catalog.goSearchDexNumber(species)?.toString() ?: return null
            val shadow = base.drop(1).firstOrNull { it.equals("shadow", true) || it.equals("!shadow", true) }
            return identity to shadow?.equals("shadow", true)
        }
        val scopes = step.prevSources.mapNotNull(::scope).map { (identity, shadow) ->
            identity to (shadow ?: false)
        }.toSet()
        val tag = SelectionTagPolicy.tagForTarget(step.target)
        fun overlaps(item: OverlayQueueStore.Item?): Boolean {
            if (item == null) return true // The reservation survived but its scope cannot be recovered.
            if (SelectionTagPolicy.tagForTarget(item.targetName) != tag &&
                !SelectionTagPolicy.ambiguousMankeySource(item.search, item.targetName)) return false
            val (identity, shadow) = scope(item.search) ?: return true
            return scopes.any { (otherIdentity, otherShadow) ->
                identity == otherIdentity && (shadow == null || shadow == otherShadow)
            }
        }
        return olderPending.any(::overlaps) || items.any { item ->
            (store.keepTagReserved(item.id) || store.keepTagVerified(item.id) || store.workflowCompleted(item.id, false)) &&
                overlaps(item)
        }
    }

    private fun olderPendingKeepTags(session: Long) =
        store.pendingKeepTagItems().filter { (owner, _) -> owner != session }.map { (_, item) -> item }

    private fun showPendingKeepTags() {
        if (controlsLocked) return
        val pending = store.pendingKeepTagItems().sortedByDescending { it.first }
        if (pending.isEmpty()) {
            setInputStatus("確認待ちの保護予約はありません")
            return
        }
        val labels = pending.map { (session, item) ->
            "履歴 #$session · ${item?.speciesLabel ?: "対象データを確認できません"}"
        }.toTypedArray()
        val dialog = AlertDialog.Builder(app)
            .setTitle("確認待ちの保護予約")
            .setItems(labels) { _, which ->
                if (controlsLocked) return@setItems
                val (session, item) = pending[which]
                if (item == null) {
                    setInputStatus("履歴と保護予約が一致しません。該当範囲の解除を見送ります")
                } else {
                    store.currentSessionId = session
                    onImported()
                    itemPositions[item.id]?.let { index ->
                        cursor.moveTo(index, steps.size)
                        saveFlow()
                        refresh(reload = false)
                        list?.setSelectionFromTop(0, 0)
                    }
                    setInputStatus("履歴を開きました。GOで個体を確認し、自動モードで保護タグの確認まで実行すると予約が解消されます")
                }
            }
            .setNegativeButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun prevGroupCheckpoint(session: Long, index: Int) =
        "session_${session}_group_${index}_index_v2"
    private fun prevGroupDone(index: Int, step: OverlayQueuePresentation.Step): Boolean =
        step.prevSources.isNotEmpty() &&
            placement.getInt(prevGroupCheckpoint(store.currentSessionId, index), -1) ==
                verifiedPrevCount(step.prevSources, SelectionTagPolicy.tagForTarget(step.target))

    /** A group Prev reset always precedes its own first IV search. */
    internal fun startPrevGroup(index: Int, directlyStarted: Boolean = true) {
        if (controlsLocked || readerCleanupMode) return
        val step = steps.getOrNull(index)?.takeIf { it.prevSources.isNotEmpty() } ?: return
        val session = store.currentSessionId
        val items = store.items(id = session, filter = OverlayQueueStore.Filter.ALL)
        if (session < 0 || !tagPlanSafe()) return
        if (resetTouchesConflict(step, searchConflicts(items))) {
            setInputStatus("同じ検索条件の個体がいるため、このグループの前回タグ解除は保留しました")
            return
        }
        if (SelectionTagPolicy.isIndependentTarget(step.target) &&
            !independentTagsReady(items.filter { SelectionTagPolicy.isIndependentTarget(it.targetName) })) return
        if (step.prevSources.any { SelectionTagPolicy.ambiguousMankeySource(it, step.target) }) {
            setInputStatus("マンキー系統の進化先を特定できません。タグ解除を停止しました")
            return
        }
        if (prevGroupDone(index, step)) {
            setInputStatus("この系統の${SelectionTagPolicy.tagForTarget(step.target)}解除は完了済みです")
            return
        }
        val tagName = SelectionTagPolicy.tagForTarget(step.target)
        val queries = verifiedPrevQueries(step.prevSources, tagName)
            ?: run { setInputStatus("種名を安全に確認できないためprev解除を開始しません"); return }
        // Auto-continuing a sequence must never reset tags after tagging for this target has started,
        // while an explicit tap on the prev reset button is always allowed.
        if (!directlyStarted && groupAlreadyTagged(step, items, olderPendingKeepTags(session))) {
            setInputStatus("この進化先の今回タグ付けが始まっています。prev解除でタグを戻さないよう停止しました")
            return
        }
        if (directlyStarted) {
            stopContinuous()
            cursor.moveTo(index, steps.size)
            saveFlow()
            if (continuous && !manualHandoffs) {
                sequenceRunning = true
                prevSequenceAuthorized = true
            }
        }
        if (panel == null) openPanel()
        if (panel == null) { toast("オーバーレイの表示を許可してください"); return }
        val generation = continuousGeneration
        val key = prevGroupCheckpoint(session, index)
        fun current() = generation == continuousGeneration &&
            store.currentSessionId == session && panel != null
        fun stop(message: String) {
            if (!current()) return
            inputPending = false
            stopContinuous()
            saveFlow()
            saveListScroll()
            setInputStatus(message)
            refreshInputControls()
        }
        var lastPrevResult: String? = null
        fun finishGroup() {
            if (!current()) return
            inputPending = false
            retryAction = null
            cursor.moveTo(index + 1, steps.size)
            saveFlow()
            refresh(reload = false)
            if (sequenceRunning) continueWithNextStep(session)
            else {
                val summary = lastPrevResult ?: "「${step.target}」のprev解除を確認しました"
                setInputStatus(summary)
                toast(summary)
            }
        }
        fun next() {
            if (!current()) return
            val at = placement.getInt(key, 0)
            if (at !in 0..queries.size) {
                stop("prev解除の保存済み進捗が一致しません"); return
            }
            if (at == queries.size) { finishGroup(); return }
            setInputStatus("「${step.target}」prev解除 ${at + 1}/${queries.size}")
            val complete = onceWhileCurrent(::current) { ok, message ->
                if (!ok) {
                    stop(message)
                    toast(message)
                } else if (!placement.edit().putInt(key, at + 1).commit()) {
                    stop("prev解除の進捗を保存できませんでした")
                } else {
                    lastPrevResult = message
                    panel?.post { next() }
                }
            }
            if (directlyStarted) {
                val query = queries[at]
                val terms = query.split('&')
                // Before language resolution, an eligible species can become a family
                // query. Invalidate overlapping evidence for both possible scopes.
                val family = PokemonCatalog.get(app).goSearchEvolutionFamilyToken(
                    terms.first(), java.util.Locale.ENGLISH, terms.drop(1),
                )?.let { (listOf(it) + terms.drop(1)).joinToString("&") }
                val affected = items.asSequence().filter {
                    SelectionTagPolicy.tagForTarget(it.targetName) == tagName &&
                        store.keepTagCompleted(it.id) && (cleanupOverlapsImportant(query, it) ||
                            (family != null && cleanupOverlapsImportant(family, it)))
                }.map { it.id }.toList()
                if (!store.invalidateKeepTagsForReset(session, affected)) {
                    complete(false, "解除前の保護記録を更新できなかったため、prev解除を実行しませんでした")
                    return
                }
            }
            if (!prevResetRequester(queries[at], complete))
                complete(false, "ユーザー補助を有効にしてprev解除を再開してください")
        }
        retryAction = { startPrevGroup(index, directlyStarted = true) }
        inputPending = true
        setInputStatus("前回タグの解除を準備中")
        refreshPendingRows()
        val ready = goForegroundForPrev()
        if (!ready) goLauncherForPrev()
        panel?.postDelayed({ next() }, if (ready) 0L else 700L)
    }

    // Generate the old ordinary-form exclusions only when the source supplied none.
    // The evaluation target never feeds the GO query.
    private data class CleanupScope(val manual: String, val automatic: String?)

    private fun cleanupSourceScope(expression: String, consolidateFamily: Boolean = true): CleanupScope {
        val catalog = PokemonCatalog.get(app)
        val goLocale = goLocaleProvider()
        val terms = expression.split('&')
        val token = terms.first()
        val rawToken = token.trim().removePrefix("+")
        val filters = terms.drop(1)
        val familyToken = if (consolidateFamily) {
            catalog.goSearchCleanupFamilyToken(rawToken, goLocale, filters)
                ?: token.takeIf { it.trim().startsWith("+") }
        } else null
        if (familyToken != null && familyToken.startsWith("+")) {
            val regionFilters = catalog.cleanupFamilyRegionalFilters(rawToken, filters)
            val resolved = (listOf(familyToken) + filters + regionFilters)
                .distinctBy { it.lowercase(java.util.Locale.ROOT) }
                .joinToString("&")
            return CleanupScope(resolved, resolved)
        }
        // Names can also match GO nicknames. Use the exact number for automatic
        // tag/favorite edits. An existing positive number needs no catalog lookup.
        val dex = rawToken.toIntOrNull()?.takeIf { it > 0 } ?: catalog.goSearchDexNumber(rawToken, filters)
            ?: catalog.missingCleanupDex(rawToken, filters)?.takeIf {
                // Only newly resolved exact sources. Do not widen unsupported or
                // contradictory filters that were previously held.
                CleanupOverlapScope.parse(expression, catalog, allowSupplement = true) != null
            }
        val extraFilters = filters + catalog.cleanupSourceRegionalFilters(dex, filters)
        return CleanupScope(
            (listOf(token) + extraFilters).distinctBy { it.lowercase(java.util.Locale.ROOT) }.joinToString("&"),
            dex?.let { (listOf(it.toString()) + extraFilters).distinctBy { it.lowercase(java.util.Locale.ROOT) }.joinToString("&") },
        )
    }

    private fun manualCleanupExpression(query: String, transfer: Boolean = false): String {
        val catalog = PokemonCatalog.get(app)
        val token = query.substringBefore('&')
        val exclusions = if (token.trim().startsWith('+')) emptyList()
        else catalog.goSearchPrefixExclusions(token, goLocaleProvider()).map { "!$it" }
        val transferGuards = if (transfer) listOf("!favorite", "!#send") else emptyList()
        return SelectionTagPolicy.cleanupSearchWithGuards(query, transferGuards + exclusions)
    }

    private fun heldCleanupMessage(held: Int, unresolvedSpecies: Int) = buildString {
        append("整理${held}件を保留しました。")
        if (unresolvedSpecies > 0) append("種名・図鑑番号・対象範囲が不明：${unresolvedSpecies}件。")
        if (held > unresolvedSpecies) append("検索条件・保護条件が不足または競合：${held - unresolvedSpecies}件。")
        append("検索式を確認し、必要なら厳選結果を再取り込みしてください。")
    }

    private fun cleanupBatch(query: String?, batchId: String, mode: GoSendWorkflow.Mode) =
        query?.let { GoSendWorkflow.Batch(it, batchId, true, mode) }?.takeIf { it.protectedQuery != null }

    // Prev-reset checks keep the original conservative catalog, even when an
    // ordinary species number is available for the automatic cleanup stage.
    private fun cleanupOverlapsImportant(
        query: String, item: OverlayQueueStore.Item, allowSupplement: Boolean = false,
    ): Boolean {
        val catalog = PokemonCatalog.get(app)
        val cleanup = CleanupOverlapScope.parse(query, catalog, allowSupplement) ?: return true
        val importantBase = OverlayCleanupSearch.overlapBase(item.search) ?: return true
        val important = CleanupOverlapScope.parse(importantBase, catalog, allowSupplement) ?: return true
        return cleanup.overlaps(important)
    }

    private fun manualDiscardFromLatestBatch() {
        if (controlsLocked) return
        val source = com.example.pokemonivreader.ReaderAutomationStore(app)
        if (source.state != "ready" || source.hasUnverifiedHolds) {
            GoAutomationMetrics(app).recordCleanupPreSearch("CLEANUP_MANUAL", "cleanup_keeps_unverified")
            setInputStatus("確定済みの厳選結果が必要です。保留個体がある場合は確認を先に済ませてください")
            return
        }
        val catalog = PokemonCatalog.get(app)
        val batchId = source.batchId
        val candidates = source.discards().map { query ->
            manualCleanupExpression(cleanupSourceScope(query, consolidateFamily = false).manual, transfer = true)
        }.distinct()
        if (candidates.isEmpty()) {
            GoAutomationMetrics(app).recordCleanupPreSearch("CLEANUP_MANUAL", "invalid_input")
            setInputStatus("安全に検索できる博士送り候補がありません")
            return
        }
        val goLocale = goLocaleProvider()
        val labels = candidates.mapIndexed { i, q ->
            val token = q.substringBefore('&')
            val species = catalog.goSearchSpeciesName(token, goLocale) ?: token
            val constraints = q.split('&').drop(1).filter { part ->
                Regex("(?i)(?:cp[0-9]{1,5}|[0-4](?:attack|defense|hp))").matches(part)
            }.joinToString(" ")
            "${i + 1}. $species　$constraints".take(160)
        }.toTypedArray()
        val dialog = AlertDialog.Builder(app)
            .setTitle("博士送り候補を検索（sendタグなし）")
            // Android AlertDialog message may hide the selection list;
            // show the verified choices, not a competing message view.
            .setItems(labels) { _, which ->
                if (source.state != "ready" || source.hasUnverifiedHolds || source.batchId != batchId) {
                    GoAutomationMetrics(app).recordCleanupPreSearch("CLEANUP_MANUAL", "cleanup_keeps_unverified")
                    return@setItems
                }
                inputCleanup(candidates[which])
                toast("GOで対象を確認し、博士送りは手動で行ってください")
            }
            .setNegativeButton("閉じる", null).create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    /** Leave the game on its send-tag results, with no automatic transfer. */
    private fun finishOnSendResults(session: Long, message: String, after: () -> Unit = {}) {
        if ((session >= 0 && session != store.currentSessionId) || panel == null) return
        inputPending = true
        setInputStatus("整理が完了しました。GOのsendタグ一覧を開いています")
        refreshInputControls()
        var received = false
        val generation = continuousGeneration
        val accepted = sendLandingRequester { ok, result ->
            if (received) return@sendLandingRequester
            received = true
            if (generation != continuousGeneration ||
                (session >= 0 && session != store.currentSessionId) || panel == null) return@sendLandingRequester
            inputPending = false
            if (ok) {
                cursor.moveTo(steps.size, steps.size)
                saveFlow()
                setInputStatus(message + "。GOのsend一覧を表示しました")
                after()
                closePanel() // Do not cover the transfer candidates in GO.
            } else {
                stopContinuous()
                setInputStatus(message + "。send一覧の表示を確認できません: " + result)
                refreshInputControls()
            }
        }
        if (!accepted) {
            inputPending = false
            stopContinuous()
            setInputStatus(message + "。send一覧を開くにはユーザー補助を有効にしてください")
            refreshInputControls()
        }
    }

    /** Resume only after an explicit start or the nonce-bound browser result of that start. */
    fun startAutomationBatch(launchFrom: Context = app) {
        if (controlsLocked) return
        val source = com.example.pokemonivreader.ReaderAutomationStore(app)
        if (source.state != "ready" || source.batchId.isBlank()) {
            GoAutomationMetrics(app).recordCleanupPreSearch("READER_DISCARD", "invalid_input")
            toast("今回の厳選結果を先に取得してください")
            return
        }
        val batchId = source.batchId
        val progress = app.getSharedPreferences("automation_apply_v1", Context.MODE_PRIVATE)
        val keeps = source.keeps().takeIf { it.isNotBlank() }?.let {
            val root=org.json.JSONObject(it)
            if (root.getJSONArray("items").length()==0) emptyList() else OverlayPairParser.parse(it)
        }.orEmpty()
        // TALLEST is a distinct tag-only operation. It must never flow through
        // the generic rename/previous-tag reset ahead of safe replacement.
        if (progress.getString("batch", "") != batchId) {
            val session = if (keeps.isEmpty()) -1L else store.importPairs(keeps)
            check(progress.edit().clear().putString("batch",batchId).putLong("session",session)
                .putBoolean("grouped_prev_order_v3", true).commit())
        }
        val session=progress.getLong("session",-1)
        if (session >= 0 && store.items(id = session, filter = OverlayQueueStore.Filter.ALL).any {
                SelectionTagPolicy.ambiguousMankeySource(it.search, it.targetName)
            }) {
            toast("マンキー系統の進化先情報がないため、タグ操作を停止しました")
            return
        }
        if (session >= 0 && store.currentSessionId != session) {
            toast("別の取り込みへ切り替わっています。今回の整理は停止しています"); return
        }
        val items = store.items(id = session, filter = OverlayQueueStore.Filter.ALL)
        val olderPending = olderPendingKeepTags(session)
        val conflicts = searchConflicts(items)
        val pendingConflicts = conflicts.rows.filterNot { store.keepTagCompleted(it.id) &&
            store.workflowCompleted(it.id, true) && store.workflowCompleted(it.id, false) }
        if (!progress.getBoolean("grouped_prev_order_v3", false) || (session >= 0 && !tagPlanSafe())) {
            toast("旧方式の整理進捗を新方式へ自動移行できません。新しい厳選結果を取り込んでください")
            return
        }
        val discardQueries by lazy { source.discards() }
        val discardProgress = CleanupProgress(progress, "discard_v1")
        var nextDiscard = 0
        var unresolvedSpecies = 0
        val migrationConfirmed = placement.getBoolean("mankey_subprev_migrated_v1", false)
        val orderedPlan = taggedSteps(items).withIndex().filter {
            it.value.prevSources.isNotEmpty() || it.value.item != null
        }
        var nextStep = 0
        var skippedGroups = 0
        stopContinuous()
        readerCleanupMode=false
        if(panel==null) openPanel() else refresh()
        if(panel==null) { toast("オーバーレイの表示を許可して整理を再開してください"); return }
        sequenceRunning = true
        val generation=continuousGeneration
        val initialQueueSession = store.currentSessionId
        fun current() = generation == continuousGeneration && source.batchId == batchId &&
            source.state == "ready" && store.currentSessionId == initialQueueSession && panel != null
        fun stop(message:String) {
            if (generation != continuousGeneration) return
            inputPending=false; stopContinuous(); setInputStatus(message); refreshInputControls()
        }
        fun next() {
            if (!current()) return
            while (nextStep < orderedPlan.size) {
                val (groupIndex, step) = orderedPlan[nextStep]
                if (step.prevSources.isNotEmpty()) {
                    val queries = if (!migrationConfirmed && SelectionTagPolicy.isIndependentTarget(step.target)) null
                        else verifiedPrevQueries(step.prevSources, SelectionTagPolicy.tagForTarget(step.target))
                    // Each reset entry is authoritative for its own group. A flat
                    // cursor can't distinguish verified resets from skipped ones.
                    val key = prevGroupCheckpoint(session, groupIndex)
                    val saved = placement.getInt(key, 0)
                    if (queries != null && saved == queries.size) { nextStep++; continue }
                    if (queries == null || resetTouchesConflict(step, conflicts) || groupAlreadyTagged(step, items, olderPending)) {
                        skippedGroups++
                        nextStep++
                        continue
                    }
                    if (saved !in queries.indices) {
                        stop("グループ解除進捗が不正なため処理を停止しました")
                        return
                    }
                    inputPending = true
                    refreshInputControls()
                    setInputStatus("「${step.target}」前回タグを解除中 ${saved + 1}/${queries.size}")
                    val complete = onceWhileCurrent(::current) { ok, message ->
                        if (!ok) stop(message)
                        else if (!placement.edit().putInt(key, saved + 1).commit())
                            stop("グループの解除進捗を保存できませんでした")
                        else panel?.post { next() }
                    }
                    if (!prevResetRequester(queries[saved], complete))
                        complete(false, "ユーザー補助を有効にしてprev解除から再開してください")
                    return
                }

                val item = checkNotNull(step.item)
                // This legacy batch path does not prove a unique match across
                // all candidates. Leave those rows for individual IV search.
                if (item.id in conflicts.ids) { nextStep++; continue }
                if (store.workflowVerified(item.id, true) &&
                    (item.nickname.isBlank() || store.workflowVerified(item.id, false))) {
                    nextStep++
                    continue
                }
                inputPending = true
                refreshInputControls()
                val complete = onceWhileCurrent(::current) { ok, message ->
                    if (!ok) stop(message)
                    else {
                        val recorded = runCatching {
                            val saved = OverlayInputProgress.record(store, flow, session, item.id, true) &&
                                (item.nickname.isBlank() ||
                                    OverlayInputProgress.record(store, flow, session, item.id, false))
                            if (saved && item.nickname.isNotBlank()) store.recordKeepTag(item.id)
                            saved
                        }.getOrDefault(false)
                        if (!recorded) stop("ゲーム操作は成功しましたが記録できませんでした。画面を確認してください")
                        else {
                            nextStep++
                            refresh()
                            panel?.post { next() }
                        }
                    }
                }
                if (!GoTextInputAccessibilityService.requestIndividual(
                        item, GoTextInputAccessibilityService.Target.SEARCH, continuingSequence = true,
                        reserveKeepTag = { current() && keepTagReserver(item.id, session) },
                        result = complete
                    )) complete(false, "ユーザー補助を有効にして整理を再開してください")
                return
            }
            inputPending = true
            refreshInputControls()
            if (source.hasUnverifiedHolds) {
                GoAutomationMetrics(app).recordCleanupPreSearch("READER_DISCARD", "cleanup_keeps_unverified")
                stop("保留タグを確認できない個体がいるため、send付与・お気に入り解除を見送りました")
                return
            }
            while (nextDiscard < discardQueries.size) {
                val index = nextDiscard++
                val key = index.toString() // The confirmed batch and its discard order are immutable.
                if (discardProgress.isComplete(key)) continue
                val scope = cleanupSourceScope(discardQueries[index], consolidateFamily = false)
                val batch = cleanupBatch(scope.automatic, batchId, GoSendWorkflow.Mode.READER_DISCARD)
                val base = batch?.let { OverlayCleanupSearch.overlapBase(it.query) }
                if (batch == null || pendingConflicts.any {
                        base == null || cleanupOverlapsImportant(base, it, allowSupplement = true)
                    }) {
                    if (scope.automatic == null) unresolvedSpecies++
                    GoAutomationMetrics(app).recordCleanupPreSearch("READER_DISCARD", "cleanup_protection_unavailable")
                    if (!discardProgress.hold(key)) {
                        stop("整理の保留を保存できませんでした")
                        return
                    }
                    continue
                }
                val complete = onceWhileCurrent(::current) { ok, message ->
                    if (!ok) stop(message)
                    else if (!discardProgress.complete(key)) stop("sendの進捗を保存できませんでした")
                    else panel?.post { next() }
                }
                if (!cleanupRequester(batch, { id -> id == batchId && current() }, complete)) {
                    GoAutomationMetrics(app).recordCleanupPreSearch("READER_DISCARD", "service_unavailable")
                    complete(false, "ユーザー補助を有効にして整理を再開してください")
                }
                return
            }
            val held = discardQueries.indices.count { discardProgress.isHeld(it.toString()) }
            val message = buildString {
                if (pendingConflicts.isNotEmpty())
                    append("同じ検索条件の個体${pendingConflicts.size}件を保留しました。整理保留${held}件。個体値で区別できる場合は「検索 自動入力」で再開できます")
                else if (held > 0)
                    append(heldCleanupMessage(held, unresolvedSpecies))
                else append("今回の厳選・send付与・お気に入り解除が完了しました。要確認個体は保持しています")
                if (skippedGroups > 0) append("。未解除の前回タグが${skippedGroups}グループ残っています")
            }
            stop(message)
            if (held == 0 && pendingConflicts.isEmpty()) finishOnSendResults(session, message)
        }
        retryAction={startAutomationBatch()}
        inputPending = true
        refreshInputControls()
        val entered = onceWhileCurrent(::current) { ok, message -> if (ok) next() else stop(message) }
        if (!automationEntryRequester(launchFrom, ::current, entered)) {
            GoAutomationMetrics(app).recordCleanupPreSearch("READER_DISCARD", "service_unavailable")
            entered(false, "ユーザー補助を有効にして整理を再開してください")
        }
    }

    /** Explicit full preparation uses the same checkpoints as each prev group. */
    internal fun startPrevPreparation() {
        if (controlsLocked || readerCleanupMode) {
            setInputStatus("実行中の操作・非厳選画面を終了してからprev解除を開始してください")
            return
        }
        val session = store.currentSessionId
        if (session < 0 || !tagPlanSafe()) return
        val items = store.items(id = session, filter = OverlayQueueStore.Filter.ALL)
        val olderPending = olderPendingKeepTags(session)
        val conflicts = searchConflicts(items)
        val migrationConfirmed = placement.getBoolean("mankey_subprev_migrated_v1", false)
        val plan = mutableListOf<Triple<Int, OverlayQueuePresentation.Step, List<String>>>()
        var unverifiedGroups = 0
        for ((index, step) in taggedSteps(items).withIndex()) {
            if (step.prevSources.isEmpty()) continue
            val safeTarget = (migrationConfirmed || !SelectionTagPolicy.isIndependentTarget(step.target)) &&
                step.prevSources.none { SelectionTagPolicy.ambiguousMankeySource(it, step.target) }
            val queries = if (safeTarget) verifiedPrevQueries(step.prevSources, SelectionTagPolicy.tagForTarget(step.target))
                else null
            if (queries == null || resetTouchesConflict(step, conflicts)) unverifiedGroups++ else plan.add(Triple(index, step, queries))
        }
        val prefs = app.getSharedPreferences("overlay_import_prev_v1", Context.MODE_PRIVATE)
        val checkpointKey = "session_${session}_index_v2"
        stopContinuous()
        if (panel == null) openPanel()
        if (panel == null) { toast("オーバーレイ表示を許可してprev解除を再開してください"); return }
        val generation = continuousGeneration
        fun current() = generation == continuousGeneration && session == store.currentSessionId && panel != null
        fun stop(message: String) {
            if (!current()) return
            inputPending = false
            setInputStatus(message)
            refreshInputControls()
        }
        var lastPrevResult: String? = null
        fun next() {
            if (!current()) return
            var totalDone = 0
            var skippedGroups = unverifiedGroups
            for ((index, step, queries) in plan) {
                val key = prevGroupCheckpoint(session, index)
                val done = placement.getInt(key, 0)
                if (done !in 0..queries.size) {
                    stop("解除済み件数が現在の進化系統と一致しないため停止しました")
                    return
                }
                totalDone += done
                if (done == queries.size) continue
                if (groupAlreadyTagged(step, items, olderPending)) {
                    skippedGroups++
                    continue
                }
                setInputStatus("前回タグを解除中 ${totalDone + 1}/${plan.sumOf { it.third.size }}")
                val complete = onceWhileCurrent(::current) { ok, message ->
                    if (!ok) stop(message)
                    else if (!placement.edit().putInt(key, done + 1).commit())
                        stop("進化系統の解除進捗を保存できませんでした")
                    else if (!prefs.edit().putInt(checkpointKey, totalDone + 1).commit())
                        stop("解除記録の保存に失敗しました。進捗を確認して再開してください")
                    else {
                        lastPrevResult = message
                        panel?.post { next() }
                    }
                }
                if (!prevResetRequester(queries[done], complete))
                    complete(false, "ユーザー補助を有効にして解除を再開してください")
                return
            }
            if (!prefs.edit().putInt(checkpointKey,totalDone).commit()) {
                stop("解除記録の保存に失敗しました")
                return
            }
            retryAction = null
            val base = if (skippedGroups == 0) "前回タグの解除が完了しました"
            else "前回タグの一括処理が終了しました。対象確認・タグ保護のため${skippedGroups}グループを見送りました"
            stop(lastPrevResult?.let { "$base（$it）" } ?: base)
        }
        retryAction = { startPrevPreparation() }
        inputPending = true
        refreshInputControls()
        val foreground = goForegroundForPrev()
        if (!foreground) goLauncherForPrev()
        panel?.postDelayed({ next() }, if (foreground) 0L else 700L)
    }

    fun openPanel() {
        if (!show() || panel != null) return
        val m = app.resources.displayMetrics
        val defaultWidth = min(dp(240), (m.widthPixels * .62f).toInt()).coerceAtLeast(1)
        val defaultHeight = min(dp(280), (m.heightPixels * .32f).toInt()).coerceAtLeast(1)
        val density = m.density
        val width = (placement.getFloat("panel_width_dp", defaultWidth / density) * density).roundToInt()
        val height = (placement.getFloat("panel_height_dp", defaultHeight / density) * density).roundToInt()
        val p = params(width, height, 0, 0)
        clampPanel(p)
        p.x = (placement.getFloat("panel_x_ratio", 1f).coerceIn(0f, 1f) * (m.widthPixels - p.width - dp(10)).coerceAtLeast(0)).roundToInt() + dp(5)
        p.y = if (placement.contains("panel_y_ratio"))
            (placement.getFloat("panel_y_ratio", 0f).coerceIn(0f, 1f) * (m.heightPixels - p.height - dp(10)).coerceAtLeast(0)).roundToInt() + dp(5)
            else dp(58)
        clampPanel(p)
        val root = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(3), dp(6), dp(3))
            background = background(Color.rgb(24, 31, 41))
        }
        val header = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
        val moveHandle = label("↔", 17f).apply {
            tag = "overlay_move_handle"
            contentDescription = "ドラッグして一覧を移動"
            setOnClickListener { toast("上部をドラッグして移動できます") }
        }
        header.addView(moveHandle, LinearLayout.LayoutParams(0, dp(30), 1f))
        handoffModeButton = button("") {
            if (!controlsLocked) {
                stopContinuous()
                manualHandoffs = !manualHandoffs
                placement.edit().putBoolean("manual_handoffs_v1", manualHandoffs).apply()
                refreshInputControls(notify = false)
                setInputStatus(if (manualHandoffs) "手動：Pokémon GOで個体を開いてから名前自動入力を押してください" else "自動：名前とタグ付けまで続けます")
            }
        }.also { header.addView(it, LinearLayout.LayoutParams(dp(46), dp(36)).apply { marginEnd = dp(2) }) }
        val learn = button("学習") {}
        learn.contentDescription = "GOのボタンとタグを学習"
        learn.setOnClickListener { showLearningMenu(learn) }
        header.addView(learn, LinearLayout.LayoutParams(dp(42), dp(36)).apply { marginEnd = dp(2) })
        val other = button("その他") {}
        other.setOnClickListener { PopupMenu(app, other).apply { populateOtherMenu(menu); show() } }
        header.addView(other, LinearLayout.LayoutParams(dp(46), dp(36)).apply { marginEnd = dp(2) })
        header.addView(button("×") { closePanel() }.apply {
            contentDescription = "丸いボタンに縮める"
        }, LinearLayout.LayoutParams(dp(32), dp(36)))
        root.addView(header)
        // Learning feedback returns here even if the search panel is being recreated.
        inputStatus = label("", 11f).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            maxLines = 12
            ellipsize = null
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.rgb(34, 44, 56))
                cornerRadius = dp(6).toFloat()
            }
            setTextColor(Color.rgb(205, 227, 216))
            setOnClickListener {
                val full = (it as? TextView)?.text?.toString()?.takeIf { s -> s.isNotBlank() } ?: return@setOnClickListener
                val dialog = AlertDialog.Builder(app)
                    .setTitle("状態・エラー全文")
                    .setMessage(full)
                    .setPositiveButton("閉じる", null)
                    .setNeutralButton("コピー") { _, _ ->
                        (app.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("status", full))
                        toast("メッセージをコピーしました")
                    }.create()
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                dialog.show()
            }
        }.also { root.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2); bottomMargin = dp(2) }) }
        renderInputStatus(learningResult)
        confirmButton = button("種・姿・IVを照合して続行") {
            val action = confirmAction
            confirmAction = null; confirmButton?.visibility = View.GONE
            action?.invoke()
        }.apply { visibility = View.GONE }.also { root.addView(it, LinearLayout.LayoutParams(-1, dp(44))) }
        val navigation = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
        stopButton = button("停止") { stopInput() }.also {
            navigation.addView(it, LinearLayout.LayoutParams(0, dp(36), 1f))
        }
        root.addView(navigation)
        // Per-evolution-group Prev buttons now live immediately above their IV rows.
        // Global reset remains available in the "整理" submenu for legacy sessions.
        val l = object : ListView(app) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                val pending = pendingScrollRebase
                if (list === this && pending?.view === this && pending.session == store.currentSessionId &&
                    pending.cursor == cursor.position && pending.headId == visibleSteps.firstOrNull()?.item?.id &&
                    childCount > 0 && firstVisiblePosition == 0) pendingScrollRebase = null
            }
        }.apply { dividerHeight = dp(1); cacheColorHint = Color.TRANSPARENT }
        list = l; adapter = QueueAdapter(); l.adapter = adapter
        root.addView(l, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottomBar = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val resizeHandle = label("↙", 16f).apply {
            tag = "overlay_resize_handle"
            gravity = Gravity.CENTER
            contentDescription = "ドラッグしてサイズ変更。左へ広げる、下へ伸ばす"
            setOnClickListener { toast("左下のつまみをドラッグしてサイズ変更できます") }
        }
        bottomBar.addView(resizeHandle, LinearLayout.LayoutParams(dp(36), dp(30)))
        previousButton = button("戻る") { previousIndividual() }.also {
            bottomBar.addView(it, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginEnd = dp(4) })
        }
        nextButton = button("次へ") { nextIndividual() }.also {
            bottomBar.addView(it, LinearLayout.LayoutParams(0, dp(30), 1f))
        }
        root.addView(bottomBar)
        attachPanelGesture(moveHandle, root, p, resize = false)
        attachPanelGesture(resizeHandle, root, p, resize = true)
        try {
            // Hide the bubble before adding the panel (Android touch opacity limit).
            bubble?.visibility = View.GONE
            manager.addView(root, p); panel = root; panelParams = p
            SearchOverlayVisibility.setActive(true)
            refresh()
            restoreListScroll()
        } catch (e: Exception) { bubble?.visibility = View.VISIBLE; toast("一覧を表示できません: ${e.localizedMessage}") }
    }
    private fun Menu.action(label: String, enabled: Boolean = true, run: () -> Unit) {
        add(Menu.NONE, View.generateViewId(), Menu.NONE, label).apply {
            isEnabled = enabled
            setOnMenuItemClickListener {
                if (isEnabled) run()
                true
            }
        }
    }

    private fun requestLearning(role: GoButtonTemplateStore.Role? = null, replace: Int? = null,
                                preview: Boolean = false) {
        val host = panel ?: return
        // Allow the popup/modal to leave the screen before a screenshot is requested.
        host.postDelayed({
            if (panel === host && !controlsLocked && !GoTextInputAccessibilityService.learn(role, replace, preview))
                setInputStatus("Androidのユーザー補助で「厳選テキスト入力」を有効にしてください")
        }, 250L)
    }

    private fun showLearningMenu(anchor: View) {
        GoButtonLearningMenu.show(
            context = app,
            anchor = anchor,
            isLocked = { controlsLocked },
            showDialog = ::showRecoveryDialog,
            onStatus = ::setInputStatus,
            onRename = { role ->
                if (!GoTextInputAccessibilityService.renameLearned(role)) {
                    setInputStatus("Androidのユーザー補助で「厳選テキスト入力」を有効にしてください")
                }
            },
            requestLearning = ::requestLearning,
        )
    }

    private fun showRecoveryDialog(dialog: AlertDialog) {
        recoveryDialog?.dismiss()
        recoveryDialog = dialog
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dialog.setOnDismissListener { if (recoveryDialog === dialog) recoveryDialog = null }
        if (runCatching { dialog.show() }.isFailure) recoveryDialog = null
    }

    private fun openNameOkRecovery(message: String, logExcerpt: String, keyboardBlocked: Boolean) =
        showCleanupRecovery(message, logExcerpt, GoLearningTarget.NAME_OK, "名前変更のOKで停止", keyboardBlocked)

    internal fun showCleanupRecovery(message: String, logExcerpt: String, target: GoLearningTarget?,
                                     title: String = "自動整理で停止", keyboardBlocked: Boolean = false) {
        if (panel == null || controlsLocked) return
        val log = GoAutomationMetrics(app).latestStopReport() ?: logExcerpt
        val body = buildString {
            append(message)
            if (keyboardBlocked) append("\n\nキーボード操作または検索画面の継続を確認できませんでした。")
            if (logExcerpt.isNotBlank()) append("\n\n直前のログ\n").append(logExcerpt)
        }
        val builder = AlertDialog.Builder(app)
            .setTitle(if (keyboardBlocked) "キーボード操作で停止" else title)
            .setMessage(body)
            .setNegativeButton("閉じる", null)
        if (log.isNotBlank()) builder.setNeutralButton("ログをコピー", null)
        if (keyboardBlocked && GoTextInputAccessibilityService.hasStoppedKeyboardFrame()) {
            builder.setPositiveButton("停止画面から学習") { _, _ -> chooseStoppedKeyboardTarget() }
        } else if (keyboardBlocked && target?.keyboardControl == true) {
            builder.setPositiveButton("現在の画面で学習") { _, _ -> learnRecoveryTarget(target) }
        } else if (keyboardBlocked) {
            builder.setPositiveButton("キーボードの閉じ方") { _, _ ->
                showRecoveryDialog(AlertDialog.Builder(app)
                    .setTitle("キーボードの閉じ方")
                    .setMessage("キーボードの非表示キーを確認し、検索条件が残っていることを確かめてください。")
                    .setPositiveButton("閉じる", null).create())
            }
        } else if (target != null) {
            val action = when {
                target.keyboardControl -> "キーボード操作を学習"
                target == GoLearningTarget.NAME_OK -> "OKを学習"
                else -> "学習"
            }
            builder.setPositiveButton(action) { _, _ -> learnRecoveryTarget(target) }
        }
        val dialog = builder.create()
        showRecoveryDialog(dialog)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            runCatching { com.example.pokemonivreader.ClipboardCopy.write(app, "自動入力の停止ログ", log) }
                .onSuccess { toast("直前のログをコピーしました") }
                .onFailure { toast("停止ログをコピーできませんでした") }
        }
    }

    private fun learnFromStoppedKeyboard(target: GoLearningTarget, replacement: Int? = null) {
        val host = panel ?: return
        host.postDelayed({
            if (panel === host && !controlsLocked &&
                !GoTextInputAccessibilityService.learnStoppedKeyboard(
                    GoButtonTemplateStore(app).role(target), replacement)) {
                setInputStatus("停止画面を復元できません。キーボードを再表示して学習してください")
            }
        }, 250L)
    }

    private fun chooseStoppedKeyboardTarget() {
        val roles = GoCleanupKeyboard.Control.entries.map { it.target }
        showRecoveryDialog(AlertDialog.Builder(app).setTitle("停止した画面から学習")
            .setItems(roles.map { it.title }.toTypedArray()) { _, which ->
                val target = roles[which]
                val store = GoButtonTemplateStore(app)
                val count = store.count(store.role(target))
                if (count < GoButtonTemplateStore.MAX_SAMPLES) learnFromStoppedKeyboard(target)
                else showRecoveryDialog(AlertDialog.Builder(app).setTitle("置き換える見本")
                    .setItems(Array(count) { "見本 ${it + 1} を置き換える" }) { _, index ->
                        learnFromStoppedKeyboard(target, index)
                    }.setNegativeButton("戻る", null).create())
            }.setNegativeButton("戻る", null).create())
    }

    private fun learnRecoveryTarget(target: GoLearningTarget) {
        GoButtonLearningMenu.learnRecoveryTarget(app, target, ::showRecoveryDialog, ::requestLearning)
    }

    private fun openAutomationLog() {
        val metrics = GoAutomationMetrics(app)
        val exportAction = {
            stopInput()
            app.startActivity(android.content.Intent(app, GoAutomationLogActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        com.example.pokemonivreader.DiagnosticLogDialog.showAutomationTabs(
            app,
            metrics.automationTabItems(),
            metrics.individualRunItems(pilot = true),
            metrics.individualRunReport(pilot = false) + "\n\n" + metrics.exportReport(),
            metrics.individualRunReport(pilot = true),
            metrics.latestErrorBundleReport(),
            exportAction,
        )
    }

    private fun showStopGuidanceIfError(message: String) {
        if (panel == null || controlsLocked || recoveryDialog?.isShowing == true) return
        if (GoAutomationMetrics.failureEvent(message) == "reason_cancel") return
        if (message.contains("ユーザー補助")) return
        val metrics = GoAutomationMetrics(app)
        val bundle = metrics.latestErrorBundleReport() ?: metrics.latestStopReport()
        val dialog = com.example.pokemonivreader.DiagnosticLogDialog.buildStopGuidanceDialog(
            app, message, bundle, ::openAutomationLog,
        )
        showRecoveryDialog(dialog)
    }

    internal fun populateOtherMenu(menu: Menu) {
        menu.addSubMenu("表示").apply {
            action(if (showNavigation) "戻る・次へを隠す" else "戻る・次へを表示", !controlsLocked) {
                if (!controlsLocked) {
                    showNavigation = !showNavigation
                    placement.edit().putBoolean("show_navigation_v1", showNavigation).apply()
                    refreshInputControls(notify = false)
                }
            }
            action(if (readerCleanupMode) "厳選へ切替" else "非厳選へ切替", !controlsLocked) {
                if (!controlsLocked) {
                    if (readerCleanupMode) {
                        readerCleanupMode = false
                        refresh()
                        restoreListScroll()
                    } else showReaderCleanup()
                }
            }
        }
        menu.addSubMenu("自動入力").apply {
            addSubMenu("個体照合：" + individualChecks.label).apply {
                GoIndividualChecks.entries.forEach { preset ->
                    action(preset.label, !controlsLocked && !sequenceRunning) {
                        if (!controlsLocked && !sequenceRunning) {
                            individualChecks = preset
                            placement.edit().putString("individual_checks_v1", preset.name).apply()
                            setInputStatus("個体照合：" + preset.label)
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 34 && !readerCleanupMode) {
                action(if (windowPilot) "個体撮影：従来方式に戻す" else "個体撮影：GO単体を試す",
                    !controlsLocked && !sequenceRunning) {
                    if (!controlsLocked && !sequenceRunning) {
                        windowPilot = !windowPilot
                        placement.edit().putBoolean("individual_window_pilot_v1", windowPilot).apply()
                        setInputStatus(if (windowPilot) "個体撮影：GO単体（検証中）" else "個体撮影：従来方式")
                    }
                }
            }
            action(if (pipGuideVisible) "小窓の配置ガイドを隠す" else "小窓の配置ガイド",
                !controlsLocked || pipGuideVisible) {
                togglePipGuide()
            }
            action(if (continuous) "連続 ON" else "連続 OFF", !controlsLocked) {
                if (!controlsLocked) {
                    stopContinuous()
                    continuous = !continuous
                    placement.edit().putBoolean("continuous_enabled_v1", continuous).apply()
                    refreshInputControls()
                }
            }
            action("再試行", !controlsLocked && retryAction != null) {
                if (!controlsLocked) retryAction?.invoke()
            }
        }
        menu.addSubMenu("整理").apply {
            action("マンキー系統：独立タグ移行を確認", !controlsLocked) {
                if (!controlsLocked) {
                    val dialog = android.app.AlertDialog.Builder(app)
                        .setTitle("prev / subprev の移行確認")
                        .setMessage("以前のマンキー系統のprevタグは、オコリザル用かコノヨザル用か自動判定できません。Pokémon GOで既存個体のタグを手動確認し、コノヨザル用をsubprevへ移行し、subprevタグが存在することを確認してください。未確認なら続行しないでください。\n\nこの操作は既存GOタグの変更を行いません。")
                        .setNegativeButton("まだ確認していない", null)
                        .setPositiveButton("GOで確認・移行済み") { _, _ ->
                            if (placement.edit().putBoolean("mankey_subprev_migrated_v1", true).commit())
                                setInputStatus("独立タグの移行確認を保存しました")
                            else setInputStatus("移行確認を保存できませんでした")
                        }.create()
                    dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                    dialog.show()
                }
            }
            action("確認待ちの保護予約を見る", !controlsLocked) { showPendingKeepTags() }
            action("前回タグを一括解除", !controlsLocked) { startPrevPreparation() }
            action("今回の整理を開始・再開", !controlsLocked) { startAutomationBatch() }
            action("手動で博士送り（sendタグなし）", !controlsLocked) { manualDiscardFromLatestBatch() }
        }
        menu.addSubMenu("診断・履歴").apply {
            action("自動入力の停止ログ") { openAutomationLog() }
            action("自動入力の計測結果") {
                val metrics = GoAutomationMetrics(app)
                val dialog = android.app.AlertDialog.Builder(app).setTitle("自動入力の計測結果")
                    .setMessage(metrics.report()).setPositiveButton("閉じる", null)
                    .setNeutralButton("集計を消去") { _, _ -> metrics.clear() }.create()
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                dialog.show()
            }
            action("読取履歴を削除・復元", !controlsLocked) {
                if (!controlsLocked) com.example.pokemonivreader.ReaderHistoryDialog.show(app)
            }
        }
        menu.action("パネルを閉じる") { closePanel() }
    }

    private fun stopInput() {
        val wasRunning = inputPending || sequenceRunning
        stopContinuous()
        inputPending = false
        saveFlow()
        saveListScroll()
        if (wasRunning) setInputStatus("停止しました。未完了の行から再開できます")
        refreshInputControls()
        GoTextInputAccessibilityService.stopByUser()
    }

    private fun clampPanel(p: WindowManager.LayoutParams) {
        val m = app.resources.displayMetrics
        val margin = min(dp(5), min(m.widthPixels, m.heightPixels) / 4)
        val maxWidth = (m.widthPixels - margin * 2).coerceAtLeast(1)
        val maxHeight = min((m.heightPixels - margin * 2).coerceAtLeast(1), min(dp(640), (m.heightPixels * .8f).toInt()).coerceAtLeast(1))
        p.width = p.width.coerceIn(min(dp(196), maxWidth), maxWidth)
        p.height = p.height.coerceIn(min(dp(220), maxHeight), maxHeight)
        p.x = p.x.coerceIn(margin, (m.widthPixels - p.width - margin).coerceAtLeast(margin))
        p.y = p.y.coerceIn(margin, (m.heightPixels - p.height - margin).coerceAtLeast(margin))
    }
    private fun savePanel(p: WindowManager.LayoutParams) {
        val m = app.resources.displayMetrics
        val maxX = (m.widthPixels - p.width - dp(10)).coerceAtLeast(0)
        val maxY = (m.heightPixels - p.height - dp(10)).coerceAtLeast(0)
        placement.edit()
            .putFloat("panel_width_dp", p.width / m.density)
            .putFloat("panel_height_dp", p.height / m.density)
            .putFloat("panel_x_ratio", if (maxX == 0) 0f else ((p.x - dp(5)).toFloat() / maxX).coerceIn(0f, 1f))
            .putFloat("panel_y_ratio", if (maxY == 0) 0f else ((p.y - dp(5)).toFloat() / maxY).coerceIn(0f, 1f))
            .apply()
    }
    private fun attachPanelGesture(handle: View, root: View, p: WindowManager.LayoutParams, resize: Boolean) {
        handle.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f; var downY = 0f
            var startX = 0; var startY = 0; var startWidth = 0; var startHeight = 0
            var dragged = false
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX; downY = event.rawY
                        startX = p.x; startY = p.y; startWidth = p.width; startHeight = p.height
                        dragged = false; return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX; val dy = event.rawY - downY
                        if (abs(dx) > dp(5) || abs(dy) > dp(5)) dragged = true
                        if (dragged) {
                            // Bottom-left resizing grows toward the free area to the left
                            // when the panel starts against the right edge.
                            p.x = startX + dx.toInt()
                            p.y = if (resize) startY else startY + dy.toInt()
                            if (resize) {
                                p.width = startWidth - dx.toInt()
                                p.height = startHeight + dy.toInt()
                                clampPanel(p)
                                p.x = startX + startWidth - p.width
                                p.y = startY
                            }
                            clampPanel(p)
                            try { manager.updateViewLayout(root, p) } catch (_: Exception) {}
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragged) savePanel(p)
                        else if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                        return true
                    }
                }
                return false
            }
        })
    }
    fun closePanel() {
        recoveryDialog?.dismiss(); recoveryDialog = null
        val wasInputPending = inputPending
        stopContinuous()
        if (wasInputPending) GoTextInputAccessibilityService.cancel()
        inputPending = false
        if (!readerCleanupMode) saveListScroll()
        panel?.let { try { manager.removeView(it) } catch (_: Exception) {} }
        panel = null; panelParams = null; list = null; adapter = null; rows = emptyList()
        inputStatus = null
        confirmAction = null; confirmButton = null; stopButton = null; handoffModeButton = null
        prevPreparationButton = null
        retryAction = null
        previousButton = null; nextButton = null; steps = emptyList(); visibleSteps = emptyList(); itemsById.clear(); itemPositions.clear()
        bubble?.visibility = View.VISIBLE
        SearchOverlayVisibility.setActive(false)
    }
    fun togglePanel() { if (panel == null) openPanel() else closePanel() }

    private fun systemBarInsets(): GoPipPlacementGuide.RectBox {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val insets = manager.maximumWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
                return GoPipPlacementGuide.RectBox(insets.left, insets.top, insets.right, insets.bottom)
            }
        }
        fun dimenPx(name: String): Int = runCatching {
            val id = app.resources.getIdentifier(name, "dimen", "android")
            if (id > 0) app.resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0)
        return GoPipPlacementGuide.RectBox(0, dimenPx("status_bar_height"), 0, dimenPx("navigation_bar_height"))
    }

    internal fun evaluatePipGuide(): GoPipPlacementGuide.Evaluation {
        val m = app.resources.displayMetrics
        val storeTemplates = GoButtonTemplateStore(app)
        val yRatios = buildMap<GoLearningTarget, List<Float>> {
            for (target in GoLearningTarget.entries) {
                if (target.isRegionTarget) continue
                val ratios = storeTemplates.load(target).map { it.yRatio }
                if (ratios.isNotEmpty()) put(target, ratios)
            }
        }
        val dynamic = GoPipPlacementGuide.DynamicInput(
            firstCardNorm = storeTemplates.loadFirstCard(),
            learnedYRatios = yRatios,
        )
        val ime = keyboardBoundsProvider().map {
            GoPipPlacementGuide.RectBox(it.left, it.top, it.right, it.bottom)
        }
        val pips = foreignPipBoundsProvider().map {
            GoPipPlacementGuide.RectBox(it.left, it.top, it.right, it.bottom)
        }
        return GoPipPlacementGuide.evaluate(
            screenWidth = m.widthPixels,
            screenHeight = m.heightPixels,
            density = m.density,
            safeInsets = systemBarInsets(),
            keyboardBounds = ime,
            activePipBounds = pips,
            dynamicInput = dynamic,
        )
    }

    private fun togglePipGuide() {
        if (pipGuideVisible) hidePipGuide() else showPipGuide()
    }

    private fun showPipGuide() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) {
            toast("ガイド表示にはオーバーレイの表示権限が必要です")
            return
        }
        val eval = evaluatePipGuide()
        lastPipGuideEvaluation = eval
        val view = pipGuideView ?: GoPipPlacementGuideView(app)
        view.update(eval)
        if (pipGuideView == null) {
            val type = if (Build.VERSION.SDK_INT >= 26) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            )
            try {
                manager.addView(view, p)
                pipGuideView = view
            } catch (e: Exception) {
                toast("小窓配置ガイドを表示できません: ${e.localizedMessage}")
                return
            }
        }
        setInputStatus(GoPipPlacementGuide.summaryMessage(eval))
    }

    private fun hidePipGuide(notifyStatus: Boolean = true) {
        pipGuideView?.let { view ->
            hiddenLeases.remove(view)
            try { manager.removeView(view) } catch (_: Exception) {}
        }
        pipGuideView = null
        if (notifyStatus) setInputStatus("小窓の配置ガイドを閉じました")
    }

    /** Stop both windows; leave SQLite history and the independent OCR service intact. */
    fun hide() {
        clearForegroundReveal()
        hidePipGuide(notifyStatus = false)
        hideDropTarget()
        closePanel()
        bubble?.let { try { manager.removeView(it) } catch (_: Exception) {} }
        bubble = null
    }
    fun destroy() { hide(); store.close(); instance = null }
    fun onImported(): Boolean {
        clearForegroundReveal()
        val wasInputPending = inputPending
        stopContinuous() // invalidate callbacks before cancellation clears the old GO operation
        if (wasInputPending) GoTextInputAccessibilityService.cancel()
        retryAction = null
        confirmAction = null
        confirmButton?.visibility = View.GONE
        readerCleanupMode = false
        // Newly received session always opens without restoring the previous session scroll.
        if (panel != null) {
            refresh()
            list?.setSelectionFromTop(0, 0)
        } else {
            openPanel()
        }
        return panel != null
    }

    /**
     * When returning from Web selection to Pokémon GO, bind the search overlay reveal to
     * Accessibility's observed full-screen GO window; a launch request and a
     * focused small window are not proof. No fixed sleeps or polling.
     */
    fun showAfterGameForeground(cleanup: Boolean = false, launchGame: () -> Boolean): Boolean {
        val session = store.currentSessionId
        val cleanupItems = if (cleanup) readerCleanupStore.items() else emptyList()
        return runAfterGameForeground(launchGame) {
            if (store.currentSessionId == session) {
                if (!cleanup) onImported()
                else if (readerCleanupStore.items() == cleanupItems) showReaderCleanup()
            }
        }
    }

    fun startAutomationBatchAfterGameForeground(batchId: String, launchGame: () -> Boolean): Boolean {
        val source = com.example.pokemonivreader.ReaderAutomationStore(app)
        val session = store.currentSessionId
        if (batchId.isBlank() || source.batchId != batchId || source.state != "ready") return false
        return runAfterGameForeground(launchGame) {
            if (source.batchId == batchId && source.state == "ready" && store.currentSessionId == session) {
                startAutomationBatch()
            }
        }
    }

    private fun runAfterGameForeground(launchGame: () -> Boolean, action: () -> Unit): Boolean {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) return false
        hide()
        if (!launchGame()) return false
        val generation = continuousGeneration
        return foregroundRevealScheduler {
            if (generation == continuousGeneration) action()
        }
    }
    private fun refresh(reload: Boolean = true) {
        val position = list?.firstVisiblePosition ?: 0
        val top = list?.getChildAt(0)?.top ?: 0
        if (readerCleanupMode) {
            // Reader cleanup has its own cursor and never changes selection history.
            hasSessionItems = false
            rows = emptyList()
            readerCursor.clamp(readerCleanupItems.size)
        } else {
            loadFlow()
            if (reload) {
                val all = store.items(filter = OverlayQueueStore.Filter.ALL)
                hasSessionItems = all.isNotEmpty()
                itemsById.clear(); all.associateByTo(itemsById) { it.id }
                steps = taggedSteps(all)
                if (migratePrevGroupCursor) {
                    val oldRows = steps.withIndex().filter { it.value.prevSources.isEmpty() }
                    val oldPosition = cursor.position
                    val mapped = if (oldPosition == 0) 0
                        else oldRows.getOrNull(oldPosition)?.index ?: steps.size
                    // Never migrate a cursor past the newly inserted reset row.
                    val migrated = if (mapped > 0 && mapped < steps.size &&
                        steps[mapped - 1].prevSources.isNotEmpty() &&
                        !prevGroupDone(mapped - 1, steps[mapped - 1])) mapped - 1 else mapped
                    cursor.moveTo(migrated, steps.size)
                    migratePrevGroupCursor = false
                    saveFlow()
                }
                if (migrateCleanupCursor) {
                    // Legacy cursors counted two commands per species. Keep individual progress,
                    // and restart the cleanup suffix with its new, idempotent workflow.
                    val cleanupStart = steps.indexOfFirst { it.expression != null }.takeIf { it >= 0 } ?: steps.size
                    cursor.moveTo(minOf(cursor.position, cleanupStart), steps.size)
                    migrateCleanupCursor = false
                }
                if (recoverLegacyCleanupRows) {
                    if (cursor.position in 1 until steps.size && steps[cursor.position].item == null &&
                        steps.any { it.item != null }) cursor.moveTo(0, steps.size)
                    recoverLegacyCleanupRows = false
                    saveFlow()
                }
                itemPositions.clear()
                steps.forEachIndexed { index, step -> step.item?.let { itemPositions[it.id] = index } }
                rows = steps.mapNotNull { it.item }
            }
            cursor.clamp(steps.size)
            visibleSteps = steps.subList(cursor.position, steps.size)
        }
        refreshInputControls(notify = false)
        adapter?.notifyDataSetChanged()
        val count = if (readerCleanupMode) readerCleanupItems.size - readerCursor.position else visibleSteps.size
        if (count > 0) list?.setSelectionFromTop(position.coerceAtMost(count - 1), top)
    }
    // Starting a later row advances the cursor before GO responds. Rebase the displayed
    // suffix now, including on rejection or Stop. Otherwise its enabled rows can address
    // positions before the cursor, or the wrong command when the adapter rebinds.
    private fun refreshPendingRows(trackLaterItem: Boolean = false) {
        if (!readerCleanupMode && visibleSteps.size != steps.size - cursor.position) {
            refresh(reload = false)
            selectListHead(trackLaterItem)
        } else refreshInputControls()
    }

    private fun selectListHead(trackRebase: Boolean) {
        val currentList = list ?: return
        val headId = visibleSteps.firstOrNull()?.item?.id
        if (trackRebase && headId != null) {
            pendingScrollRebase = PendingScrollRebase(currentList, store.currentSessionId, cursor.position, headId)
        }
        currentList.setSelectionFromTop(0, 0)
    }

    /** Busy-state changes do not change SQLite rows or the current scroll position. */
    private fun refreshInputControls(notify: Boolean = true) {
        val running = controlsLocked || sequenceRunning
        stopButton?.isEnabled = running
        stopButton?.visibility = if (running) View.VISIBLE else View.GONE
        prevPreparationButton?.visibility = View.GONE
        handoffModeButton?.isEnabled = !controlsLocked
        handoffModeButton?.text = if (manualHandoffs) "手動" else "自動"
        handoffModeButton?.contentDescription = if (manualHandoffs)
            "手動。個体を開いた後は名前保存とタグ付けを自動実行"
        else "工程のつなぎ：自動。名前入力とタグ付けまで続ける"
        previousButton?.visibility = if (showNavigation && !running) View.VISIBLE else View.GONE
        nextButton?.visibility = if (showNavigation && !running) View.VISIBLE else View.GONE
        val position = if (readerCleanupMode) readerCursor.position else cursor.position
        val size = if (readerCleanupMode) readerCleanupItems.size else steps.size
        previousButton?.isEnabled = position > 0 && !controlsLocked
        nextButton?.text = "次へ"
        nextButton?.isEnabled = !inputPending && !sequenceRunning && position < size
        if (notify) adapter?.notifyDataSetChanged()
    }
    private fun requestManualInput(item: OverlayQueueStore.Item, search: Boolean) {
        // Read-only manual search is available for legacy SQLite sessions: it
        // never renames or edits tags. Legacy automated tagging still fails closed.
        if (!search && (!tagPlanSafe() ||
            SelectionTagPolicy.ambiguousMankeySource(item.search, item.targetName))) return
        stopContinuous()
        val generation = continuousGeneration
        val session = store.currentSessionId
        val resumeSavedName = !search && store.pendingManualTag(item.id, session)
        retryAction = { requestGoInput(store.item(item.id, session) ?: item, search) }
        inputPending = true
        setInputStatus(if (search) "検索式を入力中" else "名前を入力中")
        refreshInputControls()
        fun complete(ok: Boolean, message: String) {
            if (generation != continuousGeneration || session != store.currentSessionId) return
            inputPending = false
            if (ok) retryAction = null
            val recorded = if (!ok || search) true else runCatching {
                val saved = OverlayInputProgress.record(store, flow, session, item.id, false, individualChecks) &&
                    OverlayInputProgress.record(store, flow, session, item.id, true, individualChecks)
                if (saved && !resumeSavedName && individualChecks == GoIndividualChecks.STRICT)
                    store.recordKeepTag(item.id)
                saved && store.clearManualCheckpoint(item.id, session)
            }.getOrDefault(false)
            if (ok && !search) store.item(item.id, session)?.let { itemsById[item.id] = it }
            setInputStatus(when {
                !recorded -> "ゲーム操作は完了しましたが、読み取りアプリで記録できませんでした"
                ok && search -> "検索式を入力しました。GOで対象を選んでください"
                !ok && !search && store.pendingManualTag(item.id, session) ->
                    "$message。Pokémon GOで同じ個体の詳細を開き、タグ付けを再開してください"
                else -> message
            })
            refreshInputControls()
            if (!ok) showStopGuidanceIfError(message)
        }
        val manualSearch = if (search) {
            val goLocale = goLocaleProvider()
            val catalog = PokemonCatalog.get(app)
            val normalized = OverlayGoSearch.normalize(item.search)
            val token = normalized.substringBefore('&').trim()
            val query = OverlayGoSearch.namedIndividual(normalized) { number ->
                catalog.goSearchSpeciesName(number, goLocale)
            } ?: if (goLocale == null && OverlayGoSearch.hasNumericSpecies(normalized) &&
                inputRequester === defaultInputRequester && catalog.isKnownGoSearchSpecies(token)
            ) normalized else null
            if (query == null) {
                complete(false, if (goLocale == null && OverlayGoSearch.hasNumericSpecies(normalized))
                    "Pokémon GOの表示言語を確認できないため、図鑑番号からポケモン名へ変換できませんでした"
                else "図鑑番号をポケモン名に変換できないため、検索入力を停止しました")
                return
            }
            query
        } else null
        val finished = onceWhileCurrent({ generation == continuousGeneration && session == store.currentSessionId }, ::complete)
        // Once the GO editor/list is handed back, the user can apply a tag without a callback.
        if (item.nickname.isNotBlank() && !keepTagReserver(item.id, session)) {
            finished(false, "保護予約を保存できなかったため、手動操作への引き渡しを見送りました")
            return
        }
        val accepted = when {
            !search -> individualRequester(item, GoTextInputAccessibilityService.Target.NICKNAME, finished)
            inputRequester === defaultInputRequester ->
                GoTextInputAccessibilityService.requestManualIndividualSearch(manualSearch!!, windowPilot, finished)
            else -> inputRequester(GoTextInputAccessibilityService.Target.SEARCH, manualSearch!!, finished)
        }
        if (!accepted) finished(false, "自動入力にはAndroidのユーザー補助「厳選テキスト入力」の有効化が必要です")
    }

    /** A check records a verified detail screen or saved name plus return to the list. */
    private fun requestGoInput(item: OverlayQueueStore.Item, search: Boolean, directlyStarted: Boolean = true) {
        if (controlsLocked) return
        val session = store.currentSessionId
        if (readerCleanupMode || session != flowSession || (itemPositions[item.id] ?: -1) < cursor.position ||
            store.item(item.id, session) == null) {
            retryAction = null
            stopContinuous()
            refresh()
            setInputStatus("検索一覧が変わりました。表示中の対象を選んでください")
            return
        }
        if (directlyStarted) stopContinuous()
        // Do not reinterpret "検索 自動入力" as an evolution-family prev reset.
        // This guard also applies when individualRequester is replaced in tests.
        if (search && !GoSearchIntent.isIndividualQuery(item.search)) {
            stopContinuous()
            setInputStatus("個体検索には個体用の検索式を指定してください。prev / subprev解除は別の専用工程です")
            return
        }
        if (manualHandoffs && search) {
            requestManualInput(item, search) // No tag writes, including in old sessions.
            return
        }
        if (!tagPlanSafe()) return
        val conflicts = searchConflicts(store.items(id = session, filter = OverlayQueueStore.Filter.ALL))
        val collision = item.id in conflicts.ids
        if (collision && (item.id !in conflicts.canAppraise || individualChecks == GoIndividualChecks.NONE ||
                manualHandoffs || (directlyStarted && !search))) {
            stopContinuous()
            setInputStatus(if (item.id in conflicts.canAppraise)
                "同じ検索条件です。「ゆるめ」または「厳しめ」の検索 自動入力から個体値を照合してください"
            else "同じ検索条件で個体値が同じか不明のため、この個体の名前・タグを保留しました")
            return
        }
        if (SelectionTagPolicy.ambiguousMankeySource(item.search, item.targetName)) {
            setInputStatus("マンキー系統の進化先が不明のため処理を停止しました")
            return
        }
        // Missing prev preparation does not block individual search/rename.
        // These entrypoints never perform a reset; any leftover old prev tags
        // remain protected by !#prev / !#subprev in downstream cleanup.
        // The name button means the user opened this individual, even in Auto mode.
        // A continuation created by an automatic search must still find its own individual.
        if (manualHandoffs || (directlyStarted && !search)) {
            requestManualInput(item, search)
            return
        }
        val rebaseLaterItem = continuous && !sequenceRunning &&
            visibleSteps.firstOrNull { it.item != null }?.item?.id?.let { it != item.id } == true
        if (continuous && !sequenceRunning) {
            // Start the individual sequence at the selected item. Never dispatch
            // a prev-reset command from the per-Pokémon search button.
            sequenceRunning = true
            cursor.moveTo(itemPositions.getValue(item.id), steps.size)
        }
        val target = GoTextInputAccessibilityService.Target.SEARCH
        val runGeneration = continuousGeneration
        inputPending = true
        retryAction = { requestGoInput(store.item(item.id, session) ?: item, search, directlyStarted) }
        setInputStatus("Pokémon GOで個体を検索中")
        refreshPendingRows(trackLaterItem = rebaseLaterItem)
        var delivered = false
        val accepted = individualRequester(if (collision) item.copy(requireUniqueIvMatch = true) else item, target) { ok, message ->
            if (delivered || runGeneration != continuousGeneration) return@individualRequester
            delivered = true
            inputPending = false
            confirmAction = null; confirmButton?.visibility = View.GONE
            var recorded = false
            if (session == store.currentSessionId) {
                if (ok) try {
                    recorded = OverlayInputProgress.record(store, flow, session, item.id, search, individualChecks)
                    if (recorded && search && item.nickname.isNotBlank())
                        recorded = OverlayInputProgress.record(store, flow, session, item.id, false, individualChecks)
                    if (recorded && item.nickname.isNotBlank() && individualChecks == GoIndividualChecks.STRICT)
                        store.recordKeepTag(item.id)
                    val updated = store.item(item.id, session)
                    if (updated != null) itemsById[item.id] = updated
                    val complete = updated != null && store.workflowCompleted(item.id, true) &&
                        (updated.nickname.isBlank() || store.workflowCompleted(item.id, false))
                    if (complete && (continuous || visibleSteps.firstOrNull()?.item?.id == item.id))
                        cursor.moveTo(itemPositions.getValue(item.id) + 1, steps.size)
                    saveFlow()
                } catch (e: Exception) { recorded = false }
                setInputStatus(if (ok && !recorded) "ゲーム操作は成功しましたが記録できませんでした。画面を確認してください" else message)
            }
            if (ok && !recorded) GoAutomationMetrics(app).recordStop(target.name, "RECORD", "reason_other", detail = "progress_write_failed")
            if (!ok || !recorded || session != store.currentSessionId) stopContinuous()
            if (session != store.currentSessionId) refresh()
            else if (ok && recorded && continuous && runGeneration == continuousGeneration) continueWithNextStep(session)
            else if (ok) refresh(reload = false) else {
                saveFlow()
                saveListScroll()
                refreshInputControls()
                showStopGuidanceIfError(message)
            }
        }
        if (!accepted) {
            GoAutomationMetrics(app).recordStop(target.name, "SERVICE", "reason_input", detail = "service_unavailable")
            inputPending = false
            stopContinuous()
            refreshInputControls()
            setInputStatus("自動入力にはAndroidのユーザー補助「厳選テキスト入力」の有効化が必要です")
        }
    }
    /** Advance from verified individuals to the final cleanup section. */
    private fun continueWithNextStep(session: Long) {
        val conflicts = searchConflicts(itemsById.values)
        while(cursor.position<steps.size) {
            val index=cursor.position
            val step=steps[index]
            val item=step.item?.let{itemsById[it.id]}
            if(item!=null && store.workflowCompleted(item.id,true) &&
                (item.nickname.isBlank() || store.workflowCompleted(item.id,false))) {
                cursor.next(steps.size);continue
            }
            if (item != null && item.id in conflicts.ids &&
                (item.id !in conflicts.canAppraise || individualChecks == GoIndividualChecks.NONE)) {
                cursor.next(steps.size)
                continue
            }
            if (step.prevSources.isNotEmpty()) {
                if (!tagPlanSafe()) return
                if (prevGroupDone(index, step)) { cursor.next(steps.size); continue }
                if (prevSequenceAuthorized && !resetTouchesConflict(step, conflicts) &&
                    !groupAlreadyTagged(step, itemsById.values, olderPendingKeepTags(session)) &&
                    (placement.getBoolean("mankey_subprev_migrated_v1", false) ||
                        !SelectionTagPolicy.isIndependentTarget(step.target)) &&
                    verifiedPrevQueries(step.prevSources, SelectionTagPolicy.tagForTarget(step.target)) != null) {
                    // Only an explicit prev workflow may dispatch another reset.
                    saveFlow(); refresh(reload = false)
                    val generation = continuousGeneration
                    panel?.post {
                        if (sequenceRunning && prevSequenceAuthorized &&
                            generation == continuousGeneration && session == store.currentSessionId)
                            startPrevGroup(index, directlyStarted = false)
                    }
                    return
                }
                // Individual search intentionally skips incomplete resets rather than
                // stopping the user's entire sequence. It never marks reset as done.
                cursor.next(steps.size)
                saveFlow()
                continue
            }
            if(item==null && step.expression==null) {cursor.next(steps.size);continue}
            saveFlow();refresh(reload=false)
            val generation=continuousGeneration
            panel?.post {
                if(continuous && sequenceRunning && generation==continuousGeneration && !inputPending && session==store.currentSessionId) {
                    if (item != null) requestGoInput(item, !store.workflowCompleted(item.id, true), directlyStarted = false)
                    else requestCommand(step,index)
                }
            }
            return
        }
        stopContinuous();saveFlow();refresh(reload=false)
        val incompletePrev = steps.withIndex().count { (index, step) ->
            step.prevSources.isNotEmpty() && !prevGroupDone(index, step)
        }
        setInputStatus(buildString {
            append("連続処理が終了しました")
            if (incompletePrev > 0) append("。未解除のprev / subprevが${incompletePrev}グループ残っています")
        })
    }
    private fun requestCommand(step: OverlayQueuePresentation.Step, index: Int) {
        if (controlsLocked || readerCleanupMode || steps.getOrNull(index) != step) return
        val expression = step.expression ?: return
        val session = store.currentSessionId
        if (manualHandoffs) {
            inputCleanup(manualCleanupExpression(expression))
            return
        }
        val metrics = GoAutomationMetrics(app)
        if (!tagPlanSafe()) {
            metrics.recordCleanupPreSearch("OVERLAY_CLEANUP", "cleanup_tag_plan_unavailable")
            return
        }
        val progress = overlayCleanupProgress()
        val previousHold = steps.indexOfFirst { progress.isHeld(it.cleanupProgressKey) }
        val important = store.items(id = session, filter = OverlayQueueStore.Filter.ALL).filter { it.nickname.isNotBlank() }
        val pendingCollisions = searchConflicts(important).rows.filterNot { store.keepTagCompleted(it.id) }
        val blockedKeepIds = mutableSetOf<Long>()
        var unresolvedSpecies = 0
        var nextIndex = if (previousHold < 0) index else minOf(index, previousHold)
        sequenceRunning = true
        val generation = continuousGeneration
        val batchId = "overlay-$session-$generation"
        fun current() = generation == continuousGeneration && session == store.currentSessionId && panel != null
        fun stop(message: String) {
            stopContinuous()
            saveFlow()
            saveListScroll()
            setInputStatus(message)
            refreshInputControls()
        }
        fun next() {
            if (!current()) return
            while (nextIndex < steps.size) {
                val at = nextIndex++
                val row = steps[at]
                val key = row.cleanupProgressKey ?: continue
                if (progress.isComplete(key)) continue
                val liveQuery = row.automaticCleanup?.let { cleanupSourceScope(it).automatic }
                val blockedBy = if (liveQuery == null) emptyList() else important.filter {
                    !store.keepTagCompleted(it.id) && cleanupOverlapsImportant(liveQuery, it, allowSupplement = true)
                }
                if (blockedBy.isNotEmpty()) {
                    blockedBy.mapTo(blockedKeepIds) { it.id }
                    metrics.recordCleanupPreSearch("OVERLAY_CLEANUP", "cleanup_keeps_unverified")
                    if (!progress.hold(key)) {
                        stop("整理の保留を保存できませんでした")
                        return
                    }
                    continue
                }
                val batch = cleanupBatch(liveQuery, batchId, GoSendWorkflow.Mode.OVERLAY_CLEANUP)
                if (batch == null) {
                    if (liveQuery == null) unresolvedSpecies++
                    metrics.recordCleanupPreSearch("OVERLAY_CLEANUP", "cleanup_protection_unavailable")
                    if (!progress.hold(key)) {
                        stop("整理の保留を保存できませんでした")
                        return
                    }
                    continue
                }
                val moved = cursor.position != at
                cursor.moveTo(at, steps.size)
                saveFlow()
                inputPending = true
                setInputStatus("整理対象のお気に入りとsendを確認中")
                if (moved) refresh(reload = false) else refreshInputControls()
                val complete = onceWhileCurrent(::current) { ok, message ->
                    if (!ok) stop(message)
                    else if (!progress.complete(key)) stop("整理の進捗を保存できませんでした")
                    else panel?.post { next() }
                }
                if (!cleanupRequester(batch, { id -> id == batchId && current() }, complete)) {
                    val message = "ユーザー補助を有効にして、このコマンドから再開してください"
                    metrics.recordCleanupPreSearch("OVERLAY_CLEANUP", "service_unavailable")
                    complete(false, message)
                    showCleanupRecovery(message, "", GoLearningTarget.SEARCH)
                }
                return
            }
            retryAction = null
            stopContinuous()
            val held = steps.indices.filter { progress.isHeld(steps[it].cleanupProgressKey) }
            // The hold message asks the user to resume the individual search. A cleanup
            // cursor hides all those rows, even though their queries are still in SQLite.
            val firstPending = (pendingCollisions.asSequence().map { it.id } + blockedKeepIds.asSequence())
                .mapNotNull(itemPositions::get).minOrNull()
            // Only finishOnSendResults may commit the end cursor on a verified landing.
            // Keep the last cleanup row usable if opening #send fails or is stopped.
            (firstPending ?: held.firstOrNull())?.let { pending ->
                cursor.moveTo(pending, steps.size)
                saveFlow()
            }
            if (blockedKeepIds.isNotEmpty()) {
                refresh(reload = false)
                if (firstPending != null) selectListHead(trackRebase = true)
                setInputStatus("保護未確認の重要個体${blockedKeepIds.size}件に重なる整理を保留しました。" +
                    "該当する個体の「検索 自動入力」で名前と保護タグを確認してから整理を再開できます。")
            } else if (pendingCollisions.isNotEmpty()) {
                refresh(reload = false)
                setInputStatus("同じ検索条件の個体${pendingCollisions.size}件と整理${held.size}件を保留しました")
            } else if (held.isNotEmpty()) {
                refresh(reload = false)
                setInputStatus(heldCleanupMessage(held.size, unresolvedSpecies))
            } else finishOnSendResults(session, "自動整理とsendタグ・お気に入りの確認が完了しました")
        }
        retryAction = { requestCommand(step, index) }
        next()
    }
    private fun inputCleanup(value: String) {
        if (controlsLocked) return
        stopContinuous()
        val generation = continuousGeneration
        val session = store.currentSessionId
        inputPending = true
        setInputStatus("整理用の検索式を入力中")
        refreshInputControls()
        val completed = onceWhileCurrent({
            generation == continuousGeneration && session == store.currentSessionId && panel != null
        }) { _, message ->
            inputPending = false
            refreshInputControls()
            setInputStatus(message)
        }
        val accepted = if (inputRequester === defaultInputRequester)
            GoTextInputAccessibilityService.requestCleanupSearch(value, completed)
        else inputRequester(GoTextInputAccessibilityService.Target.SEARCH, value, completed)
        if (!accepted) {
            GoAutomationMetrics(app).recordCleanupPreSearch("CLEANUP_MANUAL", "service_unavailable")
            completed(false, "Androidのユーザー補助「厳選テキスト入力」を有効にしてください")
        }
    }
    private data class CleanupHolder(val title: TextView, val action: Button, val manual: Button)
    private data class ReaderCleanupHolder(
        val title: TextView, val preview: TextView, val input: Button, val copy: Button
    )
    private data class Holder(
        val heading: TextView, val title: TextView, val preview: TextView, val inputSearch: Button, val inputNick: Button
    )
    private inner class QueueAdapter : BaseAdapter() {
        // ListView may still deliver a click from a previously bound view after a
        // navigation or re-import. Never reinterpret the old row as the new target.
        private fun currentRow(position: Int, step: OverlayQueuePresentation.Step, session: Long): Boolean {
            if (controlsLocked) return false
            if (adapter === this && !readerCleanupMode && session == store.currentSessionId &&
                steps.getOrNull(cursor.position + position) === step) return true
            if (panel != null) {
                refresh()
                setInputStatus("検索一覧が変わりました。表示中の対象を選んでください")
            }
            return false
        }

        override fun getCount() = if (readerCleanupMode) readerCleanupItems.size - readerCursor.position else visibleSteps.size
        override fun getItem(position: Int): Any =
            if (readerCleanupMode) readerCleanupItems[position + readerCursor.position] else visibleSteps[position]
        override fun getItemId(position: Int): Long =
            if (readerCleanupMode) -1_000_000L - position - readerCursor.position
            else visibleSteps[position].item?.id ?: -(position + cursor.position + 1L)
        override fun getViewTypeCount() = 3
        override fun getItemViewType(position: Int) =
            if (readerCleanupMode) 2 else if (visibleSteps[position].item != null) 0 else 1
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            if (readerCleanupMode) return readerCleanupView(position, convertView)
            if (visibleSteps[position].item == null) return cleanupView(position, convertView)
            val root = (convertView as? LinearLayout)?.takeIf { it.tag is Holder } ?: LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), 0, dp(5))
                val heading = label("", 13f); addView(heading, LinearLayout.LayoutParams(-1, -2))
                val title = label("", 13f); addView(title, LinearLayout.LayoutParams(-1, -2))
                val preview = label("", 11f).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(Color.rgb(200, 221, 207))
                }
                addView(preview, LinearLayout.LayoutParams(-1, -2))
                val inputButtons = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
                val inputSearch = button("検索 自動入力") {}
                val inputNick = button("名前 自動入力") {}
                inputButtons.addView(inputSearch, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(3) })
                inputButtons.addView(inputNick, LinearLayout.LayoutParams(0, dp(36), 1f))
                addView(inputButtons)
                tag = Holder(heading, title, preview, inputSearch, inputNick)
            }
            val h = root.tag as Holder; val step = visibleSteps[position]; val item = itemsById[step.item!!.id] ?: requireNotNull(step.item)
            h.heading.text = step.target
            h.heading.visibility = if (position == 0 || visibleSteps[position - 1].target != step.target) View.VISIBLE else View.GONE
            val cp = Regex("(?:^|&)cp([0-9]+)(?:&|$)", RegexOption.IGNORE_CASE).find(item.search)?.groupValues?.get(1)
            h.title.text = if (item.nickname.isBlank()) "低スコア検索式 ${item.sequence}"
                else "${item.ivs ?: OverlayPairParser.legacyIvLabel(item.search)}${cp?.let { "  CP$it" } ?: ""}"
            h.preview.text = item.search
            h.inputNick.visibility = if (item.nickname.isBlank()) View.GONE else View.VISIBLE
            h.title.contentDescription = "${item.speciesLabel} ${h.title.text}"
            val session = flowSession
            for ((b, isSearch) in listOf(h.inputSearch to true, h.inputNick to false)) {
                val done = store.workflowCompleted(item.id, isSearch)
                val tagPending = !isSearch && store.pendingManualTag(item.id, session)
                val resumeTag = manualHandoffs && tagPending
                b.text = if (resumeTag) "タグ付けを再開" else
                    (if (done) "✓ " else "") + if (isSearch) "検索 自動入力" else "名前 自動入力"
                b.isEnabled = !controlsLocked
                b.background = background(if (done) Color.rgb(91, 115, 99) else Color.rgb(79, 96, 88))
                b.contentDescription = when {
                    resumeTag -> "タグ付けを再開。Pokémon GOで同じ個体の詳細を開いてからタップ。長押しで再開を解除"
                    tagPending -> "${b.text}。タップで開始、長押しでタグ付けの再開を解除"
                    else -> "${b.text}。タップで開始、長押しでチェック解除"
                }
                b.setOnClickListener { if (currentRow(position, step, session)) requestGoInput(item, isSearch) }
                b.setOnLongClickListener {
                    if (currentRow(position, step, session)) {
                        if (tagPending) {
                            val cleared = store.clearManualCheckpoint(item.id, session)
                            setInputStatus(if (cleared) "タグ付けの再開を解除しました" else "タグ付けの再開を解除できませんでした")
                            refreshInputControls()
                        } else if (done) {
                            store.setCopied(item.id, isSearch, false)
                            store.setWorkflowVerified(item.id, isSearch, false)
                            flow.markReview(item.id, isSearch, false)
                            store.item(item.id)?.let { itemsById[item.id] = it }
                            saveFlow(); refresh(reload = false)
                        }
                    }
                    true
                }
            }
            return root
        }
        private fun readerCleanupView(position: Int, recycled: View?): View {
            val root = (recycled as? LinearLayout)
                ?.takeIf { it.tag is ReaderCleanupHolder }
                ?: LinearLayout(app).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(4), 0, dp(6))
                    val heading = label("", 12f)
                    val preview = label("", 11f).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(Color.rgb(200, 221, 207))
                    }
                    addView(heading, LinearLayout.LayoutParams(-1, -2))
                    addView(preview, LinearLayout.LayoutParams(-1, -2))
                    val controls = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
                    val input = button("検索 自動入力") {}
                    val copy = button("コピー") {}
                    controls.addView(input, LinearLayout.LayoutParams(0, dp(36), 1f)
                        .apply { marginEnd = dp(4) })
                    controls.addView(copy, LinearLayout.LayoutParams(dp(66), dp(36)))
                    addView(controls)
                    tag = ReaderCleanupHolder(heading, preview, input, copy)
                }
            val holder = root.tag as ReaderCleanupHolder
            val actualPosition = position + readerCursor.position
            val item = readerCleanupItems[actualPosition]
            val review = item.confidence == "unranked_review"
            holder.title.text = "非厳選 ${actualPosition + 1} / ${readerCleanupItems.size}" +
                if (review) " · 未評価・要確認（削除禁止）" else " · 評価済み"
            holder.preview.text = item.search
            holder.input.isEnabled = !controlsLocked
            holder.copy.isEnabled = !controlsLocked
            holder.input.contentDescription = "非厳選検索式 ${actualPosition + 1} をGO検索欄に入力"
            holder.copy.contentDescription = "非厳選検索式 ${actualPosition + 1} をコピー"
            holder.input.setOnClickListener { inputCleanup(item.search) }
            holder.copy.setOnClickListener {
                try {
                    com.example.pokemonivreader.ClipboardCopy.write(app, "非厳選検索式", item.search)
                    if (review) toast("要確認候補。博士送りはしないでください")
                } catch (_: Exception) {
                    toast("検索式をコピーできませんでした")
                }
            }
            return root
        }
        private fun cleanupView(position: Int, recycled: View?): View {
            val root = (recycled as? LinearLayout)?.takeIf { it.tag is CleanupHolder } ?: LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6))
                val title = label("", 12f); addView(title)
                val action = button("") {}.apply { maxLines = 3; minimumHeight = dp(44) }
                addView(action, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                val manual = button("手動で博士送り（sendなし）") {}
                addView(manual, LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(4) })
                tag = CleanupHolder(title, action, manual)
            }
            val h = root.tag as CleanupHolder
            val step = visibleSteps[position]
            val session = flowSession
            val heading = if (position == 0 || visibleSteps[position - 1].target != step.target) step.target + "\n" else ""
            if (step.prevSources.isNotEmpty()) {
                val i = cursor.position + position
                val names = step.prevSources.map { it.substringBefore('&') }.distinct().joinToString("・")
                val tagName = SelectionTagPolicy.tagForTarget(step.target)
                h.title.text = heading + "重要個体の検索前に$tagName を解除"
                h.action.visibility = View.VISIBLE
                h.action.text = (if (prevGroupDone(i, step)) "✓ " else "") + "${tagName}解除 · $names"
                h.action.contentDescription = "${step.target}の前回タグを安全に解除"
                h.action.setOnClickListener {
                    if (currentRow(position, step, session)) startPrevGroup(i, directlyStarted = true)
                }
                h.manual.visibility = View.GONE
            } else {
                val expression = step.expression
                val manualQuery = expression?.let { manualCleanupExpression(it) }
                val transferQuery = manualQuery?.let { SelectionTagPolicy.cleanupSearchWithGuards(it, listOf("!favorite", "!#send")) }
                val display = (if (manualHandoffs) manualQuery else step.automaticCleanup) ?: expression.orEmpty()
                val cleanupNote = "整理用 · prev / subprev / curr / tallest / remote trade / pending を保護"
                h.title.text = heading + OverlayQueuePresentation.annotation(step, itemsById)
                    .takeIf { it.isNotBlank() }?.let { "$it\n" }.orEmpty() +
                    cleanupNote
                h.action.visibility = if (expression == null) View.GONE else View.VISIBLE
                h.action.text = (if (manualHandoffs) "検索入力 · " else "自動整理 · ") + display
                h.action.contentDescription = "$display の整理"
                h.action.setOnClickListener {
                    if (!currentRow(position, step, session)) return@setOnClickListener
                    if (manualHandoffs) manualQuery?.let(::inputCleanup)
                    else requestCommand(step, cursor.position + position)
                }
                h.manual.visibility = if (expression == null) View.GONE else View.VISIBLE
                h.manual.text = "手動で博士送り（sendタグなし）"
                h.manual.contentDescription = "$display を検索して手動で博士送り。タグは付与しない"
                h.manual.setOnClickListener {
                    if (currentRow(position, step, session)) transferQuery?.let(::inputCleanup)
                }
            }
            h.action.isEnabled = !controlsLocked
            h.manual.isEnabled = !controlsLocked
            return root
        }
    }
}


