package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

/** Pure clock and ownership transitions. No services, files, renderers or player required. */
class VideoExportPolicyTest {
    private fun grid(kind:OutputKind,seconds:Float=.501f)=
        SampleGrid(ExportOptions(kind,256,144,24,0f,seconds,1f,0))

    @Test fun videoReturnsAfterFinalCopyNotAfterMuxer(){
        for(kind in listOf(OutputKind.MP4,OutputKind.WEBM))for(seconds in listOf(.01f,.501f,4f)){
            val grid=grid(kind,seconds)
            var calls=0
            val capture=CaptureReturn(grid){calls++}
            for(i in 0 until grid.count){
                assertEquals(0,calls)
                capture.copied(i)
            }
            assertEquals(1,calls)
            capture.finish()
            assertEquals(1,calls)
        }
    }
    @Test fun balancedGifStillOwnsItsPaletteAndOutputPass(){
        for(kind in listOf(OutputKind.GIF,OutputKind.PNG)){
            val grid=grid(kind)
            var calls=0
            val capture=CaptureReturn(grid){calls++}
            repeat(if(kind==OutputKind.GIF)2 else 1){
                repeat(grid.count,capture::copied)
                assertEquals(0,calls)
            }
            capture.finish()
            assertEquals(1,calls)
        }
    }
    @Test fun abandonedAndFailingHandoffsDoNotDoubleDispatch(){
        val grid=grid(OutputKind.MP4)
        var calls=0
        val abandoned=CaptureReturn(grid){calls++}
        abandoned.copied(0)
        repeat(2){abandoned.finish()}
        assertEquals(1,calls)
        val failed=CaptureReturn(grid){calls++;error("player unavailable")}
        assertThrows(IllegalStateException::class.java){failed.copied(grid.count-1)}
        failed.finish()
        assertEquals(2,calls)
    }
    @Test fun waitingNoticeTracksActualProgressNotTheEntireMovie(){
        var ns=0L
        val notice=VideoDelay(0){ns}
        repeat(100){
            ns+=19_999_999_999L
            assertNull(notice.notice(it,false))
        }
        ns+=20_000_000_000L
        assertEquals("导出长时间没有进度，可尝试取消",notice.notice(99,false))
        assertNull(notice.notice(100,false))
        assertEquals("已请求取消，正在等待编码器退出",notice.notice(100,true))
        assertEquals("已请求取消，正在等待编码器退出",notice.notice(101,true))
    }
    @Test fun backgroundDoesNotCountAgainstNewForegroundWindow(){
        var ns=0L
        val previous=VideoDelay(4){ns}
        ns+=19_000_000_000L
        assertNull(previous.notice(4,false))
        ns+=3_600_000_000_000L
        val resumed=VideoDelay(4){ns}
        assertNull(resumed.notice(4,false))
        ns+=20_000_000_000L
        assertNotNull(resumed.notice(4,false))
    }
    @Test fun lateMuxPacketsExtendTheDeadlineAndReportTheActualStage(){
        var ns=0L
        val timer=VideoDelay(25){ns}
        ns=29_900_000_000L
        assertNull(timer.notice(25,false,1))
        ns+=20_000_000_000L
        assertNotNull(timer.notice(25,false,1))
        assertFalse(timer.timedOut())
        ns+=10_000_000_000L
        assertTrue(timer.timedOut())
        checkNotNull(ExportRun.claim()).use {job->
            job.media.phase="MUX_STOP"
            assertTrue(job.timeoutMessage().startsWith("封装"))
            job.media.phase="SWAP"
            assertTrue(job.timeoutMessage().startsWith("渲染"))
            job.media.phase="SIGNAL_EOS"
            assertTrue(job.timeoutMessage().startsWith("编码"))
        }
    }

    @Test fun stuckNativeCallKeepsItsOwnSlotAndNeverPublishesAfterRetry(){
        val blocked=checkNotNull(ExportRun.claim())
        val entered=java.util.concurrent.CountDownLatch(1)
        val finish=java.util.concurrent.CountDownLatch(1)
        var published=false
        val worker=kotlin.concurrent.thread(isDaemon=true){
            blocked.use {
                try{
                    blocked.stop.run {
                        entered.countDown()
                        while(true)try{finish.await();break}catch(_:InterruptedException){}
                        Thread.interrupted() // a vendor call can swallow cancellation
                        exportCheckpoint()
                        published=true
                    }
                }catch(_:InterruptedException){}
            }
        }
        try{
            assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS))
            blocked.stop.cancel()
            worker.interrupt()
            checkNotNull(ExportRun.claim()).use {retry->
                assertNull(ExportRun.claim())
                retry.stop.run {exportCheckpoint()}
                assertTrue(worker.isAlive)
            }
        }finally{finish.countDown();worker.join(3000)}
        assertFalse(worker.isAlive)
        assertFalse(published)
        checkNotNull(ExportRun.claim()).use {checkNotNull(ExportRun.claim()).close()}
    }

    @Test fun missingServiceIsRecoverableButCancellationIsPreserved(){
        val missing=UnsatisfiedLinkError("unavailable")
        val failure=assertThrows(VideoServiceMissing::class.java){videoService<Unit>{throw missing}}
        assertSame(missing,failure.cause)
        assertEquals("设备编码器不可用",failure.message)
        val stop=InterruptedException()
        assertSame(stop,assertThrows(InterruptedException::class.java){videoService<Unit>{throw stop}})
    }
}
