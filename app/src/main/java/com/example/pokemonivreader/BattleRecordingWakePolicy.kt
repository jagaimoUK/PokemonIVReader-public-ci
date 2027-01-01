package com.example.pokemonivreader

/** Elapsed realtime only. Never renew a CPU lease just because a timer fired. */
internal class BattleRecordingWakePolicy(private val startedMs:Long) {
    enum class Action { NONE, ACQUIRE, RELEASE }
    data class Decision(val action:Action,val maxMs:Long=0)
    private var expiresMs:Long=0L
    private var lastProgress:String?=null
    private var progressedAt:Long=startedMs
    private var wasActive=false
    fun update(now:Long,active:Boolean,progress:String):Decision {
        if(!active||now<startedMs||now-startedMs>=MAX_RUN_MS){
            val held=wasActive||expiresMs>0;wasActive=false;expiresMs=0
            return Decision(if(held)Action.RELEASE else Action.NONE)
        }
        val starting=!wasActive;wasActive=true
        if(starting||lastProgress!=progress){lastProgress=progress;progressedAt=now}
        // Resume/start or recent useful progress near expiry. If stalled, let the finite lease lapse.
        if(starting||(now>=expiresMs-RENEW_MARGIN_MS && now-progressedAt<=RECENT_PROGRESS_MS)){
            val ttl=minOf(LEASE_MS,MAX_RUN_MS-(now-startedMs));if(ttl<=0)return Decision(Action.RELEASE)
            expiresMs=now+ttl;return Decision(Action.ACQUIRE,ttl)
        }
        return Decision(Action.NONE)
    }
    companion object {
        const val LEASE_MS=120_000L
        const val RENEW_MARGIN_MS=15_000L
        const val RECENT_PROGRESS_MS=30_000L
        const val MAX_RUN_MS=6*60*60*1000L
    }
}
