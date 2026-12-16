package io.github.kivotos.studio

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CancellationException

/** Ask the system picker for local documents only. The provider still owns its backing storage. */
internal fun ExportDraft.createDocumentIntent()=Intent(Intent.ACTION_CREATE_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .setType(kind.mime)
    .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
    .putExtra(Intent.EXTRA_TITLE,title)

internal fun contentDocumentParts(scheme:String?,authority:String?,path:String?)=
    scheme=="content" && !authority.isNullOrBlank() && path?.startsWith("/") == true && path.trim('/').isNotBlank()

/** Validate picker result shape, not the provider's storage. Caller must also request EXTRA_LOCAL_ONLY. */
internal fun Uri.isLocalDocumentResult():Boolean {
    if(!isHierarchical || !contentDocumentParts(scheme,authority,path))return false
    val segments=pathSegments
    return segments.isNotEmpty() && segments[0]!="tree"
}

internal sealed interface DocumentReply {
    data object Cancelled:DocumentReply
    data object Malformed:DocumentReply
    data class Selected(val uri:Uri,val advertised:Int):DocumentReply
}

/** Only read the original Result Intent. None of its flags is proof that a URI grant exists. */
internal fun Intent?.singleExportReply(resultCode:Int):DocumentReply {
    if(resultCode!=Activity.RESULT_OK)return DocumentReply.Cancelled
    return try {
        val response=this ?: return DocumentReply.Malformed
        val target=response.data?.takeIf{it.isLocalDocumentResult()} ?: return DocumentReply.Malformed
        val clip=response.clipData
        if(clip!=null && (clip.itemCount!=1 || clip.getItemAt(0).uri!=target))return DocumentReply.Malformed
        val mask=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        DocumentReply.Selected(target,response.flags and mask)
    }catch(_:RuntimeException){DocumentReply.Malformed}
}

internal const val SAF_FAILED="所选位置保存失败，请重选位置 · 原位置可能留下空文件"
internal const val SAF_DENIED="所选文件无写入权限，请重选位置 · 原位置可能留下空文件"
internal const val SAVE_FAILED="保存失败"
internal const val SAVE_UNVERIFIED="已写入，无法回读核验"

/** Generic, localized status text only; never show provider exceptions containing raw URI/path. */
internal class ExportSaveFailure(val notice:String):Exception(notice)

internal interface ExportWrite {
    val source:ExportDraft
    val systemPicker:Boolean
    val destination:Any get()=this // MediaStore inserts a fresh, uniquely named pending item.
    fun write(context:Context,save:ExportSave):String

    fun failure(error:Exception):String =
        (error as? ExportSaveFailure)?.notice ?: if(systemPicker)SAF_FAILED else SAVE_FAILED
}

/** A single short-lived URI; do not persist a grant or expose the URI to a player. */
internal class ExportDocument private constructor(override val source:ExportDraft,
                                                   private val target:DocumentReply.Selected):ExportWrite {
    override val systemPicker=true
    override val destination:Any=target.uri.buildUpon().clearQuery().fragment(null).build()
    private val kind get()=when(target.uri.authority?.substringAfterLast('@')){
        "com.android.providers.downloads.documents" ->
            if(target.uri.pathSegments.getOrNull(1)?.startsWith("raw:")==true)"DOWNLOADS_RAW" else "DOWNLOADS"
        "com.android.externalstorage.documents" -> "EXTERNAL_STORAGE"
        else -> "OTHER"
    }

    private fun trace(context:Context,event:String){
        // Only the separately built QA app. No names, authorities from other providers, URI or location.
        if(context.packageName.endsWith(".validation"))
            Log.i("KivotosExport","saf=$event provider=$kind resultGrantMask=${target.advertised}")
    }

    override fun write(context:Context,save:ExportSave):String {
        val resolver=context.contentResolver
        // Let the provider check the exact returned URI. checkUriPermission only sees
        // explicit grants; neither that preflight nor the result flags reflect all access.
        return writeSelectedDocument(source,{resolver.output(target.uri,save)},
            {resolver.verify(target.uri,save)},{trace(context,it)})
    }

    companion object {
        fun accept(delivery:ExportDelivery,token:String,reply:DocumentReply):ExportDocument? =
            when(reply){
                DocumentReply.Cancelled->{delivery.resolve(token,false);null}
                DocumentReply.Malformed->{delivery.rejectPicker(token,SAF_FAILED);null}
                is DocumentReply.Selected-> {
                    // Do not trust even internal/synthetic callers to pass a safe URI.
                    if(!reply.uri.isLocalDocumentResult()){delivery.rejectPicker(token,SAF_FAILED);null}
                    else delivery.resolve(token,true)?.let{ExportDocument(it,reply)}
                }
            }
    }
}

internal fun writeSelectedDocument(
    source:ExportDraft,
    openOutput:()->OutputStream,
    readBack:()->Boolean?,
    trace:(String)->Unit={}
):String {
    var stage="SOURCE"
    try {
        source.copyTo {
            stage="OPEN"
            openOutput().also{stage="WRITE"}
        }
    }catch(e:Exception){
        if(e is InterruptedException || e is CancellationException)throw e
        val denied=stage!="SOURCE" && e is SecurityException
        trace(if(denied) "${stage}_DENIED" else "${stage}_FAILED")
        throw ExportSaveFailure(if(denied)SAF_DENIED else SAF_FAILED)
    }
    trace("WRITE_OK")
    // A provider can allow writes but not readback. Don't claim verification in that case.
    val verified=try{readBack()}catch(e:Exception){
        if(e is InterruptedException || e is CancellationException)throw e
        trace(if(e is SecurityException)"READBACK_DENIED" else "READBACK_FAILED")
        return SAVE_UNVERIFIED
    }
    if(verified==false){
        trace("READBACK_MISMATCH")
        throw ExportSaveFailure(SAF_FAILED)
    }
    trace(if(verified==true)"READBACK_OK" else "WRITTEN_UNVERIFIED")
    return if(verified==true)"已保存" else SAVE_UNVERIFIED
}

/** Previews are generated by this app. Never hand a picker URI to ImageDecoder or VideoView. */
internal fun previewCacheFile(cache:File,scheme:String?,authority:String?,path:String?):File? {
    if(scheme!="file" || !authority.isNullOrEmpty() || path==null || !File(path).isAbsolute)return null
    return runCatching {
        val file=File(path).canonicalFile
        val root=cache.canonicalFile
        file.takeIf{it.toPath().startsWith(root.toPath()) && it.isFile && it.length()>0}
    }.getOrNull()
}
