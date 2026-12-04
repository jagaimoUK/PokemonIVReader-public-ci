package com.example.pokemonivreader

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

internal fun readerStatusLabel(context: Context, initialText: String = "") = TextView(context).apply {
    fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    text = initialText
    textSize = 12f
    setTextColor(Color.WHITE)
    setBackgroundColor(Color.argb(225, 32, 45, 39))
    setPadding(dp(8), dp(4), dp(8), dp(4))
    setHorizontallyScrolling(false)
    maxWidth = (resources.displayMetrics.widthPixels - dp(24)).coerceIn(1, dp(360))
}

internal class ReaderRunningControls(
    context: Context,
    initialText: String,
    onReturnToBox: (() -> Unit)?,
    onStop: () -> Unit,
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
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(24).toFloat()
        }
        setOnClickListener { run() }
    }

    val stop = action(context, "停止", Color.rgb(168, 42, 42), onStop)
    val box = onReturnToBox?.let {
        action(context, "BOX", Color.rgb(46, 92, 74), it).apply {
            contentDescription = "BOXのCP収集に戻る"
            visibility = View.GONE
        }
    }
    val status = readerStatusLabel(context, initialText)
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(stop)
            box?.let { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) }) }
            val description = if (box == null) "停止は現在の読み取りを終了します。"
                else "停止は読み取りを終了します。BOXは取得済みの進捗を保持してCP収集に戻ります。"
            addView(help.icon("読み取りの操作説明", description))
        }, LinearLayout.LayoutParams(-2, -2))
        addView(status, LinearLayout.LayoutParams(-2, -2))
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = help.dismiss()
        })
    }
}

/** Short, optional help anchored to a separately tappable icon. */
internal class ReaderActionHelp(private val context: Context) {
    private var popup: PopupWindow? = null
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()

    fun icon(label: String, description: String) = TextView(context).apply {
        text = "ⓘ"
        textSize = 17f
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(Color.rgb(50, 70, 62))
            cornerRadius = dp(24).toFloat()
        }
        contentDescription = label
        setOnClickListener { anchor ->
            val wasOpen = popup?.isShowing == true
            dismiss()
            if (wasOpen) return@setOnClickListener
            val text = TextView(context).apply {
                this.text = description
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setHorizontallyScrolling(false)
            }
            val width = (context.resources.displayMetrics.widthPixels - dp(24)).coerceIn(1, dp(260))
            val window = PopupWindow(text, width, -2, true).apply {
                isOutsideTouchable = true
                isClippingEnabled = true
                setBackgroundDrawable(ColorDrawable(Color.rgb(36, 53, 46)))
            }
            if (anchor.isAttachedToWindow) runCatching { window.showAsDropDown(anchor, 0, 0, Gravity.END) }
            popup = window
        }
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }
}
