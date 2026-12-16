package io.github.kivotos.studio

import kotlin.math.abs
import kotlin.math.roundToLong

/** A vendor call can swallow the thread's interrupt flag. The export owner
 * also leaves a durable stop request for the next cooperative checkpoint. */
internal class ExportStop(val trace:MediaPhase?=null) {
    companion object {val active=ThreadLocal<ExportStop>()}
    @Volatile var cancelled=false
        private set
    fun cancel(){cancelled=true}
    fun <T> run(block:()->T):T{
        val previous=active.get()
        active.set(this)
        return try { block() } finally { if(previous==null)active.remove() else active.set(previous) }
    }
}

internal fun exportCheckpoint() {
    if(Thread.currentThread().isInterrupted || ExportStop.active.get()?.cancelled==true)throw InterruptedException()
}

internal class EncoderWait(private val now:()->Long=System::nanoTime) {
    private var last=now()
    fun progressed(){last=now()}
    fun poll(){
        exportCheckpoint()
        check(now()-last<30_000_000_000L){"编码器长时间没有响应"}
    }
}

// Source time includes trim and speed. Encoded timestamps start at zero.
internal fun SampleGrid.outputTime(i:Int,unitsPerSecond:Long):Long =
    (i*unitsPerSecond+fps/2)/fps

internal fun SampleGrid.lastFrameLength(unitsPerSecond:Long):Long =
    ((duration*unitsPerSecond).roundToLong()-outputTime(count-1,unitsPerSecond)).coerceAtLeast(1L)

/** Validate real codec output, not just submitted frame count. Never invent a missing picture. */
internal class Mp4Samples(private val grid:SampleGrid) {
    private var written=0
    private var first=0L
    private var last=0L
    fun record(timeUs:Long){
        if(written==0)first=timeUs
        val relative=timeUs-first
        check(written<grid.count && (written==0 || timeUs>last) &&
            abs(relative-grid.outputTime(written,1_000_000L))<500_000L/grid.fps){
            "H.264 帧时间无效 · $written · $timeUs"
        }
        last=timeUs
        written++
    }
    fun eosTimeUs():Long {
        check(written==grid.count){"H.264 实际帧数 $written / ${grid.count}"}
        // MediaMuxer uses a zero-size EOS marker to set the duration of the last sample.
        return last+grid.lastFrameLength(1_000_000L)
    }
}
