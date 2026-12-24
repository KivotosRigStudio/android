package io.github.kivotos.studio

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.provider.MediaStore
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.unity3d.player.UnityPlayer
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal fun Context.saveStudioDownload(name:String,mime:String,folder:String="",write:(OutputStream)->Unit) {
    val resolver=contentResolver
    val values=ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME,name)
        put(MediaStore.MediaColumns.MIME_TYPE,mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/KivotosStudio/"+folder)
        put(MediaStore.MediaColumns.IS_PENDING,1)
    }
    val uri=checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use(write)
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING,0)
        check(resolver.update(uri,values,null,null)==1)
    } catch(e:Exception){resolver.delete(uri,null,null);throw e}
}

internal class PhoneExport(private val s:PhoneStudio) {
    private val app=s.activity
    val session=ViewModelProvider(app)[ExportSession::class.java]
    init { app.lifecycleScope.launch(Dispatchers.IO){recoverExportCache(app.cacheDir)} }
    var visible by mutableStateOf(false)
    var format by mutableStateOf("MP4")
    var ratio by mutableStateOf("16:9")
    private var ratioSelected=false
    var cropping by mutableStateOf(false)
    var cropScale by mutableFloatStateOf(1f)
    var cropOffset by mutableStateOf(Offset.Zero)
    private var resume=false
    var pixels by mutableIntStateOf(if(s.performance.light)1280 else 1920)
    var fps by mutableIntStateOf(30)
    var matte by mutableStateOf("原画面")
    var rgb by mutableIntStateOf(0xD6E5F4)
    var start by mutableFloatStateOf(0f)
    var end by mutableFloatStateOf(0f)
    var quality by mutableStateOf("均衡")
    var includeFx by mutableStateOf(true)
    var includeMusic by mutableStateOf(true)
    var mixing by mutableStateOf(false)
    val sounds=mutableListOf<StudioSound>()
    var progress by mutableIntStateOf(0)
    var count by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var result by mutableStateOf("")
    var failed by mutableStateOf(false)
    var stop=ExportStop()
    @Volatile var buffer:ByteBuffer?=null
    @Volatile var context=EGL14.EGL_NO_CONTEXT
    private var texture=0
    private var rendered=0L
    @Volatile private var consumed=0L
    var route by mutableStateOf("")
    val reply=ArrayBlockingQueue<String>(1)
    val still get()=format=="当前 PNG"
    val sequence get()=format=="PNG 序列"

    private fun fence():Long {
        val handle=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0)
        glFlush()
        return handle
    }
    private fun waitGpu(handle:Long) {
        if(handle==0L)return
        glWaitSync(handle,0,GL_TIMEOUT_IGNORED)
        glDeleteSync(handle)
    }

    // Unity and the encoder share a texture. Neither context may overwrite it while the other reads it.
    fun textureReady(id:Int){
        if(id==-1){
            waitGpu(consumed)
            consumed=0L
            if(rendered!=0L){glDeleteSync(rendered);rendered=0L}
            return
        }
        texture=id
        rendered=fence()
        reply.offer("")
    }

    fun show() {
        if(!ratioSelected){
            val size=app.screenExportCrop()
            val next=if(s.cut!=null || s.stage!=null || size.viewWidth>size.viewHeight)"16:9" else "9:16"
            if(next!=ratio){ratio=next;resetCrop()}
        }
        resume=s.playing
        if(resume)s.control("play",enabled=false)
        start=0f
        end=s.duration
        visible=true
        failed=false
        result=""
    }
    fun close() {
        visible=false
        if(resume)s.control("play",enabled=true)
    }
    fun reframe(value:String) {
        ratioSelected=true
        ratio=value
        resetCrop()
    }
    fun resetCrop() {
        cropOffset=Offset.Zero
        cropScale=1f
    }
    fun crop():Rect {
        val w=1f/cropScale
        val h=w
        val x=.5f+cropOffset.x.coerceIn((w-1f)/2,(1f-w)/2)
        val y=.5f+cropOffset.y.coerceIn((h-1f)/2,(1f-h)/2)
        return Rect(x-w/2,y-h/2,x+w/2,y+h/2)
    }
    fun options():ExportOptions {
        val kind=when(format){"MP4"->OutputKind.MP4;"WebM"->OutputKind.WEBM;"GIF"->OutputKind.GIF;else->OutputKind.PNG}
        val size=app.screenExportCrop()
        val (w,h)=when(ratio){
            "9:16"->pixels*9/16 to pixels
            else->ExportCrop(size.viewWidth,size.viewHeight,ratio).pixels(pixels,kind)
        }
        val bg=when(matte){"透明"->0;"绿幕"->0xff00ff00.toInt();else->rgb or -0x1000000}
        return ExportOptions(kind,w,h,fps,start,end,s.speed,bg,quality=quality,loop=s.looping)
    }
    private fun saveFrame(bitmap:Bitmap,folder:String,i:Int){
        app.saveStudioDownload("frame_"+(i+1).toString().padStart(5,'0')+".png","image/png","$folder/"){
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
        }
    }

    private fun capture(grid:SampleGrid,at:Float,file:File?,folder:String,song:SongMix?,rect:Rect) {
        val o=grid.options
        val n=o.width*o.height
        val pixels by lazy(LazyThreadSafetyMode.NONE){IntArray(n)}
        val words by lazy(LazyThreadSafetyMode.NONE){
            ByteBuffer.allocateDirect(n*4).order(ByteOrder.nativeOrder()).also {buffer=it}.asIntBuffer()
        }
        val shot=JSONObject().put("width",o.width).put("height",o.height).put("color",o.background).put("matte",matte!="原画面")
            .put("widthFraction",rect.width).put("heightFraction",rect.height)
            .put("offsetX",rect.center.x-.5f).put("offsetY",rect.center.y-.5f)
            .put("audio",o.kind==OutputKind.MP4 && includeFx)
        reply.clear()
        fun request(i:Int,direct:Boolean){
            exportCheckpoint()
            shot.put("direct",direct)
            val msg=shot.put("time",if(still)at else grid.seconds(i)).toString()
            UnityPlayer.UnitySendMessage("Studio","CaptureFrame",msg)
            val response=reply.poll(30,TimeUnit.SECONDS) ?: error("Unity 渲染超时")
            exportCheckpoint()
            check(response==""){response}
        }
        fun read(i:Int):IntArray {
            words.rewind()
            request(i,false)
            words.get(pixels)
            return pixels
        }
        fun frame(i:Int):Int {
            request(i,true)
            waitGpu(rendered)
            rendered=0L
            return texture
        }
        if(sequence || still){
            val bitmap=Bitmap.createBitmap(o.width,o.height,Bitmap.Config.ARGB_8888)
            try {
                repeat(count){i->
                    bitmap.setPixels(read(i),0,o.width,0,0,o.width,o.height)
                    if(still)file!!.outputStream().buffered().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
                    else saveFrame(bitmap,folder,i)
                    progress=i+1
                }
            }finally {bitmap.recycle()}
        }else{
            checkNotNull(file)
            if(o.kind==OutputKind.MP4){
                val shared=if(s.graphics=="OpenGLES3")context else EGL14.EGL_NO_CONTEXT
                val begin=android.os.SystemClock.elapsedRealtime()
                writePixelMp4Traced(file,grid,{progress=it},::read,null,null,shared,::frame,{consumed=fence()}) {codec,direct->
                    val mode=when {
                        codec.isSoftwareOnly || codec.name.startsWith("OMX.google.") || codec.name.startsWith("c2.android.")->"SW"
                        codec.isHardwareAccelerated->"HW"
                        else->"MediaCodec"
                    }
                    route=(if(direct)"GPU → Surface" else "RGBA → Surface")+" · "+
                        mode+" · "+codec.name
                    android.util.Log.i("KRS","MP4 $route ${o.width}x${o.height}@${o.fps}")
                }
                android.util.Log.i("KRS","MP4 frames=${grid.count} elapsedMs=${android.os.SystemClock.elapsedRealtime()-begin} readback=${buffer!=null}")
            }else writePixelFrames(file,grid,{progress=it},::read)
            if(o.kind==OutputKind.MP4 && (sounds.isNotEmpty()||song!=null)){
                mixing=true
                val movie=File.createTempFile("studio-",".mp4",app.cacheDir)
                try {
                    mixMovie(file,movie,grid,sounds,song,s)
                    check(movie.renameTo(file)){"无法保存混音结果"}
                }finally{movie.delete()}
            }
        }
    }

    fun render(){
        if(busy || !s.ready)return
        val o=options()
        val grid=SampleGrid(o)
        val rect=crop()
        val at=s.now
        val ext=if(still)"png" else o.kind.suffix
        val folder="Studio_"+System.currentTimeMillis()
        val title=s.index?.actors?.get(s.role.body)?.getString("code")?:"Kivotos"
        val delivery=session.delivery
        val m=s.music
        val song=m.track?.takeIf {includeMusic && !m.pending && o.kind==OutputKind.MP4 && m.gain>0}?.let {
            val window=if(m.loop)it.loopWindow(m.duration) else null
            SongMix(it.trackPath(),m.seconds.takeIf {v->v<m.duration}?:0f,m.gain,
                if(m.loop)window?.start?:0f else -1f,window?.endInclusive?:m.duration)
        }
        val resumeSong=m.playing
        if(resumeSong)m.play(false)
        sounds.clear()
        mixing=false
        stop=ExportStop()
        route=""
        failed=false
        result=""
        count=if(still)1 else grid.count
        progress=0
        busy=true
        app.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        app.lifecycleScope.launch {
            var file:File?=null
            try {
                if(!sequence)file=File.createTempFile("studio-","."+ext,app.cacheDir)
                runInterruptible(Dispatchers.IO){stop.run {
                    capture(grid,at,file,folder,song,rect)
                    exportCheckpoint()
                }}
                if(sequence)result="已保存到 Download/KivotosStudio/$folder"
                else {
                    val draft=ExportDraft(file!!,o.kind,"$title.$ext","${o.width} × ${o.height} · $count 帧"+if(mixing)" · AAC" else "")
                    check(draft.available()){"导出文件为空"}
                    delivery.present(draft)
                    file=null
                }
            } catch(e:CancellationException){if(stop.cancelled)result="已取消" else throw e}
              catch(e:InterruptedException){result="已取消"}
              catch(e:Exception){failed=true;result=e.message?:e.javaClass.simpleName}
            finally {
                UnityPlayer.UnitySendMessage("Studio","EndCapture","")
                file?.delete()
                buffer=null
                sounds.clear()
                if(resumeSong && app.hasWindowFocus())m.play(true)
                busy=false
                app.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}
