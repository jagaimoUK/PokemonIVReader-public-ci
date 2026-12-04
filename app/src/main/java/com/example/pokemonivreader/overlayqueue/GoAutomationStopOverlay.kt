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

/** A separate, always reachable stop control with live status while the search panel is hidden. */
internal class GoAutomationStopOverlay(private val context: Context, private val stop: () -> Unit) {
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: GoIndividualStopView? = null
    private val content = GoStopPopupContent()

    fun showIndividual(search: String): Boolean {
        content.beginIndividual(search)
        val current = view
        if (current != null) {
            current.render(content)
            return true
        }
        return show()
    }

    fun targetPopupBounds(): Rect? {
        if (!content.isIndividual) return null
        val popup = view ?: return null
        if (!popup.isShown || popup.width <= 0 || popup.height <= 0) return null
        val location = IntArray(2)
        popup.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + popup.width, location[1] + popup.height)
    }
    fun show(): Boolean {
        if (view != null) return true
        val density = context.resources.displayMetrics.density
        val popup = GoIndividualStopView(context, stop).apply { render(content) }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (10 * density).toInt()
            y = (28 * density).toInt()
        }
        return try { manager.addView(popup, params); view = popup; true } catch (_: Exception) { false }
    }
    fun update(status: String) {
        content.update(status)
        view?.render(content)
    }

    fun close() {
        view?.let { try { manager.removeViewImmediate(it) } catch (_: Exception) {} }
        view = null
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

/** Show the current status below the independent stop control. */
internal class GoIndividualStopView(context: Context, stop: () -> Unit) : LinearLayout(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private val help = ReaderActionHelp(context)

    internal val stopButton = Button(context).apply {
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
    internal val cpLabel = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 12f
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
        setPadding(dp(8), 0, dp(8), dp(3))
    }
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
