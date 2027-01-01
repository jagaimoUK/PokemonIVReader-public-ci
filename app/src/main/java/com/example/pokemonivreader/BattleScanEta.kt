package com.example.pokemonivreader

/** Estimate remaining elapsed seconds from completed media windows, not from
 * a requested PTS or a decoder/OCR percentage masquerading as exact progress. */
internal class BattleScanEta {
    private val rates=ArrayDeque<Double>()
    fun record(mediaAdvancedMs:Long,elapsedMs:Long) {
        if(mediaAdvancedMs<=0||elapsedMs<=0)return
        val rate=elapsedMs.toDouble()/mediaAdvancedMs
        if(!rate.isFinite()||rate<=0)return
        rates.addLast(rate);while(rates.size>3)rates.removeFirst()
    }
    fun remainingSeconds(remainingMediaMs:Long,activeWindowElapsedMs:Long=0):Long? {
        if(remainingMediaMs<=0)return 0L
        if(rates.isEmpty())return null
        val sorted=rates.sorted()
        val rate=sorted[sorted.size/2]
        val estimate=remainingMediaMs.toDouble()*rate-activeWindowElapsedMs.coerceAtLeast(0)
        if(!estimate.isFinite())return null
        return kotlin.math.ceil(estimate.coerceAtLeast(1.0)/1000.0).toLong().coerceAtLeast(1)
    }
}
