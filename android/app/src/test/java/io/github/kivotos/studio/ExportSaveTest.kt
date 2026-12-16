package io.github.kivotos.studio

import android.content.Context
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ExportSaveTest {
    private class Sink(override val source:ExportDraft,override val destination:String):ExportWrite {
        override val systemPicker=true
        override fun write(context:Context,save:ExportSave):String=error("Use synthetic provider")
    }

    private fun fixture(run:(ExportDelivery,ExportDraft)->Unit){
        val file=File.createTempFile("save-cancel-",".gif")
        try{
            file.writeBytes(byteArrayOf(1,2,3))
            val draft=ExportDraft(file,OutputKind.GIF,"test.gif","test")
            val state=ExportDelivery()
            state.present(draft)
            run(state,draft)
        }finally{file.delete()}
    }

    private fun ExportDelivery.pick(name:String):ExportWrite {
        begin(key)
        return Sink(checkNotNull(resolve(key,true)),name)
    }

    @Test fun blockedWriteCannotOverwriteRetryOrReopenSameDestination()=fixture {state,draft->
        val pending=LinkedBlockingQueue<()->Unit>()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val oldCallbacks=mutableListOf<String>()
        try{
            state.startWrite(state.pick("slow"),{pending.add(it)},{
                entered.countDown()
                // Simulate a provider that ignores interrupts and returns success late.
                while(true)try{release.await();break}catch(_:InterruptedException){}
                "late"
            }){message,_->oldCallbacks+=message}
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            state.cancelWrite()
            assertEquals(SAVE_STOPPED,state.message)
            assertTrue(state.downloadsOffered && !state.saving && draft.available())
            state.startWrite(state.pick("slow"),{pending.add(it)},{error("overlap")})
            assertEquals(SAVE_BUSY,state.message)
            state.startWrite(state.pick("alternate"),{pending.add(it)},{"retry complete"})
            checkNotNull(pending.poll(3,TimeUnit.SECONDS)).invoke()
            assertEquals("retry complete",state.message)
            assertFalse(state.saving)
            state.discard()
            assertTrue(draft.available()) // old worker still owns the file
            release.countDown()
            checkNotNull(pending.poll(3,TimeUnit.SECONDS)).invoke()
            assertFalse(draft.available())
            assertEquals(listOf(SAVE_STOPPED),oldCallbacks)
            assertEquals("",state.message)
        }finally{release.countDown()}
    }

    @Test fun providerThatClearsInterruptCannotContinueIntoNextChunk()=fixture {state,draft->
        val pending=LinkedBlockingQueue<()->Unit>()
        val entered=CountDownLatch(1)
        val finish=CountDownLatch(1)
        val continued=CountDownLatch(1)
        try{
            state.startWrite(state.pick("readback"),{pending.add(it)},{
                entered.countDown()
                while(true)try{finish.await();break}catch(_:InterruptedException){}
                Thread.interrupted()
                exportCheckpoint()
                continued.countDown()
                "failure"
            })
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            state.cancelWrite()
            finish.countDown()
            checkNotNull(pending.poll(3,TimeUnit.SECONDS)).invoke()
            assertEquals(1L,continued.count)
            assertSame(draft,state.draft)
            assertEquals(SAVE_STOPPED,state.message)
        }finally{finish.countDown()}
    }
}
