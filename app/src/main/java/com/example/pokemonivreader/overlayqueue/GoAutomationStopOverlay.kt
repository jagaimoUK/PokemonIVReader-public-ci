package com.example.pokemonivreader.overlayqueue

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Button

/** A separate, always reachable stop control with live status while the search panel is hidden. */
internal class GoAutomationStopOverlay(private val context: Context, private val stop: () -> Unit) {
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: View? = null
    private val content = GoStopPopupContent()

    fun showIndividual(search: String): Boolean {
        content.beginIndividual(search)
        val current = view
        if (current is GoIndividualStopView) {
            current.render(content)
            return true
        }
        if (current != null) {
            runCatching { manager.removeViewImmediate(current) }.getOrElse { return false }
            view = null
        }
        return show()
    }

    fun targetPopupBounds(): Rect? {
        val popup = view as? GoIndividualStopView ?: return null
        if (!popup.isShown || popup.width <= 0 || popup.height <= 0) return null
        val location = IntArray(2)
        popup.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + popup.width, location[1] + popup.height)
    }
    fun show(): Boolean {
        if (view != null) return true
        val density = context.resources.displayMetrics.density
        val popup = if (content.isIndividual) GoIndividualStopView(context, stop).apply { render(content) }
        else Button(context).apply {
            text = content.text()
            maxWidth = (context.resources.displayMetrics.widthPixels * .72f).toInt()
                .coerceAtLeast((140 * density).toInt())
            stateListAnimator = null
            elevation = 0f
            textSize = 11.5f
            isAllCaps = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            minWidth = (48 * density).toInt()
            minimumWidth = (48 * density).toInt()
            minHeight = (36 * density).toInt()
            minimumHeight = (36 * density).toInt()
            background = GradientDrawable().apply {
                setColor(Color.argb(232, 46, 79, 64))
                cornerRadius = 18 * density
            }
            contentDescription = "自動操作を停止"
            setOnClickListener { stop() }
        }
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
        when (val popup = view) {
            is GoIndividualStopView -> popup.render(content)
            is Button -> popup.text = content.text()
        }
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

/** Keep Stop reachable even when a long status needs to scroll. */
internal class GoIndividualStopView(context: Context, stop: () -> Unit) : LinearLayout(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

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
        setPadding(dp(6), dp(4), dp(6), dp(4))
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = "自動操作を停止"
        setOnClickListener { stop() }
    }
    internal val cpLabel = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 12f
        setPadding(dp(8), 0, dp(8), dp(3))
    }
    internal val statusLabel = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 11.5f
        setPadding(dp(8), 0, dp(8), dp(6))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    internal val statusScroll = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val heightLimit = (resources.displayMetrics.heightPixels * .28f).toInt()
            val incoming = MeasureSpec.getSize(heightMeasureSpec)
            val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) heightLimit
                else minOf(heightLimit, incoming)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }.apply {
        addView(statusLabel, android.widget.FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.argb(232, 46, 79, 64))
            cornerRadius = dp(12).toFloat()
        }
        addView(stopButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(cpLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(statusScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
        if (statusLabel.text.toString() != status) {
            statusLabel.text = status
            statusScroll.scrollTo(0, 0)
        }
        statusScroll.visibility = if (status.isBlank()) View.GONE else View.VISIBLE
    }
}
