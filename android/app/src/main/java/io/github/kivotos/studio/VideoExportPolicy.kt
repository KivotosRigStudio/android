package io.github.kivotos.studio

internal val OutputKind.videoOutput get()=this==OutputKind.MP4 || this==OutputKind.WEBM

/** Detaching a blocked job releases only its UI, never its file, GPU or codec.
 * A single retry can run with new resources. Admission remains bounded across
 * Activity recreation even when the old native call ignores cancellation. */
internal class ExportRun private constructor():AutoCloseable {
    companion object {
        private val slots=java.util.concurrent.Semaphore(2)
        fun claim():ExportRun?=if(slots.tryAcquire())ExportRun() else null
        const val busy="导出任务仍在结束，请稍后再试"
    }
    val media=MediaPhase()
    val stop=ExportStop(media)
    private val closed=java.util.concurrent.atomic.AtomicBoolean()
    override fun close(){if(closed.compareAndSet(false,true))slots.release()}
    fun timeoutMessage()=when{
        media.phase.startsWith("MUX")->"封装超时，已停止等待"
        media.phase in listOf("PREPARE","DRAW","PRESENT","SWAP","EGL_INIT","EGL_RELEASE")->"渲染超时，已停止等待"
        else->"编码超时，已停止等待"
    }
}

/** A missing platform entry point is not a successful export, and must not kill the Activity. */
internal class VideoServiceMissing(cause:LinkageError):IllegalStateException("设备编码器不可用",cause)

internal inline fun <T> videoService(block:()->T):T =
    try{block()}catch(missing:LinkageError){throw VideoServiceMissing(missing)}

/**
 * Worker-owned. The last copied video buffer is independent of Unity. A palette pass in a
 * balanced GIF can reach the end once before the actual export, so never close on its index.
 * Mark the handoff before trying it: a failed native dispatch must not be replayed at cleanup.
 */
internal class CaptureReturn(private val grid:SampleGrid,private val release:()->Unit) {
    private var returned=false
    fun copied(index:Int){
        if(grid.options.kind.videoOutput && index==grid.count-1)finish()
    }
    fun finish(){
        if(returned)return
        returned=true
        release()
    }
}

/**
 * Foreground-only advisory, deliberately independent of codec ownership. A native call may
 * ignore interruption. Neither notice is permission to publish, discard or reuse its handles.
 * Start a new timer when the UI comes back, so background time cannot trigger a warning.
 */
internal class VideoDelay(initialFrames:Int,private val now:()->Long=System::nanoTime) {
    private var frames=initialFrames
    private var since=now()
    private var encoded=0
    fun timedOut()=now()-since>=30_000_000_000L
    fun notice(submitted:Int,cancellationRequested:Boolean,packets:Int=0):String? {
        if(cancellationRequested)return "已请求取消，正在等待编码器退出"
        val current=now()
        if(submitted!=frames || packets!=encoded){
            encoded=packets
            frames=submitted
            since=current
        }
        return if(current-since>=20_000_000_000L)"导出长时间没有进度，可尝试取消" else null
    }
}
