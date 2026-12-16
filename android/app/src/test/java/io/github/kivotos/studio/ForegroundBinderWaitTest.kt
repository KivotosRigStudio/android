package io.github.kivotos.studio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ForegroundBinderWaitTest {
    @Test fun cancelledScanKeepsItsPredecessorUntilCleanupEvenBeforeDispatch()=runBlocking {
        for(alreadyWaiting in listOf(false,true)){
            val closing=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            val events=mutableListOf<String>()
            val first=launch(start=CoroutineStart.UNDISPATCHED){
                try { awaitCancellation() }
                finally {withContext(NonCancellable){
                    closing.complete(Unit)
                    release.await()
                    events+="closed"
                }}
            }
            first.cancel()
            closing.await()
            try {
                val second=launchForegroundScan(first){events+="cancelled"}
                if(alreadyWaiting)yield()
                second.cancel()
                val third=launchForegroundScan(second){events+="scan"}
                val manual=launch {second.join();events+="manual"}
                repeat(4){yield()}
                assertTrue("waiting=$alreadyWaiting · $events",events.isEmpty())
                assertFalse(second.isCompleted)
                release.complete(Unit)
                third.join()
                manual.join()
                assertTrue(second.isCancelled)
                assertEquals("closed",events.first())
                assertEquals(listOf("manual","scan"),events.drop(1).sorted())
            }finally{release.complete(Unit)}
        }
    }

    @Test fun scanBodyItselfRemainsCancellable()=runBlocking {
        val entered=CompletableDeferred<Unit>()
        val scan=launchForegroundScan(null){entered.complete(Unit);awaitCancellation()}
        entered.await()
        scan.cancelAndJoin()
        assertTrue(scan.isCancelled)
    }

    private class BinderSignal {
        var live=false
        var probes=0
        var subscriptions=0
        var removals=0
        var onSubscribe:(()->Unit)?=null
        private var callback:(()->Unit)?=null

        fun ping():Boolean {
            probes++
            return live
        }
        fun listen(handler:()->Unit):()->Unit {
            check(callback==null)
            callback=handler
            subscriptions++
            onSubscribe?.invoke()
            return {
                check(callback===handler)
                callback=null
                removals++
            }
        }
        fun registered()=checkNotNull(callback)
        suspend fun awaitReady(graceMillis:Long=2_000L)=
            waitForForegroundBinder(::ping,::listen,graceMillis)
    }

    @Test fun alreadyLiveDoesNotSubscribe()=runBlocking {
        val binder=BinderSignal().also{it.live=true}
        assertTrue(binder.awaitReady())
        assertEquals(1,binder.probes)
        assertEquals(0,binder.subscriptions)
    }

    @Test fun lateSignalWakesTheSameWaitAndRemovesListener()=runBlocking {
        val binder=BinderSignal()
        val result=async(start=CoroutineStart.UNDISPATCHED){binder.awaitReady()}
        assertFalse(result.isCompleted)
        binder.live=true
        binder.registered().invoke()
        assertTrue(result.await())
        assertEquals(1,binder.subscriptions)
        assertEquals(1,binder.removals)
    }

    @Test fun registrationRaceDoesNotNeedAnEvent()=runBlocking {
        val binder=BinderSignal()
        binder.onSubscribe={binder.live=true}
        assertTrue(binder.awaitReady())
        assertEquals(3,binder.probes)
        assertEquals(1,binder.removals)
    }

    @Test fun noSignalFinishesWithOneSubscriptionAndNoLiveBinder()=runBlocking {
        val binder=BinderSignal()
        assertFalse(binder.awaitReady(2L))
        assertEquals(3,binder.probes)
        assertEquals(1,binder.subscriptions)
        assertEquals(1,binder.removals)
    }

    @Test fun signalDoesNotAuthorizeADeadBinder()=runBlocking {
        val binder=BinderSignal()
        binder.onSubscribe={binder.registered().invoke()}
        assertFalse(binder.awaitReady())
        assertEquals(1,binder.removals)
    }

    @Test fun cancelledCallbackCannotWakeTheNextForegroundWait()=runBlocking {
        val binder=BinderSignal()
        val old=async(start=CoroutineStart.UNDISPATCHED){binder.awaitReady()}
        val queued=binder.registered()
        old.cancelAndJoin()
        assertTrue(old.isCancelled)
        assertEquals(1,binder.removals)

        val next=async(start=CoroutineStart.UNDISPATCHED){binder.awaitReady()}
        binder.live=true
        queued()
        yield()
        assertFalse(next.isCompleted)
        binder.registered().invoke()
        assertTrue(next.await())
        assertEquals(2,binder.subscriptions)
        assertEquals(2,binder.removals)
    }
}
