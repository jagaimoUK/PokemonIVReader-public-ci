package com.example.pokemonivreader.overlayqueue

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button

/** A separate, always reachable stop control with live status while the search panel is hidden. */
internal class GoAutomationStopOverlay(private val context: Context, private val stop: () -> Unit) {
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: Button? = null
    fun show(): Boolean {
        if (view != null) return true
        val density = context.resources.displayMetrics.density
        val button = Button(context).apply {
            text = "⏹ 停止"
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
        val maxWidth = (context.resources.displayMetrics.widthPixels * 0.72f).toInt().coerceAtLeast((140 * density).toInt())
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
        button.maxWidth = maxWidth
        return try { manager.addView(button, params); view = button; true } catch (_: Exception) { false }
    }
    fun update(status: String) {
        val b = view ?: return
        val compact = status.trim().takeIf { it.isNotBlank() }
        b.text = if (compact == null) "⏹ 停止" else "⏹ 停止 | $compact"
    }
    fun close() { view?.let { try { manager.removeViewImmediate(it) } catch (_: Exception) {} }; view = null }
}
