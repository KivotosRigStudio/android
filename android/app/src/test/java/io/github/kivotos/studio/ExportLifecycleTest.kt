package io.github.kivotos.studio

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** No sleeps, Android framework, player, provider or real files. */
class ExportLifecycleTest {
    private val second=1_000_000_000L
    private class Clock {
        val ns=AtomicLong(0)
        val sampled=AtomicReference(CountDownLatch(1))
        val gate=UnityCaptureGate {
            val at=ns.get()
            if(Thread.currentThread().name=="capture-test")sampled.get().countDown()
            at
        }
        fun waitForSample(){assertTrue(sampled.get().await(3,TimeUnit.SECONDS))}
    }

    private fun <T> worker(action:()->T,assertions:(Thread,FutureTask<T>)->Unit) {
        val task=FutureTask<T>{action()}
        val thread=Thread(task,"capture-test")
        thread.start()
        try{assertions(thread,task)}
        finally{thread.interrupt();thread.join(3_000);assertFalse(thread.isAlive)}
    }

    @Test fun failureClosesQueuedTransportAndSurvivesRebindUntilANewLaunch() {
        val playback=UnityPlaybackGate()
        val queued={current:UnityPlaybackGate?->playback.accepts(current)}
        assertTrue(queued(playback))
        worker({playback.reject("first failed pose")}){_,task->assertTrue(task.get(3,TimeUnit.SECONDS))}
        repeat(4){
            assertFalse(queued(playback))
            assertFalse(playback.reject("late callback"))
        }
        assertEquals("first failed pose",playback.failure)
        assertFalse(queued(null))
        val fresh=UnityPlaybackGate()
        assertFalse(queued(fresh))
        assertTrue(fresh.accepts(fresh))
    }

    @Test fun failureBeforePostedUiCancelDiscardsDeferredPublicationExactlyOnce() {
        val playback=UnityPlaybackGate()
        val capture=UnityCaptureGate()
        val events=mutableListOf<String>()
        capture.foreground(false)
        capture.publish {events+=if(playback.accepts(playback))"shown" else "deleted"}
        worker({playback.reject("late pose")}){_,task->assertTrue(task.get(3,TimeUnit.SECONDS))}
        capture.foreground(true) // onResume can flush before the posted status handler arrives
        repeat(3){capture.flush()}
        assertEquals(listOf("deleted"),events)
        val fresh=UnityPlaybackGate()
        capture.publish {if(fresh.accepts(fresh))events+="next preview"}
        assertEquals(listOf("deleted","next preview"),events)
    }

    @Test fun longPauseDoesNotExpireAHealthyFrame() {
        val c=Clock()
        val frame=CompletableFuture<Int>()
        worker({c.gate.frame(frame)}){_,task->
            c.waitForSample()
            c.ns.addAndGet(29*second)
            c.gate.foreground(false)
            c.ns.addAndGet(10*60*second)
            c.gate.foreground(false)
            c.sampled.set(CountDownLatch(1))
            c.gate.foreground(true)
            c.waitForSample()
            frame.complete(42)
            assertEquals(42,task.get(3,TimeUnit.SECONDS))
        }
    }

    @Test fun repeatedlyLeavingDoesNotResetWatchdog() {
        val c=Clock()
        val frame=CompletableFuture<Int>()
        worker({c.gate.frame(frame)}){_,task->
            repeat(3){
                c.waitForSample()
                c.ns.addAndGet(10*second)
                c.gate.foreground(true)
                c.gate.foreground(false)
                c.ns.addAndGet(7*60*second)
                c.sampled.set(CountDownLatch(1))
                c.gate.foreground(true)
            }
            val error=assertThrows(ExecutionException::class.java){task.get(3,TimeUnit.SECONDS)}
            assertTrue(error.cause is TimeoutException)
        }
    }

    @Test fun preemptedWorkerDoesNotPostAnotherFrame() {
        val gate=UnityCaptureGate()
        gate.foreground(false)
        val reached=CountDownLatch(1)
        worker({reached.countDown();gate.beforeFrame();error("dispatched a hidden capture")}){thread,task->
            assertTrue(reached.await(3,TimeUnit.SECONDS))
            thread.interrupt()
            val error=assertThrows(ExecutionException::class.java){task.get(3,TimeUnit.SECONDS)}
            assertTrue(error.cause is InterruptedException)
        }
    }

    @Test fun cancelWhileWaitingAndLateUnityCompletion() {
        val c=Clock()
        val frame=CompletableFuture<Int>()
        worker({c.gate.frame(frame)}){thread,task->
            c.waitForSample()
            c.gate.foreground(false)
            frame.complete(42)
            thread.interrupt()
            val error=assertThrows(ExecutionException::class.java){task.get(3,TimeUnit.SECONDS)}
            assertTrue(error.cause is InterruptedException)
        }
        c.gate.foreground(true)
        assertEquals(43,c.gate.frame(CompletableFuture.completedFuture(43)))
    }

    @Test fun responseFailureIsNotMaskedAsTimeout() {
        val gate=UnityCaptureGate()
        val frame=CompletableFuture<Int>()
        val error=IllegalStateException("failed to render")
        frame.completeExceptionally(error)
        assertSame(error,assertThrows(ExecutionException::class.java){gate.frame(frame)}.cause)
    }

    @Test fun completingWhileAwayPublishesOnlyOnceOnReturn() {
        val gate=UnityCaptureGate()
        var shown=0
        gate.foreground(false)
        gate.publish{shown++}
        assertEquals(0,shown)
        repeat(3){gate.foreground(true)}
        assertEquals(1,shown)
        gate.publish{shown++}
        assertEquals(2,shown)
    }

    @Test fun cancellingDeferredPreviewDisposesOnceAndAllowsNextExport() {
        val gate=UnityCaptureGate()
        val events=mutableListOf<String>()
        var cancelled=false
        gate.foreground(false)
        gate.publish{events+=if(cancelled)"deleted" else "shown"}
        cancelled=true
        repeat(2){gate.flush()}
        gate.foreground(true)
        gate.publish{events+="new"}
        assertEquals(listOf("deleted","new"),events)
    }

    @Test fun lateDecodeWhileHiddenDoesNotAutoplay() {
        val p=PreviewPlayback(PreviewBookmark())
        assertNull(p.visibility(false,null,0))
        assertEquals(PreviewStep(false),p.prepared(false))
        assertNull(p.visibility(false,null,0))
        assertEquals(PreviewStep(true),p.visibility(true,null,0))
        assertNull(p.visibility(true,null,0))
        p.release()
        assertNull(p.visibility(true,null,0))
    }

    @Test fun canceledChooserRestoresPlaybackPositionOnNewSurface() {
        val p=PreviewPlayback(PreviewBookmark())
        assertEquals(PreviewStep(true),p.prepared(true))
        assertEquals(PreviewStep(false),p.visibility(false,true,1530))
        assertNull(p.visibility(false,false,0))
        assertEquals(PreviewStep(false),p.prepared(false))
        assertEquals(PreviewStep(true,1530),p.visibility(true,null,0))
    }

    @Test fun manualPauseAndDraftPositionSurviveViewReplacement() {
        val bookmark=PreviewBookmark()
        val first=PreviewPlayback(bookmark)
        first.prepared(true)
        first.visibility(false,false,912)
        first.release()
        val next=PreviewPlayback(bookmark)
        assertEquals(PreviewStep(false,912),next.prepared(true))
        next.visibility(false,null,0)
        assertEquals(PreviewStep(false,912),next.visibility(true,null,0))
        assertEquals(PreviewStep(true),PreviewPlayback(PreviewBookmark()).prepared(true))
    }

    @Test fun togglingPreviewWhilePlayingIgnoresGoneSurfaceAndNegativeSeek() {
        val p=PreviewPlayback(PreviewBookmark())
        p.prepared(true)
        p.visibility(false,true,224)
        p.visibility(true,null,0)
        p.visibility(false,null,0)
        assertEquals(PreviewStep(true,224),p.visibility(true,null,0))
        p.visibility(false,true,-1)
        assertEquals(PreviewStep(true),p.visibility(true,null,0))
    }
}
