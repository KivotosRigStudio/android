package io.github.kivotos.studio

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal const val SAVE_STOPPED="已停止等待，草稿保留；请检查原位置或另存"
internal const val SAVE_BUSY="上次保存尚未结束，请更换位置或稍后重试"

/** A provider may ignore interruption or finish a write after cancellation.
 * Never reopen its target until it returns. Allow one other destination, not
 * an unbounded chain of blocked threads. User documents are never deleted. */
internal class ExportSave(val task:ExportWrite) {
    private companion object {
        val targets=mutableSetOf<Any>()
        // Even a remote cancellation request may block. Never send it on main.
        val signals=ThreadPoolExecutor(0,1,10,TimeUnit.SECONDS,ArrayBlockingQueue(2),
            {job->Thread(job,"Studio save cancel").apply{isDaemon=true}},
            ThreadPoolExecutor.DiscardPolicy())
    }
    private val key=task.destination
    private val stop=ExportStop()
    private var thread:Thread?=null
    private var done:((String,Boolean)->Unit)?=null // read and cleared on UI thread only
    @Volatile private var signal:CancellationSignal?=null

    fun cancellation():CancellationSignal {
        val result=signal ?: CancellationSignal().also {signal=it}
        exportCheckpoint()
        return result
    }

    fun cancel(){
        if(done==null)return
        stop.cancel()
        thread?.interrupt()
        signal?.let {request->signals.execute {runCatching {request.cancel()}}}
        complete(SAVE_STOPPED,false)
    }

    private fun complete(message:String,success:Boolean){
        val callback=done ?: return
        done=null
        callback(message,success)
    }

    fun start(post:(()->Unit)->Unit,work:(ExportSave)->String,finish:(String,Boolean)->Unit){
        done=finish
        if(!synchronized(targets){targets.size<2 && targets.add(key)}){
            complete(SAVE_BUSY,false)
            return
        }
        task.source.retain()
        fun release(){
            synchronized(targets){targets.remove(key)}
            task.source.release()
        }
        try{
            thread=thread(start=false,name="Studio save",isDaemon=true){
                val result=try{
                    stop.run {exportCheckpoint();work(this)} to true
                }catch(e:Exception){task.failure(e) to false}
                finally{release()}
                post {complete(result.first,result.second)}
            }.also {it.start()}
        }catch(e:Exception){
            release()
            complete(task.failure(e),false)
        }
    }
}

internal fun ExportDelivery.save(context:Context,task:ExportWrite,finish:(String,Boolean)->Unit={_,_->}){
    val app=context.applicationContext
    val main=Handler(app.mainLooper)
    startWrite(task,{main.post(it)},{task.write(app,it)},finish)
}

// Keep the original stream semantics (including document subsections); opening
// the descriptor is cancellation-aware and happens inside ExportDraft.copyTo.
internal fun ContentResolver.output(uri:Uri,save:ExportSave)=
    checkNotNull(openAssetFileDescriptor(uri,"wt",save.cancellation())).let {fd->
        try{exportCheckpoint();fd.createOutputStream()}
        catch(failure:Throwable){fd.close();throw failure}
    }

internal fun ContentResolver.verify(uri:Uri,save:ExportSave):Boolean? =
    openAssetFileDescriptor(uri,"r",save.cancellation())?.use {fd->
        exportCheckpoint()
        fd.createInputStream().use(save.task.source::sameBytes)
    }
