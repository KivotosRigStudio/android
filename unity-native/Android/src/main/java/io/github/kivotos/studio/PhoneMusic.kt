package io.github.kivotos.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as CoverCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import org.json.JSONArray

// Shared with the service. The file connection and artwork outlive the Unity view.
internal class PhoneMusic private constructor(private val app:Context) {
    companion object {
        private var instance:PhoneMusic?=null
        fun get(context:Context)=instance ?: PhoneMusic(context.applicationContext).also {instance=it}
    }

    private val prefs=app.getSharedPreferences("studio",0)
    val files=GameFiles(app)
    val catalog=MusicCatalog(app)
    var service by mutableStateOf<MusicPlaybackService?>(null)
    var attached=false
    var foreground=false
    var region:GameRegion?=null
        private set
    private var available=emptyMap<String,JSONObject>()
    var initialQueue:MusicQueue?=null
    var track by mutableStateOf<JSONObject?>(null)
    var playing by mutableStateOf(false)
    var pending by mutableStateOf(false)
    var error by mutableStateOf("")
    var seconds by mutableFloatStateOf(0f)
    var duration by mutableFloatStateOf(0f)
    var mode by mutableStateOf(MusicMode.valueOf(prefs.getString("musicMode","LIST")!!))
        private set
    val loop get()=mode==MusicMode.ONE
    var background by mutableStateOf(prefs.getBoolean("musicBackground",true))
        private set
    val notificationsAllowed get()=Build.VERSION.SDK_INT<33 ||
        app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
    var notificationDenied by mutableStateOf(prefs.getBoolean("musicNotificationAsked",false) && !notificationsAllowed)
    val canPlay get()=foreground || (background && notificationsAllowed)
    var level by mutableFloatStateOf(prefs.getFloat("main",1f))
    var bgm by mutableFloatStateOf(prefs.getFloat("music",.6f))
    var effects by mutableFloatStateOf(prefs.getFloat("sfx",1f))
    var voice by mutableFloatStateOf(prefs.getFloat("voice",1f))
    var favorites by mutableStateOf(prefs.getStringSet("tracks",emptySet())!!.toSet())
    fun gainFor(song:JSONObject?)=(level*bgm*(song?.optDouble("volume",1.0)?:1.0)).toFloat().coerceIn(0f,1f)
    val gain get()=gainFor(track)
    private val icon by lazy {cover(null)}
    var artwork by mutableStateOf<Bitmap?>(null)
        private set
    val art get()=artwork?:icon

    private fun cover(photo:Bitmap?):Bitmap {
        val size=512
        val out=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
        val canvas=CoverCanvas(out)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader=LinearGradient(0f,0f,512f,512f,0xff0655bd.toInt(),0xff071933.toInt(),Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        if(photo==null){
            app.getDrawable(R.drawable.studio_mark)!!.apply {setBounds(88,88,424,424);draw(canvas)}
        }else{
            val side=minOf(photo.width,photo.height)
            val x=(photo.width-side)/2
            val y=(photo.height-side)/2
            paint.shader=null
            canvas.drawBitmap(photo,Rect(x,y,x+side,y+side),Rect(0,0,size,size),paint)
        }
        return out
    }
    fun updateMetadata(photo:ImageBitmap?,language:String) {
        catalog.language=language
        artwork=photo?.let {cover(it.asAndroidBitmap())}
        service?.updateMetadata()
    }
    var playlists by mutableStateOf<List<MusicPlaylist>>(emptyList())
        private set
    var recent by mutableStateOf<List<String>>(emptyList())
        private set
    private val file=android.util.AtomicFile(java.io.File(app.filesDir,"playlists.json"))
    private val recentKey get()="music.recent."+checkNotNull(region).slug
    private fun readLists()=if(file.baseFile.exists())JSONObject(file.readFully().toString(Charsets.UTF_8)) else JSONObject()

    private fun readLibrary() {
        playlists=try {
            val data=readLists().optJSONArray(checkNotNull(region).slug)?:JSONArray()
            MusicPlaylist.read(data)
        }catch(e:Exception){error="歌单读取失败 · "+e.message;emptyList()}
        recent=try {
            val paths=JSONArray(prefs.getString(recentKey,"[]"))
            List(paths.length()){paths.getString(it)}.distinct().take(30)
        }catch(e:org.json.JSONException){error="播放记录读取失败 · "+e.message;emptyList()}
    }
    fun record(song:JSONObject) {
        val path=song.trackPath()
        if(recent.firstOrNull()==path)return
        recent=recentTracks(recent,path)
        prefs.edit().putString(recentKey,JSONArray(recent).toString()).apply()
    }
    fun savePlaylists(lists:List<MusicPlaylist>):Boolean {
        return try {
            val bytes=readLists().put(checkNotNull(region).slug,JSONArray(lists.map {it.json()}))
                .toString().toByteArray(Charsets.UTF_8)
            val out=file.startWrite()
            try {out.write(bytes);file.finishWrite(out)}
            catch(e:java.io.IOException){file.failWrite(out);throw e}
            playlists=lists
            error=""
            true
        }catch(e:Exception){error="歌单保存失败 · "+e.message;false}
    }

    fun bind(lib:MobileIndex) {
        if(region!=null && region!=lib.region)stop()
        if(region!=lib.region){
            region=lib.region
            readLibrary()
        }
        available=lib.music.filter {it.trackPath() in lib.downloaded}.associateBy {it.trackPath()}
        if(track==null)return
        val order=(service?.order?:initialQueue)?.refreshed(available)
        if(order==null)stop()
        else {
            track=order.current
            if(service==null)initialQueue=order else service?.refresh(order)
        }
    }
    fun mix() {
        service?.volume()
        prefs.edit().putFloat("main",level).putFloat("music",bgm).putFloat("sfx",effects).putFloat("voice",voice).apply()
    }
    fun favorite(path:String) {
        favorites=if(path in favorites)favorites-path else favorites+path
        prefs.edit().putStringSet("tracks",favorites).apply()
    }
    private fun rememberMode(next:MusicMode){
        mode=next
        prefs.edit().putString("musicMode",mode.name).apply()
    }
    fun cycle(){
        rememberMode(MusicMode.entries[(mode.ordinal+1)%MusicMode.entries.size])
        order?.let {replaceQueue(it.reordered(mode))}
    }
    fun allowBackground(value:Boolean){
        background=value
        prefs.edit().putBoolean("musicBackground",value).apply()
    }
    fun select(song:JSONObject,rows:List<JSONObject>,playMode:MusicMode=mode) {
        if(song.trackPath() !in available){error="本机未下载这首曲目";return}
        if(playMode!=mode)rememberMode(playMode)
        val order=MusicQueue.from(rows.filter {it.trackPath() in available},song,mode)
        error=""
        val active=service
        if(active!=null)active.select(order)
        else {
            initialQueue=order
            seconds=0f
            track=song
            pending=true
            duration=song.getDouble("duration").toFloat()
            app.startService(Intent(app,MusicPlaybackService::class.java))
        }
    }
    val order get()=service?.order?:initialQueue
    fun replaceQueue(next:MusicQueue){
        val active=service
        if(active==null)initialQueue=next else active.refresh(next)
    }
    fun jump(next:MusicQueue){
        val active=service
        if(active!=null)active.select(next)
        else{
            initialQueue=next
            track=next.current
            seconds=0f
            duration=next.current.getDouble("duration").toFloat()
            play(true)
        }
    }
    fun play(run:Boolean){
        if(service==null && initialQueue!=null && run && !pending){
            pending=true
            app.startService(Intent(app,MusicPlaybackService::class.java))
        }else service?.play(run)
    }
    fun seek(value:Float){
        if(service==null)seconds=value else service?.seek((value*1000).toLong())
    }
    fun stopSmoothly(){
        if(service!=null)service?.stopSmoothly() else stop()
    }
    fun stop(){
        error=""
        if(service!=null)service?.finishPlayback() else clear()
    }
    fun clear(){
        track=null
        initialQueue=null
        playing=false
        pending=false
        seconds=0f
        duration=0f
        artwork=null
        if(!attached){files.close();available=emptyMap()}
    }
    fun leaveForeground(){
        foreground=false
        if(!canPlay)play(false)
    }
    fun detach(){
        attached=false
        if(track==null || !canPlay)stop()
    }
}

@Composable internal fun TrackStar(m:PhoneMusic,song:JSONObject,small:Boolean=false){
    val path=song.trackPath()
    val star=path in m.favorites
    val view=LocalView.current
    IconButton({m.favorite(path);view.studioTick()},Modifier.size(if(small)36.dp else 44.dp)){
        Icon(Icons.Default.Star,LocalLabels.current.text("收藏"),Modifier.size(19.dp),
            tint=if(star)Amber else MaterialTheme.colorScheme.outline.copy(alpha=.56f))
    }
}

@Composable private fun MusicProgress(m:PhoneMusic,song:JSONObject){
    var drag by remember(song){mutableStateOf<Float?>(null)}
    val pos=drag?:m.seconds
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Text(musicTime(pos),color=c.onSurfaceVariant,style=studioType.labelSmall)
        StudioScrubber(pos,{drag=it},Modifier.weight(1f),0f..maxOf(.01f,m.duration),enabled=!m.pending,
            finish={drag?.let(m::seek);drag=null})
        Text(musicTime(m.duration),color=c.onSurfaceVariant,style=studioType.labelSmall)
    }
}

@Composable private fun MusicIcon(pathData:String,tint:androidx.compose.ui.graphics.Color){
    val icon=remember(pathData){PathParser().parsePathString(pathData).toPath()}
    Canvas(Modifier.size(23.dp)){
        scale(size.width/24f,pivot=Offset.Zero){drawPath(icon,tint)}
    }
}

@Composable internal fun NowPlaying(m:PhoneMusic,song:JSONObject,mixing:Boolean,toggleMix:()->Unit,showQueue:()->Unit,showTimer:()->Unit){
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val title=m.catalog.resolve(song)
    val timer=m.service
    InsetGroup(verticalPadding=8.dp,spacing=0.dp){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Image(m.art.asImageBitmap(),null,Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f).padding(start=10.dp,end=3.dp)){
                Text(title.title,Modifier.basicMarquee(),style=studioType.titleSmall.copy(fontSize=15.sp),
                    fontWeight=FontWeight.Bold,maxLines=1,color=c.onSurface)
                Text(title.artist+" · "+song.getString("name"),style=studioType.bodySmall,color=c.onSurfaceVariant,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(timer!=null && timer.sleepMinutes!=0){
                val label=if(timer.sleepMinutes==-1)labels.text("播完停止") else musicTime(timer.remaining.toFloat())
                Text(label,Modifier.clip(CircleShape).background(c.primaryContainer).clickable(onClick=showTimer)
                    .padding(horizontal=7.dp,vertical=4.dp),style=studioType.labelSmall,color=c.primary)
            }
            TrackStar(m,song,true)
            IconButton(m::stopSmoothly,Modifier.size(32.dp)){
                Icon(Icons.Default.Close,labels.text("停止"),Modifier.size(24.dp).background(c.surfaceVariant,CircleShape)
                    .padding(4.dp),tint=c.onSurfaceVariant)
            }
        }
        MusicProgress(m,song)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            val tool=Modifier.weight(1f).height(40.dp)
            IconButton(showQueue,tool.semantics {contentDescription=labels.text("待播队列")}){
                MusicIcon("M3 5h18v2H3zM3 11h10v2H3zM3 17h10v2H3zM16 11v9l6-4.5z",c.onSurfaceVariant)
            }
            IconButton(m::cycle,tool.semantics {contentDescription=labels.text(m.mode.label)}){
                if(m.mode==MusicMode.SHUFFLE)
                    MusicIcon("M3 5h3c4 0 7 12 11 12h1v-3l4 4-4 4v-3h-1C11 19 9 7 6 7H3zM3 17h3c1 0 2-1 3-3l1.4 1.6C9 18 8 19 6 19H3zM13 8c1.6-2.2 2.5-3 4-3h1V2l4 4-4 4V7h-1c-1 0-2 1-3 2.6z",c.primary)
                else Box(contentAlignment=Alignment.Center){
                    Glyph(Mark.LOOP,c.primary,23.dp)
                    if(m.loop)Box(Modifier.align(Alignment.BottomEnd).offset(x=4.dp,y=2.dp)
                        .size(13.dp).background(c.primary,CircleShape),contentAlignment=Alignment.Center){
                        Text("1",fontSize=9.sp,lineHeight=10.sp,fontWeight=FontWeight.Bold,color=c.onPrimary)
                    }
                }
            }
            for(next in listOf(false,true)){
                if(next)IconButton({m.play(!m.playing)},Modifier.size(44.dp).background(c.primary,CircleShape),enabled=!m.pending){
                    if(m.pending)CircularProgressIndicator(Modifier.size(19.dp),color=c.onPrimary,strokeWidth=2.dp)
                    else Icon(painterResource(if(m.playing)R.drawable.studio_pause else R.drawable.studio_play),
                        labels.text(if(m.playing)"暂停" else "播放"),Modifier.size(21.dp),tint=c.onPrimary)
                }
                IconButton({m.order?.let {m.jump(it.step(if(next)1 else -1))}},tool
                    .semantics {contentDescription=labels.text(if(next)"下一首" else "上一首")}){
                    MusicIcon(if(next)"M3 5v14l9-7zm9 0v14l9-7z" else "M21 5v14l-9-7zm-9 0v14l-9-7z",c.onSurface)
                }
            }
            IconButton(showTimer,tool.semantics {contentDescription=labels.text("定时关闭")},enabled=timer!=null){
                val ink=if(timer==null)c.outline else if(timer.sleepMinutes==0)c.onSurfaceVariant else c.primary
                Canvas(Modifier.size(19.dp)){
                    val sw=1.6.dp.toPx()
                    drawCircle(ink,radius=size.width/2-sw/2,style=androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    drawLine(ink,center,Offset(center.x,size.height*.22f),sw)
                    drawLine(ink,center,Offset(size.width*.72f,size.height*.63f),sw)
                }
            }
            IconButton(toggleMix,tool.semantics {contentDescription=labels.text("混音")}){
                Glyph(Mark.INSPECTOR,if(mixing)c.primary else c.onSurfaceVariant,21.dp)
            }
        }
    }
}

@Composable internal fun MiniPlayer(s:PhoneStudio,song:JSONObject,open:()->Unit){
    val m=s.music
    val info=m.catalog.resolve(song)
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    InsetGroup(verticalPadding=0.dp,spacing=0.dp){
        Row(Modifier.fillMaxWidth().clickable(onClick=open).heightIn(min=62.dp),verticalAlignment=Alignment.CenterVertically){
            Image(m.art.asImageBitmap(),null,Modifier.size(39.dp).clip(RoundedCornerShape(9.dp)))
            Column(Modifier.weight(1f).padding(start=10.dp)){
                Text(info.title,style=studioType.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(info.artist,style=studioType.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis,color=c.onSurfaceVariant)
            }
            IconButton({m.play(!m.playing)},Modifier.size(42.dp),enabled=!m.pending){
                Icon(painterResource(if(m.playing)R.drawable.studio_pause else R.drawable.studio_play),
                    labels.text(if(m.playing)"暂停" else "播放"),Modifier.size(19.dp),tint=c.primary)
            }
            IconButton({m.order?.let {m.jump(it.step(1))}},Modifier.size(42.dp)
                .semantics {contentDescription=labels.text("下一首")}){
                MusicIcon("M3 5v14l9-7zm9 0v14l9-7z",c.primary)
            }
        }
    }
}

@Composable internal fun MusicMixer(s:PhoneStudio,lib:MobileIndex){
    val m=s.music
    val c=MaterialTheme.colorScheme
    InsetGroup(verticalPadding=5.dp,spacing=0.dp){
        for((name,value) in listOf("主音量" to m.level,"BGM" to m.bgm,"音效" to m.effects,"语音" to m.voice)){
            StudioSliderRow(name,"${(value*100).toInt()}%",value,{
                when(name){"主音量"->m.level=it;"BGM"->m.bgm=it;"音效"->m.effects=it;else->m.voice=it}
                m.mix()
                s.control("mix",m.level,x=m.effects,y=m.voice)
            },0f..1f)
            HorizontalDivider(thickness=.5.dp,color=c.outlineVariant)
        }
        StudioSwitchRow("后台播放",m.background){m.allowBackground(it)}
        if(m.background && m.notificationDenied)
            Label("通知权限未开启，仅在前台播放",Modifier.padding(bottom=6.dp),style=studioType.bodySmall)
        if(s.cut!=null && s.cut!!.items("cues").none {it.optString("kind")=="Voice" && it.id() in lib.resources})
            Label("此演出没有可直接读取的独立语音。",style=studioType.bodySmall)
    }
}
