package com.example.pokemonivreader

import android.app.AlertDialog
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Overlay popup launched from the reading menu ("⋯ → ポケモンの見本を登録")
 * so users can teach/correct Pokémon visual form samples without returning to the main app.
 */
internal object VisualSampleOverlayDialog {
    private val ui = Handler(Looper.getMainLooper())

    fun show(context: Context) {
        val themed = ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert)
        OverlayIvProcessor.worker.execute {
            val store = VisualFormMemory.store(context)
            val rows = AutoIvRecords.load(context)
                .asReversed()
                .filter { it.recordId.isNotBlank() && store.feature(it.recordId) != null }
                .sortedBy { it.ready && it.manualFormId.isNotBlank() }
                .take(40)
            ui.post {
                if (rows.isEmpty()) {
                    val empty = AlertDialog.Builder(themed)
                        .setTitle("ポケモンの見本を登録")
                        .setMessage("見本に登録できる画像付きの読み取り履歴がありません。\n先に個体の評価画面を1回読み取ってから開いてください。")
                        .setPositiveButton("閉じる", null)
                        .create()
                    empty.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                    empty.show()
                    return@post
                }
                showRecordPicker(context, themed, rows)
            }
        }
    }

    private fun showRecordPicker(
        context: Context,
        themed: ContextThemeWrapper,
        rows: List<AutoIvRecords.Row>,
    ) {
        val labels = rows.map { row ->
            val state = when {
                !row.ready -> "【要確認】"
                row.manualFormId.isNotBlank() -> "【見本登録済】"
                else -> "【自動判定】"
            }
            val cpLabel = if (row.cp > 0) "CP${row.cp}" else "CP?"
            val nameLabel = row.source.ifBlank { row.nameCandidate.ifBlank { "未認識" } }
            "$state $nameLabel ($cpLabel / IV ${row.iv})"
        }.toTypedArray()

        val dialog = AlertDialog.Builder(themed)
            .setTitle("見本に登録する履歴を選択")
            .setItems(labels) { _, which ->
                showTeachDialog(context, themed, rows[which])
            }
            .setNegativeButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    internal fun showTeachDialog(
        context: Context,
        themed: ContextThemeWrapper,
        row: AutoIvRecords.Row,
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        val catalog = PokemonCatalog.get(context)
        val initialCandidates = catalog.visualCandidates(row.nameCandidate)

        val container = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(8))
        }

        val infoText = TextView(themed).apply {
            val cpLabel = if (row.cp > 0) "CP${row.cp}" else "CP?"
            val ocrLabel = row.nameCandidate.ifBlank { row.source.ifBlank { "未認識" } }
            text = "OCR: $ocrLabel / $cpLabel / IV ${row.iv}\n選んだ姿で履歴を訂正し、この画像を見本に追加します。"
            textSize = 12.5f
        }
        container.addView(infoText)

        val previewView = ImageView(themed).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val thumbFile = VisualFormMemory.store(context).thumbnail(row.recordId)
        val thumbBitmap = thumbFile?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
        if (thumbBitmap != null) {
            previewView.setImageBitmap(thumbBitmap)
            container.addView(
                previewView,
                LinearLayout.LayoutParams(dp(140), dp(140)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(8)
                },
            )
        }

        val retryBtn = Button(themed).apply {
            text = "既存の見本で再判定"
            isAllCaps = false
            textSize = 12.5f
        }
        if (row.manualFormId.isBlank()) {
            container.addView(retryBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }

        val searchBox = EditText(themed).apply {
            hint = "正しいポケモン名（日本語・英語）"
            isSingleLine = true
            textSize = 14f
        }
        container.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        var displayedSpecies = initialCandidates
        val adapter = ArrayAdapter<String>(
            themed,
            android.R.layout.simple_list_item_1,
            displayedSpecies.map { it.displayName }.toMutableList(),
        )
        val listView = ListView(themed).apply {
            this.adapter = adapter
        }
        container.addView(listView, LinearLayout.LayoutParams(-1, dp(220)).apply { topMargin = dp(4) })

        fun updateChoices(q: String) {
            displayedSpecies = if (q.isBlank()) initialCandidates else catalog.searchSpecies(q)
            adapter.clear()
            adapter.addAll(displayedSpecies.map { it.displayName })
            adapter.notifyDataSetChanged()
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateChoices(s?.toString()?.take(80).orEmpty())
            }
        })

        val dialog = AlertDialog.Builder(themed)
            .setTitle("画像の正しい名前・姿を教える")
            .setView(container)
            .setNegativeButton("閉じる", null)
            .create()

        var busy = false
        listView.setOnItemClickListener { _, _, position, _ ->
            if (busy) return@setOnItemClickListener
            val species = displayedSpecies.getOrNull(position) ?: return@setOnItemClickListener
            busy = true
            OverlayIvProcessor.worker.execute {
                val msg = runCatching { AutoIvRecords.selectForm(context, row, species.id) }
                    .getOrElse { "見本の登録に失敗しました" }
                ui.post {
                    busy = false
                    infoText.text = msg
                    dialog.dismiss()
                }
            }
        }

        retryBtn.setOnClickListener {
            if (busy) return@setOnClickListener
            busy = true
            OverlayIvProcessor.worker.execute {
                val msg = runCatching { AutoIvRecords.retryVisual(context, row) }
                    .getOrElse { "見本での再判定に失敗しました" }
                ui.post {
                    busy = false
                    infoText.text = msg
                    dialog.dismiss()
                }
            }
        }

        dialog.setOnDismissListener {
            thumbBitmap?.takeIf { !it.isRecycled }?.recycle()
        }
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }

    internal class BoxDetailReviewHandle {
        @Volatile private var closed = false
        private var dialog: AlertDialog? = null
        var beforeDismiss: (() -> Unit)? = null

        val isClosed: Boolean get() = closed
        val isShowing: Boolean get() = !closed && dialog?.isShowing == true

        fun attach(alertDialog: AlertDialog) {
            if (closed) {
                runCatching { alertDialog.dismiss() }
                return
            }
            dialog = alertDialog
        }

        fun dismiss() {
            closed = true
            runCatching { beforeDismiss?.invoke() }
            beforeDismiss = null
            runCatching { dialog?.dismiss() }
            dialog = null
        }
    }

    internal fun showBoxDetailReview(
        context: Context,
        request: BoxReverseAutoScan.DetailReviewRequest,
        onDecision: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
    ): BoxDetailReviewHandle {
        val handle = BoxDetailReviewHandle()
        val delivered = AtomicBoolean(false)
        fun deliver(decision: BoxReverseAutoScan.DetailReviewDecision) {
            if (!delivered.compareAndSet(false, true)) return
            handle.dismiss()
            onDecision(decision)
        }

        OverlayIvProcessor.worker.execute {
            val row = AutoIvRecords.load(context).firstOrNull { it.recordId == request.recordId }
            if (row == null) {
                ui.post {
                    if (!handle.isClosed) deliver(BoxReverseAutoScan.DetailReviewDecision.SkipWithPending())
                }
                return@execute
            }
            val catalog = PokemonCatalog.get(context)
            val candidates = linkedMapOf<String, PokemonCatalog.Species>()
            for ((id, _) in request.formCandidates) {
                catalog.findById(id)?.let { candidates[it.id] = it }
            }
            for (species in VisualFormMemory.candidates(context, catalog, row.nameCandidate)) {
                candidates.putIfAbsent(species.id, species)
            }
            val store = VisualFormMemory.store(context)
            val feature = store.feature(row.recordId)
            if (feature != null) {
                for (species in VisualFormMemory.suggestByImage(context, catalog, feature, limit = 6)) {
                    candidates.putIfAbsent(species.id, species)
                }
            }
            if (candidates.isEmpty() && row.nameCandidate.isNotBlank()) {
                val query = row.nameCandidate.trim()
                for (len in query.length downTo 2) {
                    val found = catalog.searchSpecies(query.substring(0, len))
                    if (found.isNotEmpty()) {
                        found.take(6).forEach { candidates.putIfAbsent(it.id, it) }
                        break
                    }
                }
            }
            val initialCandidates = candidates.values.toList()
            val thumbFile = store.thumbnail(row.recordId)
            val thumbBitmap = thumbFile?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
            ui.post {
                if (handle.isClosed) {
                    thumbBitmap?.takeIf { !it.isRecycled }?.recycle()
                    return@post
                }
                showBoxDetailDialogUi(
                    context = context,
                    handle = handle,
                    request = request,
                    row = row,
                    catalog = catalog,
                    initialCandidates = initialCandidates,
                    thumbBitmap = thumbBitmap,
                    deliver = ::deliver,
                )
            }
        }
        return handle
    }

    private fun showBoxDetailDialogUi(
        context: Context,
        handle: BoxDetailReviewHandle,
        request: BoxReverseAutoScan.DetailReviewRequest,
        row: AutoIvRecords.Row,
        catalog: PokemonCatalog,
        initialCandidates: List<PokemonCatalog.Species>,
        thumbBitmap: android.graphics.Bitmap?,
        deliver: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
    ) {
        val themed = ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()

        val container = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(8))
        }
        val cpLabel = (request.displayCp ?: row.cp.takeIf { it > 0 })?.let { "CP$it" } ?: "CP未認識"
        val ivLabel = request.displayIv?.takeIf { it.isNotBlank() } ?: row.iv.ifBlank { "—" }
        val statusInfo = TextView(themed).apply {
            text = "$cpLabel / IV $ivLabel\n${request.diagnosticText}\n候補または検索から名前を選ぶと、撮影した画像を見本に保存して次へ進みます。"
            textSize = 12.5f
        }
        container.addView(statusInfo)

        if (thumbBitmap != null) {
            container.addView(
                ImageView(themed).apply {
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(thumbBitmap)
                },
                LinearLayout.LayoutParams(dp(120), dp(120)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(8)
                },
            )
        }

        var cpEdit: EditText? = null
        if (request.displayCp == null && row.cp <= 0) {
            val edit = EditText(themed).apply {
                hint = "未認識のCPを入力（例: 126）"
                inputType = InputType.TYPE_CLASS_NUMBER
                isSingleLine = true
                textSize = 14f
            }
            cpEdit = edit
            container.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            if (request.cpCandidates.isNotEmpty()) {
                val cpRow = LinearLayout(themed).apply { orientation = LinearLayout.HORIZONTAL }
                for (cand in request.cpCandidates.take(4)) {
                    cpRow.addView(
                        Button(themed).apply {
                            text = "CP$cand"
                            isAllCaps = false
                            textSize = 12f
                            setOnClickListener { edit.setText(cand.toString()) }
                        },
                        LinearLayout.LayoutParams(0, -2, 1f),
                    )
                }
                container.addView(cpRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }
        }

        var busy = false
        fun commitSpecies(species: PokemonCatalog.Species) {
            if (busy || handle.isClosed) return
            val enteredCp = cpEdit?.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 10..99999 }
            val resolvedCp = request.displayCp?.takeIf { it > 0 } ?: row.cp.takeIf { it > 0 } ?: enteredCp
            if (resolvedCp == null) {
                statusInfo.text = "先にCPを入力または選択してください"
                return
            }
            busy = true
            OverlayIvProcessor.worker.execute {
                if (row.cp <= 0) AutoIvRecords.selectCp(context, row.recordId, resolvedCp)
                val msg = runCatching { AutoIvRecords.selectForm(context, row, species.id) }
                    .getOrElse { "見本の登録に失敗しました" }
                val updated = AutoIvRecords.load(context).firstOrNull { it.recordId == row.recordId }
                val savedOk = updated?.manualFormId == species.id
                ui.post {
                    busy = false
                    if (handle.isClosed) return@post
                    if (savedOk) {
                        deliver(
                            BoxReverseAutoScan.DetailReviewDecision.Resolved(
                                speciesName = species.displayName,
                                resolvedCp = updated?.cp?.takeIf { it > 0 } ?: resolvedCp,
                            )
                        )
                    } else {
                        statusInfo.text = msg
                    }
                }
            }
        }

        if (initialCandidates.isNotEmpty()) {
            container.addView(TextView(themed).apply {
                text = "候補（タップで確定・見本保存）"
                textSize = 12f
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            for (species in initialCandidates.take(6)) {
                container.addView(
                    Button(themed).apply {
                        text = "${species.displayName}（見本に保存して確定）"
                        isAllCaps = false
                        textSize = 13f
                        setOnClickListener { commitSpecies(species) }
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
                )
            }
        }

        val searchBox = EditText(themed).apply {
            hint = "その他のポケモン名を検索（日本語・英語）"
            isSingleLine = true
            textSize = 14f
        }
        container.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        var displayedSpecies = emptyList<PokemonCatalog.Species>()
        val adapter = ArrayAdapter<String>(
            themed,
            android.R.layout.simple_list_item_1,
            mutableListOf(),
        )
        val listView = ListView(themed).apply {
            this.adapter = adapter
            visibility = View.GONE
        }
        container.addView(listView, LinearLayout.LayoutParams(-1, dp(160)).apply { topMargin = dp(4) })

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.take(80).orEmpty().trim()
                displayedSpecies = if (q.isBlank()) emptyList() else catalog.searchSpecies(q)
                adapter.clear()
                adapter.addAll(displayedSpecies.map { it.displayName })
                adapter.notifyDataSetChanged()
                listView.visibility = if (displayedSpecies.isNotEmpty()) View.VISIBLE else View.GONE
            }
        })
        listView.setOnItemClickListener { _, _, position, _ ->
            displayedSpecies.getOrNull(position)?.let(::commitSpecies)
        }

        container.addView(
            Button(themed).apply {
                text = "#pendingでスキップ（次へ）"
                isAllCaps = false
                textSize = 12.5f
                setOnClickListener {
                    if (!busy) deliver(BoxReverseAutoScan.DetailReviewDecision.SkipWithPending(false))
                }
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
        )
        container.addView(
            Button(themed).apply {
                text = "この回は以降自動で#pending"
                isAllCaps = false
                textSize = 12f
                setOnClickListener {
                    if (!busy) deliver(BoxReverseAutoScan.DetailReviewDecision.SkipWithPending(true))
                }
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
        )

        val scroller = ScrollView(themed).apply { addView(container) }
        val titleCount = if (request.totalCount > 0) "${request.ordinal}/${request.totalCount}体目" else "${request.ordinal}体目"
        val dialog = AlertDialog.Builder(themed)
            .setTitle("個体確認・見本登録（$titleCount）")
            .setView(scroller)
            .setCancelable(false)
            .setNegativeButton("停止") { _, _ ->
                deliver(BoxReverseAutoScan.DetailReviewDecision.Stop)
            }
            .create()
        dialog.setOnDismissListener {
            thumbBitmap?.takeIf { !it.isRecycled }?.recycle()
        }
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        var usedKeyboardFocus = false
        fun enableKeyboardInput(edit: EditText?) {
            edit?.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                    usedKeyboardFocus = true
                    edit.post {
                        edit.requestFocus()
                        context.getSystemService(InputMethodManager::class.java)
                            ?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
                false
            }
        }
        enableKeyboardInput(searchBox)
        enableKeyboardInput(cpEdit)
        handle.beforeDismiss = {
            if (usedKeyboardFocus) {
                context.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(searchBox.windowToken, 0)
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            }
        }
        handle.attach(dialog)
        dialog.show()
    }
}
