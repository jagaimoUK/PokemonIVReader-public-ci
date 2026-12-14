package com.example.pokemonivreader

/** Local-only proof classifier. No transport or GO action dependencies. */
internal object BoxCleanupReceipt {
    data class Binding(val batchId: String, val generation: String) {
        fun isValid() = batchId.isNotBlank() && generation.isNotBlank()
    }
    data class Plan(
        val fromArchivedBoundedBoxCompletion: Boolean,
        val binding: Binding,
        val cps: List<Int?>,
        val readSlots: Set<Int>,
        val excluded: Set<Int>,
        val unresolvedPage: Boolean,
        val links: Map<Int, Link>,
    )
    data class Link(val cp: Int, val recordId: String)
    data class LocalRow(val cp: Int, val dex: Int?, val status: ShadowRecognizer.State)
    sealed interface Proof {
        data object Absent : Proof
        data object VerifiedEmpty : Proof
        /** Null means no trusted species bound, rather than no protection. */
        data class Held(val guardedDex: Set<Int>, val unresolvedSpecies: Boolean) : Proof {
            fun protects(dex: Int): Boolean = unresolvedSpecies || dex in guardedDex
        }
    }
    fun classify(
        plan: Plan?,
        expected: Binding,
        /** Null means unavailable or malformed, never an empty verified batch. */
        strictBatchRecordIds: List<String>?,
        strictRows: Map<String, LocalRow>?,
    ): Proof {
        if (plan == null || !plan.fromArchivedBoundedBoxCompletion || !expected.isValid() ||
            plan.binding != expected || strictBatchRecordIds == null || strictRows == null) return Proof.Absent
        if (plan.cps.isEmpty() || plan.unresolvedPage || plan.excluded.isNotEmpty()) return Proof.Absent
        val indices = plan.cps.indices.toSet()
        if (plan.readSlots != indices || plan.links.keys != indices) return Proof.Absent
        val ids = plan.links.values.map { it.recordId }
        if (ids.any(String::isBlank) || ids.toSet().size != ids.size ||
            strictBatchRecordIds.size != ids.size || strictBatchRecordIds.toSet() != ids.toSet() ||
            strictRows.keys != ids.toSet()) return Proof.Absent
        val guardedDex = mutableSetOf<Int>()
        var unresolvedSpecies = false
        for ((i, link) in plan.links) {
            val cp = plan.cps[i] ?: return Proof.Absent
            val row = strictRows[link.recordId] ?: return Proof.Absent
            if (cp !in 1..10000 || cp != link.cp || cp != row.cp) return Proof.Absent
            when (row.status) {
                ShadowRecognizer.State.NORMAL_CONFIRMED, ShadowRecognizer.State.SHADOW,
                ShadowRecognizer.State.PURIFIED -> Unit
                ShadowRecognizer.State.UNKNOWN, ShadowRecognizer.State.NORMAL -> {
                    if (row.dex == null || row.dex <= 0) unresolvedSpecies = true
                    else guardedDex += row.dex
                }
            }
        }
        return if (guardedDex.isEmpty() && !unresolvedSpecies) Proof.VerifiedEmpty
            else Proof.Held(guardedDex.toSet(), unresolvedSpecies)
    }
}
