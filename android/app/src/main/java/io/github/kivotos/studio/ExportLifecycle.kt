package io.github.kivotos.studio

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** One gate per Unity launch. JNI closes it before posting UI work; only a new session can reopen. */
internal class UnityPlaybackGate {
    private val terminal=AtomicReference<String?>(null)
    val failure:String? get()=terminal.get()
    fun reject(message:String)=terminal.compareAndSet(null,message)
    fun accepts(current:UnityPlaybackGate?)=this===current && failure==null
}

/**
 * Unity needs a player frame to finish CaptureFrame. Its 30 s watchdog must count
 * resumed time, not time spent waiting for an Android Activity to return.
 */
internal class UnityCaptureGate(private val now:()->Long=System::nanoTime) {
    private val lock=java.lang.Object()
    private var resumed=true
    private var since=now()
    private var elapsed=0L
    private var pending:(()->Unit)?=null

    // foreground(), publish() and flush() all run on the Activity's UI thread.
    fun foreground(active:Boolean) {
        synchronized(lock) {
            if(active!=resumed) {
                val at=now()
                if(resumed)elapsed+=at-since else since=at
                resumed=active
                lock.notifyAll()
            }
        }
        if(active)flush()
    }

    fun publish(done:()->Unit) {
        check(pending==null)
        if(resumed)done() else pending=done
    }

    /** Also used by cancellation: the owner performs its final validity check here. */
    fun flush() {
        val done=pending
        pending=null
        done?.invoke()
    }

    private fun activeTime()=if(resumed)elapsed+(now()-since) else elapsed

    fun beforeFrame() {
        synchronized(lock) {
            while(!resumed)lock.wait()
            exportCheckpoint()
        }
    }

    fun <T> frame(response:CompletableFuture<T>):T {
        response.whenComplete {_,_->synchronized(lock){lock.notifyAll()}}
        synchronized(lock) {
            val start=activeTime()
            while(true){
                exportCheckpoint()
                if(!resumed){lock.wait();continue}
                if(response.isDone)return response.get()
                val remaining=30_000_000_000L-(activeTime()-start)
                if(remaining<=0L)throw TimeoutException()
                lock.wait(remaining/1_000_000,(remaining%1_000_000).toInt())
            }
        }
    }
}

/** No Android references: a draft may outlive its preview View during configuration changes. */
internal class PreviewBookmark {
    var playing=true
    var positionMs=0
}

internal data class PreviewStep(val play:Boolean,val seekMs:Int=0)

/** Android may prepare or rebuild a video surface after the preview went offscreen. */
internal class PreviewPlayback(private val bookmark:PreviewBookmark) {
    private var prepared=false
    private var shown=false

    fun prepared(visible:Boolean):PreviewStep {
        prepared=true
        shown=visible
        return if(visible)restore() else PreviewStep(false)
    }

    fun visibility(visible:Boolean,playing:Boolean?,positionMs:Int):PreviewStep? {
        if(!prepared || visible==shown)return null
        shown=visible
        if(visible)return restore()
        // A detached video surface returns invalid duration/position, not a user pause.
        if(playing!=null) {
            bookmark.playing=playing
            bookmark.positionMs=positionMs.coerceAtLeast(0)
        }
        return PreviewStep(false)
    }

    fun release(){prepared=false;shown=false}
    private fun restore()=PreviewStep(bookmark.playing,bookmark.positionMs)
}
