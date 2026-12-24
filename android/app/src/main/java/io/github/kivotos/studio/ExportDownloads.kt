package io.github.kivotos.studio

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.util.UUID

/** Only called by the explicit local Downloads action. No SAF URI is used or opened here. */
internal class ExportDownloads private constructor(override val source:ExportDraft):ExportWrite {
    override val systemPicker=false

    override fun write(context:Context,save:ExportSave):String {
        val resolver=context.contentResolver
        val collection=MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        // If the preview was evicted don't insert an empty entry.
        check(source.available()){SAVE_FAILED}
        val generated=downloadName(source.title,source.kind,UUID.randomUUID())
        val name=if(source.still)generated.substringBeforeLast('.')+".png" else generated
        val initial=ContentValues().apply{
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE,source.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS + "/KivotosStudio/")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        exportCheckpoint()
        val item=checkNotNull(resolver.insert(collection,initial)){SAVE_FAILED}
        // The only URI that can be opened, published or rolled back is the item just inserted.
        check(item.isNewDownloadIn(collection)){SAVE_FAILED}
        val owner=context.packageName
        // Rollback must recheck ownership without using a cancelled signal.
        var firstCheck=true
        fun ownedPending():Boolean {
            val check=firstCheck
            firstCheck=false
            return expectedRow(resolver,item,name,owner,pending=1,if(check)save.cancellation() else null)
        }
        fun visible()=try {expectedRow(resolver,item,name,owner,pending=0,save.cancellation())}
            catch(_:RuntimeException){false}
        return withOwnedPendingDownload(::ownedPending,{
            // Query again in the failure path, then constrain the delete itself:
            // the row can become public or change before the provider executes it.
            val match="${MediaStore.MediaColumns.IS_PENDING}=? AND "+
                "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?"
            resolver.delete(item,match,arrayOf("1",owner,name))
        }){markPublished->
            source.copyTo{resolver.output(item,save)}
            val same=resolver.verify(item,save)==true
            check(same){SAVE_FAILED}
            exportCheckpoint()
            val public=ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)}
            val acknowledged=try{resolver.update(item,public,null,null)==1}
                catch(_:RuntimeException){false}
            if(acknowledged)markPublished()
            // A provider can commit and still report an exception or a surprising count.
            if(visible()){
                markPublished()
                "已保存到本机下载"
            }else{
                check(acknowledged){SAVE_FAILED}
                SAVE_UNVERIFIED
            }
        }
    }

    private fun expectedRow(resolver:ContentResolver,item:Uri,name:String,owner:String,pending:Int,signal:android.os.CancellationSignal?):Boolean =
        resolver.query(item,arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            MediaStore.MediaColumns.IS_PENDING),null,null,null,signal)?.use {row->
            row.moveToFirst() && row.getString(0)==name && row.getString(1)==owner &&
                row.getInt(2)==pending && !row.moveToNext()
        }==true

    companion object {
        fun accept(delivery:ExportDelivery,token:String):ExportDownloads? {
            if(delivery.begin(token)==null)return null
            return delivery.resolve(token,true)?.let(::ExportDownloads)
        }
    }
}

/** The caller supplies a recheck and conditional deletion of the exact URI returned by insert. */
internal fun <T> withOwnedPendingDownload(
    ownedPending:()->Boolean, deleteStillOwnedPending:()->Unit, write: (()->Unit)->T
):T {
    var published=false
    try {
        check(ownedPending()){SAVE_FAILED}
        val result=write {published=true}
        check(published){SAVE_FAILED}
        return result
    }catch(failure:Throwable){
        if(!published){
            try {
                if(ownedPending())deleteStillOwnedPending()
            }catch(cleanup:Throwable){
                // Best effort for this new app-owned pending item only. Don't mask the save error.
                if(cleanup!==failure)failure.addSuppressed(cleanup)
            }
        }
        throw failure
    }
}

private fun Uri.isNewDownloadIn(collection:Uri):Boolean =
    scheme==collection.scheme && authority==collection.authority && query==null && fragment==null &&
        pathSegments.dropLast(1)==collection.pathSegments &&
        (pathSegments.lastOrNull()?.toLongOrNull() ?: 0L)>0

/** Display name only. No user-supplied path, extension or _data column. */
internal fun downloadName(title:String,kind:OutputKind,id:UUID):String {
    val stem=title.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _-]"),"_")
        .trim(' ','_','-').take(48).trimEnd(' ','_','-')
        .ifBlank{"Kivotos"}
    return "$stem-$id.${kind.suffix}"
}
