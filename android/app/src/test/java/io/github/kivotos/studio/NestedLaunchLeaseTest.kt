package io.github.kivotos.studio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NestedLaunchLeaseTest {
    private data class Catalog(val key:String)
    private class Case {
        val one=Catalog("cn/73")
        val lease=NestedLaunchLease<Catalog>()
        val scan=lease.beginScanReplacement(one).current
        val released=mutableListOf<String>()
        fun prepare()=requireNotNull(lease.beginRequest(scan,one))
        fun open(label:String)=requireNotNull(lease.open(prepare(),one){released+=label})
    }

    @Test fun preparationAndCancellationDoNotRetireTheCurrentOwner() {
        val c=Case()
        val playing=c.open("visible").handle
        val oldDraft=c.prepare()
        val newDraft=c.prepare()
        assertFalse(c.lease.acceptsPending(oldDraft,c.one))
        assertNull(c.lease.open(oldDraft,c.one){error("rejected input must stay caller-owned")})
        assertFalse(c.lease.cancelPending(oldDraft))
        assertTrue(c.lease.cancelPending(newDraft))
        assertFalse(c.lease.cancelPending(newDraft))
        assertTrue(c.lease.isCurrent(playing,c.one))
        assertFalse(playing.isRetired)
        assertFalse(playing.releaseRetired())
        assertTrue(c.released.isEmpty())
    }

    @Test fun successfulOpenReturnsTheExactOldOwnerAndNeverCleansTheNewOwner() {
        val c=Case()
        val old=c.open("old").handle
        val next=c.open("next")
        assertSame(old,next.retired)
        assertNotSame(old,next.handle)
        assertTrue(old.isRetired)
        assertFalse(old == next.handle)
        assertTrue(c.lease.isCurrent(next.handle,c.one))
        assertTrue(c.released.isEmpty())
        assertTrue(requireNotNull(next.retired).releaseRetired())
        assertFalse(old.releaseRetired())
        assertFalse(next.handle.releaseRetired())
        assertEquals(listOf("old"),c.released)
    }

    @Test fun oldCallbackCannotCloseTheNewSessionEvenWithIdenticalCatalogAndScan() {
        val c=Case()
        val old=c.open("old").handle
        val next=c.open("new").handle
        assertSame(old.request.scan,next.request.scan)
        assertNull(c.lease.finish(old))
        assertTrue(c.lease.isCurrent(next,c.one))
        assertTrue(old.releaseRetired()) // old caller can still clean its own resources
        assertEquals(listOf("old"),c.released)
        assertSame(next,c.lease.finish(next))
        assertNull(c.lease.finish(next))
        assertTrue(next.releaseRetired())
        assertEquals(listOf("old","new"),c.released)
    }

    @Test fun realScanChangeWithSameCatalogObjectRevokesOldRequestsAndActiveOwner() {
        val c=Case()
        val owner=c.open("old").handle
        val queued=c.prepare()
        val update=c.lease.beginScanReplacement(c.one)
        assertNotSame(c.scan,update.current)
        assertSame(owner,update.retired)
        assertNull(c.lease.beginRequest(c.scan,c.one))
        assertNull(c.lease.open(queued,c.one){error("stale scan")})
        assertNull(c.lease.invalidateScan(c.scan))
        val current=requireNotNull(c.lease.beginRequest(update.current,c.one))
        val opened=requireNotNull(c.lease.open(current,c.one){c.released+="new"})
        assertTrue(c.lease.isCurrent(opened.handle,c.one))
        assertTrue(owner.releaseRetired())
        assertEquals(listOf("old"),c.released)
    }

    @Test fun equalButDistinctCatalogCannotPrepareOrCommit() {
        val c=Case()
        val lookalike=c.one.copy()
        assertEquals(c.one,lookalike)
        assertNotSame(c.one,lookalike)
        assertNull(c.lease.beginRequest(c.scan,lookalike))
        val valid=c.prepare()
        assertFalse(c.lease.acceptsPending(valid,lookalike))
        assertNull(c.lease.open(valid,lookalike){error("wrong catalog")})
        assertTrue(c.lease.acceptsPending(valid,c.one))
        assertNull(c.lease.open(NestedLaunchLease.Request(c.scan),c.one){error("fake request")})
        assertNotNull(c.lease.open(valid,c.one){})
        assertNull(c.lease.open(valid,c.one){error("already consumed")})
    }

    @Test fun invalidationDetachesOnlyTheMatchingScanAndIsTerminal() {
        val c=Case()
        val current=c.open("original").handle
        val pending=c.prepare()
        val effect=requireNotNull(c.lease.invalidateScan(c.scan))
        assertSame(current,effect.retired)
        assertNull(c.lease.invalidateScan(c.scan))
        assertNull(c.lease.open(pending,c.one){error("invalidated")})
        assertNull(c.lease.finish(current))
        assertTrue(current.releaseRetired())
        assertEquals(listOf("original"),c.released)
        val fresh=c.lease.beginScanReplacement(c.one).current
        assertNotNull(c.lease.beginRequest(fresh,c.one))
    }

    @Test fun failedCloseIsTerminalAndDoesNotAffectTheOtherOwner() {
        val c=Case()
        var tries=0
        val a=requireNotNull(c.lease.open(c.prepare(),c.one){
            tries++
            throw IllegalStateException("only the local close failed")
        }).handle
        val b=c.open("next").handle
        assertThrows(IllegalStateException::class.java){a.releaseRetired()}
        assertFalse(a.releaseRetired())
        assertEquals(1,tries)
        assertTrue(c.lease.isCurrent(b,c.one))
        assertTrue(c.released.isEmpty())
    }

    @Test fun concurrentCleanupHasOneWinnerAndDoesNotRunUnderTheLeaseLock() {
        val c=Case()
        val entered=CountDownLatch(1)
        val exit=CountDownLatch(1)
        val count=AtomicInteger()
        val old=requireNotNull(c.lease.open(c.prepare(),c.one){
            count.incrementAndGet()
            entered.countDown()
            check(exit.await(3,TimeUnit.SECONDS))
        }).handle
        val next=c.open("new").handle
        val pool=Executors.newFixedThreadPool(2)
        try {
            val winner=pool.submit<Boolean>{old.releaseRetired()}
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            val concurrent=pool.submit<Boolean>{
                c.lease.isCurrent(next,c.one) && !old.releaseRetired()
            }
            assertTrue(concurrent.get(3,TimeUnit.SECONDS))
            exit.countDown()
            assertTrue(winner.get(3,TimeUnit.SECONDS))
            assertEquals(1,count.get())
        } finally {
            exit.countDown()
            pool.shutdownNow()
        }
    }
}
