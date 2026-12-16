package io.github.kivotos.studio

import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** V2 owns one descriptor, never a service, global reader, or the next session's stream. */
internal class ScopedInputV2<M:Any>(val input:InputStream,val stat:()->M) {
    private var closed=false
    // Only worker threads enter this monitor. Avoid double close and descriptor reuse.
    @Synchronized fun closeOnce(){if(!closed){closed=true;input.close()}}
    @Synchronized fun checkedMark():M {check(!closed);return stat()}
}

internal class TransferredBufferV2(val bytes:ByteArray,val transferSha256:String)
internal fun ByteArray.scopedHexV2()=joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}

/** Lock and lambdas point at the real Binding and service fields, not saved display state. */
internal class PinnedCutEndpointV2<B:Any,R:Any>(
    private val lock:Any,private val generation:B?,val remote:R,
    private val currentGeneration:()->B?,private val currentService:()->R?
) {
    fun isBound():Boolean=synchronized(lock) {
        generation!=null && currentGeneration()===generation && currentService()===remote
    }

    fun <M:Any> readOnce(io:ScopedReadIoV2,size:Long,limit:Long,expected:M,
                        authorized:()->Boolean,open:(R)->ScopedInputV2<M>):TransferredBufferV2 =
        io.readOnce(size,limit,expected,{isBound() && authorized()}) {open(remote)}
}

internal class ScopedReadIoV2 {
    private val used=AtomicBoolean()
    private val cancelled=AtomicBoolean()
    private val descriptor=AtomicReference<ScopedInputV2<*>?>()

    // May be called from a lifecycle thread. Never wait on open(), read(), stat() or close().
    fun cancel() {
        if(!cancelled.compareAndSet(false,true))return
        val old=descriptor.get() ?: return // worker checks again immediately after registering
        kotlin.concurrent.thread(isDaemon=true,name="ScopedCutV2-Close") {
            try {old.closeOnce()}catch(_:Exception){/* cancellation is already terminal */}
        }
    }

    // Called only on an I/O worker. The runtime's limit may be stricter than the host budget.
    fun <M:Any> readOnce(size:Long,limit:Long,expected:M,
                        authorized:()->Boolean,open:()->ScopedInputV2<M>):TransferredBufferV2 {
        check(used.compareAndSet(false,true))
        require(size in 1L..minOf(limit,Int.MAX_VALUE.toLong()-8,Runtime.getRuntime().maxMemory()))
        fun checkLive(){
            if(cancelled.get() || Thread.currentThread().isInterrupted || !authorized())
                throw InterruptedIOException("Closed local bundle scope")
        }
        checkLive()
        val file=open()
        descriptor.set(file)
        val result=try {
            checkLive()
            check(file.checkedMark()==expected)
            checkLive()
            val bytes=ByteArray(size.toInt())
            val digest=MessageDigest.getInstance("SHA-256")
            var at=0
            while(at<bytes.size){
                checkLive()
                val count=minOf(bytes.size-at,256*1024)
                val n=file.input.read(bytes,at,count)
                check(n in 1..count) // no zero-progress loop; reject short or malformed input
                checkLive()
                digest.update(bytes,at,n)
                at+=n
            }
            checkLive()
            check(file.input.read()==-1)
            checkLive()
            check(file.checkedMark()==expected)
            checkLive()
            TransferredBufferV2(bytes,digest.digest().scopedHexV2())
        }finally {
            descriptor.compareAndSet(file,null)
            file.closeOnce()
        }
        // A slow close is another asynchronous boundary. Never publish a retired read.
        checkLive()
        return result
    }
}
