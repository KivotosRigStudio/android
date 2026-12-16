package io.github.kivotos.studio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ExportDocumentTest {
    private fun drafts(block:(File,(String,OutputKind)->ExportDraft)->Unit){
        val root=Files.createTempDirectory("studio-cache-test").toFile()
        try{
            block(root){name,kind->
                val file=File(root,"$name.${kind.suffix}")
                file.writeBytes(byteArrayOf(1,2,3))
                ExportDraft(file,kind,file.name,name)
            }
        }finally{root.deleteRecursively()}
    }

    private fun saved(state:ExportDelivery,source:ExportDraft){
        state.present(source)
        state.begin(state.key)
        assertSame(source,state.resolve(state.key,true))
        state.finish(source,"ok")
        state.keepSavedPreview(source)
    }

    @Test fun contentResultsAllowLocalVendorsWithoutAnAuthorityList(){
        assertTrue(contentDocumentParts("content","com.oem.storage.documents","/document/primary:Download/file.mp4"))
        assertTrue(contentDocumentParts("content","local.archive","/id"))
        assertTrue(contentDocumentParts("content","com.my.documents","/tree/vol:assets"))
    }

    @Test fun malformedAndNonContentResultsAreRejected(){
        for(scheme in listOf(null,"","file","http","https","android.resource","ftp","data","intent"))
            assertFalse(contentDocumentParts(scheme,"provider","/document/id"))
        for(authority in listOf(null,""," "))assertFalse(contentDocumentParts("content",authority,"/doc"))
        for(path in listOf(null,"","/","//","/ ","opaque"))assertFalse(contentDocumentParts("content","provider",path))
    }

    @Test fun previewNeverUsesNetworkOrProvider()=drafts {root,create->
        val file=create("preview",OutputKind.GIF).file
        assertEquals(file.canonicalFile,previewCacheFile(root,"file",null,file.path))
        for(scheme in listOf("content","http","https","android.resource",null))
            assertNull(previewCacheFile(root,scheme,"example.invalid",file.path))
        assertNull(previewCacheFile(root,"file","remote",file.path))
        assertNull(previewCacheFile(root,"file",null,"relative.gif"))
        file.writeBytes(byteArrayOf())
        assertNull(previewCacheFile(root,"file",null,file.path))
    }

    @Test fun previewRequiresCanonicalCacheContainment()=drafts {root,create->
        val cache=File(root,"cache").apply{check(mkdir())}
        val outside=create("other",OutputKind.MP4).file
        val nested=File(cache,"nested").apply{check(mkdir())}
        val inside=File(nested,"clip.mp4").apply{writeBytes(byteArrayOf(1))}
        assertEquals(inside.canonicalFile,previewCacheFile(cache,"file","",inside.path))
        assertNull(previewCacheFile(cache,"file",null,outside.path))
        assertNull(previewCacheFile(cache,"file",null,File(cache,"../other.mp4").path))
        assertNull(previewCacheFile(cache,"file",null,nested.path))
    }

    @Test fun savedCopySurvivesDismissButExpiresOnReplacementAndSceneReset()=drafts {_,create->
        val state=ExportDelivery()
        val first=create("one",OutputKind.GIF)
        saved(state,first)
        state.discard()
        assertTrue(first.available())
        val retry=create("cancel",OutputKind.GIF)
        state.present(retry)
        state.discard()
        assertFalse(retry.available())
        assertTrue(first.available())
        val next=create("two",OutputKind.MP4)
        saved(state,next)
        assertFalse(first.available())
        assertTrue(next.available())
        assertNull(state.draft)
        repeat(2){state.clearSavedPreview()}
        assertFalse(next.available())
    }

    @Test fun zipReplacesPriorPreviewAndRetainsNothingAfterClose()=drafts {_,create->
        val state=ExportDelivery()
        val file=create("first",OutputKind.WEBM)
        saved(state,file)
        val zip=create("zip",OutputKind.PNG)
        saved(state,zip)
        assertFalse(file.available())
        state.discard()
        assertFalse(zip.available())
    }

    @Test fun pickedDocumentCopiesEveryByteAndChecksTheSameOutput()=drafts {_,create->
        val source=create("received",OutputKind.GIF)
        val original=ByteArray(65_539){(it and 255).toByte()}
        source.file.writeBytes(original)
        val draft=ExportDraft(source.file,source.kind,source.title,source.summary)
        val output=ByteArrayOutputStream()
        val events=mutableListOf<String>()
        var opens=0
        val result=writeSelectedDocument(draft,{opens++;output},
            {draft.sameBytes(ByteArrayInputStream(output.toByteArray()))},{events.add(it)})
        assertEquals(1,opens)
        assertArrayEquals(original,output.toByteArray())
        assertEquals("已保存",result)
        assertEquals(listOf("WRITE_OK","READBACK_OK"),events)
    }

    @Test fun providerDenialDoesNotExposeItsUriAndRetainsDraftForExplicitLocalSave()=drafts {_,create->
        val source=create("retained",OutputKind.GIF)
        val delivery=ExportDelivery()
        delivery.present(source)
        val token=delivery.key
        delivery.begin(token)
        assertSame(source,delivery.resolve(token,true))
        val task=object:ExportWrite{
            override val source=source
            override val systemPicker=true
            override fun write(context:android.content.Context,save:ExportSave)=error("not used by host")
        }
        val events=mutableListOf<String>()
        var opens=0
        val failed=assertThrows(ExportSaveFailure::class.java){
            writeSelectedDocument(source,{opens++;throw SecurityException("content://provider/private")},
                {error("must not read after denied open")},{events.add(it)})
        }
        delivery.finishWrite(task,task.failure(failed),false)
        assertEquals(1,opens)
        assertEquals(listOf("OPEN_DENIED"),events)
        assertEquals(SAF_DENIED,delivery.message)
        assertTrue(delivery.downloadsOffered)
        assertSame(source,delivery.draft)
        assertTrue(source.available())
    }

    @Test fun providerMayAllowWriteButNotReadBackWithoutLosingSavedBytes()=drafts {_,create->
        val draft=create("write-only",OutputKind.GIF)
        val output=ByteArrayOutputStream()
        val events=mutableListOf<String>()
        val result=writeSelectedDocument(draft,{output},{throw SecurityException("read only denied")},{events.add(it)})
        assertEquals(SAVE_UNVERIFIED,result)
        assertArrayEquals(draft.file.readBytes(),output.toByteArray())
        assertEquals(listOf("WRITE_OK","READBACK_DENIED"),events)
    }

    @Test fun zeroByteReadBackDoesNotReportSuccess()=drafts {_,create->
        val draft=create("discarded-by-provider",OutputKind.GIF)
        val events=mutableListOf<String>()
        val failure=assertThrows(ExportSaveFailure::class.java){
            writeSelectedDocument(draft,{ByteArrayOutputStream()},
                {draft.sameBytes(ByteArrayInputStream(byteArrayOf()))},{events.add(it)})
        }
        assertEquals(SAF_FAILED,failure.notice)
        assertTrue(draft.available())
        assertEquals(listOf("WRITE_OK","READBACK_MISMATCH"),events)
    }

    @Test fun staleDraftDoesNotOpenTheProviderDocument()=drafts {_,create->
        val draft=create("stale",OutputKind.GIF)
        draft.file.writeBytes(byteArrayOf(42))
        var opens=0
        val events=mutableListOf<String>()
        assertThrows(ExportSaveFailure::class.java) {
            writeSelectedDocument(draft,{opens++;ByteArrayOutputStream()},
                {error("must not read")},{events.add(it)})
        }
        assertEquals(0,opens)
        assertEquals(listOf("SOURCE_FAILED"),events)
    }

    @Test fun workerCancellationIsNotTurnedIntoAProviderFailureOrSuccess()=drafts {_,create->
        val draft=create("cancelled",OutputKind.GIF)
        val stopped=CancellationException()
        assertSame(stopped,assertThrows(CancellationException::class.java) {
            writeSelectedDocument(draft,{throw stopped},{error("must not read")},{error("must not log a failure")})
        })
        val events=mutableListOf<String>()
        assertSame(stopped,assertThrows(CancellationException::class.java) {
            writeSelectedDocument(draft,{ByteArrayOutputStream()},{throw stopped},{events.add(it)})
        })
        assertTrue(draft.available())
        assertEquals(listOf("WRITE_OK"),events)
    }

    @Test fun noPreviewTransferWhileAwaitingWritingOrStale()=drafts {_,create->
        val state=ExportDelivery()
        val source=create("draft",OutputKind.MP4)
        state.present(source)
        state.begin(state.key)
        assertThrows(IllegalStateException::class.java){state.keepSavedPreview(source)}
        state.resolve(state.key,true)
        assertThrows(IllegalStateException::class.java){state.keepSavedPreview(source)}
        state.discard()
        state.finish(source,"late")
        assertThrows(IllegalStateException::class.java){state.keepSavedPreview(source)}
        assertFalse(source.available())
    }
}
