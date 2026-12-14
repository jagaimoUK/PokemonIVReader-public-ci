package com.example.pokemonivreader

/** Scratch-only canonical JSON receipt; ids and CP are private, not a Web payload. */
internal object BoxProvisionalCapture {
    private val safeId = Regex("[A-Za-z0-9_-]{1,64}")
    private val head = Regex("""\{"v":2,"batch":"([A-Za-z0-9_-]{1,64})","generation":"([A-Za-z0-9_-]{1,64})","rows":\[(.*)]}""")
    private val row = Regex("""\[(0|[1-9][0-9]{0,3}),([1-9][0-9]{0,4}),"([A-Za-z0-9_-]{1,64})",(null|[1-9][0-9]{0,3}),(null|"NORMAL_CONFIRMED"|"SHADOW"|"PURIFIED")]""")
    data class Row(val slot: Int, val cp: Int, val id: String, val dex: Int?, val sealedKnown: ShadowRecognizer.State? = null)
    data class Receipt(val batch: String, val generation: String, val rows: List<Row>)
    private val explicit = setOf(ShadowRecognizer.State.NORMAL_CONFIRMED, ShadowRecognizer.State.SHADOW, ShadowRecognizer.State.PURIFIED)
    fun explicitlyKnown(state: ShadowRecognizer.State) = state in explicit
    fun isVerifiedEmptyCandidate(receipt: Receipt) = receipt.rows.isNotEmpty() && receipt.rows.all { it.sealedKnown in explicit }
    data class History(val cp: Int, val dex: Int?, val state: ShadowRecognizer.State)
    fun capture(
        slot: Int, expectedCp: Int?, actualCp: Int?, requested: String,
        savedId: String, dex: Int?, boundedVerifiedPosition: Boolean, durableProvisional: Boolean,
    ): Row? {
        if (!boundedVerifiedPosition || !durableProvisional || expectedCp != actualCp || actualCp == null ||
            requested != savedId) return null
        return Row(slot, actualCp, savedId, dex).takeIf(::valid)
    }
    private fun valid(r: Row) =
        r.slot in 0..9999 && r.cp in 1..10000 && safeId.matches(r.id) &&
            (r.dex == null || r.dex in 1..9999) && (r.sealedKnown == null || r.sealedKnown in explicit)
    fun encode(receipt: Receipt): String? {
        val (batch, gen, rows) = receipt
        if (!safeId.matches(batch) || !safeId.matches(gen) || rows.size > 1000 || !rows.all(::valid) ||
            rows.map { it.slot }.toSet().size != rows.size || rows.map { it.id }.toSet().size != rows.size) return null
        if (rows.any { it.sealedKnown != null } && !isVerifiedEmptyCandidate(receipt)) return null
        val body = rows.sortedBy { it.slot }.joinToString(",") { "[${it.slot},${it.cp},\"${it.id}\",${it.dex ?: "null"},${it.sealedKnown?.let { state -> "\"${state.name}\"" } ?: "null"}]" }
        return """{"v":2,"batch":"$batch","generation":"$gen","rows":[$body]}"""
    }
    fun decode(raw: String?, batch: String, gen: String): Receipt? {
        if (raw == null || raw.length > 100000) return null
        val match = head.matchEntire(raw) ?: return null
        if (match.groupValues[1] != batch || match.groupValues[2] != gen) return null
        val body = match.groupValues[3]
        if (body.count { it == '[' } > 1000) return null
        val rows = row.findAll(body).map { m ->
            Row(m.groupValues[1].toInt(),m.groupValues[2].toInt(),m.groupValues[3],m.groupValues[4].toIntOrNull(),
                m.groupValues[5].trim('"').takeUnless { it == "null" }?.let { ShadowRecognizer.State.valueOf(it) })
        }.toList()
        return Receipt(batch, gen, rows).takeIf { encode(it) == raw }
    }
    /** A zero-unknown seal requires exact per-record current state, never an empty receipt. */
    fun held(receipt: Receipt?, privateHistory: Map<String, History>?): BoxCleanupReceipt.Proof {
        if (receipt == null || privateHistory == null || receipt.rows.isEmpty())
            return BoxCleanupReceipt.Proof.Absent
        if (isVerifiedEmptyCandidate(receipt)) {
            val exact = receipt.rows.all { r ->
                privateHistory[r.id] == History(r.cp, r.dex, requireNotNull(r.sealedKnown))
            }
            return if (exact) BoxCleanupReceipt.Proof.VerifiedEmpty else BoxCleanupReceipt.Proof.Absent
        }
        val dexes = mutableSetOf<Int>()
        var broad = false
        for (r in receipt.rows) {
            val h = privateHistory[r.id] ?: return BoxCleanupReceipt.Proof.Absent
            if (h.cp != r.cp || h.dex != r.dex ||
                h.state !in setOf(ShadowRecognizer.State.UNKNOWN, ShadowRecognizer.State.NORMAL))
                return BoxCleanupReceipt.Proof.Absent
            if (r.dex == null) broad = true else dexes.add(r.dex)
        }
        return BoxCleanupReceipt.Proof.Held(dexes.toSet(), broad)
    }
}
