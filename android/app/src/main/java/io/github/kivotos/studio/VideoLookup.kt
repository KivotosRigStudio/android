package io.github.kivotos.studio

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal enum class VideoSupport(val message:String){
    CHECKING("正在检查编码器…"),
    READY(""),
    UNSUPPORTED("此设备不支持所选尺寸或帧率"),
    UNAVAILABLE("设备编码器不可用")
}

private data class VideoSpec(val kind:OutputKind,val width:Int,val height:Int,val fps:Int,val alpha:Boolean) {
    constructor(options:ExportOptions):this(options.kind,options.width,options.height,options.fps,
        options.kind==OutputKind.WEBM && options.background ushr 24==0)
}

/**
 * Vendor enumeration may enter an uninterruptible binder call. Bound both concurrency and
 * backlog, never run a rejected job on the caller, and never retain a screen after disposal.
 * These workers only inspect immutable options. Real exports keep their own codec ownership.
 */
private object LookupWorkers {
    val pool=ThreadPoolExecutor(2,2,20L,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(4),
        {r->Thread(r,"Video capability lookup").apply { isDaemon=true }},
        ThreadPoolExecutor.AbortPolicy()).apply{allowCoreThreadTimeOut(true)}
}

private class VideoQuery(private val options:ExportOptions,
                         @Volatile private var notifyUi:((VideoSupport)->Unit)?):Runnable {
    private val main=Handler(Looper.getMainLooper())
    private val deadline=Runnable {finish(VideoSupport.UNAVAILABLE)}
    private val submit=Runnable {
        if(notifyUi!=null)try{LookupWorkers.pool.execute(this)}
        catch(_:RejectedExecutionException){finish(VideoSupport.UNAVAILABLE)}
    }

    fun start(){
        // Coalesce rapid crop/layout changes before calling a vendor service.
        main.postDelayed(submit,80L)
        main.postDelayed(deadline,8_000L)
    }
    override fun run(){
        if(notifyUi==null)return
        val result=try{
            if(options.videoEncoder()==null)VideoSupport.UNSUPPORTED else VideoSupport.READY
        }catch(_:RuntimeException){VideoSupport.UNAVAILABLE}
        catch(_:LinkageError){VideoSupport.UNAVAILABLE}
        if(notifyUi!=null)main.post{finish(result)}
    }

    // Main thread only. Dispose and timeout both invalidate a late vendor answer.
    private fun finish(result:VideoSupport){
        val callback=notifyUi ?: return
        close()
        callback(result)
    }
    fun close(){
        notifyUi=null
        main.removeCallbacks(submit)
        main.removeCallbacks(deadline)
        LookupWorkers.pool.remove(this)
    }
}

@Composable
internal fun rememberVideoSupport(options:ExportOptions):VideoSupport{
    if(!options.kind.videoOutput)return VideoSupport.READY
    val key=VideoSpec(options)
    var answer by remember(key){mutableStateOf(VideoSupport.CHECKING)}
    DisposableEffect(key){
        val query=VideoQuery(options){answer=it}
        query.start()
        onDispose{query.close()}
    }
    return answer
}

/** Dialog-local lookup. Changing text, trim, or speed alone cannot re-query an unchanged size. */
internal class DialogVideoSupport {
    private var key:VideoSpec?=null
    private var query:VideoQuery?=null
    private var state=VideoSupport.CHECKING
    private var disposed=false
    fun update(options:ExportOptions?,refresh:()->Unit):VideoSupport {
        if(disposed)return VideoSupport.UNAVAILABLE
        val spec=options?.takeIf{it.kind.videoOutput}?.let(::VideoSpec)
        if(spec!=key){
            query?.close()
            query=null
            key=spec
            state=VideoSupport.CHECKING
            if(spec!=null && options!=null){
                query=VideoQuery(options){
                    state=it
                    query=null
                    refresh()
                }
                query?.start()
            }
        }
        return when {
            options==null -> VideoSupport.UNAVAILABLE
            spec==null -> VideoSupport.READY
            else -> state
        }
    }
    fun close(){
        disposed=true
        query?.close()
        query=null
    }
}
