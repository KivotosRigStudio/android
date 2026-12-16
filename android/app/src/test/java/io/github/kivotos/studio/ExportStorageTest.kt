package io.github.kivotos.studio

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ExportStorageTest {
    private fun withFile(run:(ExportDraft,ByteArray)->Unit){
        val file=Files.createTempFile("test-export", ".zip").toFile()
        val data=ByteArray(130_099){(it xor (it shr 17)).toByte()}
        try{
            file.writeBytes(data)
            run(ExportDraft(file,OutputKind.PNG,"fixture.zip","preview"),data)
        }finally{file.delete()}
    }

    @Test fun exactReadbackRejectsMissingExtraAndChangedBytes()=withFile {draft,expected->
        fun verify(x:ByteArray)=ByteArrayInputStream(x).use(draft::sameBytes)
        assertTrue(verify(expected))
        assertFalse(verify(expected.copyOf(expected.size-1)))
        assertFalse(verify(expected.copyOf(expected.size+1)))
        for(i in listOf(0,65_535,65_536,expected.lastIndex)){
            val changed=expected.clone()
            changed[i]=(changed[i]+1).toByte()
            assertFalse(verify(changed))
        }
    }

    @Test fun goneDraftNeverOpensTheDestination()=withFile {draft,_->
        draft.file.delete()
        assertThrows(Exception::class.java){draft.copyTo{throw AssertionError("write")}}
    }

    @Test fun explicitLocalSaveAcceptsFirstPreviewWithoutAnyPickerAttempt()=withFile {draft,bytes->
        val state=ExportDelivery()
        state.present(draft)
        val token=state.key
        assertFalse(state.downloadsOffered || state.waiting || state.saving)
        val task=checkNotNull(ExportDownloads.accept(state,token))
        assertEquals("保存到本机下载",state.downloadsButtonLabel)
        assertSame(draft,task.source)
        assertFalse(task.systemPicker)
        assertTrue(state.saving)
        assertFalse(state.waiting)
        assertNotEquals(token,state.key)
        assertArrayEquals(bytes,draft.file.readBytes())
    }

    @Test fun localSaveRejectsNoPreviewStaleTokenAndActiveSaves()=withFile {draft,_->
        val state=ExportDelivery()
        val noPreview=state.key
        assertNull(ExportDownloads.accept(state,noPreview))
        state.present(draft)
        val token=state.key
        assertNull(ExportDownloads.accept(state,noPreview))
        assertFalse(state.waiting || state.saving)
        val task=checkNotNull(ExportDownloads.accept(state,token))
        assertNull(ExportDownloads.accept(state,state.key))
        state.finishWrite(task,SAVE_FAILED,false)
        assertSame(draft,state.draft)
        assertFalse(state.waiting || state.saving)
    }

    @Test fun cancelledPickerKeepsPreviewAndAllowsLocalSaveOnTheNewToken()=withFile {draft,_->
        val state=ExportDelivery()
        state.present(draft)
        val token=state.key
        assertSame(draft,state.begin(token))
        assertNull(ExportDownloads.accept(state,token))
        assertTrue(state.waiting)
        assertNull(ExportDocument.accept(state,token,DocumentReply.Cancelled))
        assertFalse(state.downloadsOffered || state.waiting || state.saving)
        assertSame(draft,state.draft)
        assertTrue(draft.available())
        assertNull(ExportDownloads.accept(state,token))
        val task=checkNotNull(ExportDownloads.accept(state,state.key))
        assertSame(draft,task.source)
    }

    @Test fun lostPreviewNeverQueuesLocalSave()=withFile {draft,_->
        val state=ExportDelivery()
        state.present(draft)
        assertTrue(draft.file.delete())
        assertNull(ExportDownloads.accept(state,state.key))
        assertNull(state.draft)
        assertFalse(state.waiting || state.saving)
    }

    @Test fun onlyAFailedCurrentPickChangesTheLocalSaveLabel()=withFile {draft,_->
        val state=ExportDelivery()
        state.present(draft)
        assertEquals("保存到本机下载",state.downloadsButtonLabel)
        val stale=state.key
        state.begin(stale)
        state.resolve(stale,false)
        assertFalse(state.downloadsOffered)
        val current=state.key
        state.begin(current)
        state.rejectPicker(stale,SAF_DENIED)
        assertTrue(state.waiting)
        assertFalse(state.downloadsOffered)
        state.rejectPicker(current,SAF_DENIED)
        assertFalse(state.waiting)
        assertTrue(state.downloadsOffered)
        assertEquals("另存到本机下载",state.downloadsButtonLabel)
        assertSame(draft,state.draft)
        val work=checkNotNull(ExportDownloads.accept(state,state.key))
        assertSame(draft,work.source)
        assertTrue(state.saving)
        assertNull(ExportDownloads.accept(state,state.key))
        state.finishWrite(work,SAVE_FAILED,false)
        assertTrue(state.downloadsOffered)
        assertFalse(state.saving)
        assertSame(draft,state.draft)
    }

    @Test fun firstPendingQueryFailureStillRechecksAndRollsBack(){
        val initial=IllegalStateException("query temporarily unavailable")
        var queries=0;var deletes=0;var writes=0
        val failure=assertThrows(IllegalStateException::class.java){
            withOwnedPendingDownload({
                if(++queries==1)throw initial
                true
            },{deletes++}){
                writes++
                Unit
            }
        }
        assertSame(initial,failure)
        assertEquals(2,queries)
        assertEquals(1,deletes)
        assertEquals(0,writes)
    }

    @Test fun ownershipOrPendingChangeRefusesRollback(){
        data class Row(val owner:String,val name:String,val pending:Int)
        val expected=Row("studio","new-unique.zip",1)
        for(observed in listOf(expected.copy(pending=0),expected.copy(owner="other"),expected.copy(name="old.zip"))){
            var row=expected
            var deletes=0
            val initial=java.io.IOException("write failed")
            val failure=assertThrows(java.io.IOException::class.java){
                withOwnedPendingDownload({row==expected},{deletes++}){
                    row=observed
                    throw initial
                }
            }
            assertSame(initial,failure)
            assertEquals(0,deletes)
        }
    }

    @Test fun committedItemIsNeverRolledBackAndCleanupDoesNotMaskOriginalFailure(){
        val initial=java.io.IOException("write failed")
        val cleanup=IllegalStateException("rollback unavailable")
        val failure=assertThrows(java.io.IOException::class.java){
            withOwnedPendingDownload({true},{throw cleanup}){throw initial}
        }
        assertSame(initial,failure)
        assertEquals(listOf(cleanup),failure.suppressed.toList())

        var deletes=0
        val later=java.io.IOException("readback failed after commit")
        val afterCommit=assertThrows(java.io.IOException::class.java){
            withOwnedPendingDownload({true},{deletes++}){markPublished->
                markPublished()
                throw later
            }
        }
        assertSame(later,afterCommit)
        assertEquals(0,deletes)
    }

    @Test fun filenameNeverTreatsDisplayTextAsAPathOrPermission() {
        val id=UUID.fromString("12345678-1234-5678-9abc-123456781234")
        val hostile="../../创作/界面\\表情\u0000.gif"
        for(k in OutputKind.entries){
            val name=downloadName(hostile,k,id)
            assertTrue(name.endsWith("-$id.${k.suffix}"))
            assertTrue(name.length<=90)
            assertFalse(name.contains('/'))
            assertFalse(name.contains('\\'))
            assertFalse(name.contains('\u0000'))
        }
        assertEquals("Kivotos-$id.mp4",downloadName("...",OutputKind.MP4,id))
    }
}
