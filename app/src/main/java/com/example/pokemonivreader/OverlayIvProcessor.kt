package com.example.pokemonivreader

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Phase 3E: read IV instantly, then OCR name/CP asynchronously before saving. */
internal object OverlayIvProcessor {
    private const val PREFS = "pokemon_iv_reader"
    private const val RECORDS_KEY = "auto_iv_records_v1"

    enum class Phase { SNAPSHOT, CP_READY, SAVED, REVIEW, FAILED }
    data class Outcome(val text: String, val added: Boolean, val displayIv: String? = null,
                       val displayCp: Int? = null, val phase: Phase = if(added) Phase.SAVED else Phase.FAILED,
                       val recordId: String = "", val cpCandidates: List<Int> = emptyList(),
                       val formCandidates: List<Pair<String,String>> = emptyList(),
                       val cpMissing: Boolean = false,
                       val speciesName: String? = null,
                       val pendingTagVisible: Boolean = false,
                       val boxStatusReviewOnly: Boolean = false,
                       val shadowMethod: String? = null,
                       val shadowState: ShadowRecognizer.State? = null,
                       val purificationPreview: BoxPurificationPreview.Note? = null,
                       val purificationPreviewSourceSpeciesId: String? = null,
                       val eligibilityVerdict: OverlayEligibilityBadge.Verdict? = null)
    internal var worker: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r,"IvReaderStorage").apply { isDaemon=true }
    }

    /**
     * Store one result even if OCR fails. Such entries remain unconfirmed and
     * cannot be exported by AutoIvRecords.prompt().
     */
    fun process(context: Context, frame: Image,
                shadowFrames: List<ShadowRecognizer.Evidence> = emptyList(),
                cpFrames: List<Bitmap> = emptyList(),
                shadowProvider: () -> List<ShadowRecognizer.Evidence> = { shadowFrames },
                onCaptured: () -> Unit = {}, onProgress: (Outcome) -> Unit = {},
                scanModeOverride: ShadowRecognizer.Mode? = null,
                recordIdOverride: String? = null,
                cpOverride: Int? = null,
                detectPendingTag: Boolean = false,
                boxStatus: ShadowRecognizer.BoxEvidence? = null,
                boxReverseCapture: Boolean = false,
                done: (Outcome) -> Unit) {
        var observedCp: Int? = cpOverride
        var cpFramesTransferred = false
        fun finish(outcome: Outcome) {
            if(!cpFramesTransferred) cpFrames.forEach { if(!it.isRecycled) it.recycle() }
            done(outcome.copy(displayCp=outcome.displayCp ?: observedCp))
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val scanMode = scanModeOverride ?: ShadowRecognizer.Mode.fromStored(prefs.getString(ShadowRecognizer.MODE_KEY, null))
        val raw = prefs.getString("crop_template_v1", null)
            ?: return finish(Outcome("先に評価パネルを範囲指定してね", false))
        val cfg = try { JSONObject(raw) } catch (_: Exception) {
            return finish(Outcome("評価パネルの設定を読み直してね", false))
        }
        val coordinates = listOf("x1", "y1", "x2", "y2").map { cfg.optDouble(it, Double.NaN) }
        val ratio = cfg.optDouble("aspect", Double.NaN)
        if (coordinates.any { !it.isFinite() || it !in 0.0..1.0 } || !ratio.isFinite() || ratio <= 0.0) {
            return finish(Outcome("パネルの設定が無効", false))
        }
        if (abs(frame.width.toDouble() / frame.height - ratio) / ratio > 0.025) {
            return finish(Outcome("画面の向き・比率が変わりました", false))
        }
        val (x1, y1, x2, y2) = coordinates
        val l = (min(x1, x2) * frame.width).roundToInt().coerceIn(0, frame.width - 1)
        val r = (max(x1, x2) * frame.width).roundToInt().coerceIn(l + 1, frame.width)
        val t = (min(y1, y2) * frame.height).roundToInt().coerceIn(0, frame.height - 1)
        val b = (max(y1, y2) * frame.height).roundToInt().coerceIn(t + 1, frame.height)
        if (r - l < 100 || b - t < 100) return finish(Outcome("範囲が狭すぎます", false))

        val panel = copyRegion(frame, l, t, r - l, b - t)
        val sensitivity = IvBarRecognizer.Sensitivity.entries.firstOrNull {
            it.name == prefs.getString("bar_color_sensitivity_v1", null)
        } ?: IvBarRecognizer.Sensitivity.NORMAL
        val pixels = IntArray(panel.width * panel.height)
        try {
            panel.getPixels(pixels, 0, panel.width, 0, 0, panel.width, panel.height)
        } finally {
            panel.recycle()
        }
        val result = IvBarRecognizer.read(pixels, r - l, b - t, sensitivity)
            ?: return finish(Outcome("個体値のバーを検出できません", false))
        val ivText = "${result.attack},${result.defense},${result.hp}"
        val displayIvText=if(result.reliable)ivText else "$ivText ?"

        // This is an IV-only pending record. Only the status changes after OCR;
        // it is never inserted a second time when name/CP recognition succeeds.
        val recordId = recordIdOverride ?: java.util.UUID.randomUUID().toString()
        val record = JSONObject().apply {
            put("recordId", recordId)
            put("sourceId", "")
            put("source", "要確認")
            put("cp", cpOverride ?: 0) // 0 represents an unread CP.
            if (cpOverride != null) put("cpMethod", "box_grid")
            put("attack", result.attack)
            put("defense", result.defense)
            put("hp", result.hp)
            put("targets", JSONArray())
            put("borderline", JSONArray())
            put("excluded", JSONArray())
            put("status", "pending")
            put("recognitionReady", false)
            put("ivReliable", result.reliable)
            put("shadowState", ShadowRecognizer.State.UNKNOWN.name)
            put("shadowMethod", "unknown")
            put("diagnostic", if (result.reliable) "名前・CPを読み取り中" else "個体値の確度が低い")
            put("capturedAt", System.currentTimeMillis())
        }
        // Create bitmap copies before the ImageReader image is closed. OCR is async.
        val cpCrop: Bitmap
        val cpFallback: Bitmap
        val nameCrop: Bitmap
        val typeCrop: Bitmap
        val shadowCrop: Bitmap
        val heightCrop: Bitmap
        val visualCrop: Bitmap
        val pendingTagCrop: Bitmap?
        var aura = ShadowRecognizer.Evidence(false, "オーラ未解析")
        var genderReading = GenderRecognizer.Result(GenderRecognizer.Gender.UNKNOWN, "性別未解析")
        val crops = mutableListOf<Bitmap>()
        try {
            cpCrop = copyNormalized(frame, 0.27, 0.035, 0.75, 0.115).also { crops += it }
            cpFallback = copyNormalized(frame, 0.18, 0.02, 0.82, 0.22).also { crops += it }
            // Bottom appraisal speech bubble: "This <species> was caught on ...".
            // Verified against the 1220 x 2712 reference screenshot (2026-10-15).
            // Keep the whole line width so long names and wrapping are not clipped.
            nameCrop = copyNormalized(frame, 0.02, 0.89, 0.98, 0.995).also { crops += it }
            // Covers the central type labels with/without the Remote Trade badge.
            // A hidden or partially recognized label is never guessed from color.
            typeCrop = copyNormalized(frame, 0.30, 0.50, 0.70, 0.62).also { crops += it }
            visualCrop = copyNormalized(frame, 0.10, 0.12, 0.90, 0.36).also { crops += it }
            // Right-hand Height field only (m and its adjacent XS/XL/XXL badge). Excludes Weight on the left.
            heightCrop = copyNormalized(frame, 0.665, 0.455, 0.985, 0.635).also { crops += it }
            // Fixed action-button band. Nicknames/caught text cannot confirm shadow.
            shadowCrop = copyNormalized(frame, 0.04, 0.72, 0.47, 0.83).also { crops += it }
            pendingTagCrop = if (detectPendingTag) {
                copyNormalized(frame, 0.02, 0.45, 0.72, 0.68).also { crops += it }
            } else null
            aura = shadowFrames.lastOrNull() ?: inspectShadowFrame(frame)
            genderReading = inspectGenderFrame(frame)
        } catch (e: Exception) {
            crops.forEach { it.recycle() }
            record.put("diagnostic", "文字の画像切り出しに失敗")
            val saved=AutoIvRecords.save(context, recordId, record, insert=true)
            return finish(Outcome(if(saved) "$ivText / 個体値のみ仮保存（画像切り出し失敗）" else "保存に失敗", false, displayIvText))
        }

        // Every Bitmap below belongs to THIS frame. The game can move while OCR runs.
        onCaptured()
        onProgress(Outcome("画像を確保しました", false, displayIvText, phase=Phase.SNAPSHOT))
        worker.execute {
        if (!AutoIvRecords.save(context, recordId, record, insert=true)) {
            crops.forEach { it.recycle() }
            finish(Outcome("個体値の保存に失敗",false,displayIvText));return@execute
        }
        try {
            val recognitionCpFrames = if (cpOverride != null) {
                cpFrames.forEach { if (!it.isRecycled) it.recycle() }
                emptyList()
            } else {
                cpFramesTransferred = true
                cpFrames
            }
            ScreenTextRecognizer.recognize(nameCrop, cpCrop, typeCrop, shadowCrop, cpFallback, heightCrop,
                pendingTagCrop = pendingTagCrop,
                cpFrames = recognitionCpFrames,
                needsTypes = { name -> PumpkinForms.familyFromText(name) == null &&
                    PokemonCatalog.get(context).recognize(name, observedGender=genderReading.gender).species==null },
                cpOverride = cpOverride,
                cpReady = { cp ->
                    observedCp = cpOverride ?: cp
                    onProgress(Outcome(if(cp==null) "CPを複数フレームで確認中" else "CPを認識しました",false,displayIvText,cp,Phase.CP_READY))
                }) { ocr ->
                try {
                    val decision = if (boxReverseCapture)
                        ShadowRecognizer.decideBoxCapture(scanMode, boxStatus, ocr.purifyAction)
                    else {
                        val appraisal = if (scanModeOverride != null) ReaderShadowControls.decide(scanMode, ocr.purifyAction, shadowProvider())
                            else ShadowRecognizer.decide(scanMode, ocr.purifyAction, shadowProvider())
                        ShadowRecognizer.withBoxStatus(appraisal, boxStatus, ocr.purifyAction)
                    }
                    val shadow = decision.state
                    record.put("gender", genderReading.gender.name)
                    record.put("genderMethod", if (genderReading.gender == GenderRecognizer.Gender.UNKNOWN) "unknown" else "icon")
                    record.put("genderEvidence", genderReading.diagnostic)
                    record.put("shadowState", shadow.name)
                    record.put("shadowMethod", decision.method)
                    record.put("shadowDecision", decision.diagnostic)
                    record.put("shadowSuggestion", if (aura.suggestedShadow) "SHADOW" else "")
                    record.put("shadowEvidence", decision.diagnostic + " / " + aura.diagnostic)
                    val effectiveCp = cpOverride ?: ocr.cp
                    if (effectiveCp != null) record.put("cp", effectiveCp)
                    if (cpOverride != null) record.put("cpMethod", "box_grid")
                    record.put("cpCandidates", JSONArray(ocr.cpCandidates))
                    record.put("cpFramesRead", ocr.cpFramesRead)
                    record.put("nameCandidate", ocr.nameText)
                    // Existing UI already shows nameOcr for unresolved records.
                    record.put("nameOcr", "抽出: ${ocr.nameText.ifBlank { "未認識" }}" +
                        "\nタイプOCR: ${ocr.rawTypeText.take(45).ifBlank { "未認識" }}" +
                        "\n判定タイプ: ${ocr.types.joinToString("/").ifBlank { "なし" }}" +
                        "\nタイプアイコン数: ${ocr.typeBadgeCount?.toString() ?: "未確認"}" +
                        "\n${ocr.rawNameText.take(300)}")
                    record.put("typeOcr", ocr.rawTypeText.take(300))
                    record.put("observedTypes", JSONArray(ocr.types.toList()))
                    record.put("observedTypesComplete", ocr.typesComplete)
                    record.put("typeBadgeCount", ocr.typeBadgeCount ?: 0)
                    if (PumpkinForms.familyFromText(ocr.nameText) == null) record.put("formMethod", "catalog_types_v3")
                    val catalog = PokemonCatalog.get(context)
                    record.put("catalogCount", catalog.speciesCount)
                    val tallest = isTallestHeightOcr(ocr.heightText)
                    val tallestLabel = if (tallest) " [TALLEST]" else ""
                    if (tallest) record.put("tallest", true)
                    val pumpkin = PumpkinForms.familyFromText(ocr.nameText)
                    val size = pumpkin?.let { PumpkinHeightClassifier.classify(ocr.heightText) }
                    if (size != null || tallest) {
                        record.put("heightOcr", ocr.heightText.take(250))
                    }
                    if (size != null) {
                        record.put("heightBadge", size.badge)
                        record.put("sizeDecision", if (size.form == null) "unresolved" else "height")
                    }
                    val typeResolution = if (pumpkin == null) {
                        catalog.recognize(ocr.nameText, ocr.types, genderReading.gender, ocr.typesComplete, ocr.typeBadgeCount)
                    } else {
                        val id = size?.form?.let { "${pumpkin}_$it" }
                            ?: PumpkinForms.explicitId(ocr.nameText)
                        val found = id?.let(catalog::findById)
                        PokemonCatalog.Resolution(found, if (found == null)
                            size?.message?.ifBlank { "サイズ別図鑑が見つかりません" }
                                ?: "サイズを特定できません" else "")
                    }
                    val candidates = VisualFormMemory.candidates(context,catalog,ocr.nameText)
                    val visual = if (candidates.size > 1 || typeResolution.species==null) VisualFormMemory.extract(context,visualCrop) else null
                    val match = visual?.vector?.let { VisualFormMemory.match(context,ocr.nameText,it,candidates) }
                    var resolution = typeResolution
                    var visualNote = visual?.message.orEmpty()
                    if (match != null) {
                        visualNote = match.message
                        if (pumpkin == null && match.speciesId != null && match.speciesId != typeResolution.species?.id) {
                            val found = VisualFormMemory.confirmedSpecies(
                                catalog, ocr.nameText, match.speciesId, candidates, ocr.types, genderReading.gender,
                                typeResolution.species,
                            )
                            if (found != null) {
                                resolution = PokemonCatalog.Resolution(found, "")
                                record.put("visualSpeciesId",found.id)
                                record.put("visualModel",VisualMemoryIndex.MODEL)
                                record.put("visualCandidateIds",JSONArray(candidates.map { it.id }.sorted()))
                                visualNote = "見本との比較で判定（類似度%.2f・候補差%.2f）".format(match.score,match.margin)
                            } else visualNote = "画像とタイプ・性別の判定が一致しません。姿を確認してください"
                        }
                    }
                    if (resolution.species == null) {
                        val compatibleCosmetic = candidates.filter {
                            VisualFormMemory.accepts(it, ocr.types, ocr.typesComplete, ocr.typeBadgeCount, genderReading.gender)
                        }
                        catalog.canonicalCosmeticSpecies(compatibleCosmetic)?.let { cosmeticDefault ->
                            resolution = PokemonCatalog.Resolution(cosmeticDefault, "")
                        }
                    }
                    record.put("visualNote",visualNote)
                    val teacherId = typeResolution.species?.id?.takeIf { ocr.typesComplete && it == resolution.species?.id }
                    fun persist(): Boolean {
                        val saved = saveRecord(context,recordId,record)
                        if(saved && visual?.vector != null && visual.jpeg != null)
                            AutoIvRecords.attachVisual(context,recordId,visual.vector,visual.jpeg,teacherId)
                        return saved
                    }
                    val species = resolution.species
                    val resolvedSpeciesName = species?.displayName ?: ocr.nameText.trim().takeIf { it.isNotBlank() }
                    if (species != null) {
                        record.put("source", species.displayName)
                        record.put("sourceId", species.id)
                    }
                    if (effectiveCp == null || species == null) {
                        val reason = listOfNotNull(
                            if (effectiveCp == null) (if(ocr.cpCandidates.isEmpty()) "CP未認識" else "CP候補を確認してください") else null,
                            if (species == null) {
                                if (ocr.nameText.isBlank()) ocr.diagnostic.ifBlank {
                                    "下側の捕獲文から名前を抽出できません"
                                } else resolution.message
                            } else null
                        ).joinToString(" / ")
                        record.put("diagnostic", reason)
                        val updated = persist()
                        val note = if (updated) "要確認として仮保存" else "仮保存済み・更新失敗"
                        return@recognize finish(Outcome("$ivText$tallestLabel / $reason：$note", false, displayIvText, effectiveCp, Phase.REVIEW,
                            recordId, ocr.cpCandidates, if(species==null) candidates.map { it.id to it.displayName } else emptyList(),
                            cpMissing = updated && effectiveCp == null, speciesName = resolvedSpeciesName,
                            pendingTagVisible = ocr.pendingTagVisible))
                    }
                    // No ambiguity: valid IV, recognized species/form, and numeric CP.
                    val evaluation = catalog.evaluate(
                        species, effectiveCp, intArrayOf(result.attack, result.defense, result.hp), shadow, genderReading.gender
                    )
                    record.put("targets", JSONArray(evaluation.eligible))
                    record.put("borderline", JSONArray(evaluation.borderline))
                    record.put("excluded", JSONArray(evaluation.excluded))
                    record.put("genderPending", JSONArray(evaluation.genderPending))
                    record.put("recognitionReady", true)
                    record.put("status", if (shadow == ShadowRecognizer.State.UNKNOWN) "pending" else "confirmed")
                    record.put("diagnostic", catalog.rankingProblem)
                    val saved = persist()
                    if (!saved) {
                        return@recognize finish(Outcome("$ivText / 正式登録への更新に失敗", false, displayIvText, speciesName = resolvedSpeciesName))
                    }
                    // Display-only reference. Ordinary persisted flags/results were committed above.
                    // A disabled/failed preview cannot change the captured record or its flow.
                    val purificationPreview = if (!boxReverseCapture) null else runCatching {
                        if (!prefs.getBoolean(BoxPurificationPreview.SETTING_KEY, false)) return@runCatching null
                        val actualState = when (shadow) {
                            ShadowRecognizer.State.SHADOW -> BoxPurificationPreview.ActualState.SHADOW
                            ShadowRecognizer.State.PURIFIED, ShadowRecognizer.State.NORMAL_CONFIRMED ->
                                BoxPurificationPreview.ActualState.NORMAL_OR_PURIFIED
                            else -> BoxPurificationPreview.ActualState.UNCONFIRMED
                        }
                        val targets = if (actualState == BoxPurificationPreview.ActualState.SHADOW &&
                            decision.method == "box_shadow_badge" && result.reliable) {
                            catalog.purificationPreviewTargets(species, genderReading.gender)
                        } else emptyList()
                        BoxPurificationPreview.calculate(
                            enabledAssumptionProfile = true,
                            actualState = actualState,
                            shadowMethod = decision.method,
                            reliableIv = result.reliable,
                            observedCp = effectiveCp,
                            actualIv = listOf(result.attack, result.defense, result.hp),
                            sourceStats = species.stats,
                            verifiedEvolutions = targets,
                        )
                    }.getOrNull()
                    val boxStatusUnresolved = (boxReverseCapture || boxStatus != null) && shadow == ShadowRecognizer.State.UNKNOWN
                    val eligible = evaluation.eligible.joinToString("、")
                        .ifEmpty {
                            catalog.rankingProblem.ifBlank {
                                when {
                                    boxStatusUnresolved -> decision.diagnostic
                                    shadow == ShadowRecognizer.State.UNKNOWN -> "判定が不一致のため再読取してください"
                                    RankingEligibility.get(context).mode == RankingEligibility.Mode.ALL_SPECIES -> "CP1500以下の候補なし"
                                    else -> "総合70以上・CP1500以下の候補なし"
                                }
                            }
                        }
                    val uncertain = if (evaluation.borderline.isNotEmpty()) {
                        " / 判定保留:${evaluation.borderline.joinToString("、")}" 
                    } else ""
                    val sexNote = if (evaluation.genderPending.isNotEmpty()) " / 性別条件の未確認あり" else ""
                    val shadowLabel = if (shadow == ShadowRecognizer.State.UNKNOWN && !boxStatusUnresolved) "再読取が必要" else shadow.label
                    val eligibilityVerdict = OverlayEligibilityBadge.classify(
                        ranked70Mode = RankingEligibility.get(context).mode == RankingEligibility.Mode.RANKED_70,
                        rankingReady = catalog.rankingProblem.isBlank(),
                        shadowKnown = shadow != ShadowRecognizer.State.UNKNOWN,
                        eligibleCount = evaluation.eligible.size,
                        borderlineCount = evaluation.borderline.size,
                        genderPendingCount = evaluation.genderPending.size,
                        currentEligible = ShadowRecognizer.targetName(species.displayName, shadow) in evaluation.eligible,
                        cpExcludedCount = evaluation.cpExcluded.size
                    )
                    finish(Outcome("$ivText | ${species.displayName} CP${effectiveCp} [$shadowLabel]$tallestLabel → $eligible$uncertain$sexNote", true,
                        displayIvText, effectiveCp,
                        if(shadow==ShadowRecognizer.State.UNKNOWN || evaluation.genderPending.isNotEmpty() || !result.reliable) Phase.REVIEW else Phase.SAVED,
                        speciesName = resolvedSpeciesName,
                        pendingTagVisible = ocr.pendingTagVisible,
                        boxStatusReviewOnly = boxStatusUnresolved && evaluation.genderPending.isEmpty() && result.reliable,
                        shadowMethod = decision.method, shadowState = shadow,
                        purificationPreview = purificationPreview,
                        purificationPreviewSourceSpeciesId = species.id.takeIf { purificationPreview != null },
                        eligibilityVerdict = eligibilityVerdict))
                } catch (e: Exception) {
                    record.put("status", "pending")
                    record.put("targets", JSONArray())
                    record.put("diagnostic", "処理エラー：${e.javaClass.simpleName}")
                    saveRecord(context, recordId, record)
                    finish(Outcome("$ivText / 個体値のみ仮保存（解析エラー）", false, displayIvText))
                } finally { visualCrop.recycle() }
            }
        } catch (e: Exception) {
            visualCrop.recycle()
            record.put("diagnostic", "OCR開始失敗：${e.javaClass.simpleName}")
            saveRecord(context, recordId, record)
            finish(Outcome("$ivText / 個体値のみ仮保存（OCR開始失敗）", false, displayIvText))
        }
        }
    }

    fun inspectGenderFrame(frame: Image): GenderRecognizer.Result = try {
        val crop = copyNormalized(frame, 0.80, 0.40, 0.94, 0.47)
        try {
            val pixels = IntArray(crop.width * crop.height)
            crop.getPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
            GenderRecognizer.read(pixels, crop.width, crop.height)
        } finally { crop.recycle() }
    } catch (_: Exception) { GenderRecognizer.Result(GenderRecognizer.Gender.UNKNOWN, "性別画像を解析できません") }

    fun hasAppraisalBars(context: Context, frame: Image, panel: DoubleArray?): Boolean {
        if (panel == null || panel.size != 4) return false
        val crop = copyNormalized(frame, panel[0], panel[1], panel[2], panel[3])
        return try {
            val pixels = IntArray(crop.width * crop.height)
            crop.getPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
            val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("bar_color_sensitivity_v1", null)
            val sensitivity = IvBarRecognizer.Sensitivity.entries.firstOrNull { it.name == stored }
                ?: IvBarRecognizer.Sensitivity.NORMAL
            // A partial/ambiguous panel must not authorize automatic swipe or tagging.
            IvBarRecognizer.read(pixels, crop.width, crop.height, sensitivity)?.reliable == true
        } finally { crop.recycle() }
    }

    fun inspectShadowFrame(frame: Image): ShadowRecognizer.Evidence = try {
        val sample=samplePixels(frame,0.14,0.12,0.82,0.35,144,96)
        ShadowRecognizer.inspect(sample,144,96)
    } catch (_:Exception) { ShadowRecognizer.Evidence(false,"オーラ画像を解析できません") }

    fun sceneSignature(frame: Image, panel: DoubleArray?, includeCp: Boolean = true): CaptureGate.Signature {
        val cp=samplePixels(frame,0.27,0.035,0.75,0.115,64,12).map { pixel ->
            // CP glyphs are white. Ignore moving colored scenery behind the text.
            if(((pixel ushr 16)and 255)>210 && ((pixel ushr 8)and 255)>210 && (pixel and 255)>210) -1 else 0xff000000.toInt()
        }.toIntArray()
        val name=samplePixels(frame,0.02,0.89,0.98,0.995,64,12)
        val iv=if(panel!=null && panel.size==4) samplePixels(frame,panel[0],panel[1],panel[2],panel[3],64,24) else IntArray(0)
        val gender=samplePixels(frame,0.80,0.40,0.94,0.47,24,12)
        val typeBand=samplePixels(frame,0.30,0.50,0.70,0.62,48,16)
        return if(includeCp) CaptureGate.Signature(cp+name+iv+gender+typeBand,intArrayOf(cp.size,name.size,iv.size,gender.size,typeBand.size))
        else CaptureGate.Signature(name+iv+gender+typeBand,intArrayOf(name.size,iv.size,gender.size,typeBand.size))
    }

    /** The recovery panel is at the bottom; only compare the unobscured upper BOX grid. */
    fun boxViewportSignature(frame: Image, grid: DoubleArray): CaptureGate.Signature? {
        val (x1, y1, x2, y2) = grid
        val left = minOf(x1, x2)
        val right = maxOf(x1, x2)
        val top = minOf(y1, y2).coerceAtLeast(.18)
        val bottom = maxOf(y1, y2).coerceAtMost(.53)
        if (right - left < .2 || bottom - top < .12) return null
        val pixels = samplePixels(frame, left, top, right, bottom, 96, 40)
        return CaptureGate.Signature(pixels, intArrayOf(960, 960, 960, 960))
    }

    private fun samplePixels(frame:Image,x1:Double,y1:Double,x2:Double,y2:Double,w:Int,h:Int):IntArray {
        val plane=frame.planes.firstOrNull() ?: error("画像がありません")
        require(plane.pixelStride==4)
        val source=plane.buffer.duplicate()
        return IntArray(w*h){ n ->
            val x=((x1+(x2-x1)*(n%w+0.5)/w)*frame.width).toInt().coerceIn(0,frame.width-1)
            val y=((y1+(y2-y1)*(n/w+0.5)/h)*frame.height).toInt().coerceIn(0,frame.height-1)
            val at=y*plane.rowStride+x*4
            val r=source.get(at).toInt() and 255;val g=source.get(at+1).toInt() and 255;val b=source.get(at+2).toInt() and 255
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun saveRecord(context: Context, recordId: String, record: JSONObject): Boolean =
        AutoIvRecords.save(context, recordId, record)

    fun cpFrame(frame: Image): Bitmap = copyNormalized(frame, 0.27, 0.035, 0.75, 0.115)

    private fun copyNormalized(image:Image,x1:Double,y1:Double,x2:Double,y2:Double):Bitmap {
        val left = (x1*image.width).roundToInt().coerceIn(0,image.width-1)
        val right = (x2*image.width).roundToInt().coerceIn(left+1,image.width)
        val top = (y1*image.height).roundToInt().coerceIn(0,image.height-1)
        val bottom = (y2*image.height).roundToInt().coerceIn(top+1,image.height)
        return copyRegion(image,left,top,right-left,bottom-top)
    }

    internal fun copyRegion(frame: Image,l:Int,t:Int,w:Int,h:Int):Bitmap {
        val plane = frame.planes.firstOrNull() ?: throw IllegalStateException("画像がありません")
        require(plane.pixelStride == 4 && plane.rowStride >= frame.width * 4)
        val rowBytes = w*4
        val source = plane.buffer.duplicate()
        val packed = ByteBuffer.allocateDirect(rowBytes*h)
        val row = ByteArray(rowBytes)
        for (y in t until t+h) {
            source.position(y*plane.rowStride+l*4)
            source.get(row)
            packed.put(row)
        }
        packed.flip()
        return Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(packed)
        }
    }

    internal fun isTallestHeightOcr(raw: String): Boolean {
        return ReaderTallest.hasMarker(raw)
    }
}




