package io.github.kivotos.studio

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

/** Use the system document picker, never request storage/media or tree access.
 * LOCAL_ONLY is a request to the document picker; it cannot describe or
 * guarantee how an arbitrary provider stores its own files. */
internal class LocalDocumentPicker:ActivityResultContract<Array<String>,Uri?>() {
    private val documents=ActivityResultContracts.OpenDocument()
    override fun createIntent(context:Context,input:Array<String>):Intent =
        documents.createIntent(context,input)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
    override fun parseResult(resultCode:Int,intent:Intent?):Uri? {
        val file=documents.parseResult(resultCode,intent)?.takeIf{it.isLocalDocumentResult()} ?: return null
        // A system chooser may echo the same file in ClipData. Do not accept extra or null items.
        intent?.clipData?.let {clip->
            if(clip.itemCount!=1 || clip.getItemAt(0).uri!=file)return null
        }
        return file
    }
}

internal class LocalDocumentsPicker:ActivityResultContract<Array<String>,List<Uri>>() {
    private val documents=ActivityResultContracts.OpenMultipleDocuments()
    override fun createIntent(context:Context,input:Array<String>):Intent =
        documents.createIntent(context,input)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
    override fun parseResult(resultCode:Int,intent:Intent?):List<Uri> {
        if(resultCode!=android.app.Activity.RESULT_OK || intent==null)return emptyList()
        if(intent.data?.isLocalDocumentResult()==false)return emptyList()
        // AndroidX silently drops null URI items. Validate the original group before deduplication.
        intent.clipData?.let {clip->
            if(clip.itemCount==0 || (0 until clip.itemCount).any{clip.getItemAt(it).uri?.isLocalDocumentResult()!=true})
                return emptyList()
        }
        val files=documents.parseResult(resultCode,intent)
        // Do not silently turn a bad or partial selection into another pack.
        return if(files.all {it.isLocalDocumentResult()})files else emptyList()
    }
}
