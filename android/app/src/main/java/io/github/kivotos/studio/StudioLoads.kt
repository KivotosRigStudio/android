package io.github.kivotos.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun checkStudioDecode() {
    if(Thread.currentThread().isInterrupted)throw InterruptedException("已取消加载")
}

/** Main-thread entry point shared by actor cards, ordinary clips and the other Studio loads.
 * A replacement can cancel decoding, but must not cancel the wait for an earlier decoder to exit. */
internal class StudioLoads(
    private val scope:CoroutineScope,
    private val before:()->Job?,
    private val idle:()->Unit
) {
    private class Request(val replace:Boolean,val actor:Boolean?,val clip:Boolean) {
        lateinit var job:Job
        var cancelling by mutableStateOf(false)
    }
    private var current by mutableStateOf<Request?>(null)
    private var otherSide:(()->Unit)?=null
    val busy get()=current!=null
    val canSelect get()=current?.replace!=false
    val loadingActor get()=current?.takeUnless {it.cancelling}?.actor
    val canPickClip get()=current?.clip!=false
    val pendingClip:Any? get()=current?.takeIf {it.clip && !it.cancelling}

    fun cancel(ticket:Any?=null):Boolean {
        val active=current ?: return false
        if(ticket!=null && ticket!==active || active.cancelling)return false
        otherSide=null
        active.cancelling=true
        active.job.cancel()
        return true
    }

    fun start(replace:Boolean,actor:Boolean?,clip:Boolean,onPicked:(()->Unit)?,
              failed:(Exception,Boolean)->Unit,action:suspend ()->Unit) {
        if(busy && !(replace && canSelect) || clip && !canPickClip)return
        val prior=current
        if(actor!=null && loadingActor!=null && actor!=loadingActor){
            // Coalesce B while A is loading (and vice versa), then read the newly committed side.
            otherSide={start(replace,actor,clip,onPicked,failed,action)}
            return
        }
        if(actor==null)otherSide=null
        val request=Request(replace,actor,clip)
        current=request
        prior?.job?.cancel()
        val checking=before()
        scope.launch(start=CoroutineStart.UNDISPATCHED) {
            request.job=coroutineContext.job
            var committed=false
            try {
                // A2 may already have been cancelled by A3. Keep its join of A1 alive,
                // never the decode or commit. A3 cannot overtake either predecessor.
                withContext(NonCancellable) {
                    prior?.job?.join()
                    checking?.join()
                }
                ensureActive()
                action()
                ensureActive()
                if(current===request)onPicked?.invoke()
                committed=true
            } catch (e:CancellationException) {
                throw e
            } catch (e:Exception) {
                ensureActive()
                if(current===request)failed(e,otherSide!=null)
            } finally {
                if(current===request){
                    current=null
                    val queued=otherSide
                    otherSide=null
                    if(committed && queued!=null)queued() else idle()
                }
            }
        }
    }
}
