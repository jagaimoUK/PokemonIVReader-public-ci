package com.example.pokemonivreader

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

internal fun readerStatusLabel(context: Context, initialText: String = "") = TextView(context).apply {
    fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    text = initialText
    textSize = 12f
    setTextColor(Color.WHITE)
    background = GradientDrawable().apply {
        setColor(Color.argb(225, 32, 45, 39))
        cornerRadius = dp(14).toFloat()
    }
    setPadding(dp(10), dp(6), dp(10), dp(6))
    ellipsize = null
    maxLines = Int.MAX_VALUE
    isSingleLine = false
    setHorizontallyScrolling(false)
    maxWidth = (resources.displayMetrics.widthPixels - dp(24)).coerceIn(1, dp(360))
}

internal class ReaderRunningControls(
    context: Context,
    initialText: String,
    onReturnToBox: (() -> Unit)?,
    onStop: () -> Unit,
    separateStatusWindow: Boolean = false,
) {
    private fun dp(n: Int) = (n * contextDensity + .5f).toInt()
    private val contextDensity = context.resources.displayMetrics.density
    private val help = ReaderActionHelp(context)

    private fun action(context: Context, label: String, color: Int, run: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        textSize = 13f
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setTextColor(Color.WHITE)
        ellipsize = null
        maxLines = Int.MAX_VALUE
        setHorizontallyScrolling(false)
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(24).toFloat()
        }
        setOnClickListener { run() }
    }

    val stop = action(context, "停止", Color.rgb(168, 42, 42), onStop).apply {
        help.attachLongPress(this, "現在の読み取り・自動操作を停止します。")
    }
    val box = onReturnToBox?.let {
        action(context, "BOX", Color.rgb(46, 92, 74), it).apply {
            contentDescription = "BOXのCP収集に戻る"
            visibility = View.GONE
            help.attachLongPress(this, "取得済みの進捗を保持してボックスCP収集に戻ります。")
        }
    }
    val status = readerStatusLabel(context, initialText)
    val actionsView = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(stop)
        box?.let { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }) }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = help.dismiss()
        })
    }
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (!separateStatusWindow) {
            addView(actionsView, LinearLayout.LayoutParams(-2, -2))
            addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = help.dismiss()
        })
    }
}

/** Owns the registrations, including both views on an interrupted add. Main thread only. */
internal class ReaderWindowPair(private val manager: WindowManager) {
    private val registered = mutableListOf<View>()

    fun open(
        actions: View,
        actionParams: WindowManager.LayoutParams,
        status: View,
        statusParams: WindowManager.LayoutParams,
    ): Boolean {
        var stage = "actions"
        try {
            add(actions, actionParams)
            stage = "status"
            add(status, statusParams)
            return true
        } catch (error: RuntimeException) {
            Log.w("ReaderWindowPair", "add $stage: ${error.javaClass.simpleName}")
            close()
            return false
        }
    }

    private fun add(view: View, params: WindowManager.LayoutParams) {
        registered += view
        manager.addView(view, params)
    }

    fun close() {
        // Disable touch delivery even if removing one window fails.
        val entries = registered.listIterator(registered.size)
        while (entries.hasPrevious()) {
            val view = entries.previous()
            view.visibility = View.GONE
            try {
                manager.removeViewImmediate(view)
                entries.remove()
            } catch (_: IllegalArgumentException) {
                entries.remove()
                // WindowManager did not register this view, or already removed it.
            } catch (error: RuntimeException) {
                Log.w("ReaderWindowPair", "remove: ${error.javaClass.simpleName}")
                try {
                    manager.removeView(view)
                    entries.remove()
                } catch (_: IllegalArgumentException) {
                    entries.remove()
                } catch (deferred: RuntimeException) {
                    Log.w("ReaderWindowPair", "deferred remove: ${deferred.javaClass.simpleName}")
                }
            }
        }
    }
}

/** Coordinates non-blocking overlap avoidance for the external reader Stop/BOX action window. */
internal object ReaderStopOverlayBridge {
    @Volatile
    private var avoidOverlap: ((android.graphics.Rect, List<android.graphics.Rect>) -> Boolean?)? = null

    fun register(handler: ((android.graphics.Rect, List<android.graphics.Rect>) -> Boolean?)?) {
        avoidOverlap = handler
    }

    fun avoidTapOverlap(target: android.graphics.Rect, blockedRegions: List<android.graphics.Rect> = emptyList()): Boolean? =
        avoidOverlap?.invoke(target, blockedRegions) ?: false
}

/** Optional operation help shown only on long-press without disturbing normal taps. */
internal class ReaderActionHelp(private val context: Context) {
    private var popup: PopupWindow? = null
    internal var lastShownText: String? = null
        private set

    private fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()

    fun attachLongPress(target: View, description: String) {
        target.isLongClickable = true
        target.setOnLongClickListener { anchor ->
            showFor(anchor, description)
            true
        }
    }

    fun showFor(anchor: View, description: String) {
        val wasOpen = popup?.isShowing == true && lastShownText == description
        dismiss()
        if (wasOpen) return
        val text = TextView(context).apply {
            this.text = description
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            ellipsize = null
            maxLines = Int.MAX_VALUE
            setHorizontallyScrolling(false)
        }
        val width = (context.resources.displayMetrics.widthPixels - dp(24)).coerceIn(1, dp(260))
        val window = PopupWindow(text, width, -2, true).apply {
            isOutsideTouchable = true
            isClippingEnabled = true
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(Color.rgb(36, 53, 46))
                cornerRadius = dp(14).toFloat()
            })
        }
        lastShownText = description
        popup = window
        if (anchor.isAttachedToWindow) runCatching { window.showAsDropDown(anchor, 0, dp(4), Gravity.START) }
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }
}
