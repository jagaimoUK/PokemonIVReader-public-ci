package com.example.pokemonivreader.overlayqueue

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button

/** A separate, always reachable stop control with live status while the search panel is hidden. */
internal class GoAutomationStopOverlay(private val context: Context, private val stop: () -> Unit) {
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: Button? = null
    private val content = GoStopPopupContent()

    fun showIndividual(search: String): Boolean {
        content.beginIndividual(search)
        view?.text = content.text()
        return show()
    }

    fun targetPopupBounds(): Rect? {
        val button = view ?: return null
        if (!content.hasTargetCp || !button.isShown || button.width <= 0 || button.height <= 0) return null
        val location = IntArray(2)
        button.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + button.width, location[1] + button.height)
    }
    fun show(): Boolean {
        if (view != null) return true
        val density = context.resources.displayMetrics.density
        val button = Button(context).apply {
            text = content.text()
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
        val widthFraction = if (content.hasTargetCp) .42f else .72f
        val maxWidth = (context.resources.displayMetrics.widthPixels * widthFraction).toInt()
            .coerceAtLeast((140 * density).toInt())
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
        // Allow the fixed stop/CP label to fit even with a large system font.
        val prefixWidth = kotlin.math.ceil(button.paint.measureText(content.prefix())).toInt()
        button.maxWidth = maxOf(maxWidth, prefixWidth + button.paddingLeft + button.paddingRight)
        return try { manager.addView(button, params); view = button; true } catch (_: Exception) { false }
    }
    fun update(status: String) {
        content.update(status)
        view?.text = content.text()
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
    private var status = ""
    val hasTargetCp: Boolean get() = targetCp != null

    fun beginIndividual(search: String) {
        targetCp = GoWorkflowPolicy.expectedCp(OverlayGoSearch.normalize(search))
        status = ""
    }

    fun update(message: String) { status = message.trim() }

    fun clear() {
        targetCp = null
        status = ""
    }

    fun prefix(): String = targetCp?.let { "⏹ 停止 | 処理対象 CP $it" } ?: "⏹ 停止"

    fun text(): String = if (status.isBlank()) prefix() else "${prefix()} | $status"
}
