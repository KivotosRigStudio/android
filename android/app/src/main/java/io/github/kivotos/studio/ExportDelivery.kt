package io.github.kivotos.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.OutputStream
import java.io.InputStream
import java.util.UUID

/** A save belongs to one completed export, never to the currently displayed cast. */
internal class ExportDraft(val file:File,val kind:OutputKind,val title:String,val summary:String) {
    val still=kind==OutputKind.PNG && file.extension=="png"
    val mime get()=if(still)"image/png" else kind.mime
    val bookmark=PreviewBookmark()
    private val bytes=file.length()
    private var readers=0
    private var retired=false
    @Synchronized fun retain(){check(!retired);readers++}
    @Synchronized fun release(){check(readers>0);if(--readers==0 && retired)file.delete()}
    @Synchronized fun retire(){retired=true;if(readers==0)file.delete()}
    fun available()=bytes>0 && file.isFile && file.length()==bytes

    fun copyTo(destination:()->OutputStream) {
        // Do not truncate the SAF document if the cache was evicted while picking.
        file.inputStream().use {input->
            check(bytes>0 && input.channel.size()==bytes){"导出失败"}
            exportCheckpoint()
            destination().use {output->
                val buffer=ByteArray(64*1024)
                var written=0L
                while(true){
                    exportCheckpoint()
                    val n=input.read(buffer)
                    if(n<0)break
                    check(n>0 && written+n<=bytes){"保存失败"}
                    output.write(buffer,0,n)
                    written+=n
                }
                check(written==bytes){"保存失败"}
            }
        }
    }

    /** Exact verification of the just-written item; no hash or path is retained. */
    fun sameBytes(candidate:InputStream):Boolean {
        if(!available())return false
        fun readAll(input:InputStream,buffer:ByteArray,count:Int):Boolean {
            var at=0
            while(at<count){
                exportCheckpoint()
                val n=input.read(buffer,at,count-at)
                if(n<0)return false
                if(n==0){
                    val single=input.read()
                    if(single<0)return false
                    buffer[at++]=single.toByte()
                }else at+=n
            }
            return true
        }
        return file.inputStream().use {reference->
            val original=ByteArray(64*1024)
            val stored=ByteArray(original.size)
            var remaining=bytes
            while(remaining>0){
                exportCheckpoint()
                val n=minOf(remaining,original.size.toLong()).toInt()
                if(!readAll(reference,original,n) || !readAll(candidate,stored,n))return@use false
                if(n==original.size){
                    if(!original.contentEquals(stored))return@use false
                }else for(i in 0 until n)if(original[i]!=stored[i])return@use false
                remaining-=n
            }
            reference.read()==-1 && candidate.read()==-1
        }
    }
}

/** Main-thread state. A retry gets a new key; late callbacks can never select the next preview. */
internal class ExportDelivery {
    var draft by mutableStateOf<ExportDraft?>(null)
        private set
    var key by mutableStateOf(UUID.randomUUID().toString())
        private set
    var waiting by mutableStateOf(false)
        private set
    private var writing by mutableStateOf<ExportDraft?>(null)
    private var lastPreview:ExportDraft?=null
    private var active:ExportSave?=null
    val saving get()=writing!=null
    var message by mutableStateOf("")
    // An explicit local save is always available for a ready preview; this flag only changes its label.
    var downloadsOffered by mutableStateOf(false)
        private set
    val downloadsButtonLabel get()=if(downloadsOffered)"另存到本机下载" else "保存到本机下载"

    fun present(value:ExportDraft){
        check(!waiting && !saving && draft==null)
        message=""
        downloadsOffered=false
        key=UUID.randomUUID().toString()
        draft=value
    }

    private fun available():ExportDraft? {
        val value=draft ?: return null
        if(value.available())return value
        discard()
        message="导出失败"
        return null
    }

    fun begin(token:String):ExportDraft? {
        if(key!=token || waiting || saving)return null
        val value=available() ?: return null
        waiting=true
        message=""
        return value
    }

    fun resolve(token:String,accepted:Boolean,error:String=""):ExportDraft? {
        if(key!=token || !waiting)return null
        waiting=false
        key=UUID.randomUUID().toString()
        val value=available() ?: return null
        message=error
        if(!accepted)return null
        writing=value
        return value
    }

    fun rejectPicker(token:String,notice:String){
        if(key!=token || !waiting)return
        resolve(token,false,notice)
        if(draft!=null)downloadsOffered=true
    }

    fun startWrite(task:ExportWrite,post:(()->Unit)->Unit,work:(ExportSave)->String,
                   after:(String,Boolean)->Unit={_,_->}){
        check(writing===task.source && active==null)
        val request=ExportSave(task)
        active=request
        request.start(post,work){status,success->
            if(active===request){
                active=null
                finishWrite(task,status,success)
                after(status,success)
            }
        }
    }

    fun cancelWrite(){active?.cancel()}

    fun finishWrite(task:ExportWrite,status:String,success:Boolean){
        val value=task.source
        if(writing!==value)return
        finish(value,status)
        if(draft===value){
            if(success)downloadsOffered=false
            else if(task.systemPicker)downloadsOffered=true
        }
    }

    fun finish(value:ExportDraft,status:String){
        if(writing!==value)return
        writing=null
        if(draft===value)message=status else value.retire()
    }

    /** Unity can reopen its last result without retaining a provider URI or requesting read access. */
    fun keepSavedPreview(value:ExportDraft){
        check(draft===value && !waiting && !saving)
        clearSavedPreview()
        if(value.kind==OutputKind.PNG)return // ZIP: no player.
        lastPreview=value
        draft=null
        key=UUID.randomUUID().toString()
    }

    fun clearSavedPreview(){
        lastPreview?.retire()
        lastPreview=null
    }

    fun discard() {
        cancelWrite()
        val value=draft
        draft=null
        waiting=false
        downloadsOffered=false
        message=""
        key=UUID.randomUUID().toString()
        // If the scene changes while an accepted save is copying, defer cleanup.
        if(value!=null && value!==writing)value.retire()
    }
}

/** Classic Activity result codes occupy the low 16 bits. Reserve 0x6800..0x77ff for Unity exports. */
internal class UnitySaveRequests {
    companion object {
        private const val START=0x6800
        private const val COUNT=0x1000
        private val sequence=java.util.concurrent.atomic.AtomicInteger()
    }
    private var code=-1
    val pending get()=code!=-1
    fun begin():Int {
        check(!pending)
        code=START+(sequence.getAndIncrement() and (COUNT-1))
        return code
    }
    fun consume(requestCode:Int):Boolean {
        if(!pending || requestCode!=code)return false
        clear()
        return true
    }
    fun clear(){code=-1}
}
