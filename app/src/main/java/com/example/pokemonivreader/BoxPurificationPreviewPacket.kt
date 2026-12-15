package com.example.pokemonivreader

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Other than its explicit link, this ephemeral preview has no queue, receipt or persistence. */
internal object BoxPurificationPreviewPacket {
    const val SCHEMA = "pokemoniv-box-purification-preview-v1"
    const val PROFILE = "assume-tl25-or-higher-no-buddy-v1"
    const val MAX_ROWS = 24
    const val MAX_TARGETS = 8
    const val MAX_BYTES = 8192
    private val idPattern = Regex("[a-z0-9][a-z0-9_]{0,63}")
    private val hexDigits = "0123456789abcdef"

    data class Measured(
        val speciesId: String,
        val cp: Int,
        val iv: List<Int>,
        val targets: List<String>,
    )

    private fun canonicalId(value: String): Boolean =
        idPattern.matches(value) && value.split('_', '-').none { it in setOf("shadow", "mega", "primal") }

    private fun ByteArray.hex(): String = buildString(size * 2) {
        for (b in this@hex) {
            val v = b.toInt() and 255
            append(hexDigits[v ushr 4]); append(hexDigits[v and 15])
        }
    }

    fun fragment(
        actualRows: List<Measured>,
        issuedMs: Long = System.currentTimeMillis(),
        nonce: ByteArray = ByteArray(16).also(SecureRandom()::nextBytes),
    ): String {
        require(actualRows.isNotEmpty()) { "同じBOX枠で確認できたシャドウ個体がありません。" }
        require(actualRows.size <= MAX_ROWS) { "試算は一回に24体までです。BOXの対象を絞ってください。" }
        require(issuedMs > 0L && nonce.size == 16)
        require(actualRows.all { row ->
            canonicalId(row.speciesId) && row.cp in 10..10000 &&
                row.iv.size == 3 && row.iv.all { it in 0..15 } &&
                row.targets.size <= MAX_TARGETS && row.targets.distinct().size == row.targets.size &&
                row.targets.all(::canonicalId)
        }) { "試算用の個体・進化先を安全に確認できません。" }

        // Every JSON string above/below is a fixed literal or validated ASCII canonical ID.
        // Do not include a database key, name/label, projected CP/IV or an automation token.
        val bytes = buildString {
            append("{\"schema\":\"").append(SCHEMA)
            append("\",\"nonce\":\"").append(nonce.hex())
            append("\",\"issued_ms\":").append(issuedMs)
            append(",\"profile\":\"").append(PROFILE).append("\",\"rows\":[")
            actualRows.forEachIndexed { i, row ->
                if (i != 0) append(',')
                append("{\"row_id\":").append(i)
                append(",\"source_species\":\"").append(row.speciesId)
                append("\",\"actual_status\":\"shadow\",\"actual_cp\":").append(row.cp)
                append(",\"actual_ivs\":[").append(row.iv.joinToString(","))
                append("],\"source_kind\":\"box_shadow_badge\",\"verified_evolution_targets\":[")
                append(row.targets.joinToString(",") { "\"$it\"" })
                append("]}")
            }
            append("]}")
        }.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "試算対象の情報量が上限を超えています。BOXの対象を絞ってください。" }
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        return "purify_preview=$payload&purify_preview_sha256=$sha"
    }
}
