package io.github.kivotos.studio

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.*

internal data class ExportScene(
    val actor:RigPlayback?,val cast:List<RigPlayback?>,val props:List<RigPlayback>,
)
private fun ResourceModel.exportScene()=
    ExportScene(playback,slots.map {it.playback},props.filter {it.visible}.map {it.motion})

internal class ExportProgress(options:ExportOptions,val run:ExportRun) {
    val grid=SampleGrid(options)
    var frames by mutableIntStateOf(0)
    var cancelling by mutableStateOf(false)
}

@Composable
private fun VideoDelayNotice(progress:ExportProgress,timeout:(ExportProgress)->Unit){
    if(!progress.grid.options.kind.videoOutput)return
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var warning by remember(progress,lifecycle){mutableStateOf<String?>(null)}
    LaunchedEffect(progress,lifecycle){
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED){
            val monitor=VideoDelay(progress.frames)
            try{
                while(isActive){
                    warning=monitor.notice(progress.frames,progress.cancelling,progress.run.media.encoded)
                    if(monitor.timedOut()){timeout(progress);break}
                    delay(1_000)
                }
            }finally{warning=null}
        }
    }
    val info=if(progress.cancelling)"已请求取消，正在等待编码器退出" else warning
    if(info!=null)Label(info,style=MaterialTheme.typography.bodySmall)
}

// Enter the worker's try/finally before a same-turn cancel can be dispatched.
internal fun CoroutineScope.startExportWorker(work:suspend CoroutineScope.()->Unit):Job? =
    launch(start=CoroutineStart.UNDISPATCHED,block=work).takeUnless {it.isCompleted}

/** Activity-scoped and independent of drawer composition. Never retain the Activity or SAF launcher. */
internal class ExportSession:ViewModel() {
    val delivery=ExportDelivery()
    private var scene:ExportScene?=null
    private var job:Job?=null
    var progress by mutableStateOf<ExportProgress?>(null)
        private set
    val capturing get()=progress!=null
    val available get()=!capturing && delivery.draft==null && !delivery.saving

    fun timedOut(owner:ExportProgress){
        if(progress===owner)cancelCapture(owner.run.timeoutMessage())
    }

    private fun cancelCapture(reason:String="已取消"){
        val current=progress ?: return
        val owner=job
        current.cancelling=true
        current.run.stop.cancel()
        progress=null
        job=null
        delivery.message=reason
        owner?.cancel() // Only its own finally removes a partial file and releases admission.
    }

    fun bind(value:ExportScene) {
        if(value==scene)return
        scene=value
        cancelCapture()
        delivery.discard()
    }

    fun dismiss(){
        when {
            capturing->cancelCapture()
            delivery.waiting->delivery.resolve(delivery.key,false)
            delivery.saving->delivery.cancelWrite()
            else->delivery.discard()
        }
    }

    fun start(context:Context,labels:StudioLabels,playback:RigPlayback,members:List<StageMember>,
              camera:RigCamera,crop:ExportCrop,options:ExportOptions):Boolean {
        if(!available || scene?.actor!==playback)return false
        val source=scene
        val app=context.applicationContext
        val kind=options.kind
        val title="${playback.actor.key}_${playback.driver.key}.${kind.suffix}"
        val file=try{File.createTempFile("studio-","."+kind.suffix,app.cacheDir)}
            catch(e:Exception){delivery.message=e.localizedMessage ?: "导出失败";return false}
        val run=ExportRun.claim() ?: run {file.delete();delivery.message=ExportRun.busy;return false}
        val current=ExportProgress(options,run)
        delivery.message=""
        progress=current
        job=viewModelScope.startExportWorker {
            var published=false
            try {
                val self=coroutineContext.job
                val draft=runInterruptible(Dispatchers.IO){
                    run.stop.run {
                        exportFrames(file,playback,camera,options,members,crop){n,_->
                            self.ensureActive()
                            current.frames=n
                        }
                        ExportDraft(file,kind,title,current.grid.resultLabel(app,labels,file))
                    }
                }
                self.ensureActive()
                if(progress===current && source===scene && !current.cancelling){
                    check(draft.available()){"导出失败"}
                    delivery.present(draft)
                    published=true
                }
            }catch(e:CancellationException){
                if(progress===current && source===scene)delivery.message="已取消"
                throw e
            }catch(e:Exception){
                if(progress===current && source===scene)delivery.message=e.localizedMessage ?: "导出失败"
            }finally{
                run.close()
                if(!published)file.delete()
                if(progress===current){progress=null;job=null}
            }
        }
        return true
    }

    fun save(context:Context,token:String,reply:DocumentReply) {
        val write=ExportDocument.accept(delivery,token,reply) ?: return
        startSave(context,write)
    }

    fun saveDownloads(context:Context,token:String) {
        val write=ExportDownloads.accept(delivery,token) ?: return
        startSave(context,write)
    }

    private fun startSave(context:Context,write:ExportWrite)=delivery.save(context,write)

    override fun onCleared(){
        cancelCapture()
        scene=null
        delivery.discard()
    }
}

@Composable
internal fun rememberExportSession(studio:ResourceModel):ExportSession {
    val activity=LocalActivity.current as ComponentActivity
    val session=remember(activity){ViewModelProvider(activity)[ExportSession::class.java]}
    LaunchedEffect(session){
        withContext(Dispatchers.IO){recoverExportCache(activity.applicationContext.cacheDir)}
    }
    val scene by remember(studio){derivedStateOf {studio.exportScene()}}
    val current=scene
    SideEffect {session.bind(current)}
    val delivery=session.delivery
    val token=delivery.key
    val progress=session.progress
    val draft=delivery.draft
    val labels=LocalLabels.current
    val context=LocalContext.current
    // Same key across Activity recreation, a different key for every retry.
    val launcher=key(token){
        rememberLauncherForActivityResult(remember {ActivityResultContracts.StartActivityForResult()}) {response->
            session.bind(studio.exportScene())
            session.save(context,token,response.data.singleExportReply(response.resultCode))
        }
    }
    if(progress!=null || draft!=null)Dialog(onDismissRequest=session::dismiss){
        Glass(Modifier.fillMaxWidth()){
            Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Label(if(draft==null)"导出" else "预览成品",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    ToolButton(Mark.CLOSE,if(delivery.saving)"停止等待" else "关闭",session::dismiss)
                }
                if(progress!=null){
                    val total=progress.grid.count
                    val frames=progress.frames
                    val options=progress.grid.options
                    LinearProgressIndicator(progress={frames.toFloat()/total},modifier=Modifier.fillMaxWidth())
                    val phase=when{
                        frames==total->"正在生成文件"
                        frames==0 && options.kind==OutputKind.GIF && options.quality=="均衡"->"正在提取调色板"
                        else->"正在渲染帧"
                    }
                    Label("${labels.text(phase)} · $frames / $total · ${frames*100/total}%",style=MaterialTheme.typography.bodyMedium)
                    VideoDelayNotice(progress,session::timedOut)
                    TextButton(session::dismiss,enabled=!progress.cancelling){Label("取消导出")}
                }
                if(draft!=null){
                    Label(draft.summary,style=MaterialTheme.typography.bodyMedium)
                    val canSave=!delivery.saving && !delivery.waiting
                    Button({
                        session.bind(studio.exportScene())
                        session.saveDownloads(context,token)
                    },modifier=Modifier.fillMaxWidth(),enabled=canSave){
                        Label(delivery.downloadsButtonLabel,style=MaterialTheme.typography.labelMedium)
                    }
                    if(draft.kind!=OutputKind.PNG)key(draft.file.absolutePath,draft.kind){
                        AndroidView(factory={ExportPreview(it,Uri.fromFile(draft.file),draft.kind,labels,draft.bookmark)},
                            update={it.blockMedia(delivery.waiting || delivery.saving)},
                            modifier=Modifier.fillMaxWidth().height(196.dp))
                    }
                    if(delivery.saving || delivery.message.isNotBlank())Label(
                        if(delivery.saving)"正在保存" else delivery.message,style=MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        TextButton(session::dismiss,Modifier.weight(1f)){
                            Label(when{delivery.saving->"停止等待";delivery.waiting->"取消";else->"重新导出"},style=MaterialTheme.typography.labelMedium)
                        }
                        TextButton({
                            session.bind(studio.exportScene())
                            val item=delivery.begin(token) ?: return@TextButton
                            try {
                                launcher.launch(item.createDocumentIntent())
                            }catch(_:Exception){delivery.rejectPicker(token,SAVE_FAILED)}
                        },Modifier.weight(1f),enabled=canSave){
                            Label("选择保存位置",style=MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
    return session
}
