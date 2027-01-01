package com.example.pokemonivreader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Retain enough overlap/history for a 600s battle, not all hours of observations.
 * Older fully resolved candidates are frozen once future windows no longer
 * overlap them. The bounded tail, candidates and absolute progress are the
 * resumable checkpoint state.
 */
internal object BattleScanCheckpoint {
    private const val RETAIN_MS = 630_000L
    private const val MAX_OBSERVATIONS = 4096
    private const val MAX_RANGES = 20_000
    private const val MAX_BYTES = 2 * 1024 * 1024
    const val DETECTOR_VERSION = 5
    data class Source(val sha256: String, val durationMs: Long, val version: Int = DETECTOR_VERSION) {
        init {
            require(sha256.matches(Regex("[0-9a-f]{64}")) && durationMs > 0 && version > 0)
        }
    }
    data class State(
        val scannedUntilMs: Long = 0,
        val tail: List<BattleBoundaryCandidates.Observation> = emptyList(),
        val confirmed: List<BattleBoundaryCandidates.Candidate> = emptyList(),
        val review: List<BattleBoundaryCandidates.ReviewCandidate> = emptyList(),
        val exportMayHaveOccurred: Boolean = false,
        val replayHints: List<BattleReplayHintCollector.Hint> = emptyList(),
    )
    data class Saved(val source: Source, val state: State)
    fun advance(previous: State, incoming: List<BattleBoundaryCandidates.Observation>,
                window: BattleScanWindowPlanner.ScanWindow, durationMs: Long): State {
        require(window.start <= previous.scannedUntilMs && window.end > previous.scannedUntilMs)
        require(incoming.all { it.timeMs in window.start until window.end })
        // New samples cannot change a prior end before the new window start.
        val stable = previous.confirmed.filter { it.endMs < window.start }
        val stableReview = previous.review.filter { it.endMs < window.start &&
            it.observedEnd != BattleBoundaryCandidates.ObservedEnd.LAST_HUD }
        val merged = BattleScanWindowPlanner.merge(previous.tail,incoming)
        fun overlap(a: BattleBoundaryCandidates.Candidate,b: BattleBoundaryCandidates.Candidate) =
            a.startMs < b.endMs && b.startMs < a.endMs
        val inferred = BattleBoundaryCandidates.infer(merged)
        val contradicted = previous.confirmed.filter { it !in stable && it !in inferred }
        val found = (stable + inferred.filterNot { n ->
            stable.any { overlap(it,n) } || contradicted.any { overlap(it,n) }
        }).distinct().sortedBy { it.startMs }
        val currentReview = BattleBoundaryCandidates.reviewCandidates(merged, found, scanComplete=window.end==durationMs)
        val freshReview = currentReview.filterNot { r -> stableReview.any { r.startMs < it.endMs && it.startMs < r.endMs } }
        val review = (stableReview + freshReview + contradicted.map {
            BattleBoundaryCandidates.ReviewCandidate(it.startMs,it.endMs,"境界証拠を再確認")
        }).distinctBy { it.startMs to it.endMs }.filterNot { r ->
            found.any { r.startMs < it.endMs && it.startMs < r.endMs }
        }.sortedBy { it.startMs }
        val tail = merged.filter { it.timeMs >= (window.end-RETAIN_MS).coerceAtLeast(0) }
        requireRecording(tail.size <= MAX_OBSERVATIONS && found.size <= MAX_RANGES && review.size <= MAX_RANGES,
            "保持する候補数が上限です。確定済みを保存して範囲を分けてください。")
        val hints = (found.map { it.startMs to it.endMs } + review.map { it.startMs to it.endMs }).distinct().sortedBy{it.first}.map{(a,b)->
            previous.replayHints.firstOrNull{it.startMs==a&&it.endMs==b} ?: BattleReplayHintCollector.capture(a,b,merged)
        }
        requireRecording(hints.size<=MAX_RANGES,"候補情報の保持上限です。範囲を分けてください。")
        return State(window.end,tail,found,review,previous.exportMayHaveOccurred,hints)
    }
    fun encode(source:Source,state:State):ByteArray {
        require(state.scannedUntilMs in 0..source.durationMs)
        require(state.tail.size <= MAX_OBSERVATIONS && state.confirmed.size <= MAX_RANGES && state.review.size <= MAX_RANGES && state.replayHints.size<=MAX_RANGES)
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { o ->
            o.writeInt(0x42435031);o.writeUTF(source.sha256);o.writeLong(source.durationMs);o.writeInt(source.version)
            o.writeLong(state.scannedUntilMs);o.writeBoolean(state.exportMayHaveOccurred);o.writeInt(state.tail.size)
            state.tail.forEach { row ->
                o.writeLong(row.timeMs);o.writeByte(row.centralCountdown ?: 0)
                var bits=0
                listOf(row.bothBattleHud,row.centralGo,row.resultText,row.nextBattleButton,row.rewardRing,row.introText,row.partyText,row.reviewHud).forEachIndexed { i,b->if(b)bits=bits or (1 shl i) }
                o.writeByte(bits)
                o.writeShort(row.clockMinuteOfDay ?: -1);o.writeBoolean(row.visualHint!=null);row.visualHint?.let(o::writeLong)
            }
            o.writeInt(state.confirmed.size)
            state.confirmed.forEach { o.writeLong(it.startMs);o.writeLong(it.endMs) }
            o.writeInt(state.review.size)
            state.review.forEach { o.writeLong(it.startMs);o.writeLong(it.endMs);o.writeByte(it.observedEnd.ordinal);o.writeBoolean(it.autoSelectable);o.writeBoolean(it.reason=="境界証拠を再確認") }
            o.writeInt(state.replayHints.size)
            state.replayHints.forEach { h ->
                o.writeLong(h.startMs);o.writeLong(h.endMs);o.writeShort(h.minuteOfDay ?: -1);o.writeByte(h.anchors.size)
                h.anchors.forEach { a->o.writeLong(a.offsetMs);o.writeLong(a.visualHint) }
            }
        }
        return bytes.toByteArray().also { require(it.size<=MAX_BYTES) }
    }
    fun decode(bytes:ByteArray,expected:Source):State? {
        if(bytes.size !in 1..MAX_BYTES)return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { i ->
                require(i.readInt()==0x42435031)
                val source=Source(i.readUTF(),i.readLong(),i.readInt());require(source==expected)
                val until=i.readLong();require(until in 0..source.durationMs)
                val exportMayHaveOccurred=i.readBoolean()
                val n=i.readInt();require(n in 0..MAX_OBSERVATIONS)
                val rows=List(n) {
                    val t=i.readLong();val count=i.readUnsignedByte();val bits=i.readUnsignedByte()
                    require(t in (until-RETAIN_MS).coerceAtLeast(0) until until && count in 0..3)
                    fun b(k:Int)=(bits and (1 shl k))!=0
                    val minute=i.readShort().toInt();require(minute in -1..1439)
                    val visual=if(i.readBoolean())i.readLong() else null
                    BattleBoundaryCandidates.Observation(t,b(0),count.takeIf{it>0},b(1),b(2),b(3),b(4),b(5),b(6),b(7),minute.takeIf{it>=0},visual)
                }
                require(rows.zipWithNext().all{(a,b)->a.timeMs<b.timeMs})
                fun range():Pair<Long,Long>{val a=i.readLong();val b=i.readLong();require(a>=0&&a<b&&b<=until);return a to b}
                val c=i.readInt();require(c in 0..MAX_RANGES)
                val confirmed=List(c){val (a,b)=range();BattleBoundaryCandidates.Candidate(a,b)}
                require(confirmed.zipWithNext().all{(a,b)->a.endMs<=b.startMs})
                val r=i.readInt();require(r in 0..MAX_RANGES)
                val review=List(r){
                    val (a,b)=range();val end=BattleBoundaryCandidates.ObservedEnd.entries[i.readUnsignedByte()]
                    val auto=i.readBoolean();val conflict=i.readBoolean()
                    require(!conflict || !auto)
                    val reason=if(conflict)"境界証拠を再確認" else if(end==BattleBoundaryCandidates.ObservedEnd.RESULT_OBSERVED)"観測開始・結果表示あり" else "観測開始・結果未確認"
                    BattleBoundaryCandidates.ReviewCandidate(a,b,reason,auto,end)
                }
                require(review.zipWithNext().all{(a,b)->a.startMs<=b.startMs})
                require(review.none{r0->confirmed.any{r0.startMs<it.endMs&&it.startMs<r0.endMs}})
                val h=i.readInt();require(h in 0..MAX_RANGES)
                val hints=List(h){
                    val (a,b)=range();val minute=i.readShort().toInt();require(minute in -1..1439)
                    val count=i.readUnsignedByte();require(count in 0..12)
                    val anchors=List(count) { val offset=i.readLong();require(offset in 0 until (b-a));BattleReplayHintCollector.Anchor(offset,i.readLong()) }
                    require(anchors.zipWithNext().all{(a0,b0)->a0.offsetMs<b0.offsetMs})
                    BattleReplayHintCollector.Hint(a,b,minute.takeIf{it>=0},anchors)
                }
                require(i.available()==0)
                State(until,rows,confirmed,review,exportMayHaveOccurred,hints)
            }
        }.getOrNull()
    }
}
