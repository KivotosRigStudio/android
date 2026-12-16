package io.github.kivotos.studio

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class StudioLoadsTest {
    private val unexpected:(Exception,Boolean)->Unit={e,_->throw AssertionError(e)}

    @Test fun supersededClipAndLateCancelDoNotCommitOrCancelAnotherLoad()=runBlocking {
        var idle=0
        val loads=StudioLoads(this,{null}){idle++}
        val first=CompletableDeferred<Unit>()
        val last=CompletableDeferred<Unit>()
        val opened=mutableListOf<String>()
        val slot=ActorSlot()
        val driver=NativeActor("model",emptyList(),emptyList(),emptyMap())
        slot.driver=driver
        val row=ClipPickerTarget(slot,driver,slot.externalClips)
        fun tap(name:String){
            row.click(slot,loads.canPickClip) {
                loads.start(true,null,true,{opened+=name},unexpected){
                    when(name){
                        "first"->withContext(NonCancellable){first.await()}
                        "last"->last.await()
                        else->fail("an overwritten click ran")
                    }
                }
            }
        }
        tap("first")
        val stale=requireNotNull(loads.pendingClip)
        tap("second")
        tap("last")
        val pending=requireNotNull(loads.pendingClip)
        assertNotSame(stale,pending)
        assertFalse(loads.cancel(stale))
        first.complete(Unit)
        last.complete(Unit)
        withTimeout(3000){while(loads.busy)yield()}
        assertEquals(listOf("last"),opened)
        assertNull(loads.pendingClip)
        assertEquals(1,idle)
        val unrelated=CompletableDeferred<Unit>()
        loads.start(false,null,false,null,unexpected){unrelated.await()}
        tap("blocked")
        assertFalse(loads.cancel(pending))
        assertTrue(loads.busy)
        unrelated.complete(Unit)
        withTimeout(3000){while(loads.busy)yield()}
        slot.driver=NativeActor("model",emptyList(),emptyList(),emptyMap())
        tap("stale driver with the same key")
        assertEquals(2,idle)
    }

    @Test fun failedOrCancelledChoiceClearsPendingAndKeepsLastCommit()=runBlocking {
        var shown="old"
        val failures=mutableListOf<String>()
        val loads=StudioLoads(this,{null}){}
        loads.start(true,null,true,{shown="invalid"},{e,_->failures+=e.message!!}){error("missing clip")}
        assertNull(loads.pendingClip)
        assertEquals(listOf("missing clip"),failures)
        loads.start(true,null,true,{shown="cancelled"},unexpected){awaitCancellation()}
        val ticket=requireNotNull(loads.pendingClip)
        assertTrue(loads.cancel(ticket))
        assertNull(loads.pendingClip)
        withTimeout(3000){while(loads.busy)yield()}
        assertEquals("old",shown)
        assertTrue(loads.canPickClip)
    }

    @Test fun triplePickNeverOverlapsOldCpuWorkAndOtherSideUsesCommittedActor()=runBlocking {
        val loads=StudioLoads(this,{null}){}
        val order=mutableListOf<String>()
        val first=CompletableDeferred<Unit>()
        val last=CompletableDeferred<Unit>()
        var active=0
        var peak=0
        fun pick(name:String){
            loads.start(true,name.startsWith("A"),false,{order+="commit $name"},unexpected){
                order+="read $name"
                peak=maxOf(peak,++active)
                try {
                    when(name){
                        "A1"->withContext(NonCancellable){first.await()}
                        "A3"->last.await()
                    }
                } finally { active-- }
            }
        }
        pick("A1");pick("A2");pick("A3");pick("B1");pick("B2")
        repeat(5){yield()}
        assertEquals(listOf("read A1"),order)
        assertFalse(loads.canPickClip)
        first.complete(Unit)
        last.complete(Unit)
        withTimeout(3000){while(loads.busy)yield()}
        assertEquals(1,peak)
        assertEquals(listOf("read A1","read A3","commit A3","read B2","commit B2"),order)
    }

    @Test fun failedOrCancelledActorDropsOppositeSide()=runBlocking {
        for(cancel in listOf(false,true)){
            val loads=StudioLoads(this,{null}){}
            val release=CompletableDeferred<Unit>()
            var queued=false
            loads.start(true,false,false,null,{_,q->queued=q}){
                release.await()
                error("missing B")
            }
            loads.start(true,true,false,null,unexpected){fail("cannot use old actor")}
            if(cancel)loads.cancel()
            release.complete(Unit)
            withTimeout(3000){while(loads.busy)yield()}
            assertEquals(!cancel,queued)
            assertNull(loads.loadingActor)
        }
    }

    @Test fun interruptedDecoderStopsWithoutClearingTheFlag(){
        val thread=Thread.currentThread()
        try {
            thread.interrupt()
            assertThrows(InterruptedException::class.java){checkStudioDecode()}
            assertTrue(thread.isInterrupted)
        } finally { Thread.interrupted() }
        checkStudioDecode()
    }
}
