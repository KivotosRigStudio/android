package io.github.kivotos.studio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ExportDeliveryTest {
    private fun draft(block:(ExportDraft)->Unit) {
        val file=File.createTempFile("studio-test-",".gif")
        try{
            file.writeBytes(byteArrayOf(11,42,13))
            block(ExportDraft(file,OutputKind.GIF,"actor_driver.gif","summary"))
        }finally{file.delete()}
    }

    @Test fun pickerCancelRetainsFileAndRetryGetsANewKey()=draft {source->
        val state=ExportDelivery()
        state.present(source)
        val first=state.key
        assertSame(source,state.begin(first))
        assertTrue(state.waiting)
        assertNull(state.begin(first))
        assertNull(state.resolve(first,false))
        assertFalse(state.waiting)
        assertSame(source,state.draft)
        assertTrue(source.available())
        val retry=state.key
        assertNotEquals(first,retry)
        assertSame(source,state.begin(retry))
        assertNull(state.resolve(first,true))
        assertTrue(state.waiting)
        assertSame(source,state.resolve(retry,true))
        assertTrue(state.saving)
        assertNull(state.resolve(retry,true))
        assertNull(state.begin(state.key))
        state.finish(source,"已保存")
        assertFalse(state.saving)
        assertEquals("已保存",state.message)
        state.discard()
        assertFalse(source.file.exists())
    }

    @Test fun pickerLaunchFailureSurvivesRetry()=draft {source->
        val state=ExportDelivery()
        state.present(source)
        val token=state.key
        state.begin(token)
        state.resolve(token,false,"No provider")
        assertEquals("No provider",state.message)
        assertSame(source,state.begin(state.key))
        assertEquals("",state.message)
    }

    @Test fun documentWriteFailureRetainsPreviewAndSuccessfulRetryCopiesEveryByte()=draft {source->
        val state=ExportDelivery()
        state.present(source)
        state.begin(state.key)
        val first=checkNotNull(state.resolve(state.key,true))
        assertThrows(IOException::class.java){
            first.copyTo {object:OutputStream(){override fun write(b:Int){throw IOException("disk full")}}}
        }
        state.finish(first,"保存失败")
        assertTrue(source.available())
        val bytes=ByteArrayOutputStream()
        state.begin(state.key)
        val second=checkNotNull(state.resolve(state.key,true))
        second.copyTo {bytes}
        assertArrayEquals(source.file.readBytes(),bytes.toByteArray())
        state.finish(second,"已保存")
        assertEquals("已保存",state.message)
    }

    @Test fun staleSceneCannotRedirectOldUriToANewFile()=draft {old->draft {next->
        val state=ExportDelivery()
        state.present(old)
        val a=state.key
        state.begin(a)
        state.discard()
        assertFalse(old.file.exists())
        state.present(next)
        val b=state.key
        state.begin(b)
        assertNull(state.resolve(a,true))
        assertTrue(state.waiting)
        assertSame(next,state.resolve(b,true))
        state.finish(old,"stale")
        assertTrue(state.saving)
        assertEquals("",state.message)
        state.finish(next,"current")
        assertEquals("current",state.message)
    }}

    @Test fun activeWriteFinishesBeforeDiscardDeletesSource()=draft {source->
        val state=ExportDelivery()
        state.present(source)
        state.begin(state.key)
        val item=checkNotNull(state.resolve(state.key,true))
        state.discard()
        assertTrue(item.available())
        assertNull(state.draft)
        val bytes=ByteArrayOutputStream()
        item.copyTo {bytes}
        state.finish(item,"已保存")
        assertEquals(3,bytes.size())
        assertFalse(state.saving)
        assertEquals("",state.message)
        assertFalse(source.file.exists())
    }

    @Test fun missingFileWhilePickingRefusesDestinationAndAllowsReExport()=draft {source->
        val state=ExportDelivery()
        state.present(source)
        state.begin(state.key)
        assertTrue(source.file.delete())
        assertNull(state.resolve(state.key,true))
        assertNull(state.draft)
        assertFalse(state.saving || state.waiting)
        assertEquals("导出失败",state.message)
    }

    @Test fun shrunkenSourceDoesNotTruncateDestination()=draft {source->
        source.file.writeBytes(byteArrayOf(1))
        var opens=0
        assertThrows(IllegalStateException::class.java){source.copyTo {opens++;ByteArrayOutputStream()}}
        assertEquals(0,opens)
    }

    @Test fun firstTurnCancellationCannotBypassWorkerCleanup() {
        val scope=CoroutineScope(Dispatchers.Unconfined+Job())
        var entered=false
        var finished=false
        val job=scope.startExportWorker {
            try{entered=true;awaitCancellation()}finally{finished=true}
        }
        assertTrue(entered)
        assertFalse(finished)
        runBlocking {checkNotNull(job).cancelAndJoin()}
        assertTrue(finished)
        assertNull(scope.startExportWorker { })
        scope.cancel()
    }

    @Test fun reattachingSameSceneKeepsPendingButChangingCastDiscardsIt()=draft {source->
        val session=ExportSession()
        val scene=ExportScene(null,emptyList(),emptyList())
        session.bind(scene)
        session.delivery.present(source)
        val token=session.delivery.key
        session.delivery.begin(token)
        session.bind(scene.copy())
        assertTrue(session.delivery.waiting)
        assertEquals(token,session.delivery.key)
        session.bind(scene.copy(cast=listOf(null)))
        assertFalse(session.delivery.waiting)
        assertNull(session.delivery.resolve(token,true))
        assertFalse(source.file.exists())
        assertTrue(session.available)
    }

    @Test fun strandedPickerCanBeDismissedWithoutLosingTheResult()=draft {source->
        val session=ExportSession()
        session.delivery.present(source)
        val token=session.delivery.key
        session.delivery.begin(token)
        session.dismiss()
        assertFalse(session.delivery.waiting)
        assertSame(source,session.delivery.draft)
        assertNull(session.delivery.resolve(token,true))
        session.dismiss()
        assertNull(session.delivery.draft)
        assertFalse(source.file.exists())
    }

    @Test fun unityIgnoresForeignDuplicateAndOldSceneCallbacks(){
        val requests=UnitySaveRequests()
        assertFalse(requests.consume(-1))
        val first=requests.begin()
        assertTrue(first in 0x6800..0x77ff)
        assertThrows(IllegalStateException::class.java){requests.begin()}
        assertFalse(requests.consume(6087))
        assertFalse(requests.consume(0x10000+first))
        assertTrue(requests.pending)
        requests.clear()
        val next=requests.begin()
        assertNotEquals(first,next)
        assertFalse(requests.consume(first))
        assertTrue(requests.consume(next))
        assertFalse(requests.consume(next))
        val other=UnitySaveRequests()
        assertNotEquals(next,other.begin())
        assertFalse(other.consume(next))
    }
}
