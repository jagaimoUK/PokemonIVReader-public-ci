package com.example.pokemonivreader.overlayqueue

import java.text.Normalizer
import java.util.Locale

/** No game writes: conservative, deterministic decisions over observed pixels/text. */
internal object GoWorkflowPolicy {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val cx get() = (left + right) / 2
        val cy get() = (top + bottom) / 2
    }
    fun exposed(box: Box, occlusions: List<Box>): Boolean = box.right > box.left && box.bottom > box.top &&
        occlusions.none { box.left < it.right && box.right > it.left && box.top < it.bottom && box.bottom > it.top }
    data class Line(val text: String, val box: Box)
    data class Scene(
        val detail: Boolean = false, val list: Boolean = false, val rename: Boolean = false,
        val searchSuggestions: Boolean = false,
        val keyboard: Boolean = false, val cp: Int? = null, val count: Int? = null,
        val cards: List<Card> = emptyList(),
        val lines: List<Line> = emptyList(), val close: Box? = null,
        val width: Int = 0, val height: Int = 0, val visualCount: Int = 0, val diagnostic: String = "", val ok: Box? = null,
        val appraisal: Box? = null, val menu: Box? = null, val tag: Box? = null, val tagList: Boolean = false,
        val selectAll: Box? = null, val bulkTag: Box? = null, val selectedCount: Int? = null,
        val prev: Box? = null, val prevSelected: Boolean? = null, val tagDone: Box? = null,
        val tagPickerCount: Int? = null, val observedIvs: String? = null,
        val nicknameHint: GoNicknameTrigger.Hint? = null,
        val tagCancel: Box? = null,
        val appraisalDismiss: Box? = null,
        val searchSuggestionsClose: Box? = null
    )
    data class Card(val cp: Int?, val box: Box, val label: String = "", val anchor: Box = box)
    data class Choice(val index: Int, val x: Float = .5f, val y: Float = .5f)
    private val cpToken = Regex("cp([0-9]{1,5})", RegexOption.IGNORE_CASE)
    private val cpLabel = Regex("""^C\s*P\s*[:.：]?\s*([0-9]{1,5})$""", RegexOption.IGNORE_CASE)
    private val countToken = Regex("""\(\s*([0-9]{1,5}|[il])\s*\)""")
    private val countFragment = Regex("[0-9]{1,5}|[il]")
    private val counterDecoration = Regex("[q0-9/\\s]")
    private val headerWord = Regex("""(?i)(?:\btags\b|\beggs\b|\bpok[eé]mon\b|タマゴ|タグ|ポケモン)""")
    private val evolutionWord = Regex("""(?i)(?:show\s+evolutionary\s+line|進化系を表示)""")
    private val hpLabel = Regex("""\d+\s*/\s*\d+\s*(?:HP|ＨＰ)""", RegexOption.IGNORE_CASE)
    fun normalized(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

    fun sameIvs(observed: String?, expected: String?): Boolean {
        val o = observed?.let { Regex("""\d+""").findAll(it).map { m -> m.value.toInt() }.toList() } ?: return false
        val e = expected?.let { Regex("""\d+""").findAll(it).map { m -> m.value.toInt() }.toList() } ?: return false
        return o.size == 3 && e.size == 3 && o == e
    }

    /** Ranges, alternatives, duplicate CP terms and cleanup expressions cannot identify an individual. */
    fun expectedCp(search: String): Int? {
        val parts = search.split('&')
        if (parts.any { it.contains(',') || it.contains(';') || it.contains('|') }) return null
        val tokens = parts.filter { it.startsWith("cp", ignoreCase = true) }
        return tokens.singleOrNull()?.let { cpToken.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?.takeIf { it in 10..10000 }
    }
    fun expectedSpecies(search: String): String? = search.substringBefore('&').trim().takeIf {
        it.isNotBlank() && it.none { c -> c in "!,;#|" } && !it.startsWith("cp", true)
    }
    fun validNickname(s: String) = s.isNotBlank() && s.codePointCount(0, s.length) <= 12 &&
        s.none { it.isISOControl() || Character.isSurrogate(it) }

    fun isNameOk(text: String) = normalized(text) in setOf("ok", "決定", "はい")

    private fun nameOk(lines: List<Line>, height: Int): Box? {
        val matches = lines.filter { isNameOk(it.text) && it.box.cy in (height * .25f).toInt()..(height * .85f).toInt() }
            .map { it.box }
        val first = matches.minByOrNull { (it.right - it.left) * (it.bottom - it.top) } ?: return null
        // ML Kit may return the same button both as a whole line and as a word.
        return first.takeIf { matches.all { box ->
            first.cx in box.left until box.right && first.cy in box.top until box.bottom &&
                box.cx in first.left until first.right && box.cy in first.top until first.bottom
        } }
    }

    fun observe(lines: List<Line>, width: Int, height: Int, keyboard: Boolean, close: Box?,
        visualBars: List<Box> = emptyList()): Scene {
        // Preserve whole lines for names/phrases, plus word boxes for separately sized CP / digits.
        val tokens = lines.distinctBy { normalized(it.text) to it.box }
        val labels = tokens.map { normalized(it.text) }
        val rename = labels.any { GoInputLabels.isRenameDialog(it) }
        // OCR can split the parentheses and digit; join only neighboring header-row boxes.
        val headerTokens = tokens.filter { it.box.bottom < height * .20f && it.box.top >= 0 }
        val fragments = headerTokens.filter { normalized(it.text) == "(" }.mapNotNull { left ->
            val digit = headerTokens.filter { it.box.left >= left.box.right &&
                it.box.left-left.box.right <= maxOf(4,it.box.bottom-it.box.top) &&
                kotlin.math.abs(it.box.cy-left.box.cy) <= maxOf(4,it.box.bottom-it.box.top)/2 &&
                normalized(it.text).matches(countFragment) }.minByOrNull { it.box.left }
                ?: return@mapNotNull null
            val right = headerTokens.filter { normalized(it.text) == ")" && it.box.left >= digit.box.right &&
                it.box.left-digit.box.right <= maxOf(4,digit.box.bottom-digit.box.top) &&
                kotlin.math.abs(it.box.cy-digit.box.cy) <= maxOf(4,digit.box.bottom-digit.box.top)/2 }
                .minByOrNull { it.box.left } ?: return@mapNotNull null
            Line("(${digit.text})",Box(left.box.left,minOf(left.box.top,digit.box.top,right.box.top),
                right.box.right,maxOf(left.box.bottom,digit.box.bottom,right.box.bottom)))
        }
        val counts = (headerTokens + fragments).filter {
            it.box.cx in (width * .25f).toInt()..(width * .76f).toInt() &&
            it.text.none { c -> c in "&;|" } &&
            normalized(it.text).replace(countToken, "").replace(headerWord, "")
                .replace(counterDecoration, "").isBlank() }.mapNotNull { line ->
                countToken.findAll(normalized(line.text)).toList().singleOrNull()
                    ?.groupValues?.get(1)?.replace('l','1')?.replace('i','1')?.toIntOrNull()
            }.distinct()
        val count = counts.singleOrNull()
        val header = tokens.any { it.box.bottom < height * .2f && headerWord.containsMatchIn(normalized(it.text)) }
        val evolution = tokens.any { it.box.bottom < height * .4f && evolutionWord.containsMatchIn(normalized(it.text)) }
        val cpLines = cpLines(tokens)
        val detailEvidence = tokens.any { hpLabel.containsMatchIn(it.text) } &&
            (labels.any { it in setOf("power up", "強化", "stardust", "ほしのすな", "weight", "おもさ") } ||
                cpLines.any { it.box.bottom < height * .22f })
        val suggestionHeadings=tokens.filter{it.box.cy>height*.18f && it.box.cy<height*.80f}
            .map{normalized(it.text)}.filter{it in setOf("favorite","favorites","recommended","recent","see more","お気に入り","おすすめ","最近","もっと見る")}.toSet()
        val suggestions=suggestionHeadings.size>=2 && suggestionHeadings.any{it in setOf("recommended","おすすめ","see more","もっと見る")}
        val gridCpCount = cpLines.count { it.box.top > height * .16f && it.box.bottom < height * .86f }
        val gridEvidence = gridCpCount >= 2 && (visualBars.size >= 2 || gridCpCount >= 3)
        val list = !suggestions && !rename && !detailEvidence && (header || evolution ||
            (count != null && (visualBars.isNotEmpty() || cpLines.any { it.box.top > height * .14f })) ||
            gridEvidence)
        val detail = !list && !rename && detailEvidence
        val searchBottom = tokens.filter { it.box.top > height * .08f && it.box.bottom < height * .35f &&
            (it.text.contains('&') || GoInputLabels.isSearch(it.text) ||
                (it.box.bottom < height * .18f && normalized(it.text).contains(Regex("cp\\s*[0-9]")) &&
                    normalized(it.text).replace(Regex("cp\\s*[0-9]+"),"").any { c -> c.isLetter() })) }.maxOfOrNull { it.box.bottom } ?: 0
        val gridTop = maxOf((height * .14f).toInt(), searchBottom)
        val identifiedCards = if (list) cpLines.filter { it.box.top > gridTop && it.box.bottom < height * .86f }
            .map { anchor ->
                val cp = cpValue(anchor.text)!!
                val bar = visualBars.filter { b ->
                    val bw = b.right - b.left
                    kotlin.math.abs(b.cx - anchor.box.cx) < bw * 1.1f &&
                        anchor.box.bottom < b.top && anchor.box.top > b.top - bw * 3.2f
                }.maxByOrNull { it.top }
                val possibleNames = tokens.filter { line ->
                    line.box.top > anchor.box.bottom && line.box.top < (bar?.top?.toFloat() ?: (anchor.box.bottom + width * .28f)) &&
                        kotlin.math.abs(line.box.cx - anchor.box.cx) < width * .13f &&
                        line.text.any { it.isLetter() } && cpValue(line.text) == null &&
                        normalized(line.text) !in setOf("cp", "hp")
                }
                // The bottom line above the HP bar is the name, not OCR noise on the sprite.
                val label = if (bar != null) possibleNames.maxByOrNull { it.box.bottom }
                    else possibleNames.minByOrNull { it.box.top }
                val bounds = if (bar != null) Box(minOf(anchor.box.left, bar.left), anchor.box.top,
                    maxOf(anchor.box.right, bar.right), bar.bottom)
                    else if (label == null) anchor.box else Box(minOf(anchor.box.left, label.box.left), anchor.box.top,
                        maxOf(anchor.box.right, label.box.right), label.box.bottom)
                Card(cp, bounds, label?.text.orEmpty(), anchor.box)
            }.sortedWith(compareBy<Card> { it.anchor.cy / maxOf(1, width / 20) }.thenBy { it.anchor.left })
            else emptyList()
        val cards = identifiedCards.toMutableList()
        // Small grid CP can be unreadable. A verified result count plus a detected HP bar
        // permits opening a card for a LARGE detail-CP read; it never permits a rename yet.
        if (list && count != null && identifiedCards.size < count) for (bar in visualBars.filter { it.top > gridTop }) {
            if (identifiedCards.any { it.box.bottom == bar.bottom &&
                kotlin.math.abs(it.box.cx-bar.cx) < (bar.right-bar.left) }) continue
            val bw = bar.right-bar.left
            cards += Card(null,Box((bar.left-bw*.5f).toInt().coerceAtLeast(0),
                (bar.top-bw*2.6f).toInt().coerceAtLeast(gridTop+1),
                (bar.right+bw*.5f).toInt().coerceAtMost(width),bar.bottom),anchor=bar)
        }
        cards.sortWith(compareBy<Card> { it.anchor.cy / maxOf(1,width/20) }.thenBy { it.anchor.left })
        val cp = if (list) cards.singleOrNull()?.cp else
            cpLines.filter { it.box.bottom < height * .22f }.mapNotNull { cpValue(it.text) }.singleOrNull()
        return Scene(detail = detail, list = list, rename = rename, searchSuggestions=suggestions, keyboard = keyboard, cp = cp,
            count = count, cards = cards, lines = tokens, close = close, width = width, height = height,
            visualCount = if(suggestions)0 else visualBars.size, ok = if (rename) nameOk(tokens, height) else null)
    }

    private fun cpValue(s: String) = cpLabel.matchEntire(Normalizer.normalize(s.trim(), Normalizer.Form.NFKC)
        .trimEnd('.', ',', '。'))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 10..10000 }

    private fun near(a: Box, b: Box) = kotlin.math.abs(a.cx - b.cx) <= maxOf(4, (a.right-a.left)/4) &&
        kotlin.math.abs(a.cy - b.cy) <= maxOf(4, (a.bottom-a.top)/2)

    private fun cpLines(lines: List<Line>): List<Line> {
        val found = lines.mapNotNull { line ->
            if (cpValue(line.text) != null) line else if (normalized(line.text) == "cp") {
                val candidates = lines.filter { other ->
                    normalized(other.text).trimEnd('.', ',').matches(Regex("[0-9]{1,5}")) &&
                    other.box.left >= line.box.right && other.box.left - line.box.right < (other.box.bottom-other.box.top) &&
                    kotlin.math.abs(other.box.cy-line.box.cy) < (other.box.bottom-other.box.top) * .75f
                }.sortedBy { it.box.left }
                val first = candidates.firstOrNull()
                if (first == null || candidates.any { normalized(it.text) != normalized(first.text) &&
                    near(it.box,first.box) }) null else Line("CP${first.text.trim()}", Box(line.box.left,
                    minOf(line.box.top,first.box.top),first.box.right,maxOf(line.box.bottom,first.box.bottom)))
            } else null
        }
        val unique = mutableListOf<Line>()
        for (line in found.filter { cpValue(it.text) != null }.sortedBy { it.box.right-it.box.left }) {
            if (unique.none { cpValue(it.text) == cpValue(line.text) && near(it.box,line.box) }) unique += line
        }
        return unique
    }

    fun detailCloseLabels(scene: Scene): List<Box> {
        if (!scene.detail || scene.keyboard || scene.rename || scene.tagList) return emptyList()
        return scene.lines.filter {
            normalized(it.text) in setOf("×", "✕", "✖") &&
                it.box.cx in (scene.width * .28f).toInt()..(scene.width * .72f).toInt() &&
                it.box.cy in (scene.height * .78f).toInt() until scene.height
        }.map { it.box }.distinct()
    }

    fun searchSuggestionsCloseRegion(scene: Scene): Box? {
        if (!scene.searchSuggestions || scene.keyboard || scene.detail || scene.rename || scene.tagList ||
            scene.width <= 0 || scene.height <= 0) return null
        // The sheet's floating control is below the search field and away from its right edge.
        // This bounds recognition only. The tap always uses the detected control's position.
        return Box((scene.width * .30f).toInt(), (scene.height * .70f).toInt(),
            (scene.width * .70f).toInt(), scene.height)
    }

    fun searchSuggestionsCloseLabels(scene: Scene, region: Box): List<Box> =
        scene.lines.filter {
            normalized(it.text) in setOf("×", "✕", "✖") &&
                it.box.cx in region.left until region.right && it.box.cy in region.top until region.bottom
        }.map { it.box }.distinct()

    fun tagPickerCancel(scene: Scene): Box? {
        if (!scene.tagList || scene.keyboard || scene.rename) return null
        return scene.lines.filter {
            normalized(it.text) in setOf("cancel", "キャンセル", "取り消し", "×") &&
                it.box.cy in 0 until scene.height &&
                (it.box.cy < scene.height * .2f || it.box.cy > scene.height * .72f) &&
                it.box != scene.tagDone
        }.map { it.box }.distinct().singleOrNull()
    }

    fun searchNeedsSubmit(scene: Scene, requireCount: Boolean = true): Boolean =
        scene.keyboard && !scene.detail && !scene.rename && !scene.tagList &&
            (scene.searchSuggestions || !scene.list || (requireCount && scene.count == null) || scene.count == 0 || scene.cards.isEmpty())

    /** A box list alone is insufficient evidence to remove tags from every result. */
    fun showsPrevSearch(scene: Scene, query: String): Boolean {
        if (!scene.list || scene.searchSuggestions || scene.height <= 0) return false
        fun compact(text: String) = normalized(text).replace(" ", "")
        val parts = query.split('&')
        val tag = SelectionTagPolicy.tagInQuery(query) ?: return false
        val prev = parts.indexOfFirst { it.trim().equals("#$tag", ignoreCase = true) }
        if (prev <= 0) return false
        val prefix = compact(parts.take(prev + 1).joinToString("&"))
        val expected = compact(GoHoldSearch.exclude(query))
        fun matchesCandidate(raw: String): Boolean {
            val cleaned = raw.trim()
                .replace(Regex("[×✕✖⊗]+$"), "")
                .replace(Regex("\\s+[xX]+$"), "")
                .trim()
            val hadEllipsis = cleaned.endsWith("...") || cleaned.endsWith("…")
            val text = compact(cleaned).trimEnd('.', '…')
            if (text.isEmpty()) return false
            val matchesPrefix = text == prefix || text.startsWith("$prefix&")
            if (!matchesPrefix || !expected.startsWith(text)) return false
            return text != prefix || expected == prefix || hadEllipsis
        }
        val minY = (scene.height * .06f).toInt()
        val maxY = (scene.height * .30f).toInt()
        val barLines = scene.lines.filter { it.box.cy in minY..maxY }
            .sortedWith(compareBy<Line> { it.box.top }.thenBy { it.box.left })
        if (barLines.any { matchesCandidate(it.text) }) return true
        val rowTol = maxOf(12, scene.height / 45)
        for (start in barLines) {
            if (headerWord.matches(normalized(start.text))) continue
            var curRight = start.box.right
            val merged = StringBuilder(start.text)
            for (other in barLines) {
                if (other === start) continue
                if (kotlin.math.abs(other.box.cy - start.box.cy) > rowTol) continue
                val overlapTol = maxOf(4, (other.box.right - other.box.left) / 4)
                if (other.box.left < curRight - overlapTol) continue
                merged.append(other.text)
                curRight = maxOf(curRight, other.box.right)
                if (matchesCandidate(merged.toString())) return true
            }
        }
        return false
    }

    /** OCR fallback when GO does not expose the search box to accessibility. */
    fun showsIndividualSearch(scene: Scene, query: String): Boolean {
        if (!scene.list || scene.searchSuggestions || scene.height <= 0) return false
        fun compact(text: String) = normalized(text).replace(" ", "")
        val expected = compact(query)
        return scene.lines.any { line ->
            line.box.cy in (scene.height * .06f).toInt()..(scene.height * .30f).toInt() &&
                compact(line.text.trimEnd(' ', '×', '✕', '✖', '⊗')) == expected
        }
    }

    fun sameResults(a: Scene, b: Scene, compareLabels: Boolean = true, allowUnknownCount: Boolean = false): Boolean {
        val sameCount = if (allowUnknownCount && (a.count == null || b.count == null)) {
            a.cards.isNotEmpty() && b.cards.isNotEmpty()
        } else {
            a.count != null && a.count == b.count
        }
        return a.list && b.list && a.keyboard == b.keyboard &&
            sameCount && a.width == b.width && a.height == b.height &&
            a.cards.size == b.cards.size && a.cards.zip(b.cards).all { (x,y) ->
                x.cp == y.cp && (!compareLabels || normalized(x.label) == normalized(y.label)) &&
                    kotlin.math.abs(x.anchor.cx-y.anchor.cx) <= maxOf(3,a.width/100) &&
                    kotlin.math.abs(x.anchor.cy-y.anchor.cy) <= maxOf(3,a.width/100)
            }
    }

    fun fastLabelEligible(search: String, scene: Scene): Boolean {
        val card=scene.cards.singleOrNull() ?: return false
        val species=expectedSpecies(search) ?: return false
        val special=listOf("shadow","alola","galar","hisui","paldea")
        val specialFilter=search.split('&').any { token -> !token.startsWith('!') && special.any { token.contains(it,true) } }
        return scene.count==1 && card.cp!=null && !specialFilter && normalized(card.label)==normalized(species)
    }

    fun progress(scene: Scene): String = "一覧:${if (scene.list) "検出" else "未検出"} / 件数:${scene.count ?: "不明"}" +
        " / カード:${scene.cards.size} / CP読取:${scene.cards.count { it.cp != null }} / HPバー:${scene.visualCount} / キーボード:${if (scene.keyboard) "開" else "閉"}"

    fun nameOnDetail(s: Scene): String? = detailNameLine(s)?.text

    private fun detailNameCandidates(s: Scene): List<Line> = s.lines.filter { it.box.cy in
        (s.height * .25f).toInt()..(s.height * .46f).toInt() && it.text.isNotBlank() &&
            !hpLabel.containsMatchIn(it.text) && cpValue(it.text) == null && it.text.any { c -> c.isLetter() } }

    fun detailNameLine(s: Scene): Line? = detailNameCandidates(s).singleOrNull()

    /** OCR can include scenery or other labels in the same vertical band. Reuse the
     * HP readout that established this detail screen to locate the name above it. */
    fun pencilNameLine(s: Scene): Line? {
        if (!s.detail || s.rename || s.tagList || s.keyboard || s.list) return null
        val center = s.width * .5f
        val hp = s.lines.filter {
            kotlin.math.abs(it.box.cx - center) <= s.width * .14f &&
                hpLabel.containsMatchIn(it.text)
        }.distinctBy { it.box }.singleOrNull()
        val candidates = detailNameCandidates(s).filter {
            kotlin.math.abs(it.box.cx - center) <= s.width * .14f &&
                (hp == null || hp.box.top - it.box.bottom in 0..(s.height * .085f).toInt())
        }
        return candidates.distinctBy { it.box }.singleOrNull()
    }

    fun matchesDetailNickname(scene: Scene, nickname: String): Boolean {
        if (scene.width <= 0 || scene.height <= 0 || nickname.isBlank()) return false
        val boxes = scene.lines.filter {
            it.text == nickname && it.box.cy in (scene.height * .25f).toInt()..(scene.height * .46f).toInt() &&
                it.box.cx in (scene.width * .25f).toInt()..(scene.width * .75f).toInt()
        }.map { it.box }.distinct()
        val first = boxes.firstOrNull() ?: return false
        return boxes.all { box ->
            first.cx in box.left until box.right && first.cy in box.top until box.bottom &&
                box.cx in first.left until first.right && box.cy in first.top until first.bottom
        }
    }

    fun saved(scene: Scene, expectedCp: Int?, nickname: String): Boolean =
        scene.detail && !scene.rename && !scene.keyboard && (expectedCp == null || scene.cp == expectedCp) &&
            scene.lines.count { it.box.cy in (scene.height * .25f).toInt()..(scene.height * .53f).toInt() &&
                it.text == nickname } == 1

    private val enHeaderChrome = Regex("""^(?:pok[eé]mon|eggs|tags)(?:\s*\(\s*[0-9,]+\s*\))?$""")
    private val jaHeaderChrome = Regex("""^(?:ポケモン|タマゴ|タグ)(?:\s*\(\s*[0-9,]+\s*\))?$""")
    private val enBottomChrome = Regex("""^(?:tag|transfer)\s*\(\s*[0-9,]+\s*\)$""")
    private val jaBottomChrome = Regex("""^(?:タグ|博士に送る)\s*\(\s*[0-9,]+\s*\)$""")
    private val enTagPickerChrome = Regex("""^tag\s+[0-9,]+\s+pok[eé]mon$""")
    private val jaTagPickerChrome = Regex("""^(?:[0-9,]+匹.*タグ.*|タグ.*[0-9,]+匹.*)$""")
    private val enEmptyChrome = Regex("""^no\s+(?:pok[eé]mon|results)\b.*""")
    private val jaEmptyChrome = Regex("""^(?:該当するポケモンがいません|ポケモンが見つかりませんでした|検索結果がありません)[。!]?$""")
    private val enChromeLabels = setOf(
        "select all", "deselect all", "unselect all",
        "search pokémon", "search pokemon", "show evolutionary line",
        "recommended", "see more", "power up", "stardust", "weight", "appraise",
        "unfavorite", "add to favorites", "remove from favorites",
        "edit nickname", "edit name", "set nickname", "change nickname", "change name",
    )
    private val jaChromeLabels = setOf(
        "すべて選択", "すべて選択解除", "全選択解除", "すべての選択を解除",
        "ポケモンを検索", "進化系を表示",
        "おすすめ", "もっと見る", "強化", "ほしのすな", "おもさ",
        "ポケモンを調べてもらう", "個体値を調べる", "個体値を調べてもらう",
        "お気に入りを解除", "お気に入りにする",
        "ニックネームを変更", "名前を変更", "ニックネームの変更", "名前の変更",
    )
    private val enAccessibilityChrome = enChromeLabels + setOf(
        "search", "favorites", "favorite", "rename", "nickname",
        "clear", "clear search", "clear search text",
    )
    private val jaAccessibilityChrome = jaChromeLabels + setOf(
        "検索", "お気に入り", "ニックネーム",
        "検索をクリア", "検索欄をクリア", "検索を消去",
    )

    /** Infer Pokémon GO's UI language strictly from unambiguous GO UI chrome.
     * Returns null when no chrome is detected or when EN and JA chrome conflict. */
    fun detectGoLocale(
        scene: Scene? = null,
        accessibilityLabels: Collection<String> = emptyList(),
    ): Locale? {
        var en = false
        var ja = false
        for (raw in accessibilityLabels) {
            val text = normalized(raw)
            if (text.isEmpty()) continue
            if (text in enAccessibilityChrome || enHeaderChrome.matches(text) ||
                enBottomChrome.matches(text) || enTagPickerChrome.matches(text) ||
                enEmptyChrome.matches(text)) en = true
            if (text in jaAccessibilityChrome || jaHeaderChrome.matches(text) ||
                jaBottomChrome.matches(text) || jaTagPickerChrome.matches(text) ||
                jaEmptyChrome.matches(text)) ja = true
        }
        if (scene != null) {
            val h = scene.height
            for (line in scene.lines) {
                val text = normalized(line.text)
                if (text.isEmpty()) continue
                val inHeader = h <= 0 || line.box.cy < h * .22f
                val inSearchBar = h > 0 && line.box.cy < h * .26f
                val inBottom = h <= 0 || line.box.cy > h * .70f
                if (text in enChromeLabels ||
                    (inHeader && enHeaderChrome.matches(text)) ||
                    (inSearchBar && text == "search") ||
                    (scene.searchSuggestions && text == "favorites") ||
                    (inBottom && enBottomChrome.matches(text)) ||
                    enTagPickerChrome.matches(text) ||
                    enEmptyChrome.matches(text)) en = true
                if (text in jaChromeLabels ||
                    (inHeader && jaHeaderChrome.matches(text)) ||
                    (inSearchBar && text == "検索") ||
                    (scene.searchSuggestions && text == "お気に入り") ||
                    (inBottom && jaBottomChrome.matches(text)) ||
                    jaTagPickerChrome.matches(text) ||
                    jaEmptyChrome.matches(text)) ja = true
            }
        }
        return when {
            en && !ja -> Locale.ENGLISH
            ja && !en -> Locale.JAPANESE
            else -> null
        }
    }
}

/** Observations prove transitions; timers only bound retries. No per-single-result prompt. */
internal class GoIndividualWorkflow(
    private val handler: android.os.Handler,
    private val item: OverlayQueueStore.Item,
    private val target: GoTextInputAccessibilityService.Target,
    private val port: Port,
    private val done: (Boolean, String) -> Unit
) {
    interface Port {
        fun stopped(stage: Stage, reason: String, scene: GoWorkflowPolicy.Scene?) {}
        fun metric(event: String, elapsed: Long, success: Boolean = true) {}
        fun foreground(): Boolean
        fun nameEditorOpeningOnSameGameWindow(): Boolean = false
        fun requestForeground() {}
        fun taggingEnabled(): Boolean = false
        fun reserveKeepTag(): Boolean = true
        fun recordKeepTagCompletion(): Boolean = true
        fun keepTagPreviouslyCompleted(): Boolean = false
        fun individualChecks(): GoIndividualChecks? = null
        fun requireMutationProof(): Boolean = false
        fun searchStillActive(scene: GoWorkflowPolicy.Scene): Boolean = false
        fun chainName(): Boolean = false
        fun continuingSequence(): Boolean = false
        fun observationIssue(): String = "画面取得またはOCRの結果がありません"
        fun observe(result: (GoWorkflowPolicy.Scene?) -> Unit)
        fun enter(target: GoTextInputAccessibilityService.Target, text: String, result: (Boolean, String) -> Unit)
        fun enterName(text: String, hint: GoNicknameTrigger.Hint?, result: (Boolean, String) -> Unit) =
            enter(GoTextInputAccessibilityService.Target.NICKNAME, text, result)
        fun nameKeyboardVisible(): Boolean?
        fun closeNameKeyboard(imeVisible: Boolean) {}
        fun verifiedNameEditor(): Boolean = false
        fun verifiedNameWrite(): Boolean = false
        fun nameOkBlocked(reason: String) {}
        fun canRecoverNameEdit(): Boolean = false
        fun hideInterruptedNameKeyboard(): Boolean = false
        fun recoverNameEdit(cancel: GoWorkflowPolicy.Box): Boolean = false
        fun nameEditClosed() {}
        fun nameSaved() {}
        fun manualTagging(): Boolean = false
        fun resumeSavedName(): Boolean = false
        fun checkpointNameSaved(): Boolean = true
        fun nameSaveEvidence(cpMatches: Boolean?, nicknameMatches: Boolean) {}
        fun tapNameOk(box: GoWorkflowPolicy.Box, allowNode: Boolean, completed: (Boolean) -> Unit): NameOkAction =
            if (tap(box)) NameOkAction.TOUCH else NameOkAction.REJECTED
        fun finishAfterName(): Boolean = false
        fun skipUnreadableCp(): Boolean = false
        fun submitSearch()
        fun searchConfirmationPending(scene: GoWorkflowPolicy.Scene): String? = null
        fun tap(box: GoWorkflowPolicy.Box): Boolean
        fun tapResult(box: GoWorkflowPolicy.Box): Boolean = tap(box)
        fun tapGoExit(box: GoWorkflowPolicy.Box): Boolean = tap(box)
        fun tapSearchSuggestionsClose(box: GoWorkflowPolicy.Box): Boolean = tapGoExit(box)
        fun openAppraisal(scene: GoWorkflowPolicy.Scene): Boolean = false
        fun choose(scene: GoWorkflowPolicy.Scene, result: (GoWorkflowPolicy.Choice?) -> Unit)
        fun dismissChoice() {}
        fun cardTap(card: GoWorkflowPolicy.Card, choice: GoWorkflowPolicy.Choice?, scene: GoWorkflowPolicy.Scene): GoWorkflowPolicy.Box = card.box
        fun fastResult(scene: GoWorkflowPolicy.Scene): Boolean = false
        fun verifiedResult(scene: GoWorkflowPolicy.Scene) {}
        fun failedResult(scene: GoWorkflowPolicy.Scene) {}
        fun learnCard(choice: GoWorkflowPolicy.Choice) {}
        fun hint(message: String, confirm: (() -> Unit)? = null)
    }
    enum class Stage { PREPARE, INPUT, RESULTS, CHOICE, DETAIL, NAME_INPUT, NAME_CONFIRM, SAVE, TAG_MENU, TAG_PICK, TAG_VERIFY, TAG_RETURN, TAG_EXISTING_RETURN, RETURN, DONE, STOPPED }
    enum class NameOkAction { REJECTED, NODE, TOUCH }
    private companion object {
        const val OBSERVATION_INTERVAL_MS = 260L
        const val NAME_OK_SETTLE_MS = 650L
        const val NAME_SAVE_CONFIRM_MS = 5_000L
    }
    private var stageStarted = android.os.SystemClock.elapsedRealtime()
    private val tagMenuRecovery = GoStepRecovery(settleFrames = 7, maxRetries = 1, failFastFrames = 8)
    private val tagPickOpenRecovery = GoStepRecovery(settleFrames = 7, maxRetries = 1, failFastFrames = 8)
    private val tagVerifyRecovery = GoStepRecovery(settleFrames = 0, maxRetries = 0, failFastFrames = 14)
    private val tagDoneRecovery = GoStepRecovery(settleFrames = 8, maxRetries = 1, failFastFrames = 8)
    var stage = Stage.PREPARE
        private set(value) {
            if (field != value) {
                val time = android.os.SystemClock.elapsedRealtime()
                port.metric("phase_${field.name}", time - stageStarted, value != Stage.STOPPED)
                stageStarted = time
                tagMenuRecovery.reset()
                tagPickOpenRecovery.reset()
                tagVerifyRecovery.reset()
                tagDoneRecovery.reset()
            }
            field = value
        }
    private var completedFrom: Stage? = null
    val lastActiveStage: Stage get() = completedFrom ?: stage
    val tagName: String = SelectionTagPolicy.tagForTarget(item.targetName)
    private val cp = GoWorkflowPolicy.expectedCp(item.search)
    private val species = GoWorkflowPolicy.expectedSpecies(item.search)
    private var closed = false
    private var busy = false
    private var repeats = 0
    private var deadline = 0L
    private val pump = GoInputPump(handler, ::poll)
    private var returnCp: Int? = null
    private enum class Exit { DETAIL, TAG_PICKER }
    private var pendingExit: Exit? = null
    // A close transition must not shorten the remaining budget for later candidates.
    private var individualDetailExitDeadline: Long? = null
    private val appraisalExit = GoAppraisalExit()
    private var tagPickerDetailFrames = 0
    private var reusingSearch = false
    private var searchRetried = false
    private val checks = port.individualChecks()
    private val ivMatches = mutableListOf<Int>()
    private var appraisalResult: Boolean? = null
    private var selectedCandidate = -1
    private var originalCandidates: GoWorkflowPolicy.Scene? = null
    private val verifyMutation = port.requireMutationProof()
    private val guardTagSelection = verifyMutation || (checks != null && port.taggingEnabled())
    private var tagVerified = false
    private var keepTagReserved = false
    private var namePhase = false
    private var nameOkAttempts = 0
    private var nameOkCompleted: Boolean? = null
    private var nameOkCompletedAt: Long? = null
    private var nameOkAction = NameOkAction.REJECTED
    private var nameOkSentAt = 0L
    private var previousNameOk: Pair<Boolean, GoWorkflowPolicy.Box>? = null
    private var closingInterruptedNameEdit = false
    private var interruptedNameCancelRequested = false
    private var interruptedNameKeyboardRequested = false
    private var lastObservationAt: Long? = null
    private var previousResults: GoWorkflowPolicy.Scene? = null
    private var emptyResultsSince: Long? = null
    private var chosenScene: GoWorkflowPolicy.Scene? = null
    private var choice: GoWorkflowPolicy.Choice? = null
    private var opened = false
    private var resultVerified = false
    private var candidateIndex = 0
    private var multiCandidate = false
    private var ivMatched = false
    private var appraisalMenuRequested = false
    private var appraisalRequested = false
    private val individualAppraisal = GoAppraisalNavigation.Progress()
    private var mismatchReturning = false
    private var lastBlocker = "画面の確認待ち"
    private var suggestionsCloseAttempted = false
    private var lastScene: GoWorkflowPolicy.Scene? = null
    private var lastHint = ""
    private var lastTapResults: GoWorkflowPolicy.Scene? = null
    private val activeClock = GoActiveClock()
    private var observationEpoch = 0
    private fun now() = activeClock.now()
    fun needsResultGeometry(): Boolean = target == GoTextInputAccessibilityService.Target.SEARCH &&
        stage in setOf(Stage.PREPARE, Stage.RESULTS, Stage.DETAIL)
    fun needsSearchSuggestionsClose(): Boolean =
        checks != null && stage == Stage.RESULTS && !suggestionsCloseAttempted
    fun mayCloseNameKeyboard(): Boolean =
        !closed && stage == Stage.NAME_CONFIRM && now() < deadline

    fun needsResultRecovery(): Boolean = needsResultGeometry() || stage == Stage.RETURN
    fun allowsResultRecovery(s: GoWorkflowPolicy.Scene): Boolean = checks == null ||
        (stage == Stage.RESULTS && (!s.list || s.cards.size < maxOf(s.count ?: 0, s.visualCount)))
    fun precisionCp(): Int? = cp.takeIf { checks == null || (checks == GoIndividualChecks.STRICT && stage == Stage.RESULTS) }
    fun needsIndividualIvs(): Boolean = checks == null || (stage == Stage.DETAIL && multiCandidate) ||
        (stage == Stage.PREPARE && target == GoTextInputAccessibilityService.Target.NICKNAME &&
            checks == GoIndividualChecks.STRICT)
    fun needsPencilHint(): Boolean = stage == Stage.DETAIL ||
        (stage == Stage.PREPARE && target == GoTextInputAccessibilityService.Target.NICKNAME)
    fun appraisalPanelExpected(): Boolean = checks != null && needsIndividualIvs() && individualAppraisal.panelExpected
    fun mayDismissInitialAppraisal(): Boolean = stage == Stage.PREPARE &&
        target == GoTextInputAccessibilityService.Target.SEARCH
    fun awaitingAppraisalExit(): Boolean = appraisalExit.awaitingConfirmation
    fun needsTextPrecision(s: GoWorkflowPolicy.Scene): Boolean = when(stage) {
        Stage.PREPARE -> if (checks == null) !s.rename || needsInterruptedNamePrecision(s) else needsInterruptedNamePrecision(s)
        Stage.DETAIL -> checks == null
        Stage.RESULTS -> checks == null || !s.list ||
            s.cards.size < maxOf(s.count ?: 0, s.visualCount) ||
            checks == GoIndividualChecks.STRICT && s.cards.any { it.cp == null }
        Stage.NAME_CONFIRM, Stage.SAVE -> if (checks != null && plainDetail(s))
            checks == GoIndividualChecks.STRICT && !savedName(s)
        else !savedName(s) &&
            !(s.ok != null && matchesSaveDialog(s))
        Stage.TAG_RETURN -> if (checks != null && checks != GoIndividualChecks.STRICT) !plainDetail(s)
            else !(GoWorkflowPolicy.saved(s,null,item.nickname) && s.lines.any { GoWorkflowPolicy.normalized(it.text)==tagName })
        else -> true
    }
    fun needsInterruptedNamePrecision(s: GoWorkflowPolicy.Scene): Boolean =
        stage == Stage.PREPARE && verifyMutation && s.rename && port.canRecoverNameEdit() &&
            (!matchesNameDialog(s) || interruptedNameCancel(s) == null)
    fun needsMenu(): Boolean = port.taggingEnabled() && !tagVerified &&
        (stage in setOf(Stage.NAME_CONFIRM, Stage.SAVE, Stage.TAG_MENU) || (verifyMutation && stage == Stage.DETAIL)) ||
        port.resumeSavedName() && stage == Stage.PREPARE ||
        checks != null && ((stage == Stage.DETAIL && multiCandidate) ||
            (stage == Stage.PREPARE && target == GoTextInputAccessibilityService.Target.NICKNAME &&
                checks == GoIndividualChecks.STRICT))
    fun needsClose(scene: GoWorkflowPolicy.Scene): Boolean = pendingExit == null && when (stage) {
        Stage.PREPARE -> plainDetail(scene) && (target == GoTextInputAccessibilityService.Target.SEARCH || checks == GoIndividualChecks.STRICT)
        Stage.DETAIL -> opened && plainDetail(scene) &&
            (multiCandidate || (port.continuingSequence() && item.nickname.isBlank()))
        Stage.RETURN -> sameDetailToClose(scene)
        Stage.TAG_RETURN, Stage.TAG_EXISTING_RETURN -> if (checks == null) savedName(scene) else plainDetail(scene)
        Stage.NAME_CONFIRM, Stage.SAVE -> if (checks != null) plainDetail(scene)
            else GoWorkflowPolicy.saved(scene, null, item.nickname) &&
                (!port.taggingEnabled() || hasDetailPrevTag(scene))
        else -> false
    }
    fun start() {
        if (item.requireUniqueIvMatch && (target != GoTextInputAccessibilityService.Target.SEARCH ||
                checks == null || checks == GoIndividualChecks.NONE || item.ivs.isNullOrBlank())) {
            finish(false, "同じ検索条件のため、個体値を照合できる検索から再開してください")
            return
        }
        if (verifyMutation && (target != GoTextInputAccessibilityService.Target.SEARCH ||
                !GoSearchIntent.isIndividualQuery(item.search))) {
            finish(false, "名前・タグ操作の前に個体の検索式を照合してください")
            return
        }
        if (target == GoTextInputAccessibilityService.Target.SEARCH && (cp == null || species == null)) { finish(false, "個体を特定できる種名と単一CPが必要です"); return }
        if (target == GoTextInputAccessibilityService.Target.NICKNAME && !GoWorkflowPolicy.validNickname(item.nickname)) {
            finish(false, "名前は12文字以内で指定してください。未入力のまま停止しました"); return
        }
        val preparationBudget = if (target == GoTextInputAccessibilityService.Target.SEARCH && port.continuingSequence())
            12_000L else 60_000L
        deadline = now() + preparationBudget
        if (target == GoTextInputAccessibilityService.Target.NICKNAME && port.foreground() &&
            checks != GoIndividualChecks.STRICT && !port.resumeSavedName()) enterName() else pump.wake()
    }
    fun cancel(message: String = "停止しました。チェックは付けていません。再試行できます") = finish(false, message)
    fun wake() {
        if (closed) return
        if (!port.foreground()) {
            activeClock.pause(); observationEpoch++
            repeats = 0; previousResults = null; previousNameOk = null; lastObservationAt = null
            emptyResultsSince = null
        }
        pump.wake()
    }
    private fun finish(ok: Boolean, message: String) {
        if (closed) return
        if (!ok) {
            port.metric("failure_${stage.name}", android.os.SystemClock.elapsedRealtime() - stageStarted, false)
            port.stopped(stage, message, lastScene)
        }
        completedFrom = stage
        closed = true; stage = if (ok) Stage.DONE else Stage.STOPPED
        if (!ok && !resultVerified && target == GoTextInputAccessibilityService.Target.SEARCH) lastTapResults?.let(port::failedResult)
        pump.close(); port.dismissChoice(); port.hint(message); done(ok, message)
    }
    private fun enterSearch() {
        reusingSearch = false
        suggestionsCloseAttempted = false
        stage = Stage.INPUT
        port.hint("検索欄を確認・入力しています")
        port.enter(GoTextInputAccessibilityService.Target.SEARCH, item.search) { ok, message ->
            if (closed) return@enter
            if (!ok) finish(false, message) else {
                stage = Stage.RESULTS; repeats = 0; deadline = now() + 25_000L
                previousResults = null; emptyResultsSince = null
                port.hint("検索結果を確認しています"); pump.wake()
            }
        }
    }
    private fun enterName(hint: GoNicknameTrigger.Hint? = null) {
        namePhase=true
        if(!GoWorkflowPolicy.validNickname(item.nickname)){finish(false,"名前は12文字以内で指定してください");return}
        stage = Stage.NAME_INPUT
        port.hint("名前欄を確認・置換しています")
        port.enterName(item.nickname, hint) { ok, message ->
            if (closed) return@enterName
            if (!ok) finish(false, message) else {
                stage = Stage.NAME_CONFIRM; repeats = 0; deadline = now() + 25_000L
                port.hint(if (checks == null) "名前を照合しました。ゲーム側OKを確認中"
                    else "名前の入力を送信しました。ゲーム側OKを確認中")
                pump.wake()
            }
        }
    }
    private fun poll() {
        if (closed) return
        if (awaitForeground()) return
        if (busy) { pump.schedule(120); return }
        if (stage == Stage.NAME_INPUT || stage == Stage.INPUT) return
        if (now() >= minOf(deadline, individualDetailExitDeadline ?: deadline)) {
            finish(false, "確認できず停止：$lastBlocker。画面を確認して再試行してください")
            return
        }
        if (stage == Stage.PREPARE && target == GoTextInputAccessibilityService.Target.NICKNAME &&
            checks != GoIndividualChecks.STRICT && !port.resumeSavedName()) { enterName(); return }
        if (stage == Stage.CHOICE) { pump.schedule(250); return }
        if (stage == Stage.NAME_CONFIRM || stage == Stage.SAVE) {
            val keyboard = port.nameKeyboardVisible()
            if (keyboard != false) {
                previousNameOk = null
                if (keyboard == true) lastScene = GoWorkflowPolicy.Scene(keyboard = true)
                if (mayCloseNameKeyboard()) port.closeNameKeyboard(imeVisible = keyboard == true)
                blocked(if (keyboard == true) "名前入力後のキーボードが閉じるのを確認中"
                    else "名前入力後のキーボードの状態を確認中")
                pump.schedule(220)
                return
            }
        }
        val remaining = lastObservationAt?.let { OBSERVATION_INTERVAL_MS - (now() - it) } ?: 0L
        if (remaining > 0) { pump.schedule(remaining); return }
        lastObservationAt = now(); busy = true
        val epoch = observationEpoch
        pump.schedule(120) // Keep focus/deadline suspension responsive during asynchronous OCR.
        port.observe { scene ->
            busy = false
            if (closed) return@observe
            if (awaitForeground()) return@observe
            if (epoch != observationEpoch) { pump.wake(); return@observe }
            if (scene != null) accept(scene) else {
                repeats = 0; previousResults = null; previousNameOk = null
                emptyResultsSince = null
                blocked(port.observationIssue())
            }
            if (!closed) pump.schedule(lastObservationAt?.let { maxOf(0L,OBSERVATION_INTERVAL_MS-(now()-it)) } ?: 250L)
        }
    }
    private fun awaitForeground(): Boolean {
        if (port.foreground()) { activeClock.resume(); return false }
        if ((verifyMutation || port.manualTagging()) && (opened || resultVerified || namePhase)) {
            if (stage == Stage.NAME_INPUT && port.nameEditorOpeningOnSameGameWindow()) {
                // The input pump still requires GO focus and a verified rename editor before writing.
                activeClock.pause(); observationEpoch++
                pump.schedule(250)
                return true
            }
            finish(false, "個体確認後にGOから離れたため、一覧から再試行してください")
            return true
        }
        activeClock.pause(); observationEpoch++
        repeats = 0; previousResults = null; previousNameOk = null; lastObservationAt = null
        emptyResultsSince = null
        blocked("処理を保持しています。GOに戻して続行します")
        port.requestForeground(); pump.schedule(250)
        return true
    }
    private fun accept(s: GoWorkflowPolicy.Scene) {
        lastScene = s
        if (!s.list || s.keyboard || (s.count != null && s.count != 0) || s.cards.isNotEmpty() || s.visualCount > 0)
            emptyResultsSince = null
        // PREPARE may start on a different Pokémon. Writes require this run's verified result.
        if (checks == null && target == GoTextInputAccessibilityService.Target.SEARCH && (!namePhase || verifyMutation) && stage != Stage.PREPARE && (s.detail || s.rename) && s.cp != null && s.cp != cp) {
            finish(false, "CP不一致：対象CP$cp／画面CP${s.cp}。処理を停止しました"); return
        }
        when (stage) {
            Stage.PREPARE -> {
                if (target == GoTextInputAccessibilityService.Target.SEARCH) {
                    if (appraisalExit.awaitingConfirmation && !waitForAppraisalClose(s)) return
                    if (s.appraisalDismiss != null && !s.keyboard && !s.rename && !s.tagList && !s.list &&
                        !s.searchSuggestions && s.selectAll == null && s.bulkTag == null) {
                        waitForAppraisalClose(s)
                        return
                    }
                    if (s.rename) {
                        if (pendingExit == null) recoverInterruptedName(s)
                        return
                    }
                    if ((s.list || s.searchSuggestions || s.keyboard || s.cards.isNotEmpty()) && !s.detail && !s.tagList) {
                        if (pendingExit != null && (!normalList(s) || s.keyboard)) return
                        pendingExit = null
                        port.nameEditClosed()
                        if (checks == null && !closingInterruptedNameEdit && reusableSearch(s)) {
                            reusingSearch = true
                            stage = Stage.RESULTS
                            deadline = now() + 25_000L
                            previousResults = s
                            blocked("表示済みの検索結果を確認しています")
                        } else enterSearch()
                    } else if (s.tagList && s.tagPickerCount == 1 &&
                        (port.continuingSequence() || verifyMutation) && pendingExit != Exit.DETAIL) {
                        tagPickerDetailFrames = 0
                        requestExit(Exit.TAG_PICKER, s.tagCancel, "タグ画面のキャンセル")
                    } else if (plainDetail(s)) {
                        if (pendingExit == Exit.TAG_PICKER) {
                            if (++tagPickerDetailFrames < 2) return
                            pendingExit = null
                        }
                        port.nameEditClosed()
                        if (pendingExit != Exit.DETAIL && s.observedIvs != null && !waitForAppraisalClose(s)) return
                        requestExit(Exit.DETAIL, s.close, "詳細画面の×")
                    } else if (port.continuingSequence() || pendingExit != null) {
                        blocked("次の検索を始めるためポケモン一覧の表示を待っています（${GoWorkflowPolicy.progress(s)}）")
                    } else {
                        finish(false,"検索入力はポケモン一覧で開始してください。画面を戻す操作は行いません")
                    }
                } else if (port.resumeSavedName()) {
                    if (plainDetail(s)) {
                        namePhase = true
                        resultVerified = true
                        closeSavedDetail(s)
                    } else blocked("Pokémon GOで名前を保存した対象個体の詳細を開いてください")
                } else if (checks != GoIndividualChecks.STRICT) enterName()
                else if (!plainDetail(s) && !individualAppraisal.started) blocked("Pokémon GOで対象個体の詳細を開いてください")
                else if (item.ivs.isNullOrBlank()) finish(false, "厳しめ設定で必要な対象個体値がありません")
                else when (observeIndividualIvs(s)) {
                    true -> enterName(s.nicknameHint)
                    false -> finish(false, "開いている個体の個体値が対象と異なります")
                    null -> Unit
                }
            }

            Stage.RESULTS -> {
                port.searchConfirmationPending(s)?.let {
                    previousResults = null
                    blocked(it)
                    return
                }
                if (reusingSearch && !reusableSearch(s)) {
                    if (normalList(s) && !s.keyboard) enterSearch()
                    else finish(false, "表示済みの検索結果が変わりました。ポケモン一覧で再試行してください")
                    return
                }
                if (s.searchSuggestions) {
                    previousResults = null
                    if (GoWorkflowPolicy.searchNeedsSubmit(s)) {
                        port.submitSearch()
                        blocked("検索候補画面でキーボードが閉じるのを確認中")
                    } else if (checks != null && GoWorkflowPolicy.searchSuggestionsCloseRegion(s) != null) {
                        val close = s.searchSuggestionsClose
                        if (!suggestionsCloseAttempted && close != null) {
                            suggestionsCloseAttempted = true
                            if (!port.tapSearchSuggestionsClose(close)) {
                                finish(false, "検索候補画面の閉じる×をタップできませんでした"); return
                            }
                        }
                        blocked(if (suggestionsCloseAttempted) "検索候補画面の閉じる×の後も結果一覧に切り替わりません"
                            else "検索候補画面の閉じる×を確認中")
                    } else blocked("検索候補が表示されています。検索欄の確定と結果一覧を確認中")
                    return
                }
                // A manually opened detail without a unique result/explicit choice is not evidence.
                if (s.detail) {
                    if(opened){stage=Stage.DETAIL;accept(s)}
                    else finish(false, "一覧の照合前に画面が変わりました。再試行してください")
                    return
                }
                // Do not dispatch an IME gesture and a result-card gesture in the same
                // observation. Exposed, verified cards can still be opened above the IME.
                if (GoWorkflowPolicy.searchNeedsSubmit(s, requireCount = false)) port.submitSearch()
                if (!s.list) {
                    previousResults = null
                    blocked(GoWorkflowPolicy.progress(s))
                    return
                }
                if (checks != null) {
                    acceptIndividualResults(s, checks)
                    return
                }
                if (s.count == 0) {
                    val previous = previousResults; previousResults = s
                    // An IME-covered or contradictory frame is not proof of an empty
                    // result. GO may still be applying the newly verified search text.
                    if (s.keyboard || s.cards.isNotEmpty() || s.visualCount > 0) {
                        blocked("検索結果の更新・キーボードの閉鎖を確認中 / " + GoWorkflowPolicy.progress(s))
                        return
                    }
                    val since = emptyResultsSince ?: now().also { emptyResultsSince = it }
                    if (previous == null || !GoWorkflowPolicy.sameResults(previous, s) || now() - since < 800L) {
                        blocked("0件表示を再確認中 / " + GoWorkflowPolicy.progress(s)); return
                    }
                    if (!retrySearch(s)) finish(false, "検索結果が0件です。検索式を確認してください")
                    return
                }
                if (s.cards.isEmpty()) {
                    previousResults = null
                    blocked(GoWorkflowPolicy.progress(s)); return
                }
                val effectiveCount = s.count ?: if (s.cards.size == 1 && s.visualCount <= 1) 1 else maxOf(s.cards.size, s.visualCount)
                if (s.count == null && s.cards.size == 1 && s.cards.single().cp == null) {
                    previousResults = null
                    if (s.keyboard) port.submitSearch()
                    blocked("件数・CPを確認中 / " + GoWorkflowPolicy.progress(s)); return
                }
                if (s.keyboard && ((s.count != null && s.cards.size > s.count) || (effectiveCount == 1 && s.cards.singleOrNull()?.cp?.let { it != cp } == true))) {
                    previousResults = null
                    port.submitSearch()
                    blocked("キーボードが開いています。入力した検索式の結果を再確認中")
                    return
                }
                val previous = previousResults; previousResults = s
                val learned = !verifyMutation && effectiveCount == 1 && s.cards.singleOrNull()?.cp == cp && (port.fastResult(s) ||
                    s.cards.singleOrNull()?.label?.let { GoWorkflowPolicy.normalized(it) in setOf(GoWorkflowPolicy.normalized(species.orEmpty()),GoWorkflowPolicy.normalized(item.nickname)) } == true)
                if (!learned && (previous == null || !GoWorkflowPolicy.sameResults(previous, s, compareLabels = false, allowUnknownCount = true))) {
                    blocked("カード位置を再照合中 / " + GoWorkflowPolicy.progress(s)); return
                }
                if (choice != null && chosenScene?.let { GoWorkflowPolicy.sameResults(it, s, allowUnknownCount = true) } != true) {
                    finish(false, "選択中に検索結果が変わりました。再試行してください"); return
                }
                if (effectiveCount == 1 && s.cards.size == 1) {
                    val card = s.cards.single()
                    if (card.cp != null && card.cp != cp) {
                        if (!retrySearch(s)) finish(false, "検索結果のCPが対象CP${cp}と一致しません")
                        return
                    }
                    multiCandidate = false
                    ivMatched = false
                    tapCard(card, s)
                } else if (effectiveCount > 1 && s.cards.size <= effectiveCount) {
                    val selected = choice; val beforeChoice = chosenScene
                    if (selected != null && beforeChoice != null) {
                        if (!GoWorkflowPolicy.sameResults(beforeChoice, s, allowUnknownCount = true)) {
                            finish(false, "選択中に検索結果が変わりました。再試行してください"); return
                        }
                        val card = s.cards.getOrNull(selected.index)
                        if (card == null || (card.cp != null && card.cp != cp)) { finish(false, "選択した個体のCPが対象と異なります"); return }
                        tapCard(card, s)
                    } else if (!item.ivs.isNullOrBlank()) {
                        val card = s.cards.getOrNull(candidateIndex)
                        if (card == null) {
                            finish(false, "複数候補の中に一致する個体値(${item.ivs})が見つかりませんでした")
                            return
                        }
                        if (card.cp != null && card.cp != cp) {
                            candidateIndex++
                            previousResults = null
                            blocked("候補${candidateIndex}のCPが一致しないため次を確認します")
                            return
                        }
                        multiCandidate = true
                        ivMatched = false
                        appraisalMenuRequested = false
                        appraisalRequested = false
                        mismatchReturning = false
                        tapCard(card, s)
                    } else if (verifyMutation) {
                        finish(false, "複数候補がありますが個体値(IV)情報がないため停止します")
                    } else {
                        stage = Stage.CHOICE; chosenScene = s; lastBlocker = "複数候補の選択待ち"; deadline = now() + 60_000L
                        port.hint("${effectiveCount}体います。対象の個体を画像から選んでください")
                        val choiceEpoch = observationEpoch
                        port.choose(s) { selectedChoice ->
                            if (closed || stage != Stage.CHOICE) return@choose
                            if (selectedChoice == null && (!port.foreground() || choiceEpoch != observationEpoch)) {
                                stage = Stage.RESULTS; chosenScene = null; previousResults = null
                                if (!awaitForeground()) pump.wake()
                                return@choose
                            }
                            if (selectedChoice == null) { finish(false, "個体選択を中止しました"); return@choose }
                            choice = selectedChoice; stage = Stage.RESULTS; previousResults = null
                            deadline = now() + 25_000L; pump.wake()
                        }
                    }
                } else finish(false, "件数とカード位置が一致しません / " + GoWorkflowPolicy.progress(s))
            }
            Stage.DETAIL -> {
                if (checks != null) {
                    acceptIndividualDetail(s)
                    return
                }
                if (mismatchReturning) {
                    if (normalList(s) && !s.keyboard) {
                        pendingExit = null
                        mismatchReturning = false
                        opened = false
                        candidateIndex++
                        stage = Stage.RESULTS
                        previousResults = null
                        blocked("個体値が異なったため次の候補を確認中")
                    } else if (plainDetail(s) && (pendingExit == Exit.DETAIL || waitForAppraisalClose(s))) {
                        requestExit(Exit.DETAIL, s.close, "詳細画面の×")
                    }
                    return
                }
                if (opened && s.list) {
                    repeats = 0
                    blocked("選択した個体の詳細画面への遷移を確認中")
                    return
                }
                val searched = lastTapResults
                val allowMissingCp = !verifyMutation && s.cp == null && !s.rename && port.skipUnreadableCp() &&
                    (searched?.count == 1 || (searched?.count == null && (searched?.visualCount ?: 0) <= 1)) &&
                    searched?.cards?.size == 1
                if (!opened || !s.detail || s.list || s.rename || s.tagList || (s.cp != cp && !allowMissingCp)) {
                    repeats = 0; blocked("詳細:${if (s.detail) "検出" else "未検出"} / CP:${if (s.cp == null) "未読取" else "読取済"}"); return
                }
                if (multiCandidate && ivMatched && !waitForAppraisalClose(s)) return
                if (multiCandidate && !ivMatched) {
                    val observed = s.observedIvs
                    if (observed == null) {
                        if (s.appraisal != null && !appraisalRequested) {
                            appraisalRequested = port.openAppraisal(s)
                        } else if (s.appraisal == null && s.menu != null &&
                            !appraisalMenuRequested && !appraisalRequested) {
                            appraisalMenuRequested = port.openAppraisal(s)
                        }
                        blocked("複数候補のため個体値評価を開いて照合中")
                        return
                    }
                    if (GoWorkflowPolicy.sameIvs(observed, item.ivs)) {
                        ivMatched = true
                        waitForAppraisalClose(s)
                        blocked("個体値(${observed})が一致しました。名前入力へ進みます")
                        return
                    } else {
                        mismatchReturning = true
                        waitForAppraisalClose(s)
                        blocked("個体値(${observed})が対象(${item.ivs})と異なるため次の候補へ移ります")
                        return
                    }
                }
                if (++repeats < 2) return
                resultVerified = true
                if (!allowMissingCp) {
                    lastTapResults?.let(port::verifiedResult)
                    choice?.let(port::learnCard)
                }
                choice = null
                if (target == GoTextInputAccessibilityService.Target.SEARCH && (!port.chainName() || item.nickname.isBlank())) {
                    if (port.continuingSequence()) startReturn(s)
                    else finish(true, "対象の詳細画面を確認しました")
                } else if (verifyMutation && savedName(s)) {
                    namePhase = true
                    closeSavedDetail(s)
                } else if (verifyMutation && GoWorkflowPolicy.nameOnDetail(s)?.let(GoWorkflowPolicy::normalized) ==
                    GoWorkflowPolicy.normalized(item.nickname)) {
                    blocked("現在の名前と設定した名前の表記を確認中")
                } else enterName(s.nicknameHint)
            }
            Stage.NAME_CONFIRM, Stage.SAVE -> {
                val keyboard = port.nameKeyboardVisible()
                if (s.keyboard || keyboard != false) {
                    previousNameOk = null
                    if (mayCloseNameKeyboard()) port.closeNameKeyboard(imeVisible = s.keyboard || keyboard == true)
                    return
                }
                if (checks != null && plainDetail(s) && stage == Stage.SAVE) {
                    val observedName = GoWorkflowPolicy.nameOnDetail(s)
                    if (savedName(s)) {
                        resultVerified = true
                        port.nameSaved()
                        if (!port.checkpointNameSaved()) {
                            finish(false, "名前の保存後に再開位置を記録できませんでした")
                            return
                        }
                        closeSavedDetail(s)
                    } else if (checks == GoIndividualChecks.RELAXED && observedName != null) {
                        finish(false, "名前変更画面は閉じましたが、取得済みの名前が一致しません")
                    } else blocked("厳しめ設定で必要な保存名を確認中")
                } else if (checks == null && savedName(s)) {
                    port.nameSaved()
                    closeSavedDetail(s)
                } else if (stage == Stage.NAME_CONFIRM) {
                    confirmName(s)
                } else {
                    verifyNameSave(s)
                }
            }
            Stage.TAG_MENU -> {
                if (checks == null && verifyMutation && s.detail && !savedName(s)) {
                    blocked("タグ操作の前に確認した個体と名前を再照合中")
                    return
                }
                when {
                    s.tag != null && port.tap(s.tag) -> { stage = Stage.TAG_PICK; deadline = now() + 25_000L }
                    s.detail && !s.tagList && s.menu != null -> {
                        when (tagMenuRecovery.observeUnresolved(canRetryNow = true)) {
                            GoStepRecovery.Decision.RETRY -> {
                                if (port.tap(s.menu)) blocked("TAGメニューを再度開いています")
                            }
                            GoStepRecovery.Decision.FAIL_FAST ->
                                finish(false, "TAGメニューを開けませんでした")
                            GoStepRecovery.Decision.WAIT ->
                                blocked("TAGメニューの表示待ち")
                        }
                    }
                    else -> blocked("TAGメニューの表示待ち")
                }
            }
            Stage.TAG_PICK -> {
                if (!s.tagList && s.tag != null) {
                    when (tagPickOpenRecovery.observeUnresolved(canRetryNow = true)) {
                        GoStepRecovery.Decision.RETRY -> {
                            if (port.tap(s.tag)) blocked("タグ一覧を再度開いています")
                        }
                        GoStepRecovery.Decision.FAIL_FAST ->
                            finish(false, "タグ一覧を開けませんでした")
                        GoStepRecovery.Decision.WAIT ->
                            blocked("${tagName}の行とチェック状態を確認中。未作成の場合はタグを作成してください")
                    }
                    return
                }
                if (guardTagSelection && !safePicker(s)) return
                if (!s.tagList || s.prev == null || s.prevSelected == null) { blocked("${tagName}の行とチェック状態を確認中。未作成の場合はタグを作成してください"); return }
                if (s.prevSelected && guardTagSelection) {
                    // The check predated this run. Prefer Cancel, or close/Done when Cancel is an icon.
                    if (reserveKeepTag()) {
                        stage = Stage.TAG_EXISTING_RETURN
                        deadline = now() + 15_000L
                        val (exitBox, control) = tagPickerExit(s)
                        requestExit(Exit.TAG_PICKER, exitBox, control)
                    }
                } else if (s.prevSelected) finishTagSelection(s)
                else if (reserveKeepTag() && port.tap(s.prev)) stage=Stage.TAG_VERIFY
            }
            Stage.TAG_VERIFY -> {
                if (guardTagSelection && !safePicker(s)) return
                when {
                    s.tagList && s.prevSelected == true -> finishTagSelection(s)
                    s.tagList && s.prevSelected == false -> {
                        when (tagVerifyRecovery.observeUnresolved(canRetryNow = false)) {
                            GoStepRecovery.Decision.FAIL_FAST ->
                                finish(false, "${tagName}のチェック反映を確認できませんでした。二重タップはしていません")
                            else ->
                                blocked("${tagName}のチェック反映を確認中。二重タップはしません")
                        }
                    }
                    else -> blocked("${tagName}のチェック反映を確認中。二重タップはしません")
                }
            }
            Stage.TAG_RETURN, Stage.TAG_EXISTING_RETURN -> {
                val returned = if (checks == null) savedName(s) else plainDetail(s)
                if (returned && (stage == Stage.TAG_EXISTING_RETURN ||
                        (checks != null && checks != GoIndividualChecks.STRICT) || hasDetailPrevTag(s))) {
                    pendingExit = null
                    if (!recordKeepTagCompletion()) return
                    closeSavedDetail(s)
                } else if (stage == Stage.TAG_EXISTING_RETURN && s.tagList && s.tagPickerCount == 1) {
                    val (exitBox, control) = tagPickerExit(s)
                    requestExit(Exit.TAG_PICKER, exitBox, control)
                } else if (stage == Stage.TAG_RETURN && s.tagList && s.tagPickerCount == 1 &&
                    s.prevSelected != false && s.tagDone != null) {
                    when (tagDoneRecovery.observeUnresolved(canRetryNow = true)) {
                        GoStepRecovery.Decision.RETRY -> {
                            if (port.tap(s.tagDone)) blocked("DONEを再送して詳細画面へ戻るのを待っています")
                        }
                        GoStepRecovery.Decision.FAIL_FAST ->
                            finish(false, "DONEの後に詳細画面へ戻ったことを確認できませんでした")
                        GoStepRecovery.Decision.WAIT ->
                            blocked("タグ確認後に同じ個体の詳細画面へ戻るのを待っています")
                    }
                } else blocked("タグ確認後に同じ個体の詳細画面へ戻るのを待っています")
            }
            Stage.RETURN -> {
                if (normalList(s)) {
                    finish(true, when {
                        !namePhase -> "対象の詳細と検索一覧への復帰を確認しました"
                        tagVerified -> "名前の保存・${tagName}タグ・検索一覧への復帰を確認しました"
                        else -> "名前の保存と検索一覧への復帰を確認しました"
                    })
                } else if (sameDetailToClose(s)) {
                    requestExit(Exit.DETAIL, s.close, "詳細画面の×")
                } else blocked("検索一覧への復帰を確認中")
            }
            else -> Unit
        }
    }
    private fun acceptIndividualResults(scene: GoWorkflowPolicy.Scene, policy: GoIndividualChecks) {
        if (!normalList(scene) || scene.keyboard) {
            previousResults = null
            blocked("Pokémon GOの検索結果一覧を確認中"); return
        }
        if (scene.cards.isEmpty() && scene.visualCount == 0) {
            if (scene.count == 0) {
                finish(false, "検索結果が0件です（対象個体に #pending タグが残っている場合は除外されます）"); return
            }
            if (scene.count == null) {
                val previous = previousResults
                previousResults = scene
                val since = emptyResultsSince ?: now().also { emptyResultsSince = it }
                val sameEmptyList = previous != null && previous.list && !previous.keyboard &&
                    previous.count == null && previous.cards.isEmpty() && previous.visualCount == 0 &&
                    previous.width == scene.width && previous.height == scene.height
                if (sameEmptyList && now() - since >= 800L) {
                    finish(false, "検索結果が0件です（対象個体に #pending タグが残っている場合は除外されます）"); return
                }
                blocked("0件表示を確認中 / " + GoWorkflowPolicy.progress(scene)); return
            }
        }
        val count = scene.count ?: maxOf(scene.cards.size, scene.visualCount)
        // A matching CP on the only card corroborates an explicit one-result header.
        // Raw mint pixel runs can overcount and cannot override all three signals.
        val verifiedSingleton = scene.count == 1 && cp != null && scene.cards.singleOrNull()?.cp == cp
        if (count <= 0 || count != scene.cards.size || (scene.visualCount > count && !verifiedSingleton)) {
            previousResults = null
            blocked("検索結果の候補数と位置を確認中"); return
        }
        if (policy == GoIndividualChecks.STRICT && scene.cards.any { it.cp == null }) {
            blocked("厳しめ設定で必要な一覧CPを確認中"); return
        }
        val eligible = scene.cards.indices.filter { policy.eligibleCp(scene.cards[it].cp, cp) }
        if (eligible.isEmpty()) { finish(false, "検索結果のCPが対象CPと一致しません"); return }
        // A single visible result may be another entry from the same query. Do not
        // fall through to the relaxed singleton shortcut or add an appraisal.
        if (item.requireUniqueIvMatch && !policy.needsIvs(eligible.size)) {
            finish(false, "同じ検索条件の個体を一覧で区別できないため、名前とタグを保留しました")
            return
        }
        if (eligible.size > 1 && (!policy.needsIvs(eligible.size) || item.ivs.isNullOrBlank())) {
            finish(false, "複数候補を特定できません。Pokémon GOで対象個体を開いて手動設定から実行してください")
            return
        }
        if (originalCandidates?.let { !GoWorkflowPolicy.sameResults(it, scene, compareLabels = item.requireUniqueIvMatch, allowUnknownCount = true) } == true) {
            finish(false, "個体値確認中に候補一覧が変わりました"); return
        }
        val index = if (eligible.size == 1) eligible.single() else eligible.firstOrNull { it >= candidateIndex }
        if (index == null) {
            val match = ivMatches.singleOrNull()
            if (match == null) { finish(false, "個体値が一致する候補を一意に特定できません"); return }
            multiCandidate = false
            tapCard(scene.cards[match], scene)
            return
        }
        multiCandidate = policy.needsIvs(eligible.size)
        if (multiCandidate && item.ivs.isNullOrBlank()) {
            finish(false, "照合に必要な対象個体値がありません"); return
        }
        if (eligible.size > 1 && originalCandidates == null) originalCandidates = scene
        selectedCandidate = index
        appraisalResult = null
        appraisalRequested = false
        appraisalMenuRequested = false
        individualAppraisal.reset()
        tapCard(scene.cards[index], scene)
    }

    private fun acceptIndividualDetail(scene: GoWorkflowPolicy.Scene) {
        if (mismatchReturning && normalList(scene) && !scene.keyboard) {
            pendingExit = null
            individualDetailExitDeadline = null
            mismatchReturning = false
            opened = false
            candidateIndex = selectedCandidate + 1
            stage = Stage.RESULTS
            return
        }
        if (!opened || scene.list || scene.rename || scene.tagList) {
            blocked("選んだ個体の詳細への遷移を確認中"); return
        }
        if (multiCandidate && !mismatchReturning) {
            val matches = observeIndividualIvs(scene) ?: return
            if (originalCandidates != null) {
                if (matches) ivMatches += selectedCandidate
                if (ivMatches.size > 1) { finish(false, "一覧CPと個体値が同じ候補が複数あります"); return }
                mismatchReturning = true
            } else if (!matches) {
                finish(false, "個体値が対象と一致しません"); return
            }
        }
        if (!plainDetail(scene)) { blocked("選んだ個体の詳細を確認中"); return }
        if (mismatchReturning) { requestExit(Exit.DETAIL, scene.close, "詳細画面の×"); return }
        resultVerified = true
        if (!port.chainName() || item.nickname.isBlank()) {
            if (port.continuingSequence()) startReturn(scene) else finish(true, "対象の詳細画面へ移動しました")
        } else if (GoWorkflowPolicy.matchesDetailNickname(scene, item.nickname)) {
            namePhase = true
            port.nameSaved()
            closeSavedDetail(scene)
        } else enterName(scene.nicknameHint)
    }

    /** The appraisal overlay must be gone before another control on the detail is used. */
    private fun observeIndividualIvs(scene: GoWorkflowPolicy.Scene): Boolean? {
        if (scene.keyboard || scene.list || scene.rename || scene.tagList) return null
        val observed = scene.observedIvs
        if (observed != null) {
            appraisalResult = GoWorkflowPolicy.sameIvs(observed, item.ivs)
            waitForAppraisalClose(scene)
            return null
        }
        val known = appraisalResult
        if (known != null) {
            if (plainDetail(scene) && waitForAppraisalClose(scene)) {
                individualAppraisal.reset()
                return known
            }
            blocked("評価画面から個体詳細へ戻るのを確認中")
            return null
        }
        val control = individualAppraisal.next(scene)
        if (control != null) {
            val navigationScene = if (control.kind == GoAppraisalNavigation.Kind.MENU)
                scene.copy(appraisal = null, menu = control.box)
            else scene.copy(appraisal = control.box, menu = null)
            if (port.openAppraisal(navigationScene)) individualAppraisal.sent(control)
        }
        blocked("Pokémon GOの個体値評価を確認中")
        return null
    }

    private fun savedName(scene: GoWorkflowPolicy.Scene): Boolean =
        if (checks != null) plainDetail(scene) && checks.acceptsSavedName(
            GoWorkflowPolicy.nameOnDetail(scene), GoWorkflowPolicy.matchesDetailNickname(scene, item.nickname))
        else if (verifyMutation) scene.detail && !scene.list && !scene.tagList && !scene.rename && !scene.keyboard &&
            cp != null && scene.cp == cp && GoWorkflowPolicy.matchesDetailNickname(scene, item.nickname)
        else GoWorkflowPolicy.saved(scene, null, item.nickname)

    private fun safePicker(scene: GoWorkflowPolicy.Scene): Boolean {
        if (scene.tagList && scene.tagPickerCount?.let { it != 1 } == true) {
            finish(false, "タグ画面で選択中の個体が1体ではないため停止しました")
            return false
        }
        val exact = GoTagRecognition.namedTagRow(scene, tagName)
        if (scene.tagPickerCount == 1 && exact != null && exact == scene.prev) return true
        blocked("タグ操作の対象が1体で、対象タグの行が一致することを確認中")
        return false
    }

    private fun reserveKeepTag(): Boolean {
        if (keepTagReserved) return true
        keepTagReserved = port.reserveKeepTag()
        if (!keepTagReserved) finish(false, "保護タグの記録を保存できないため停止しました")
        return keepTagReserved
    }

    private fun finishTagSelection(s: GoWorkflowPolicy.Scene) {
        val done=s.tagDone ?: return
        if (reserveKeepTag() && port.tap(done)) {
            stage=Stage.TAG_RETURN
            if (port.manualTagging()) { port.hint("タグを確定しました。詳細画面を確認します"); return }
            port.hint("${tagName}を選択済み。タグ保存後に詳細画面を閉じます") }
    }
    private fun matchesNameDialog(scene: GoWorkflowPolicy.Scene): Boolean =
        scene.rename && (checks != null || scene.lines.any { it.text == item.nickname } ||
            (scene.keyboard && port.verifiedNameEditor()))

    private fun matchesSaveDialog(scene: GoWorkflowPolicy.Scene): Boolean {
        if (!scene.rename || scene.keyboard || scene.list || scene.tagList) return false
        if (checks != null) return true
        val ok = scene.ok
        val maxNameBottom = ok?.top ?: (scene.height * .55f).toInt()
        val titles = scene.lines.filter { GoInputLabels.isRenameDialog(it.text) }
        val textMatches = scene.lines.any { name ->
            val box = name.box
            name.text == item.nickname && box.bottom <= maxNameBottom &&
                box.cx in scene.width / 8 until scene.width * 7 / 8 &&
                (titles.isEmpty() || titles.any { it.box.bottom <= box.top }) &&
                scene.lines.none { other ->
                    other.text != name.text && box.cx in other.box.left until other.box.right &&
                        box.cy in other.box.top until other.box.bottom &&
                        other.box.right - other.box.left > box.right - box.left
                }
        }
        if (textMatches) return true
        if (!port.verifiedNameWrite() || ok == null) return false
        if (target == GoTextInputAccessibilityService.Target.SEARCH && !resultVerified) return false
        if (cp != null && scene.cp != null && scene.cp != cp) return false
        if (ok.left >= ok.right || ok.top >= ok.bottom) return false
        if (scene.width > 0 && (ok.cx !in scene.width / 8 until scene.width * 7 / 8 || ok.right > scene.width)) return false
        if (scene.height > 0 && (ok.cy !in (scene.height * .25f).toInt()..(scene.height * .85f).toInt() || ok.bottom > scene.height)) return false
        return titles.isEmpty() || titles.any { it.box.bottom <= ok.top }
    }

    private fun recoverInterruptedName(scene: GoWorkflowPolicy.Scene) {
        if (!verifyMutation || !port.canRecoverNameEdit()) {
            finish(false, "Pokémon GOの名前変更画面が中断した操作と一致するか確認できません。ポケモン一覧に戻って再開してください")
            return
        }
        if (checks == null && scene.cp != null && scene.cp != cp) {
            finish(false, "CP不一致：中断した名前変更画面を操作せず停止しました")
            return
        }
        blocked("中断した名前変更画面を閉じ、対象を検索し直しています")
        deadline = minOf(deadline, now() + NAME_SAVE_CONFIRM_MS)
        if (interruptedNameCancelRequested || !matchesNameDialog(scene)) return
        val cancel = interruptedNameCancel(scene)
        if (cancel != null) {
            closingInterruptedNameEdit = true
            interruptedNameCancelRequested = port.recoverNameEdit(cancel)
        } else if (scene.keyboard && !interruptedNameKeyboardRequested) {
            interruptedNameKeyboardRequested = port.hideInterruptedNameKeyboard()
        } else {
            blocked("中断した名前変更画面のキャンセルを検出中。必要ならGOで閉じてください")
        }
    }

    private fun interruptedNameCancel(scene: GoWorkflowPolicy.Scene): GoWorkflowPolicy.Box? {
        val ok = scene.ok
        return ok?.let {
            scene.lines.filter { line ->
                GoWorkflowPolicy.normalized(line.text) in setOf("cancel", "キャンセル", "取り消し") &&
                    line.box.cx < ok.cx && kotlin.math.abs(line.box.cy - ok.cy) <= maxOf(12, ok.bottom - ok.top)
            }.map { it.box }.distinct().singleOrNull()
        }
    }

    private fun verifyNameSave(scene: GoWorkflowPolicy.Scene) {
        if (checks != null && nameOkCompleted != false) {
            blocked("Pokémon GOで名前変更画面が閉じるのを確認中")
            return
        }
        if (verifyMutation && scene.detail && !scene.keyboard && !scene.rename) {
            val cpMatches = scene.cp?.let { it == cp }
            val nicknameMatches = GoWorkflowPolicy.matchesDetailNickname(scene, item.nickname)
            port.nameSaveEvidence(cpMatches, nicknameMatches)
            blocked(if (cpMatches != true) "名前変更後の個体詳細で対象CPを確認中"
                else "対象CPが一致しました。個体詳細で変更後の名前を確認中")
            return
        }
        val ok = scene.ok?.takeIf { matchesSaveDialog(scene) }
        val observedAt = lastObservationAt ?: return
        val completedAt = nameOkCompletedAt
        val freshAfterAction = if (nameOkAction == NameOkAction.NODE) observedAt >= nameOkSentAt
            else completedAt != null && observedAt >= completedAt
        val previous = previousNameOk
        previousNameOk = ok?.takeIf { freshAfterAction }?.let { scene.keyboard to it }
        val samePosition = ok != null && previous != null && previous.first == scene.keyboard &&
            ok.cx in previous.second.left until previous.second.right && ok.cy in previous.second.top until previous.second.bottom
        val cancelled = nameOkCompleted == false
        val settled = samePosition && now() - nameOkSentAt >= NAME_OK_SETTLE_MS
        val retryLimit = if (!verifyMutation && cancelled) 3 else 2
        if (ok != null && freshAfterAction) {
            if (cancelled && nameOkAttempts >= retryLimit) {
                finish(false, "名前変更のOKタップが繰り返し中断され、保存を確認できませんでした")
                return
            }
            if (nameOkAttempts < retryLimit && (cancelled || (settled && (verifyMutation || nameOkAction == NameOkAction.NODE)))) {
                confirmName(scene, allowNode = verifyMutation && nameOkAction == NameOkAction.TOUCH && !cancelled)
                return
            }
        }
        blocked(if (scene.rename) "OK送信後も名前変更画面が閉じていません"
            else "Pokémon GOで名前変更の保存を確認中")
    }

    private fun confirmName(
        scene: GoWorkflowPolicy.Scene,
        allowNode: Boolean = !verifyMutation,
    ) {
        if (scene.keyboard || port.nameKeyboardVisible() != false) return
        val textMatches = matchesSaveDialog(scene)
        val ok = scene.ok
        if (textMatches && ok != null) {
            val attempt = nameOkAttempts + 1
            val retry = stage == Stage.SAVE
            val action = port.tapNameOk(ok, allowNode) { completed ->
                if (!closed && stage == Stage.SAVE && nameOkAttempts == attempt) {
                    nameOkCompleted = completed
                    nameOkCompletedAt = now()
                    if (!completed) blocked("名前変更のOKタップが中断されました。同じ画面を確認中")
                    pump.wake()
                }
            }
            if (action != NameOkAction.REJECTED) {
                nameOkAttempts = attempt
                nameOkCompleted = null
                nameOkCompletedAt = null
                nameOkAction = action
                nameOkSentAt = now()
                previousNameOk = null
                stage = Stage.SAVE
                if (verifyMutation) deadline = now() + NAME_SAVE_CONFIRM_MS
                blocked(if (retry) "Pokémon GOに名前変更のOKを再送しました。保存を確認中"
                    else "Pokémon GOに名前変更のOKを送りました。保存を確認中")
                return
            }
            if (retry && verifyMutation) {
                finish(false, "名前変更のOKを再送できず、Pokémon GOでの保存を確認できませんでした")
                return
            }
            blocked("ゲーム側OKのタップを送信できません。画面を再確認中")
            return
        }
        if (!scene.rename) {
            blocked("名前変更ダイアログを確認中")
        } else if (!textMatches) {
            if (ok != null) port.nameOkBlocked("dialog_text_mismatch")
            blocked("名前変更ダイアログの入力内容を確認中")
        } else blocked("名前変更ダイアログのOKを認識できません")
    }

    private fun matchesDetailTagChip(text: String): Boolean {
        val normalized = GoWorkflowPolicy.normalized(text)
        if (normalized == tagName) return true
        return normalized.split(Regex("[\\s・/,]+"))
            .any { token -> token.removePrefix("#") == tagName }
    }

    private fun hasDetailPrevTag(s: GoWorkflowPolicy.Scene): Boolean {
        if (!s.detail || s.list || s.rename || s.tagList || s.keyboard) return false
        if (checks != null) return s.lines.any {
            matchesDetailTagChip(it.text) && it.box.cy > s.height * .46f && it.box.cy < s.height * .65f
        }
        val name = s.lines.firstOrNull {
            it.text == item.nickname && it.box.cy in (s.height * .25f).toInt()..(s.height * .53f).toInt()
        } ?: return false
        return s.lines.any {
            matchesDetailTagChip(it.text) && it.box.top >= name.box.bottom &&
                it.box.cy > s.height * .46f && it.box.cy < s.height * .65f
        }
    }

    private fun closeSavedDetail(s: GoWorkflowPolicy.Scene) {
        if (port.finishAfterName()) {
            finish(true, "名前を保存しました。タグはGOで操作してください")
            return
        }
        if (port.taggingEnabled() && !tagVerified) {
            if (target == GoTextInputAccessibilityService.Target.SEARCH && resultVerified &&
                checks != GoIndividualChecks.STRICT && port.keepTagPreviouslyCompleted()) {
                tagVerified = true
                finishTagFlow(s)
                return
            }
            if (hasDetailPrevTag(s)) {
                if (!reserveKeepTag()) return
                if (!recordKeepTagCompletion()) return
                finishTagFlow(s)
                return
            }
            val menu=s.menu
            if (menu != null && port.tap(menu)) { stage=Stage.TAG_MENU; deadline=now()+25_000L; port.hint("名前を保存。${tagName}を付けています") }
            else blocked("保存確認済み。右下のメニューを検出中")
            return
        }
        finishTagFlow(s)
    }

    private fun finishTagFlow(s: GoWorkflowPolicy.Scene) {
        if (port.manualTagging()) finish(true, "名前保存とタグ操作が完了しました")
        else startReturn(s)
    }

    private fun recordKeepTagCompletion(): Boolean {
        if (!tagVerified && !runCatching { port.recordKeepTagCompletion() }.getOrDefault(false)) {
            finish(false, "保護タグの実施結果を保存できませんでした")
            return false
        }
        tagVerified = true
        return true
    }

    private fun startReturn(scene: GoWorkflowPolicy.Scene) {
        returnCp = scene.cp
        stage = Stage.RETURN
        deadline = now() + 15_000L
        if (sameDetailToClose(scene)) requestExit(Exit.DETAIL, scene.close, "詳細画面の×")
    }

    private fun reusableSearch(scene: GoWorkflowPolicy.Scene): Boolean =
        normalList(scene) && !scene.keyboard && scene.count == 1 && scene.visualCount <= 1 &&
            scene.cards.singleOrNull()?.cp == cp && port.searchStillActive(scene)

    private fun normalList(scene: GoWorkflowPolicy.Scene): Boolean =
        scene.list && !scene.detail && !scene.rename && !scene.tagList && !scene.searchSuggestions &&
            scene.selectAll == null && scene.bulkTag == null

    private fun plainDetail(scene: GoWorkflowPolicy.Scene): Boolean =
        scene.detail && !scene.list && !scene.rename && !scene.keyboard && !scene.tagList &&
            !scene.searchSuggestions && scene.selectAll == null && scene.bulkTag == null

    private fun sameDetailToClose(scene: GoWorkflowPolicy.Scene): Boolean =
        plainDetail(scene) && scene.observedIvs == null &&
            (checks != null || ((returnCp == null || scene.cp == returnCp) &&
                (!namePhase || GoWorkflowPolicy.saved(scene, null, item.nickname))))

    private fun waitForAppraisalClose(scene: GoWorkflowPolicy.Scene): Boolean {
        if (appraisalExit.awaitingConfirmation) {
            if (appraisalExit.confirm(scene)) {
                individualDetailExitDeadline = null
                return true
            }
            blocked("評価画面から個体詳細へ戻るのを確認中")
            return false
        }
        if (scene.appraisalDismiss != null || scene.observedIvs != null) {
            repeats = 0
            val box = scene.appraisalDismiss ?: scene.close
            if (box != null && !appraisalExit.request(box, port::tapGoExit)) {
                finish(false, "評価画面を閉じる操作を送信できませんでした")
            } else {
                blocked("評価画面から個体詳細へ戻るのを確認中")
            }
            limitExitDeadline()
            return false
        }
        return true
    }

    private fun tagPickerExit(scene: GoWorkflowPolicy.Scene): Pair<GoWorkflowPolicy.Box?, String> = when {
        scene.tagCancel != null -> scene.tagCancel to "タグ画面のキャンセル"
        scene.close != null -> scene.close to "タグ画面の×"
        scene.prevSelected == true && scene.tagDone != null -> scene.tagDone to "タグ画面の完了"
        else -> null to "タグ画面のキャンセル"
    }

    private fun requestExit(exit: Exit, box: GoWorkflowPolicy.Box?, control: String) {
        if (pendingExit == null && box != null && port.tapGoExit(box)) pendingExit = exit
        blocked(if (pendingExit != null) "画面の切り替えを確認中。必要ならGOの$control で閉じてください"
            else "GOの$control を検出中。見つからない場合は手動で閉じてください")
        limitExitDeadline()
    }

    private fun limitExitDeadline() {
        val exitDeadline = now() + 8_000L
        if (stage == Stage.DETAIL && checks != null) {
            individualDetailExitDeadline = minOf(individualDetailExitDeadline ?: exitDeadline, exitDeadline)
        } else {
            deadline = minOf(deadline, exitDeadline)
        }
    }

    private fun retrySearch(scene: GoWorkflowPolicy.Scene?): Boolean {
        if (!port.continuingSequence() || searchRetried || choice != null ||
            scene?.list != true || scene.detail || scene.rename || scene.tagList) return false
        searchRetried = true
        opened = false
        chosenScene = null
        lastTapResults = null
        enterSearch()
        return true
    }

    private fun blocked(reason: String) {
        lastBlocker = reason
        if (reason != lastHint) { lastHint = reason; port.hint(reason) }
    }
    private fun tapCard(card: GoWorkflowPolicy.Card, scene: GoWorkflowPolicy.Scene) {
        appraisalExit.reset()
        lastTapResults = scene
        if (port.tapResult(port.cardTap(card, choice, scene))) {
            opened = true; stage = Stage.DETAIL; repeats = 0
            port.hint("選択した個体の詳細画面への遷移を確認しています")
        } else if (scene.keyboard) {
            port.submitSearch()
            blocked("キーボードと対象カードの位置を再確認中")
        } else if (!awaitForeground()) finish(false, "対象のタップを開始できませんでした。再試行してください")
    }
}

/** Shared recognition of appraisal controls; requests are not proof of transitions. */
internal object GoAppraisalNavigation {
    enum class Kind { MENU, APPRAISE, INTRODUCTION }
    data class Control(val kind: Kind, val box: GoWorkflowPolicy.Box)

    fun control(scene: GoWorkflowPolicy.Scene): Control? {
        if (scene.keyboard || scene.rename || scene.list || scene.tagList) return null
        val labels = scene.lines.filter {
            GoWorkflowPolicy.normalized(it.text) in setOf("appraise", "個体値を調べてもらう", "個体値", "評価") &&
                it.box.cx > scene.width * .45f && it.box.cy > scene.height * .25f
        }.distinctBy { it.box }
        val introduction = scene.lines.firstOrNull {
            it.box.top > scene.height * .76f &&
                Regex("(?i)(?:take a look at|shall we|let'?s see|個体値を調べ|ポケモンを調べ|調べよう|調べてみる|見てみよう|強さを調べ)").containsMatchIn(it.text)
        }?.box
        return labels.singleOrNull()?.box?.let { Control(Kind.APPRAISE, it) }
            ?: introduction?.let { Control(Kind.INTRODUCTION, it) }
            ?: scene.appraisal?.let { Control(Kind.APPRAISE, it) }
            ?: scene.menu?.let { Control(Kind.MENU, it) }
    }

    class Progress {
        private var menuSent = false
        private var appraisalSent = false
        private var introductionSent = false
        val started get() = menuSent || appraisalSent || introductionSent
        val panelExpected get() = appraisalSent || introductionSent

        fun next(scene: GoWorkflowPolicy.Scene): Control? {
            if (!started && !scene.detail) return null
            val found = control(scene) ?: return null
            return found.takeIf {
                when (it.kind) {
                    Kind.MENU -> !started
                    Kind.APPRAISE -> !appraisalSent && !introductionSent
                    Kind.INTRODUCTION -> !introductionSent
                }
            }
        }

        fun sent(control: Control) {
            when (control.kind) {
                Kind.MENU -> menuSent = true
                Kind.APPRAISE -> appraisalSent = true
                Kind.INTRODUCTION -> introductionSent = true
            }
        }

        fun reset() {
            menuSent = false
            appraisalSent = false
            introductionSent = false
        }
    }

    // Existing ReaderControl closes the confirmed appraisal by tapping the lower speech bubble.
    fun dismissBox(width: Int, height: Int): GoWorkflowPolicy.Box? {
        if (width < 2 || height < 2) return null
        val x = width / 2
        val y = (height * .925f).toInt().coerceIn(1, height - 1)
        return GoWorkflowPolicy.Box(x - 1, y - 1, x + 1, y + 1)
    }
}
