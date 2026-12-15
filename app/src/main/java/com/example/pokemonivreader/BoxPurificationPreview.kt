package com.example.pokemonivreader

import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Separate display-only projection. Never persist, export, rank or apply
 * this scenario as an observed Pokémon. The selected profile is an explicit
 * assumption, not inferred from Trainer or buddy data on the device.
 */
internal object BoxPurificationPreview {
    const val SETTING_KEY = "box_purification_preview_v1"
    internal const val MODEL = "assumption-iv-plus2-min-pl25-unboosted-v1"

    // PvPoke Pokemon.js effective levels 1.0..50.0. Matches the previously
    // approved pin and Web main's CPM prefix byte-for-number, compact-JSON SHA256:
    // 64da70025645379e9ae802edaebfc221a5172b12edb54832214dcbcc180df285.
    private val cpms = doubleArrayOf(
        0.0939999967813491, 0.135137430784308, 0.166397869586944, 0.192650914456886, 0.215732470154762, 0.236572655026622,
        0.255720049142837, 0.273530381100769, 0.29024988412857, 0.306057381335773, 0.321087598800659, 0.335445032295077,
        0.349212676286697, 0.36245774877879, 0.375235587358474, 0.387592411085168, 0.399567276239395, 0.41119354951725,
        0.422500014305114, 0.432926413410414, 0.443107545375824, 0.453059953871985, 0.46279838681221, 0.472336077786704,
        0.481684952974319, 0.490855810259008, 0.499858438968658, 0.508701756943992, 0.517393946647644, 0.525942508771329,
        0.534354329109191, 0.542635762230353, 0.550792694091796, 0.558830599438087, 0.566754519939422, 0.574569148039264,
        0.582278907299041, 0.589887911977272, 0.59740000963211, 0.604823657502073, 0.61215728521347, 0.61940411056605,
        0.626567125320434, 0.633649181622743, 0.640652954578399, 0.647580963301656, 0.654435634613037, 0.661219263506722,
        0.667934000492096, 0.674581899290818, 0.681164920330047, 0.687684905887771, 0.694143652915954, 0.700542893277978,
        0.706884205341339, 0.713169102333341, 0.719399094581604, 0.725575616972598, 0.731700003147125, 0.734741011137376,
        0.737769484519958, 0.740785574597326, 0.743789434432983, 0.746781208702482, 0.749761044979095, 0.752729105305821,
        0.75568550825119, 0.758630366519684, 0.761563837528228, 0.764486065255226, 0.767397165298461, 0.77029727397159,
        0.77318650484085, 0.776064945942412, 0.778932750225067, 0.781790064808426, 0.784636974334716, 0.787473583646825,
        0.790300011634826, 0.792803950958807, 0.795300006866455, 0.79780392148697, 0.800300002098083, 0.802803892322847,
        0.805299997329711, 0.807803863460723, 0.81029999256134, 0.812803834895026, 0.815299987792968, 0.817803806620319,
        0.820299983024597, 0.822803778631297, 0.825299978256225, 0.827803750922782, 0.830299973487854, 0.832803753381377,
        0.835300028324127, 0.837803755931569, 0.840300023555755,
    )

    enum class ActualState { SHADOW, NORMAL_OR_PURIFIED, UNCONFIRMED }
    data class Target(val speciesId: String, val label: String, val stats: EvolutionMath.Stats)
    data class TargetCp(val target: Target, val hypotheticalCp: Int?)
    data class Note(
        val observedCp: Int?,
        val hypotheticalCp: Int?,
        val hypotheticalIv: List<Int> = emptyList(),
        val observedIv: List<Int> = emptyList(),
        val evolution: List<TargetCp> = emptyList(),
        val unavailable: String? = null,
    ) {
        val title: String = "リトレーン後の試算"
        fun formatDisplayLines(): List<String> = buildList {
            add("前提：TL25以上・相棒CPブーストなし。IV+2（上限15）、PL25未満は25と仮定。")
            if (unavailable != null || observedCp == null || hypotheticalCp == null) {
                add("試算保留：${unavailable ?: "必要な情報を確認できません"}")
                return@buildList
            }
            add("元の個体値（検索で使う）：${observedIv.joinToString(" / ")}")
            add("実測CP$observedCp → 試算CP$hypotheticalCp（試算用IV ${hypotheticalIv.joinToString("/")}）")
            add("現在の姿：${caps(hypotheticalCp)}")
            for ((target, cp) in evolution) {
                add(if (cp == null) "${target.label}：試算CPを確定できません"
                    else "${target.label}：進化後の試算CP$cp ／ ${caps(cp)}")
            }
            add("参考値です。実際の個体・厳選記録・GO操作は変わりません。")
        }

        private fun caps(cp: Int): String = "GL ${if (cp <= 1500) "CP範囲内" else "CP上限超過"}、" +
            "UL ${if (cp <= 2500) "CP範囲内" else "CP上限超過"}"
    }

    private fun valid(stats: EvolutionMath.Stats): Boolean =
        stats.attack > 0 && stats.defense > 0 && stats.stamina > 0

    private fun cp(stats: EvolutionMath.Stats, iv: List<Int>, multiplier: Double): Int {
        val raw = (stats.attack.toDouble() + iv[0]) * sqrt(stats.defense.toDouble() + iv[1]) *
            sqrt(stats.stamina.toDouble() + iv[2]) * (multiplier * multiplier) / 10.0
        return floor(raw).toInt().coerceAtLeast(10)
    }

    fun calculate(
        enabledAssumptionProfile: Boolean,
        actualState: ActualState,
        shadowMethod: String?,
        reliableIv: Boolean,
        observedCp: Int?,
        actualIv: List<Int>,
        sourceStats: EvolutionMath.Stats?,
        verifiedEvolutions: List<Target> = emptyList(),
        knownIncompatibleProfile: Boolean = false,
    ): Note? {
        if (!enabledAssumptionProfile || actualState == ActualState.NORMAL_OR_PURIFIED) return null
        fun held(reason: String) = Note(observedCp, null, unavailable = reason)
        if (actualState != ActualState.SHADOW || shadowMethod != "box_shadow_badge")
            return held("シャドウを同一BOX枠で確認できません")
        if (knownIncompatibleProfile) return held("トレーナーレベルまたは相棒CPが試算の前提と異なります")
        if (!reliableIv || actualIv.size != 3 || actualIv.any { it !in 0..15 })
            return held("個体値を確認できません")
        if (observedCp == null || observedCp !in 10..10000 || sourceStats == null || !valid(sourceStats))
            return held("元のCPまたは姿を確認できません")
        val possible = cpms.indices.filter { cp(sourceStats, actualIv, cpms[it]) == observedCp }
        if (possible.isEmpty()) return held("実測CPと図鑑から、補正なしのPLを求められません")
        val purifiedIv = actualIv.map { (it + 2).coerceAtMost(15) }
        // Index 48 is PL25; retain every possible higher original PL.
        val after = possible.map { it.coerceAtLeast(48) }.distinct()
        fun consensus(stats: EvolutionMath.Stats): Int? =
            if (!valid(stats)) null else after.map { cp(stats, purifiedIv, cpms[it]) }.distinct().singleOrNull()
        val projected = consensus(sourceStats)
            ?: return held("元のPL候補によって試算CPが変わります")
        val evolution = verifiedEvolutions.distinctBy { it.speciesId }.take(24).map {
            TargetCp(it, consensus(it.stats))
        }
        return Note(observedCp, projected, purifiedIv, observedIv = actualIv.toList(), evolution = evolution)
    }
}
