package com.example.pokemonivreader

/** Pure candidate transport planning; never exports, publishes or alters the existing clip. */
internal object BattleClipTransportPlan {
    const val MAX_BYTES = 128L * 1024 * 1024
    data class Range(val from: Long, val to: Long) {
        init { require(from >= 0 && to > from) }
        fun intersection(b: Range): Range? {
            val l = maxOf(from,b.from)
            val r = minOf(to,b.to)
            return if (l < r) Range(l,r) else null
        }
    }
    data class Source(val matchId: String, val parentSha: String, val clip: BattleClipPlan,
        val indexComplete: Boolean, val videoCount: Long, val audioCount: Long)
    data class Gop(val pts: Range, val bytes: Long, val videoCount: Long, val audioCount: Long,
        val sync: Boolean, val complete: Boolean)
    data class Part(val index: Int, val matchId: String, val parentSha: String,
        val media: Range, val score: Range?, val estimatedBytes: Long, val videoCount: Long, val audioCount: Long)
    data class Plan(val source: Source,val cap: Long,val parts: List<Part>)
    private fun hash(s: String) = s.matches(Regex("[a-f0-9]{64}"))

    fun plan(s: Source, gops: List<Gop>, header: Long, cap: Long = MAX_BYTES): Plan {
        require(s.matchId.isNotBlank() && hash(s.parentSha) && s.indexComplete && s.videoCount > 0 && s.audioCount >= 0)
        require(cap in 1..MAX_BYTES && header in 1 until cap && gops.isNotEmpty())
        val media = Range(s.clip.startUs,s.clip.endUs)
        val score = Range(s.clip.requestedStartUs,s.clip.requestedEndUs)
        require(score.from >= media.from && score.to <= media.to)
        var cursor = media.from
        var video = 0L
        var audio = 0L
        for (g in gops) {
            require(g.sync && g.complete && g.videoCount > 0 && g.audioCount >= 0)
            require(g.pts.from == cursor && g.pts.to <= media.to)
            require(g.bytes in 1..(cap-header)) { "Single GOP exceeds transport budget" }
            video = Math.addExact(video,g.videoCount)
            audio = Math.addExact(audio,g.audioCount)
            cursor = g.pts.to
        }
        require(cursor == media.to && video == s.videoCount && audio == s.audioCount)
        val parts = mutableListOf<Part>()
        var begin = 0
        while (begin < gops.size) {
            var end = begin
            var bytes = header
            var v = 0L
            var a = 0L
            while(end < gops.size && gops[end].bytes <= cap-bytes) {
                val g = gops[end++]
                bytes += g.bytes
                v = Math.addExact(v,g.videoCount)
                a = Math.addExact(a,g.audioCount)
            }
            require(end > begin)
            val range = Range(gops[begin].pts.from,gops[end-1].pts.to)
            parts += Part(parts.size,s.matchId,s.parentSha,range,range.intersection(score),bytes,v,a)
            begin = end
        }
        return Plan(s,cap,parts.toList())
    }

    /** Estimate only; callers must verify all actual child bytes and packet/clock coverage. */
    data class Measured(val index: Int,val matchId: String,val parentSha: String,val childSha: String,
        val actualBytes: Long,val packetCoverageVerified: Boolean)
    fun validateMeasured(p: Plan,m: List<Measured>) {
        require(p.parts.isNotEmpty() && m.size == p.parts.size && p.cap in 1..MAX_BYTES)
        m.zip(p.parts).forEach { (a,b) ->
            require(a.index == b.index && a.matchId == b.matchId && a.parentSha == b.parentSha)
            require(hash(a.childSha) && a.actualBytes in 1..p.cap && a.packetCoverageVerified)
        }
        require(m.map { it.childSha }.distinct().size == m.size)
    }
}
