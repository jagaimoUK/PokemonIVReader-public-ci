package com.example.pokemonivreader

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.text.Text

/** Local OCR of name, CP and the visible type-label band. */
internal object ScreenTextRecognizer {
    data class TextResult(
        val cp: Int?,
        val nameText: String,
        val diagnostic: String,
        val rawNameText: String = "",
        val rawTypeText: String = "",
        val types: Set<String> = emptySet(),
        val rawShadowText: String = "",
        val purifyAction: Boolean = false,
        val heightText: String = "",
        val typesComplete: Boolean = false,
        val typeBadgeCount: Int? = null,
        val cpCandidates: List<Int> = emptyList(),
        val cpFramesRead: Int = 1,
        val pendingTagVisible: Boolean = false,
    )
    private val recognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val cpPattern = Regex("(?:CP|ＣＰ)\\s*[:：]?\\s*([0-9０-９]{1,5})", RegexOption.IGNORE_CASE)
    // Read the appraisal sentence, never the editable nickname above the panel.
    private val caughtPattern = Regex(
        """\bThis\s+(.{1,80}?)\s+was\s+caught\s+on\b""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    internal fun extractCaughtName(raw: String): String? {
        val normalized = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            .replace('\u00a0', ' ')
        val names = caughtPattern.findAll(normalized).map {
            it.groupValues[1].replace(Regex("\\s+"), " ").trim()
        }.filter { it.isNotBlank() }.distinct().toList()
        // If the anchors are missing or there are two different names, keep it pending.
        return names.singleOrNull()
    }

    private val typeNames = mapOf(
        "normal" to "ノーマル", "fire" to "ほのお", "water" to "みず",
        "electric" to "でんき", "grass" to "くさ", "ice" to "こおり",
        "fighting" to "かくとう", "poison" to "どく", "ground" to "じめん",
        "flying" to "ひこう", "psychic" to "エスパー", "bug" to "むし",
        "rock" to "いわ", "ghost" to "ゴースト", "dragon" to "ドラゴン",
        "dark" to "あく", "steel" to "はがね", "fairy" to "フェアリー"
    )

    private val typePatterns = typeNames.mapValues { (english, japanese) ->
        Regex("(?<![\\p{L}])(?:${Regex.escape(english)}|${Regex.escape(japanese)})(?![\\p{L}])", RegexOption.IGNORE_CASE)
    }

    internal fun extractTypes(raw: String): Set<String> {
        val text = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
        val matches = typePatterns.filterValues { it.containsMatchIn(text) }.keys.toSet()
        // Three or more distinct labels cannot describe one Pokémon.
        return matches.takeIf { it.size <= 2 } ?: emptySet()
    }

    internal var callbackExecutor: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "IvReaderOcrResults").apply { isDaemon = true }
    }

    fun warmUp() {
        val crop = Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888)
        try { recognizer.process(InputImage.fromBitmap(crop,0)).addOnCompleteListener(callbackExecutor) { crop.recycle() } }
        catch (_: Exception) { crop.recycle() }
    }

    internal fun extractCp(raw: String, allowBare: Boolean = false): Int? {
        val normalized=java.text.Normalizer.normalize(raw,java.text.Normalizer.Form.NFKC)
        val labeled=Regex("""C\s*P\s*[:.：]?\s*([0-9]{1,5})(?![0-9])""",RegexOption.IGNORE_CASE)
            .findAll(normalized).map{it.groupValues[1].toIntOrNull()}.toList()
        if(labeled.isNotEmpty())return labeled.distinct().singleOrNull()?.takeIf{it in 10..99999}
        if(!allowBare)return null
        return Regex("""^\s*([0-9]{1,5})\s*$""").find(normalized)?.groupValues?.get(1)
            ?.toIntOrNull()?.takeIf{it in 10..99999}
    }

    internal fun extractPendingTag(raw: String): Boolean {
        if (raw.isBlank()) return false
        val normalized = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
        return Regex("""(?:^|[\s・/|,])[#＃]?pending(?=$|[\s・/|,])""", RegexOption.IGNORE_CASE)
            .containsMatchIn(normalized)
    }

    fun recognize(nameCrop: Bitmap, cpCrop: Bitmap, typeCrop: Bitmap? = null,
                  shadowCrop: Bitmap? = null, cpFallback: Bitmap? = null,
                  heightCrop: Bitmap? = null,
                  pendingTagCrop: Bitmap? = null,
                  cpFrames: List<Bitmap> = emptyList(),
                  needsTypes: (String) -> Boolean = { true },
                  cpOverride: Int? = null,
                  cpReady: (Int?) -> Unit = {}, done: (TextResult) -> Unit) {
        val jobs = mutableListOf<Task<Text>>()
        var typeImage: Bitmap? = null
        var heightImage: Bitmap? = null
        fun start(crop:Bitmap)=recognizer.process(InputImage.fromBitmap(crop,0))
        fun startType():Task<Text> {
            val crop=checkNotNull(typeCrop)
            val image=if(crop.width < 800) Bitmap.createScaledBitmap(crop,crop.width*2,crop.height*2,true) else crop
            typeImage=image
            return start(image)
        }
        fun recycle(){(listOfNotNull(nameCrop,cpCrop,typeCrop,typeImage,shadowCrop,cpFallback,heightCrop,heightImage,pendingTagCrop) + cpFrames).distinct().forEach{it.recycle()}}
        val cpTask:Task<Text>?
        val nameTask:Task<Text>
        val shadowTask:Task<Text>?
        val pendingTagTask:Task<Text>?
        try {
            cpTask = if (cpOverride != null) null else {
                val firstCp=start(cpCrop).also{jobs+=it}
                firstCp.continueWithTask(callbackExecutor) { task ->
                    val raw=if(task.isSuccessful)task.result?.text.orEmpty() else ""
                    if(extractCp(raw,true)!=null || cpFallback==null) task else start(cpFallback)
                }.also{jobs+=it}
            }
            nameTask=start(nameCrop).also{jobs+=it}
            shadowTask=shadowCrop?.let{start(it).also{job->jobs+=job}}
            pendingTagTask=pendingTagCrop?.let{start(it).also{job->jobs+=job}}
        } catch (_:Exception) {
            Tasks.whenAllComplete(jobs).addOnCompleteListener(callbackExecutor) {
                recycle();done(TextResult(null,"","OCR開始失敗"))
            }
            return
        }
        Tasks.whenAllComplete(jobs).addOnCompleteListener(callbackExecutor) {
            val cpRaw=if(cpTask?.isSuccessful==true)cpTask.result?.text.orEmpty() else ""
            val primaryCp=cpOverride ?: extractCp(cpRaw,true)
            val nameRaw=if(nameTask.isSuccessful)nameTask.result?.text.orEmpty() else ""
            val name=extractCaughtName(nameRaw).orEmpty()
            val shadowRaw=if(shadowTask?.isSuccessful==true)shadowTask.result?.text.orEmpty() else ""
            val pendingTagVisible=extractPendingTag(if(pendingTagTask?.isSuccessful==true)pendingTagTask.result?.text.orEmpty() else "")
            val readTypes=typeCrop!=null && name.isNotBlank() && try { needsTypes(name) } catch (_:Exception) { false }
            // Count badges only when forms need type OCR; ordinary species stay fast.
            val badgeCount = if(readTypes && typeCrop != null) try {
                val pixels = IntArray(typeCrop.width*typeCrop.height)
                typeCrop.getPixels(pixels,0,typeCrop.width,0,0,typeCrop.width,typeCrop.height)
                TypeBandEvidence.count(pixels,typeCrop.width,typeCrop.height)
            } catch (_:Exception) { null } else null
            fun finishWithCp(typeRaw:String, heightRaw:String, cp:Int?, cpCandidates:List<Int>, framesRead:Int) {
                val types = extractTypes(typeRaw)
                recycle()
                done(TextResult(cp,name,when {
                    (cpTask != null && !cpTask.isSuccessful) || !nameTask.isSuccessful -> "OCR処理に失敗"
                    nameRaw.isBlank() -> "ポケモン名を読み取れません"
                    name.isBlank() -> "下側の捕獲文から名前を抽出できません"
                    cp==null -> "CPを読み取れません"
                    else -> ""
                },nameRaw,typeRaw,types,shadowRaw,ShadowRecognizer.hasPurifyAction(shadowRaw),heightRaw,
                    badgeCount != null && badgeCount == types.size, badgeCount, cpCandidates, framesRead, pendingTagVisible))
            }
            fun finish(typeRaw:String, heightRaw:String = "") {
                if (cpOverride != null) {
                    cpReady(cpOverride)
                    finishWithCp(typeRaw, heightRaw, cpOverride, listOf(cpOverride), 0)
                    return
                }
                if(cpFrames.isEmpty()) {
                    // A clipped CP can still look like a valid number. One frame is a candidate, not proof.
                    cpReady(null)
                    finishWithCp(typeRaw,heightRaw,null,listOfNotNull(primaryCp),1)
                    return
                }
                val retries=mutableListOf<Task<Text>>()
                try { cpFrames.forEach { retries += start(it) } } catch (_:Exception) { /* settle started tasks before recycling */ }
                Tasks.whenAllComplete(retries).addOnCompleteListener(callbackExecutor) {
                    val evidence=CpConsensus.resolve(listOf(primaryCp) + retries.map { task ->
                        if(task.isSuccessful) extractCp(task.result?.text.orEmpty(),true) else null
                    })
                    cpReady(evidence.cp)
                    finishWithCp(typeRaw,heightRaw,evidence.cp,evidence.candidates,evidence.framesRead)
                }
            }
            // Every resolved appraisal name can have TALLEST. Read the existing
            // crop on the same frame; do not request an extra capture or OCR pass.
            val readHeight=heightCrop!=null && name.isNotBlank()
            if (readHeight) {
                try {
                    val crop = checkNotNull(heightCrop)
                    val scaled = if (PumpkinForms.familyFromText(name) == null &&
                        crop.width < 500 && crop.height < 500) {
                        Bitmap.createScaledBitmap(crop, crop.width * 2, crop.height * 2, true)
                    } else crop
                    heightImage = scaled
                    val heightTask = start(scaled)
                    if (typeCrop != null && readTypes) {
                        val typeTask = runCatching { startType() }.getOrNull()
                        Tasks.whenAllComplete(listOfNotNull(heightTask, typeTask)).addOnCompleteListener(callbackExecutor) {
                            val typeRaw = if (typeTask?.isSuccessful == true) typeTask.result?.text.orEmpty() else ""
                            val heightRaw = if (heightTask.isSuccessful) heightTask.result?.text.orEmpty() else ""
                            finish(typeRaw, heightRaw)
                        }
                    } else heightTask.addOnCompleteListener(callbackExecutor) { task ->
                        finish("", if(task.isSuccessful) task.result?.text.orEmpty() else "")
                    }
                } catch (_:Exception) { finish("") }
            } else if (typeCrop != null && readTypes) {
                try { startType().addOnCompleteListener(callbackExecutor) { task -> finish(if(task.isSuccessful)task.result?.text.orEmpty() else "") } }
                catch (_:Exception){finish("")}
            } else finish("")
        }
    }
}

