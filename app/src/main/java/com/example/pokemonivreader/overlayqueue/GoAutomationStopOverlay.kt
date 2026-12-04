package com.example.pokemonivreader.overlayqueue

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.pokemonivreader.ReaderActionHelp
import com.example.pokemonivreader.readerStatusLabel

/**
 * Separates the touchable Stop control from the touch-passthrough CP/status window
 * so GO targets behind the status panel receive taps unobstructed while Stop stays reachable.
 */
internal class GoAutomationStopOverlay(private val context: Context, private val stop: () -> Unit) {
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    internal var actionView: GoStopActionView? = null
        private set
    internal var statusView: GoStopStatusView? = null
        private set
    private var actionParams: WindowManager.LayoutParams? = null
    private var statusParams: WindowManager.LayoutParams? = null
    private val content = GoStopPopupContent()

    private fun dp(value: Int) = (context.resources.displayMetrics.density * value + .5f).toInt()

    fun showIndividual(search: String): Boolean {
        content.beginIndividual(search)
        if (actionView != null && statusView != null) {
            renderAndSync()
            return true
        }
        return show()
    }

    /** Bounds of the actually touchable Stop action window only (never includes passthrough status). */
    fun touchableBounds(): Rect? = screenBoundsOf(actionView, actionParams)

    /** Bounds that contain our rendered overlay text (used only to mask display screenshots from OCR). */
    fun captureMaskRects(): List<Rect> {
        if (!content.isIndividual) return emptyList()
        return listOfNotNull(screenBoundsOf(actionView, actionParams), screenBoundsOf(statusView, statusParams))
    }

    /**
     * Moves ONLY the touchable action button if it overlaps [target].
     * Returns null if overlap cannot be safely avoided, false if no move needed, true if moved.
     */
    fun avoidTapOverlap(target: Rect, blockedRegions: List<Rect> = emptyList()): Boolean? {
        val controls = actionView ?: return false
        val params = actionParams ?: return false
        val current = screenBoundsOf(controls, params) ?: return false
        if (!Rect.intersects(current, target)) return false
        val metrics = context.resources.displayMetrics
        val nextOrigin = GoStopOverlayPlacement.chooseNonOverlappingActionOrigin(
            currentRect = current,
            buttonWidth = controls.width.coerceAtLeast(1),
            buttonHeight = controls.height.coerceAtLeast(1),
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            defaultX = dp(10),
            defaultY = dp(28),
            marginPx = dp(10),
            avoidTargets = listOf(target),
            blockedRegions = blockedRegions,
        ) ?: return null
        if (nextOrigin.first == params.x && nextOrigin.second == params.y) {
            return if (Rect.intersects(current, target)) null else false
        }
        params.x = nextOrigin.first
        params.y = nextOrigin.second
        runCatching { manager.updateViewLayout(controls, params) }
        syncStatusPosition()
        return true
    }

    fun show(): Boolean {
        if (actionView != null && statusView != null) return true
        removeWindows()
        val x = dp(10)
        val y = dp(28)
        val controls = GoStopActionView(context, stop).apply {
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncStatusPosition() }
        }
        val status = GoStopStatusView(context).apply {
            render(content)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncStatusPosition() }
        }
        val aParams = GoStopOverlayPlacement.touchableLayoutParams(
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            x,
            y,
        )
        val sParams = GoStopOverlayPlacement.passthroughLayoutParams(
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            x,
            y + dp(52),
        )
        val addedAction = runCatching { manager.addView(controls, aParams); true }.getOrDefault(false)
        if (!addedAction) return false
        val addedStatus = runCatching { manager.addView(status, sParams); true }.getOrDefault(false)
        if (!addedStatus) {
            runCatching { manager.removeViewImmediate(controls) }
            return false
        }
        actionView = controls
        statusView = status
        actionParams = aParams
        statusParams = sParams
        syncStatusPosition()
        return true
    }

    fun update(status: String) {
        content.update(status)
        renderAndSync()
    }

    private fun renderAndSync() {
        statusView?.render(content)
        syncStatusPosition()
    }

    private fun syncStatusPosition() {
        val controls = actionView ?: return
        val status = statusView ?: return
        val aParams = actionParams ?: return
        val sParams = statusParams ?: return
        if (!status.isAttachedToWindow || status.visibility != View.VISIBLE) return
        val anchor = screenBoundsOf(controls, aParams) ?: Rect(
            aParams.x,
            aParams.y,
            aParams.x + controls.measuredWidth.coerceAtLeast(dp(64)),
            aParams.y + controls.measuredHeight.coerceAtLeast(dp(48)),
        )
        val metrics = context.resources.displayMetrics
        val statusW = (status.width.takeIf { it > 0 } ?: status.measuredWidth).coerceAtLeast(1)
        val statusH = (status.height.takeIf { it > 0 } ?: status.measuredHeight).coerceAtLeast(1)
        val (nx, ny) = GoStopOverlayPlacement.statusOffsetBelowOrAbove(
            anchorRect = anchor,
            statusWidth = statusW,
            statusHeight = statusH,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            gapPx = dp(4),
            marginPx = dp(8),
        )
        if (sParams.x != nx || sParams.y != ny) {
            sParams.x = nx
            sParams.y = ny
            runCatching { manager.updateViewLayout(status, sParams) }
        }
    }

    private fun screenBoundsOf(v: View?, params: WindowManager.LayoutParams?): Rect? {
        if (v == null || !v.isShown || v.width <= 0 || v.height <= 0) return null
        if (params != null && params.gravity == (Gravity.TOP or Gravity.START)) {
            return Rect(params.x, params.y, params.x + v.width, params.y + v.height)
        }
        val location = IntArray(2)
        v.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + v.width, location[1] + v.height)
    }

    private fun removeWindows() {
        actionView?.let { runCatching { manager.removeViewImmediate(it) } }
        statusView?.let { runCatching { manager.removeViewImmediate(it) } }
        actionView = null
        statusView = null
        actionParams = null
        statusParams = null
    }

    fun close() {
        removeWindows()
        content.clear()
    }
}

/** Presentation only. This value is never passed to the recognizer or workflow. */
internal class GoStopPopupContent {
    private var targetCp: Int? = null
    var status = ""
        private set
    var isIndividual = false
        private set
    val hasTargetCp: Boolean get() = targetCp != null

    fun beginIndividual(search: String) {
        isIndividual = true
        targetCp = GoWorkflowPolicy.expectedCp(OverlayGoSearch.normalize(search))
        status = ""
    }

    fun update(message: String) { status = message.trim() }

    fun clear() {
        isIndividual = false
        targetCp = null
        status = ""
    }

    fun targetLabel(): String? = targetCp?.let { "処理対象 CP $it" }
    fun prefix(): String = targetLabel()?.let { "⏹ 停止 | $it" } ?: "⏹ 停止"

    fun text(): String = if (status.isBlank()) prefix() else "${prefix()} | $status"
}

private fun createStopButton(context: Context, help: ReaderActionHelp, stop: () -> Unit): Button {
    fun dp(value: Int) = (context.resources.displayMetrics.density * value).toInt()
    return Button(context).apply {
        text = "⏹ 停止"
        textSize = 12f
        minHeight = dp(44)
        minimumHeight = dp(44)
        minWidth = dp(56)
        minimumWidth = dp(56)
        isAllCaps = false
        stateListAnimator = null
        elevation = 0f
        setTextColor(Color.WHITE)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = GradientDrawable().apply {
            setColor(Color.rgb(168, 42, 42))
            cornerRadius = dp(18).toFloat()
        }
        contentDescription = "自動操作を停止"
        setOnClickListener { stop() }
        help.attachLongPress(this, "自動操作・自動入力を安全に停止します。")
    }
}

private fun createCpLabel(context: Context): TextView {
    fun dp(value: Int) = (context.resources.displayMetrics.density * value).toInt()
    return TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 12f
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
        setPadding(dp(8), 0, dp(8), dp(3))
    }
}

/** Separate touchable action window containing only the Stop button. */
internal class GoStopActionView(context: Context, stop: () -> Unit) : LinearLayout(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private val help = ReaderActionHelp(context)

    internal val stopButton = createStopButton(context, help, stop)

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.argb(232, 46, 79, 64))
            cornerRadius = dp(20).toFloat()
        }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(stopButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = help.dismiss()
        })
    }
}

/** Separate FLAG_NOT_TOUCHABLE display window for target CP and status text. */
internal class GoStopStatusView(context: Context) : LinearLayout(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    internal val cpLabel = createCpLabel(context)
    internal val statusLabel = readerStatusLabel(context).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.argb(228, 36, 58, 48))
            cornerRadius = dp(14).toFloat()
        }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(cpLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(statusLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resources.displayMetrics.widthPixels
        val maxWidth = (width * .56f).toInt().coerceAtLeast(dp(140)).coerceAtMost(width)
        val constrained = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) maxWidth
            else minOf(maxWidth, MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(MeasureSpec.makeMeasureSpec(constrained, MeasureSpec.AT_MOST), heightMeasureSpec)
    }

    fun render(content: GoStopPopupContent) {
        val cp = content.targetLabel()
        cpLabel.text = cp.orEmpty()
        cpLabel.visibility = if (cp == null) View.GONE else View.VISIBLE
        val status = content.status
        if (statusLabel.text.toString() != status) statusLabel.text = status
        statusLabel.visibility = if (status.isBlank()) View.GONE else View.VISIBLE
        visibility = if (cp == null && status.isBlank()) View.GONE else View.VISIBLE
    }
}

/** Combined stop view preserved for narrow/large-font layout unit assertions. */
internal class GoIndividualStopView(context: Context, stop: () -> Unit) : LinearLayout(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private val help = ReaderActionHelp(context)

    internal val stopButton = createStopButton(context, help, stop)
    internal val cpLabel = createCpLabel(context)
    internal val statusLabel = readerStatusLabel(context).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.argb(232, 46, 79, 64))
            cornerRadius = dp(14).toFloat()
        }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(stopButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(cpLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(statusLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = help.dismiss()
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Keep the stop overlay within its existing horizontal footprint over GO.
        val width = resources.displayMetrics.widthPixels
        val maxWidth = (width * .56f).toInt().coerceAtLeast(dp(140)).coerceAtMost(width)
        val constrained = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) maxWidth
            else minOf(maxWidth, MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(MeasureSpec.makeMeasureSpec(constrained, MeasureSpec.AT_MOST), heightMeasureSpec)
    }

    fun render(content: GoStopPopupContent) {
        val cp = content.targetLabel()
        cpLabel.text = cp.orEmpty()
        cpLabel.visibility = if (cp == null) View.GONE else View.VISIBLE
        val status = content.status
        if (statusLabel.text.toString() != status) statusLabel.text = status
        statusLabel.visibility = if (status.isBlank()) View.GONE else View.VISIBLE
    }
}

/** Shared WindowManager layout params and overlap-avoidance geometry for Stop vs Status windows. */
internal object GoStopOverlayPlacement {
    fun touchableLayoutParams(type: Int, x: Int, y: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }

    fun passthroughLayoutParams(
        type: Int,
        x: Int,
        y: Int,
        maxObscuringOpacity: Float? = null,
    ): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            // On Android 12+ (API 31+), non-accessibility TYPE_APPLICATION_OVERLAY passthrough windows
            // must stay below maximumObscuringOpacityForTouch so underlying touches are never rejected.
            if (type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && maxObscuringOpacity != null) {
                alpha = (maxObscuringOpacity - 0.02f).coerceIn(0.4f, 0.78f)
            }
        }

    fun statusOffsetBelowOrAbove(
        anchorRect: Rect,
        statusWidth: Int,
        statusHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        gapPx: Int,
        marginPx: Int,
    ): Pair<Int, Int> {
        val maxX = (screenWidth - statusWidth - marginPx).coerceAtLeast(marginPx)
        val x = anchorRect.left.coerceIn(marginPx, maxX)
        val belowY = anchorRect.bottom + gapPx
        val maxY = (screenHeight - statusHeight - marginPx).coerceAtLeast(marginPx)
        val y = if (belowY + statusHeight + marginPx <= screenHeight) belowY
        else (anchorRect.top - gapPx - statusHeight).coerceIn(marginPx, maxY)
        return x to y
    }

    fun chooseNonOverlappingActionOrigin(
        currentRect: Rect,
        buttonWidth: Int,
        buttonHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        defaultX: Int,
        defaultY: Int,
        marginPx: Int,
        avoidTargets: List<Rect>,
        blockedRegions: List<Rect> = emptyList(),
    ): Pair<Int, Int>? {
        if (avoidTargets.none { Rect.intersects(currentRect, it) }) {
            return currentRect.left to currentRect.top
        }
        if (buttonWidth <= 0 || buttonHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) return null
        val rightX = (screenWidth - buttonWidth - marginPx).coerceAtLeast(marginPx)
        val candidates = listOf(
            defaultX to defaultY,
            rightX to defaultY,
            marginPx to (screenHeight * 0.42f).toInt(),
            rightX to (screenHeight * 0.42f).toInt(),
            marginPx to (screenHeight * 0.22f).toInt(),
            rightX to (screenHeight * 0.22f).toInt(),
            marginPx to (screenHeight * 0.72f).toInt(),
            rightX to (screenHeight * 0.72f).toInt(),
        ).distinct()
        val forbidden = avoidTargets + blockedRegions
        return candidates.firstOrNull { (cx, cy) ->
            cx >= 0 && cy >= 0 &&
                cx + buttonWidth <= screenWidth &&
                cy + buttonHeight <= screenHeight &&
                Rect(cx, cy, cx + buttonWidth, cy + buttonHeight).let { rect ->
                    forbidden.none { Rect.intersects(rect, it) }
                }
        }
    }
}

/** Ensures a single active Stop UI owner across reader capture, appraisal, hold-tagging, and accessibility automation. */
internal class GoStopOverlayCoordinator {
    enum class Owner { NONE, READER_EXTERNAL, ACCESSIBILITY }

    var owner: Owner = Owner.NONE
        private set

    val requiresAccessibilityStopOverlay: Boolean
        get() = owner != Owner.READER_EXTERNAL

    fun beginReader(showAccessibilityStopOverlay: Boolean) {
        owner = if (showAccessibilityStopOverlay) Owner.ACCESSIBILITY else Owner.READER_EXTERNAL
    }

    fun releaseReader() {
        owner = Owner.NONE
    }

    fun beginAccessibilityOverlay() {
        owner = Owner.ACCESSIBILITY
    }

    fun releaseAll() {
        owner = Owner.NONE
    }
}
