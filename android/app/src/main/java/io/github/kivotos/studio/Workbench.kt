package io.github.kivotos.studio

import android.graphics.BitmapFactory
import android.content.Intent
import android.net.Uri
import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import kotlin.math.*

// A permit belongs to one composition of the cast. An A -> B -> A sequence
// gets three permits, so a cancelled fit cannot release the next preview.
internal class OrdinaryFraming(key:List<Subject>) {
    data class Subject(val actor:NativeActor,val driver:NativeActor,val motion:SampledAnimation,val clip:String)
    companion object {
        fun key(slots:List<ActorSlot>):List<Subject> {
            return slots.mapNotNull {slot->
                val p=slot.playback ?: return@mapNotNull null
                val take=p.animation
                if(slot.recast!=null || slot.pickup!=null || slot.cafe!=null || take is RecastTrack ||
                    take is CafeTrack || take is ShotCamera || (take is ClipChain && take.joint))return emptyList()
                // Pose edits also replace RigPlayback; they must not reset a hand-positioned view.
                Subject(p.actor,p.driver,take,slot.clipName)
            }
        }
    }
    var ready by mutableStateOf(key.isEmpty())
        private set
    fun complete(){ready=true}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Workbench(studio: ResourceModel,exLink:ExLink?,consumeExLink:(ExLink)->Unit,dark: Boolean,onTheme:()->Unit,language:String,setLanguage:(String)->Unit,resources:@Composable (()->Unit)->Unit) {
    var left by rememberSaveable {mutableStateOf(if(exLink==null)"" else "EX")}
    var right by rememberSaveable {mutableStateOf("")}
    var dialog by rememberSaveable {mutableStateOf("")}
    var lastLeft by rememberSaveable {mutableStateOf("A")}
    var lastRight by rememberSaveable {mutableStateOf("调整")}
    var borrowReturn by rememberSaveable {mutableStateOf("调整")}
    var clipsOpen by rememberSaveable {mutableStateOf(false)}
    var defaultRequested by rememberSaveable {mutableStateOf(exLink!=null)}
    var wideLayout by rememberSaveable {mutableStateOf<Boolean?>(null)}
    val active=studio.active
    LaunchedEffect(exLink) {
        if(exLink!=null){
            defaultRequested=true;left="EX";lastLeft="EX";dialog=""
            if(wideLayout!=true)right=""
            snapshotFlow {studio.busy}.first {!it}
            if(studio.active==null)dialog="资源"
        }
    }
    LaunchedEffect(active,studio.busy,studio.updates.checking) {
        // Automatic preview is lower priority than completing the first
        // catalog snapshot. An explicit user selection can still preempt it.
        if(active!=null && !studio.busy && !studio.updates.checking && !defaultRequested && exLink==null && studio.timelineDonor==null &&
            studio.failure==null && studio.slots.none {it.actor!=null}){
            defaultRequested=true
            studio.openDefault()
        }
    }
    fun consumePendingLink(){exLink?.let(consumeExLink)}
    val labels=LocalLabels.current
    val ctx=LocalContext.current
    fun launchOriginalEx(){
        ctx.startActivity(Intent().setClassName(ctx,STUDIO_UNITY_CLASS)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
    val livePlaybackIdentity=remember(studio){derivedStateOf {studio.workbenchPlaybackIdentity()}}
    val playbackIdentity=livePlaybackIdentity.value
    val transportClock=remember(studio){WorkbenchTransportClock(playbackIdentity)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var foreground by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))}
    DisposableEffect(lifecycle,transportClock) {
        val observer=object:androidx.lifecycle.DefaultLifecycleObserver {
            override fun onPause(owner:androidx.lifecycle.LifecycleOwner){foreground=false;transportClock.forgetEnd()}
            override fun onResume(owner:androidx.lifecycle.LifecycleOwner){foreground=true}
        }
        lifecycle.addObserver(observer)
        onDispose {lifecycle.removeObserver(observer)}
    }
    val shortcuts=remember { FocusRequester() }
    var camera by remember { mutableStateOf(RigCamera(style=StageStyle(grid=true,shadow=true))) }
    val preview=transportClock.preview(playbackIdentity)
    var time by transportClock.seconds
    var playing by rememberSaveable { mutableStateOf(true) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var loop by rememberSaveable { mutableStateOf(true) }
    var trim by transportClock.trim
    var stageWidth by remember { mutableIntStateOf(0) }
    var stageHeight by remember { mutableIntStateOf(0) }
    var tool by rememberSaveable {mutableStateOf(StageTool.OFF)}
    var selectedProp by remember(studio.currentSlot){ mutableStateOf<SceneProp?>(null) }
    val propTarget=selectedProp?.takeIf { it in studio.props }
    val playback=studio.playback
    val members by remember(studio) { derivedStateOf { stageMembers(studio.slots,studio.props) } }
    val duration=workbenchDuration(members)
    val renderer=remember { ActorRenderer { msg -> android.os.Handler(ctx.mainLooper).post { studio.status(msg) } } }
    var viewPreset by rememberSaveable {mutableStateOf("正面")}
    var framing by remember {mutableIntStateOf(0)}
    var exportKind by rememberSaveable { mutableStateOf(OutputKind.GIF) }
    var exportFps by rememberSaveable { mutableIntStateOf(24) }
    val exportScene=studio.recastRequest?.id ?: studio.clipName
    var exportBackground by rememberSaveable(exportScene) { mutableStateOf<String?>(null) }
    var exportColor by rememberSaveable { mutableStateOf("dce8f7") }
    var exportCutoff by rememberSaveable { mutableIntStateOf(128) }
    var exportQuality by rememberSaveable { mutableStateOf("均衡") }
    var showCrop by rememberSaveable { mutableStateOf(false) }
    val exportSession=rememberExportSession(studio)
    val capturing=exportSession.capturing
    val director=members.directorMember(playback)
    val cinematic=director!=null
    val motion=(director?.playback ?: playback)?.animation
    val exExport=studio.recastRequest?.id?.startsWith("ex/")
        ?: (motion?.localDirector!=null || motion?.websiteShot!=null)
    val exScene=exportScene.takeIf {exExport}
    var aspect by rememberSaveable(exExport,exScene) { mutableStateOf(if(exExport)SCREEN_ASPECT else "16:9") }
    var exportResolution by rememberSaveable(exExport,exScene) { mutableIntStateOf(0) }
    val cinematicName=remember {Regex("cut_?in|(?:^|_)exs?[0-9]*(?:_|$)|^ScCutScene|^Story_",RegexOption.IGNORE_CASE)}
    val daylightAllowed=!cinematic && studio.slots.all {it.recast==null && it.jointIdentity==null &&
        it.playback?.animation !is ShotCamera && !cinematicName.containsMatchIn(it.clipName)}
    val stageCamera=if(daylightAllowed || !camera.style.daylight)camera else camera.copy(style=camera.style.copy(daylight=false))
    val exporting=right=="导出"
    val crop=remember(stageWidth,stageHeight,aspect){ExportCrop(stageWidth.coerceAtLeast(1),stageHeight.coerceAtLeast(1),aspect)}
    val outputCrop=if(exporting && aspect==SCREEN_ASPECT){
        remember(ctx,androidx.compose.ui.platform.LocalConfiguration.current){ctx.screenExportCrop()}
    }else crop
    val storySet=studio.recastBackdrop?.visible==true
    val background=exportBackground ?: if(cinematic || storySet)"舞台" else "透明"
    val renderMembers=if(exporting && background!="舞台")members.withoutStorySet() else members
    val stageBackground=camera.style.backgroundColor(dark)
    val solid=0xff000000.toInt() or (exportColor.toIntOrNull(16) ?: 0xdce8f7)
    fun exportOptions(kind:OutputKind):ExportOptions {
        val bg=when(background){"舞台"->stageBackground;"透明"->0;else->solid}
        val (width,height)=outputCrop.pixels(exportResolution,kind)
        return ExportOptions(kind,width,height,exportFps,preview.trim.start*duration,preview.trim.endInclusive*duration,speed,
            if(bg==0 && kind==OutputKind.MP4)solid else bg,exportCutoff,exportQuality,loop)
    }
    val options=exportOptions(exportKind)
    val backgroundLabel=when{background=="舞台"->"沿用舞台";options.background==0->"透明";else->"纯色"}
    val exportCamera=stageCamera.forExport(background,stageBackground)
    val colorValid=exportColor.matches(Regex("[0-9a-fA-F]{6}"))
    val fitKey by remember(studio){derivedStateOf {OrdinaryFraming.key(studio.slots)}}
    val cameraFit=remember(studio,fitKey){OrdinaryFraming(fitKey)}
    val cameraReady=cameraFit.ready
    val readyToExport=cameraReady && stageWidth>0 && stageHeight>0 && options.end>options.start && !studio.busy &&
        studio.slots.all {it.playback!=null} && (background!="纯色" || colorValid)
    fun setRange(start:Float,end:Float) {
        if(duration<=0f)return
        val gap=(1f/exportFps/duration).coerceAtMost(1f)
        val a=start.coerceIn(0f,1f-gap)
        val b=end.coerceIn(gap,1f)
        val next=if(start!=trim.start)minOf(a,b-gap)..b else a..minOf(1f,maxOf(b,a+gap))
        val clamped=time.coerceIn(next.start*duration,next.endInclusive*duration)
        if(next!=trim || clamped!=time)transportClock.invalidateFrames()
        trim=next
        time=clamped
    }
    fun pause(){
        transportClock.invalidateFrames()
        playing=false
    }
    fun seek(value:Float){
        pause()
        time=value.coerceIn(trim.start*duration,trim.endInclusive*duration)
    }
    fun step(forward:Boolean){
        if(duration<=0f)return
        if(exporting)seek(SampleGrid(options).adjacent(time,forward))
        else seek(time+(if(forward)1f else -1f)/exportFps)
    }
    fun toggle(){
        if(duration<=0f)return
        if(playing){pause();return}
        transportClock.forgetEnd()
        if(time>=trim.endInclusive*duration)time=trim.start*duration
        playing=true
    }
    fun frame(view:String){viewPreset=view;framing++}
    fun trimThree(){if(duration>0f)setRange(trim.start,trim.start+3f*speed/duration)}
    fun playOpened(){
        transportClock.restart(studio.workbenchPlaybackIdentity());playing=true
    }
    val pickup=studio.currentSlot.pickup?.takeIf {studio.slots.size==1 && it.active}
    val animations=studio.slots.map {it.playback?.animation}
    SideEffect {
        // Only a successful composition of the current playback can apply
        // a reset. Rebinding this same clock is not a playback command.
        val visibleSolo=if(!playing && foreground && dialog.isEmpty() && !exporting && !exportSession.capturing)
            studio.slots.singleOrNull() else null
        transportClock.applyCommit(playbackIdentity,studio.workbenchPlaybackIdentity(),visibleSolo){playing=true}
    }
    LaunchedEffect(exportFps,duration){setRange(trim.start,trim.endInclusive)}
    LaunchedEffect(cinematic,left=="EX",exExport){if(!exExport && (cinematic || left=="EX"))aspect="16:9"}
    val fittingCrop=crop.takeIf {viewPreset=="适合画幅"}
    val fullStage=left.isEmpty() && right.isEmpty() && !cinematic
    val density=LocalDensity.current
    val face=viewPreset=="面部"
    val following=viewPreset=="角色跟拍" && studio.currentSlot.recast!=null
    val focusRecast=(face || following || viewPreset=="全身检查") && studio.currentSlot.recast!=null
    // A recast can keep the same slot, track and time but replace the followed skeleton.
    val focusActor=playback?.actor.takeIf {face || focusRecast}
    LaunchedEffect(pickup ?: animations,framing,stageWidth,stageHeight,fittingCrop,fullStage,preview.trim.takeIf {fittingCrop!=null},
        studio.slotIndex.takeIf {face || focusRecast},focusActor,cameraFit) {
        if(members.isEmpty() || stageWidth<=0 || stageHeight<=0)return@LaunchedEffect
        val orientation=if(fittingCrop!=null)camera else stageView(viewPreset)
        val inset=fullStage && fittingCrop==null
        val edge=if(inset)with(density){16.dp.roundToPx()} else 0
        val top=if(inset)with(density){76.dp.roundToPx()} else 0
        val bottom=if(inset)with(density){90.dp.roundToPx()} else 0
        val frame=fittingCrop ?: ExportCrop((stageWidth-2*edge).coerceAtLeast(1),(stageHeight-top-bottom).coerceAtLeast(1),
            if(face)"自由" else aspect)
        val fitAspect=(frame.width/frame.height).toFloat()
        val focusTime=preview.seconds
        val subjects=if(face || focusRecast)members.filter {it.playback===playback} else members.withoutStorySet()
        val fitted=withContext(Dispatchers.Default){
            val from=if(focusRecast)focusTime else preview.trim.start*duration
            val until=if(focusRecast)focusTime else preview.trim.endInclusive*duration
            val mark=if(following)subjects.firstOrNull {it.only==null}?.let {StagePose(from).followOrigin(it)} else null
            fitStage(subjects,orientation.copy(follow=mark),fitAspect,from,until,face,(frame.height/stageHeight).toFloat())
        }
        val shortEdge=min(stageWidth,stageHeight)
        val zoom=fitted.zoom*min(frame.width,frame.height).toFloat()/shortEdge
        val shift=(top-bottom)*.66f/(zoom*shortEdge)
        val pitch=fitted.pitch*PI/180
        val yaw=fitted.yaw*PI/180
        camera=fitted.copy(style=camera.style,zoom=zoom,
            panX=fitted.panX-shift*(sin(yaw)*sin(pitch)).toFloat(),
            panY=fitted.panY+shift*cos(pitch).toFloat(),
            panZ=fitted.panZ-shift*(cos(yaw)*sin(pitch)).toFloat())
        cameraFit.complete()
    }
    val frameEpoch=transportClock.frameEpoch
    LaunchedEffect(frameEpoch,playbackIdentity,playing,animations,duration,trim,speed,loop,dialog,capturing,studio.chainStartEnd,foreground,cameraReady) {
        if(!cameraReady || !playing || !foreground || duration<=0f || dialog.isNotEmpty() || capturing)return@LaunchedEffect
        val start=trim.start*duration
        val end=trim.endInclusive*duration
        val span=(trim.endInclusive-trim.start)*duration
        if(span<=0f)return@LaunchedEffect
        var position=(time-start).coerceIn(0f,span).toDouble()
        var last=withFrameNanos { it }
        val pauseAtEnd={transportClock.endedAt(studio.slots.singleOrNull());playing=false}
        while(isActive) {
            val now=withFrameNanos { it }
            position+=(now-last)*1e-9*speed;last=now
            val ended=position>=span && !loop
            if(!ended)position%=span
            val next=if(ended)end else start+position.toFloat()
            // A resumed old frame must not write time or pause after the scene or transport changed.
            if(!transportClock.writeFrame(frameEpoch,playbackIdentity,livePlaybackIdentity.value,
                    playing && foreground && dialog.isEmpty() && !exportSession.capturing,next,ended,pauseAtEnd) || ended)break
        }
    }
    WorkbenchPage(dialog=="资源", resourceContent={
        fun back(){dialog=""}
        BackHandler {back()}
        resources {back()}
    }) {
        val failure=studio.loadFailure
        var dismissed by remember(failure){mutableStateOf(false)}
        if(failure!=null && !dismissed){
            AlertDialog(onDismissRequest={dismissed=true},title={Label("加载失败")},
                text={Label(failure.text,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodyMedium)},
                confirmButton={TextButton({dismissed=true}){Label("关闭")}})
        }
        Surface(color=MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().focusRequester(shortcuts)
                .onPreviewKeyEvent {event->
                    if(event.type==KeyEventType.KeyDown && event.key==Key.Escape && pickup?.cancel()==true)return@onPreviewKeyEvent true
                    if(dialog.isNotEmpty() || event.type!=KeyEventType.KeyDown || event.isCtrlPressed || event.isAltPressed)return@onPreviewKeyEvent false
                    if(left.isNotEmpty() || right.isNotEmpty())return@onPreviewKeyEvent false
                    when(event.key){
                        Key.Spacebar->toggle()
                        Key.DirectionLeft->step(false)
                        Key.DirectionRight->step(true)
                        Key.Slash->if(event.isShiftPressed)dialog="帮助" else left="A"
                        Key.F1->dialog="帮助"
                        else->return@onPreviewKeyEvent false
                    }
                    true
                }.focusable()) {
                val w=maxWidth;val h=maxHeight
                val phone=w<=640.dp
                val compact=w<=900.dp
                val portrait=compact && w<=h
                val edge=if(phone)8.dp else 12.dp
                val top=if(phone)62.dp else 76.dp
                val bottom=90.dp
                val leftWidth=when{!compact->minOf(312.dp,w*.23f);phone->w*.5f;else->312.dp}
                val rightWidth=when{!compact->minOf(324.dp,w*.23f);phone->w*.5f;else->324.dp}
                val hasDrawer=left.isNotEmpty() || right.isNotEmpty()
                val stacked=portrait && hasDrawer
                val previewHeight=minOf((w-32.dp)*9/16,((h-top-bottom)*.4f).coerceAtLeast(0.dp))
                val startMargin=if(!portrait && left.isNotEmpty())leftWidth+22.dp else 16.dp
                val endMargin=if(!portrait && right.isNotEmpty())rightWidth+22.dp else 16.dp
                val title=playback?.let {labels.actorName(it.actor)}
                val c=MaterialTheme.colorScheme
                fun closeLeft(){
                    if(left=="EX"){consumePendingLink();if(studio.busy && studio.canSelect)studio.cancelLoad()}
                    if(left=="C")studio.borrowTarget=null
                    left=""
                }
                fun showLeft(key:String){
                    if(key=="C")borrowReturn=right.ifEmpty {"调整"}
                    if(key!="EX" && left=="EX")closeLeft()
                    if(key!="C" && left=="C")studio.borrowTarget=null
                    if(compact)right=""
                    left=key
                    if(key!="C")lastLeft=key
                }
                fun showRight(key:String){
                    if(compact)closeLeft()
                    if(key=="槽位")selectedProp=null
                    right=key
                    if(key in listOf("调整","舞台","导出"))lastRight=key
                }
                fun open(key:String){
                    when(key){
                        "资源","帮助","时间轴"->dialog=key
                        "导出"->if(exporting)right="" else showRight(key)
                        "调整","舞台","槽位","道具"->showRight(key)
                        else->showLeft(key)
                    }
                }
                LaunchedEffect(compact){
                    if(wideLayout == !compact)return@LaunchedEffect
                    if(compact){
                        if(exLink==null)left=""
                        right=""
                    }else{
                        if(left.isEmpty())left=lastLeft
                        right=lastRight
                    }
                    clipsOpen=!phone
                    wideLayout = !compact
                }
                LaunchedEffect(left,right,dialog){if(!hasDrawer && dialog.isEmpty())shortcuts.requestFocus()}
                BackHandler(enabled=hasDrawer && dialog.isEmpty()){
                    when{
                        left=="C"->{closeLeft();showRight(borrowReturn)}
                        right=="槽位" || right=="道具"->showRight("调整")
                        right.isNotEmpty()->right=""
                        else->closeLeft()
                    }
                }
                val viewSpace=when{
                    stacked->Modifier.padding(start=16.dp,end=16.dp,top=top).fillMaxWidth().height(previewHeight)
                    hasDrawer || cinematic->Modifier.padding(start=startMargin,end=endMargin,top=top,bottom=bottom).fillMaxSize()
                    else->Modifier.fillMaxSize()
                }
                Box(viewSpace,contentAlignment=Alignment.Center) {
                    Box((when {
                        exporting && aspect==SCREEN_ASPECT->Modifier.aspectRatio(outputCrop.viewWidth.toFloat()/outputCrop.viewHeight)
                        cinematic->Modifier.aspectRatio(16f/9)
                        else->Modifier.fillMaxSize()
                    }).then(
                        if(hasDrawer || cinematic)Modifier.clip(MaterialTheme.shapes.small) else Modifier)){
                        AndroidView(factory={context->GLSurfaceView(context).apply {
                            setEGLContextClientVersion(3);preserveEGLContextOnPause=true
                            setEGLConfigChooser(stagePreviewConfig())
                            setRenderer(renderer);renderMode=GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            addOnLayoutChangeListener {_,l,t,r,b,_,_,_,_->stageWidth=r-l;stageHeight=b-t}
                        }},update=stage@{view->
                            // Keep the previous complete GL frame while fitting, but always allow layout.
                            if(!cameraReady)return@stage
                            renderer.frame=StageFrame(playback,preview.seconds,if(exporting)exportCamera else stageCamera,
                                if(exporting)options.background else stageBackground,renderMembers)
                            view.requestRender()
                        },modifier=Modifier.matchParentSize())
                        val target=propTarget?.motion ?: playback
                        val member=members.firstOrNull {it.playback===target && it.only==null}
                        val toolView=if(tool!=StageTool.OFF && camera.follow!=null)
                            camera.trackAt(StagePose(preview.seconds),members.firstOrNull {it.playback===playback && it.only==null},preview.seconds)
                            else camera
                        StageManipulator(Modifier.matchParentSize(),member,if(exporting || studio.busy)StageTool.OFF else tool,
                            propTarget!=null,toolView,preview.seconds,director,
                            {if(propTarget!=null)propTarget.place=it else studio.currentSlot.place=it},
                            {pan,zoom,multi->
                                camera=if(multi)camera.drag(pan.x/stageWidth.coerceAtLeast(1),pan.y/stageHeight.coerceAtLeast(1))
                                    .copy(zoom=(camera.zoom*zoom).coerceIn(.2f,6f))
                                else camera.copy(yaw=(camera.yaw-pan.x*.35f)%360f,pitch=(camera.pitch+pan.y*.25f)%360f)
                            },::pause,{},
                            pickup=pickup?.takeIf {foreground && !exporting && !studio.busy && dialog.isEmpty() && propTarget==null},
                            onPickupPlay={playing=true;loop=true})
                        if(playback!=null && stageWidth>0 && stageHeight>0 && (exporting || showCrop)){
                            CropGuide(crop,Modifier.matchParentSize())
                            if(!compact || showCrop)Glass(Modifier.align(Alignment.BottomStart).padding(9.dp)){
                                Label(SampleGrid(options).specLabel(labels,backgroundLabel),Modifier.padding(horizontal=8.dp,vertical=4.dp),
                                    style=MaterialTheme.typography.labelSmall,maxLines=2)
                            }
                        }
                        if(members.isEmpty() && !studio.busy && !hasDrawer)
                            Box(Modifier.padding(bottom=bottom).fillMaxSize()){
                                StudioCover(dark,active?.let {"本机${it.region.label} · ${it.version}"},{showLeft("A")},{showLeft("EX")},{open("资源")})
                            }
                    }
                }
                if(!cinematic && !exporting && (!compact || !hasDrawer) && playback!=null){
                    Box(Modifier.padding(start=startMargin,end=endMargin,top=top,bottom=bottom).fillMaxSize()){
                        Canvas(Modifier.matchParentSize()){
                            val mark=c.outline.copy(alpha=.40f)
                            for(i in 0..3){
                                val x=if(i%2==0)0f else size.width
                                val y=if(i<2)0f else size.height
                                val corner=Offset(x,y)
                                drawLine(mark,corner,corner.copy(x=x+(if(i%2==0)1 else -1)*14.dp.toPx()))
                                drawLine(mark,corner,corner.copy(y=y+(if(i<2)1 else -1)*14.dp.toPx()))
                            }
                        }
                        Column(Modifier.align(Alignment.BottomStart).padding(start=12.dp,end=12.dp,bottom=if(phone)27.dp else 7.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Box(Modifier.size(3.dp,18.dp).background(Sky))
                                Label(title.orEmpty(),Modifier.padding(start=7.dp),style=MaterialTheme.typography.titleSmall,maxLines=1)
                                if(studio.slots.size>1)Label("槽位 ${studio.slotIndex+1}",Modifier.padding(start=6.dp),style=MaterialTheme.typography.labelSmall)
                            }
                            val clip=remember(studio.clipName,playback.driver.key){
                                studio.clipName.split(" → ").joinToString(" → "){clipCaption(it,playback.driver.key)}
                            }
                            val displayed=when{
                                playback.animation is BattleSequence<*>->labels.text(ExPlayback.STAGE_SEQUENCE.label)+" · "+clip
                                playback.animation.localDirector?.timeline?.bodyPreview!=null->labels.text(ExPlayback.STAGE_PREVIEW.label)+" · "+clip
                                else->clip
                            }
                            Text(displayed,Modifier.clickable{showLeft("A");clipsOpen=true}.padding(horizontal=10.dp,vertical=7.dp),
                                style=MaterialTheme.typography.labelSmall.copy(fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,
                                    letterSpacing=0.sp),color=c.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        Row(Modifier.align(Alignment.BottomEnd).padding(end=11.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically) {
                            Glyph(Mark.HAND,size=12.dp)
                            Label("单指旋转 · 双指缩放",Modifier.padding(start=5.dp),style=MaterialTheme.typography.labelSmall,maxLines=1)
                        }
                        val tools=if(phone) Modifier.align(Alignment.TopCenter) else Modifier.align(Alignment.TopEnd).padding(top=7.dp,end=if(right.isEmpty())46.dp else 0.dp)
                        StudioViewTools(viewPreset,::frame,tool.takeIf {studio.slots.size>1 || studio.props.isNotEmpty() || it!=StageTool.OFF},{tool=it},phone,tools) {
                            if(studio.slots.size==1 && !studio.busy && (pickup!=null || studio.props.isEmpty())){
                                ToolButton(Mark.HAND,if(pickup==null)"提起学生" else if(pickup.holding)"放下" else "提起",{
                                    tool=StageTool.OFF
                                    if(pickup!=null){
                                        if(pickup.holding)pickup.drop() else pickup.resume()
                                        loop=true;playOpened()
                                    } else studio.startPickup(language,choose={
                                        studio.recastShelf.select("动作","formation")
                                        studio.recastShelf.keep=true
                                        showLeft("换人")
                                    }){loop=true;playOpened()}
                                },active=pickup?.holding==true)
                            }
                        }
                    }
                }
                if(studio.busy && !hasDrawer){
                    Glass(Modifier.align(Alignment.BottomCenter).padding(start=12.dp,end=12.dp,bottom=bottom+12.dp).widthIn(max=460.dp)){
                        Column(Modifier.padding(10.dp)){
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Row(verticalAlignment=Alignment.CenterVertically){Label(studio.message,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,maxLines=2);Chip("取消加载",studio::cancelLoad)}
                        }
                    }
                }
                if(!compact || !hasDrawer)for(isLeft in listOf(true,false)){
                    if((if(isLeft)left else right).isEmpty()){
                        Glass(Modifier.align(if(isLeft)Alignment.TopStart else Alignment.TopEnd).padding(start=edge,end=edge,top=top),11) {
                            ToolButton(if(isLeft)Mark.LEFT else Mark.RIGHT,if(isLeft)"显示模型库" else "显示检查器",
                                {if(isLeft)showLeft(lastLeft) else showRight(lastRight)},size=if(phone)38.dp else 35.dp)
                        }
                    }
                }
                StudioTopBar(studio,w,dark,onTheme,language,setLanguage,labels::actorName,::open,exporting,
                    Modifier.align(Alignment.TopCenter).padding(start=if(phone)8.dp else 16.dp,end=if(phone)8.dp else 16.dp,top=edge).fillMaxWidth())
                val besideDrawer=compact && !portrait && hasDrawer && w>=560.dp
                val timelineSpace=when{
                    besideDrawer->Modifier.padding(start=startMargin,end=endMargin,bottom=10.dp).fillMaxWidth()
                    phone->Modifier.padding(start=8.dp,end=8.dp,bottom=8.dp).fillMaxWidth()
                    else->Modifier.padding(bottom=10.dp).width((w*.54f).coerceIn(440.dp,760.dp))
                }
                StudioTimeline(preview.seconds,duration,preview.trim,options,playing,studio.chainStartEnd,{toggle()},{loop=!loop},
                    {studio.toggleClipChain(!studio.chainStartEnd)},{speed=it},{seek(it)},{a,b->setRange(a,b)},{dialog="时间轴"},
                    Modifier.align(Alignment.BottomCenter).then(timelineSpace),besideDrawer)
                fun drawerArea(isLeft:Boolean):Modifier {
                    if(stacked)return Modifier.padding(start=8.dp,end=8.dp,top=top+previewHeight+10.dp,bottom=bottom).fillMaxSize()
                    return Modifier.align(if(isLeft)Alignment.TopStart else Alignment.TopEnd)
                        .padding(start=edge,end=edge,top=top,bottom=if(besideDrawer)8.dp else 84.dp)
                        .width(if(isLeft)leftWidth else rightWidth).fillMaxHeight()
                }
                val short=compact && h<=750.dp
                if(left.isNotEmpty()){
                    WorkbenchDrawer(true,left,studio.slotIndex,studio.web.wikiCatalog.size,compact,short,::showLeft,
                        {showRight(lastRight)},::closeLeft,drawerArea(true)){
                        val showClips=left in listOf("A","B") && studio.driver!=null
                        val clipHeight=if(stacked)(h-top-bottom-previewHeight-10.dp) else h-top-(if(compact)8.dp else 84.dp)
                        Box(Modifier.weight(1f).fillMaxWidth()){
                            when(left){
                                "A","B","C"->ActorPicker(studio,left,{left},{
                                    dialog.isEmpty() && canChangeTabAfterFailure(studio.loadFailure,failure,dismissed)
                                },{
                                    !exportSession.capturing && right!="导出"
                                },::showLeft,{dialog="资源"}){
                                    if(left=="C"){closeLeft();showRight(borrowReturn)}
                                }
                                "EX"->LocalCutInPanel(studio,exLink,::consumePendingLink,{dialog="资源"},::launchOriginalEx){
                                    playOpened()
                                    if(compact)left=""
                                }
                                "换人"->RecastPanel(studio,::open,{
                                    tool=StageTool.OFF;selectedProp=null;loop=true
                                    val preset=when {
                                        studio.recastRequest?.id?.startsWith("furniture/")==true->cafeCamera(studio.slots.first().clipName)
                                        studio.slots.size==1->"正面"
                                        else->"合照"
                                    }
                                    frame(preset);playOpened()
                                    if(compact)left=""
                                },::seek,::frame,{time},{trim.start*duration..trim.endInclusive*duration},
                                    pickupPlay={tool=StageTool.OFF;loop=true;playOpened()},launchUnity=::launchOriginalEx)
                                "咖啡厅"->CafeLibrary(studio){
                                    frame(it);playOpened()
                                }
                                "联合"->JointPanel(studio,{index->studio.changeSlot(index);showLeft("A")},
                                    {studio.recastShelf.select("结算","groups");showLeft("换人")},{open("资源")}){
                                    frame("合照");playOpened()
                                }
                                "内置道具"->BuiltinPropLibrary(studio,{showRight("道具")},{selectedProp=it;showRight("道具")},{
                                    selectedProp=null;playOpened()
                                })
                            }
                        }
                        if(showClips)ClipPicker(studio,clipsOpen,{clipsOpen=!clipsOpen},
                            (clipHeight*.57f).coerceIn(112.dp,215.dp),{showLeft("EX")},::playOpened,::launchOriginalEx)
                    }
                }
                if(right.isNotEmpty()) {
                    WorkbenchDrawer(false,right,studio.slotIndex,0,compact,short,::showRight,{showLeft(lastLeft)},{right=""},drawerArea(false)){
                        when(right){
                            "槽位"->Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                                TextButton({showRight("调整")}){Label("‹  "+labels.text("调整"))}
                                studio.slots.forEachIndexed {i,slot ->
                                    TextButton({studio.changeSlot(i)}){Label((if(i==studio.slotIndex)"● " else "")+"${i+1}　"+labels.actorName(slot.actor))}
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState())){
                                    TextButton(studio::addSlot,enabled=!studio.busy && studio.slots.size<4){Label("添加槽位")}
                                    TextButton(studio::removeSlot,enabled=!studio.busy && studio.slots.size>1){Label("移除当前槽")}
                                }
                                val slot=studio.currentSlot
                                StageToolPicker(tool){tool=it}
                                PlacementFields(slot.place){slot.place=it}
                                TextButton({showRight("道具")}){Label("道具与家具")}
                            }
                            "道具"->PropPanel(studio,{showLeft("C")},{showLeft("内置道具")},propTarget,{selectedProp=it},
                                {StageToolPicker(tool){tool=it}}){showRight("调整")}
                            "舞台"->Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)){
                                val style=camera.style
                                fun change(value:StageStyle){camera=camera.copy(style=value)}
                                StudioHeading("外观",Mark.CUBE)
                                Choice("着色",listOf("无光","柔光","线框"),style.shading,{change(style.copy(shading=it))}){if(it=="无光")"原版无光照" else it}
                                if(director?.playback?.animation?.localDirector!=null){
                                    Label("开启演出效果后，柔光使用可读取的本机灯光，工作室背景可显示原镜头景深。",
                                        style=MaterialTheme.typography.labelSmall)
                                }
                                if(daylightAllowed && style.shading!="线框"){
                                    StudioSwitchRow("动漫日光",style.daylight){change(style.copy(daylight=it))}
                                    if(style.daylight){
                                        StudioSliderRow("日光方向","${style.sunAngle.toInt()}°",style.sunAngle,{change(style.copy(sunAngle=it))},-180f..180f)
                                        StudioSliderRow("暗面强度","${(style.shade*100).roundToInt()}%",style.shade,{change(style.copy(shade=it))},0f..1f)
                                        StudioSliderRow("边缘光","${(style.rim*100).roundToInt()}%",style.rim,{change(style.copy(rim=it))},0f..1f)
                                        StudioSliderRow("曝光","${(style.exposure*100).roundToInt()}%",style.exposure,{change(style.copy(exposure=it))},.5f..1.5f)
                                    }
                                }
                                StudioSwitchRow("平滑描边",style.outline){change(style.copy(outline=it))}
                                if(style.outline){
                                    StudioSliderRow("线宽","%.0f%%".format(style.outlineWidth),style.outlineWidth,
                                        {change(style.copy(outlineWidth=it))},valueRange=0f..200f)
                                    ColorField("颜色",style.outlineColor){change(style.copy(outlineColor=it))}
                                }
                                StudioHeading("环境",Mark.FRONT)
                                Choice("背景",listOf("工作室","透明","纯色","色键"),style.background,{change(style.copy(background=it))}){it}
                                if(style.background=="纯色")ColorField("底色 RGB",style.rgb){change(style.copy(rgb=it))}
                                StudioSwitchRow("地面网格",style.grid){change(style.copy(grid=it))}
                                StudioSwitchRow("地面阴影",style.shadow){change(style.copy(shadow=it))}
                                StudioHeading("摄像机",Mark.FIT)
                                StudioSegmented("",views.map {it.first},viewPreset,::frame){it}
                                StudioDisclosure("更多选项"){
                                    StudioSegmented("",listOf("侧面","背面","俯视","合照"),viewPreset,::frame){it}
                                    StageToolPicker(tool){tool=it}
                                    StudioSwitchRow("显示取景框",showCrop){showCrop=it}
                                }
                                TextButton({open("资源")}){Label("本机游戏资源")}
                            }
                            "调整"->if(playback!=null)RigEditor(playback,studio,{showRight("槽位")},{showRight("道具")},{showLeft("C")})
                                else TextButton({showLeft("A")}){Label("选择角色 A")}
                            "导出"->if(playback!=null)ExportPanel(playback,renderMembers,exportCamera,outputCrop,::exportOptions,
                                readyToExport,{exportKind=it},exportSession,
                                matteValid=colorValid || (background=="舞台" && stageBackground!=0)) {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    StudioHeading("画幅",Mark.FIT)
                                    Spacer(Modifier.weight(1f))
                                    Label("${options.width} × ${options.height}",style=MaterialTheme.typography.labelSmall)
                                }
                                val ratios=listOf("1:1","4:3","16:9","自由")
                                StudioSegmented("",if(exExport)listOf(SCREEN_ASPECT)+ratios else ratios,aspect,{
                                    aspect=it
                                    if(it==SCREEN_ASPECT)exportResolution=0
                                }){it}
                                if(!cinematic)Chip("适配取景框",{frame("适合画幅")},viewPreset=="适合画幅",modifier=Modifier.fillMaxWidth())
                                StudioSegmented("分辨率",listOf(0,256,480,720),exportResolution,{exportResolution=it}){if(it==0)"原始精度" else it.toString()}
                                StudioSegmented("帧率",listOf(15,24,30,60),exportFps,{exportFps=it}){it.toString()}
                                StudioHeading("背景",Mark.CUBE)
                                StudioSegmented("",listOf("透明","舞台","纯色"),background,{exportBackground=it}){if(it=="舞台")"沿用舞台" else it}
                                if(background=="纯色"){
                                    OutlinedTextField(exportColor,{exportColor=it.take(6)},label={Label("底色 RGB")},singleLine=true,isError=!colorValid)
                                }
                                StudioDisclosure("高级导出选项"){
                                    StudioSwitchRow("显示取景框",showCrop){showCrop=it}
                                    StudioSegmented("长边",listOf(0,256,360,480,512,720),exportResolution,{exportResolution=it}){if(it==0)"原始精度" else it.toString()}
                                    Choice("调色",listOf("快速","均衡","精细"),exportQuality,{exportQuality=it}){it}
                                    if(exportOptions(OutputKind.GIF).background==0)StudioSliderRow("透明阈值",exportCutoff.toString(),exportCutoff.toFloat(),
                                        {exportCutoff=it.roundToInt()},valueRange=0f..255f)
                                    if(background=="透明" || (background=="舞台" && stageBackground==0)){
                                        Label("导出 H.264 视频，透明区域使用所选底色",style=MaterialTheme.typography.labelSmall)
                                        OutlinedTextField(exportColor,{exportColor=it.take(6)},label={Label("底色 RGB")},singleLine=true,isError=!colorValid)
                                    }
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
                                    StudioHeading("片段裁剪",Mark.CLIP)
                                    TextButton(::trimThree,enabled=duration>0f){Label("裁成 3 秒",style=MaterialTheme.typography.labelSmall)}
                                    TextButton({setRange(0f,1f)}){Label("重置范围",style=MaterialTheme.typography.labelSmall)}
                                }
                                Label("%.2f → %.2f s · %.2f×".format(options.start,options.end,speed),style=MaterialTheme.typography.labelMedium)
                                StudioSegmented("预览格式",OutputKind.entries.toList(),exportKind,{exportKind=it}){if(it==OutputKind.PNG)"PNG ZIP" else it.name}
                                Label(SampleGrid(options).specLabel(labels,backgroundLabel),style=MaterialTheme.typography.labelSmall)
                                TextButton({dialog="时间轴"}){Label("时间轴")}
                            }else Label("请等待所有角色与道具载入，并选择有时长的动作。",Modifier.padding(14.dp))
                        }
                    }
                }
                when(dialog){
                    "帮助"->StudioHelp({dialog=""}){destination->
                        dialog=""
                        if(destination=="导出")showRight(destination) else open(destination)
                    }
                    "时间轴"->StudioModalSheet("时间轴",{dialog=""},fraction=.49f) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
                            StudioSwitchRow("起止段连播",studio.chainStartEnd,studio::toggleClipChain)
                            RangeSlider(preview.trim,{setRange(it.start,it.endInclusive)})
                            Label("%.2f – %.2f s".format(preview.trim.start*duration,preview.trim.endInclusive*duration))
                            Row(Modifier.horizontalScroll(rememberScrollState())){
                                TextButton(::trimThree,enabled=duration>0f){Label("裁成 3 秒")}
                                TextButton({setRange(0f,1f)}){Label("重置范围")}
                            }
                            Choice("倍速",listOf(.25f,.5f,.75f,1f,1.25f,1.5f,2f),speed,{speed=it}) {it.toString().removeSuffix(".0")+"×"}
                            Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
                                TextButton({step(false)}) {Label("上一帧")}
                                Text("%.3f s".format(preview.seconds))
                                TextButton({step(true)}) {Label("下一帧")}
                            }
                            StudioSwitchRow("循环",loop){loop=it}
                        }
                    }
                }
            }
        }
    }
}

// Keep the resource and stage slots separate while retaining the Workbench above them.
@Composable
internal inline fun WorkbenchPage(showResources:Boolean,
    crossinline resourceContent:@Composable ()->Unit,crossinline stageContent:@Composable ()->Unit) {
    key(showResources) {
        if(showResources)resourceContent() else stageContent()
    }
}

internal fun exEntries(row:JSONObject?,field:String):List<JSONObject> {
    val entries=row?.optJSONArray(field) ?: return emptyList()
    return List(entries.length()) { entries.getJSONObject(it) }.filter {field!="cutins" || it.optJSONObject("shot")!=null}
}

private fun findExStudent(roster:List<JSONObject>,name:String):JSONObject? {
    fun normalize(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
    val key=normalize(name)
    return roster.firstOrNull { it.optString("id")==key } ?: roster.firstOrNull { row ->
        listOf("studio","dev","en","zh","ja").any {normalize(row.optString(it)).equals(key,true)}
    }
}

private fun resolveExKey(keys:List<String>,roster:List<JSONObject>,name:String):String? {
    keys.find {it.equals(name,true)}?.let {return it}
    val student=findExStudent(roster,name)
    val dev=student?.optString("dev") ?: name
    val expected=exEntries(student,"cutins").map {
        it.optString("source").lowercase().substringBeforeLast("_cutin","").substringBeforeLast("_ex")
    }
    return keys.find {key -> key.equals(dev,true) || key.equals("${dev}_original",true) ||
        expected.any {it.equals(key,true)}}
}

private fun matchesExCut(name:String,query:String):Boolean {
    val source=query.removePrefix("JP ")
    return name.equals(source,true) || name.endsWith("_${source}_cutin",true)
}

internal fun matchesExBattle(name:String,query:String):Boolean {
    val source=query.removePrefix("JP ")
    if(name.equals(source,true))return true
    val suffix=name.lowercase().substringAfterLast("_exs","").trimStart('_')
    if(source.equals("skill",true))return name.contains("_Exs",true)
    if(!source.startsWith("Exs",true) || !name.contains("_Exs",true))return false
    val number=source.drop(3).trimStart('_')
    return suffix.equals(number,true) || number.toIntOrNull()?.let {it==suffix.toIntOrNull()}==true
}

@Composable
private fun LocalCutInPanel(studio:ResourceModel,link:ExLink?,consumeLink:()->Unit,resources:()->Unit,launchUnity:()->Unit,opened:()->Unit) {
    val labels=LocalLabels.current
    val catalog=studio.active
    val roster=studio.web.students
    val atlas=rememberPortraits()
    val names=labels.characters
    val keys=remember(catalog) {catalog?.localDirectorKeys().orEmpty()}
    val initial=studio.driver?.key.orEmpty()
    val current=remember(catalog,initial){roster.find {studio.web.findLocalKey(it).equals(initial,true)}}
    var studentId by rememberSaveable(catalog?.region,initial){mutableStateOf(current?.getString("id").orEmpty())}
    var local by rememberSaveable(catalog?.region,initial){mutableStateOf(if(current==null)keys.firstOrNull {it.equals(initial,true)}.orEmpty() else "")}
    var nativeList by rememberSaveable {mutableStateOf(local.isNotEmpty())}
    var search by rememberSaveable {mutableStateOf("")}
    var linkError by rememberSaveable {mutableStateOf("")}
    fun selectLocal(key:String) {
        local=key;studentId="";nativeList=true;linkError=""
        studio.loadEx(key)
    }
    LaunchedEffect(link,catalog){
        if(catalog==null)return@LaunchedEffect
        val request=link
        if(request==null){
            if(local.isNotEmpty() && studio.timelineDonor!=local && !studio.busy)studio.loadEx(local)
            return@LaunchedEffect
        }
        linkError=""
        fun unavailable(value:String){
            linkError=labels.text("找不到链接指定的资源")+" · "+labels.text(catalog.region.label)+" · "+value
            consumeLink()
        }
        snapshotFlow {studio.busy}.first {!it}
        val wiki=studio.web.wikiCatalog
        fun findModel(name:String)=wiki.find {it.getString("id").equals(name,true)}
        val entry=request.websiteId ?: request.wikiId
        if(entry!=null){
            val row=if(request.websiteId!=null)roster.find {it.getString("id")==entry}
                else roster.singleOrNull {it.optString("studio").equals(entry,true)}
            val actor=if(request.actor==null)row else findExStudent(roster,request.actor) ?: findModel(request.actor)
            val cuts=exEntries(row,"cutins")
            val hint=request.cut
            val first=hint==null || request.websiteId==null &&
                (hint.equals("EX1",true) || hint.equals("Exs_Cutin",true) || hint.equals("Cutin",true))
            val cut=if(first)cuts.firstOrNull() else cuts.find {matchesExCut(it.getString("source"),hint.orEmpty())}
            val battle=request.sequence?.let {name->exEntries(row,"battles").find {matchesExBattle(it.getString("source"),name)}}
            studentId=row?.optString("id").orEmpty();local="";nativeList=false
            when{
                row==null->unavailable(entry)
                actor==null->unavailable(request.actor.orEmpty())
                cut==null->unavailable(hint ?: entry)
                request.sequence!=null && battle==null->unavailable(request.sequence)
                else->{consumeLink();studio.websiteCut(row,cut,battle,opened,actor,launchUnity)}
            }
            return@LaunchedEffect
        }
        val query=requireNotNull(request.donor)
        val donor=resolveExKey(keys,roster,query)
        if(donor==null){unavailable(query);return@LaunchedEffect}
        local=donor;studentId="";nativeList=true
        if(studio.timelineDonor!=donor){
            studio.loadEx(donor)
            snapshotFlow {studio.busy}.first {!it}
            if(studio.timelineDonor!=donor){consumeLink();return@LaunchedEffect}
        }
        if(request.actor==null && request.cut==null && request.sequence==null){consumeLink();return@LaunchedEffect}
        val actor=if(request.actor==null)donor else {
            val key=request.actor.lowercase()
            key.takeIf {catalog.hasModel(it)}
                ?: (findModel(request.actor) ?: findExStudent(roster,request.actor))?.let {studio.web.findLocalKey(it)}
                ?: "${key}_original".takeIf {catalog.hasModel(it)}
        }
        val cut=if(request.cut==null)studio.timelines.firstOrNull() else studio.timelines.find {matchesExCut(it.name,request.cut)}
        val battle=request.sequence?.let {hint->studio.battleClips.find {matchesExBattle(it,hint)}}
        when{
            actor==null->unavailable(request.actor.orEmpty())
            cut==null->unavailable(request.cut ?: query)
            request.sequence!=null && battle==null->unavailable(request.sequence)
            else->{
                consumeLink()
                if(battle!=null || cut.canPreviewWithoutCamera)
                    studio.localStageCut(donor,cut.name,opened,battle,actor,cut.canPreviewWithoutCamera)
                else studio.playUnityCutIn(donor,cut,actor,launchUnity)
            }
        }
    }
    DisposableEffect(Unit){onDispose {studio.clearEx()}}
    val student=roster.find {it.getString("id")==studentId}
    val assets=studio.timelines.takeIf {studio.timelineDonor==local}.orEmpty()
    val phases=exEntries(student,"cutins")
    val casts=exEntries(student,"battles")
    val cuts=if(student==null)assets.map {it.name} else phases.map {it.getString("source")}
    val battles=if(student!=null)casts.map {it.getString("source")} else studio.battleClips.takeIf {studio.timelineDonor==local}.orEmpty()
    var phase by rememberSaveable(studentId,local){mutableIntStateOf(0)}
    var chain by rememberSaveable(studio.slotIndex){mutableStateOf(studio.playback?.animation is BattleSequence<*>)}
    var cast by rememberSaveable(studentId,local){mutableIntStateOf(0)}
    val selected=phase.coerceIn(0,maxOf(0,cuts.lastIndex))
    val battle=cast.coerceIn(0,maxOf(0,battles.lastIndex))
    val main=if(student==null)assets.getOrNull(selected) else null
    val issue=main?.authoredMotionIssue
    val canPlay=cuts.isNotEmpty() && !studio.busy && catalog!=null
    val motionOnly=main?.canPreviewWithoutCamera==true
    val sequence=chain && issue==null && battles.isNotEmpty()
    val route=exPlayback(cuts.isNotEmpty(),sequence,BuildConfig.HAS_UNITY_PLAYER,true,motionOnly)
    fun playOriginal(originalActor:Boolean){
        if(student!=null){
            studio.websiteCut(student,phases.getOrNull(selected),casts.getOrNull(battle).takeIf {sequence},opened,
                linkedActor=student.takeIf {originalActor},launchUnity=launchUnity)
        }else if(main!=null){
            val target=local.takeIf {originalActor}
            if(route==ExPlayback.NATIVE_SINGLE)studio.playUnityCutIn(local,main,target,launchUnity)
            else if(route.playable)studio.localStageCut(local,main.name,opened,battles.getOrNull(battle).takeIf {sequence},target,motionOnly)
        }
    }
    fun playBattle(){
        if(student!=null)studio.websiteCut(student,null,casts.getOrNull(battle),opened)
        else battles.getOrNull(battle)?.let {studio.playLooseBattle(local,it,opened)}
    }
    val matches=remember(roster,search,nativeList,keys,labels){
        val needle=search.trim()
        if(nativeList)keys.filter {it.contains(needle,true) || names.optJSONArray(it)?.toString()?.contains(needle,true)==true}
        else roster.filter {row->listOf("id","studio","zh","ja","dev","en").any {row.optString(it).contains(needle,true)}
            || labels.studentName(row).contains(needle,true)}.map {it.getString("id")}
    }
    val rosterById=remember(roster){roster.associateBy {it.getString("id")}}
    val grid=rememberLazyGridState()
    LaunchedEffect(search,nativeList,studentId,local){grid.scrollToItem(0)}
    LazyVerticalGrid(GridCells.Fixed(2),Modifier.fillMaxSize(),state=grid,contentPadding=PaddingValues(12.dp),
        horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        item(span={GridItemSpan(maxLineSpan)}){Column{
            if(catalog==null)Chip("连接本机游戏资源",resources,modifier=Modifier.fillMaxWidth())
            if(linkError.isNotEmpty())Label(linkError,style=MaterialTheme.typography.bodySmall)
            if(student!=null || local.isNotEmpty()){
                val key=student?.let {studio.web.findLocalKey(it)} ?: local
                val title=student?.let {labels.studentName(it)} ?: labels.actorName(local)
                Column(Modifier.fillMaxWidth().border(1.dp,MaterialTheme.colorScheme.outlineVariant,MaterialTheme.shapes.medium).padding(10.dp),
                    verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Portrait(atlas,names.optJSONArray(key.lowercase())?.optInt(3,-1) ?: -1,36)
                        Column(Modifier.weight(1f)){
                            Label("技能来源角色",style=MaterialTheme.typography.labelSmall)
                            Text(title,style=MaterialTheme.typography.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        if(catalog!=null)Label(catalog.region.label,style=MaterialTheme.typography.labelSmall)
                    }
                    if(student!=null)keys.firstOrNull {it.equals(key,true)}?.let {donor->
                        Chip("查看本机版本",{selectLocal(donor)},enabled=!studio.busy,modifier=Modifier.fillMaxWidth())
                    }
                    if(cuts.isNotEmpty()){
                        MenuChoice("EX 动画",cuts.indices.toList(),selected,{phase=it}) {i->
                            if(student!=null)"技能特写 ${i+1} · %.2f s".format(phases[i].optDouble("duration",0.0))
                            else (if(assets[i].canPreviewWithoutCamera)labels.text("仅动作")+" · " else "")+
                                cuts[i]+" · %.2f s".format(assets[i].duration)
                        }
                        if(main!=null)StudioDisclosure("演出镜头"){
                            for(track in main.tracks)for(clip in track.clips)
                                Label("${track.kind}　${clip.prefabName ?: clip.label}　%.3f – %.3f".format(clip.start,clip.start+clip.length),
                                    style=MaterialTheme.typography.bodySmall)
                        }
                        if(motionOnly)Label("本机原镜头为空",style=MaterialTheme.typography.bodySmall)
                        if(issue!=null && !motionOnly){
                            Label(issue,style=MaterialTheme.typography.bodySmall)
                        }else if(!route.playable){
                            Label(route.label,style=MaterialTheme.typography.bodySmall)
                        }else{
                            Label(route.menuLabel(student!=null),style=MaterialTheme.typography.bodySmall)
                            Button({playOriginal(false)},Modifier.fillMaxWidth().heightIn(min=34.dp),enabled=canPlay,
                                shape=MaterialTheme.shapes.small,contentPadding=PaddingValues(6.dp)){
                                Icon(Icons.Default.PlayArrow,null,Modifier.size(16.dp))
                                Label("用当前角色播放",style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold)
                            }
                            Chip("用原角色播放",{playOriginal(true)},enabled=canPlay,modifier=Modifier.fillMaxWidth())
                        }
                        if(battles.isNotEmpty()){
                            if(issue==null)StudioSwitchRow("工作台连播 EX 特写与技能",chain){chain=it}
                            if(sequence)Label("可拖动和导出，暂不支持 Unity 原生连播",style=MaterialTheme.typography.bodySmall)
                            if(battles.size>1)MenuChoice("技能动作",battles.indices.toList(),battle,{cast=it}){i->battles[i]}
                            Chip("在工作台单独播放技能动作",::playBattle,enabled=!studio.busy && catalog!=null,modifier=Modifier.fillMaxWidth())
                        }
                    }else if(!studio.busy && local.isNotEmpty())Chip("重新加载",{studio.loadEx(local)})
                }
            }
            if(studio.busy)Row(verticalAlignment=Alignment.CenterVertically){
                LinearProgressIndicator(Modifier.weight(1f))
                TextButton({consumeLink();studio.cancelLoad()}){Label("取消加载")}
            }
            if(studio.message.isNotBlank())Label(studio.message,Modifier.padding(vertical=4.dp),style=MaterialTheme.typography.labelSmall,maxLines=3)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Label("EX 角色速选",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                Chip("角色",{nativeList=false},!nativeList)
                Chip("本机",{nativeList=true},nativeList)
                Text(matches.size.toString(),style=MaterialTheme.typography.labelSmall)
            }
            StudioSearch(search,{search=it},"搜索 EX 角色…",Modifier.padding(vertical=5.dp))
            if(matches.isEmpty())Label("当前服缺少此资源",style=MaterialTheme.typography.bodySmall)
        }}
        items(matches,key={it}){id->
            val row=if(nativeList)null else rosterById[id]
            val key=row?.let {studio.web.findLocalKey(it) ?: it.optString("dev")} ?: id
            val index=names.optJSONArray(key.lowercase())?.optInt(3,-1) ?: -1
            GalleryRow(row?.let {labels.studentName(it)} ?: labels.actorName(id),"",atlas,index,studio.canSelect,
                assigned=if(id==studentId || id==local)"B" else ""){
                if(row==null)selectLocal(id)
                else {
                    studentId=id;local="";linkError="";studio.clearEx()
                    phase=0;cast=0
                }
                search=""
            }
        }
    }
}

@Composable
internal fun rememberPortraits():androidx.compose.ui.graphics.ImageBitmap? {
    val context=LocalContext.current
    return remember(context) {
        try {
            context.assets.open("student-portraits.webp").use {BitmapFactory.decodeStream(it)?.asImageBitmap()}
        } catch (_: java.io.IOException) {
            null // The source-only checkout uses generic avatars.
        }
    }
}

@Composable internal fun Portrait(atlas:androidx.compose.ui.graphics.ImageBitmap?,index:Int,dpSize:Int){
    val circle=androidx.compose.foundation.shape.CircleShape
    Box(Modifier.size(dpSize.dp).clip(circle).background(MaterialTheme.colorScheme.surface).border(2.dp,Color.White,circle).padding(2.dp),contentAlignment=Alignment.Center){
        if(atlas==null || index !in 0 until 16*17 || atlas.width<16 || atlas.height<17)Icon(Icons.Default.Person,null) else Canvas(Modifier.fillMaxSize().clip(circle)){
            val w=atlas.width/16;val h=atlas.height/17
            drawImage(atlas,IntOffset(index%16*w,index/16*h),IntSize(w,h),IntOffset.Zero,IntSize(size.width.toInt(),size.height.toInt()))
        }
    }
}

@Composable
internal fun GalleryRow(title:String,detail:String,atlas:androidx.compose.ui.graphics.ImageBitmap?,index:Int,
                        enabled:Boolean,assigned:String="",hasEx:Boolean=false,open:()->Unit) {
    val c=MaterialTheme.colorScheme
    val shape=MaterialTheme.shapes.small
    Row(Modifier.fillMaxWidth().height(39.dp).clip(shape)
        .background(if(assigned.isEmpty())c.surfaceContainerLow else c.primaryContainer)
        .border(1.dp,if(assigned.isEmpty())c.outlineVariant else c.primary,shape).clickable(enabled=enabled,onClick=open)
        .padding(horizontal=5.dp),horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(7.dp)).background(c.surfaceVariant),contentAlignment=Alignment.Center){
            if(atlas==null || index !in 0 until 16*17 || atlas.width<16 || atlas.height<17)Icon(Icons.Default.Person,null,Modifier.size(18.dp),tint=c.onSurfaceVariant)
            else Canvas(Modifier.fillMaxSize()){
                val w=atlas.width/16;val h=atlas.height/17
                drawImage(atlas,IntOffset(index%16*w,index/16*h),IntSize(w,h),IntOffset.Zero,IntSize(size.width.toInt(),size.height.toInt()))
            }
        }
        Column(Modifier.weight(1f)){
            Text(title,style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(detail.isNotEmpty())Text(detail,fontSize=9.sp,lineHeight=12.sp,color=c.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(assigned.isNotEmpty() || hasEx)Text(assigned.ifEmpty {"EX"},fontSize=9.sp,color=c.primary,fontWeight=FontWeight.Bold)
    }
}

@Composable
internal fun FilterPill(title:String,selected:Boolean,click:()->Unit){
    val c=MaterialTheme.colorScheme
    val shape=androidx.compose.foundation.shape.CircleShape
    Box(Modifier.clip(shape).background(if(selected)c.primaryContainer else c.surfaceVariant)
        .border(1.dp,if(selected)Sky else Color.Transparent,shape).clickable(onClick=click).padding(horizontal=7.dp,vertical=3.dp)){
        Text(LocalLabels.current.text(title),color=if(selected)c.onPrimaryContainer else c.onSurfaceVariant,
            fontSize=10.sp,lineHeight=14.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
    }
}

@Composable
private fun BoxScope.ActorPicker(studio:ResourceModel,slot:String,liveSlot:()->String,
                                 allowInteraction:()->Boolean,mayQueue:()->Boolean,
                                 changeSlot:(String)->Unit,resources:()->Unit,selected:()->Unit){
    var search by rememberSaveable {mutableStateOf("")}
    var library by rememberSaveable {mutableStateOf("角色")}
    var school by rememberSaveable {mutableStateOf("全部")}
    var variant by rememberSaveable {mutableStateOf("全部")}
    var more by remember {mutableStateOf(false)}
    val context=LocalContext.current
    val labels=LocalLabels.current
    val language=labels.language
    val names=labels.characters
    val catalog=studio.active
    val priorStage=studio.hasPriorGameScene
    var startNew by rememberSaveable(slot,catalog?.version,catalog?.region?.name,priorStage){mutableStateOf(false)}
    val fresh=priorStage && slot=="A" && startNew
    val mayPick=studio.canSelect && (!priorStage || fresh) && allowInteraction()
    val source=studio.web
    val atlas=rememberPortraits()
    val groups=remember(catalog){catalog?.actors.orEmpty()}
    val listed=library=="角色"
    val rows=when(library){"本机"->emptyList();"EX"->source.students;else->source.wikiCatalog}
    val extra=remember(catalog,rows){rows.any {it.has("deviceKey")}}
    val recentAdditions=studio.updates.notices[catalog?.region]?.recent.orEmpty()
    val exSources=remember(source){source.students.mapTo(mutableSetOf()){it.getString("studio")}}
    val localNames=remember(catalog,rows){rows.associate {it.getString("id") to source.findLocalKey(it)}}
    val featured=buildList {
        add("全部")
        if(recentAdditions.isNotEmpty())add(FRESH_TAG)
        if(extra)add(DISCOVERED_TAG)
        addAll(listOf("NPC","Default","Swimsuit","Dress","Band","Maid","带道具","有 EX 动画"))
    }
    LaunchedEffect(extra,recentAdditions,listed,school,variant){
        if(listed){
            if(variant==FRESH_TAG && recentAdditions.isEmpty() || variant==DISCOVERED_TAG && !extra)variant="全部"
            if(school==DISCOVERED_TAG && !extra)school="全部"
        }
    }
    val dresses=remember(source,catalog,featured){
        source.wikiCatalog.flatMap {row->row.getJSONArray("tags").let {tags->List(tags.length(),tags::getString)}}
            .distinct().filterNot {it in featured || it.all(Char::isDigit)}
    }
    val schools=remember(source,catalog){listOf("全部")+source.wikiCatalog.map {it.getString("school")}.distinct().sorted()}
    fun tagName(tag:String)=source.variants.optJSONObject(tag)?.optString(language) ?: labels.text(tag)
    val matches=remember(rows,localNames,search,school,variant,language,recentAdditions){
        val terms=java.text.Normalizer.normalize(search,java.text.Normalizer.Form.NFKC).lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotEmpty)
        rows.filter {row->
            val id=row.getString("id")
            val words=if(listed)row.optString("search") else listOf("dev","zh","ja","en","ko","id","studio").joinToString(" "){row.optString(it)}
            val key=localNames[id].orEmpty()
            terms.all {term->words.contains(term,true) || key.contains(term,true) || names.optJSONArray(key)?.toString()?.contains(term,true)==true} &&
                (!listed || ((school=="全部" || school==row.optString("school")) && when(variant){
                    "全部"->true
                    "带道具"->row.optBoolean("props")
                    "有 EX 动画"->id in exSources
                    FRESH_TAG->key in recentAdditions
                    "换装"->row.optString("skin").isNotEmpty()
                    else->row.getJSONArray("tags").let {tags->(0 until tags.length()).any {tags.getString(it)==variant}}
                }))
        }
    }
    val localMatches=remember(groups,search){
        groups.keys.filter {it.contains(search.trim(),true) || names.optJSONArray(it)?.toString()?.contains(search.trim(),true)==true}
            .sortedWith(compareBy({!names.has(it)},{it}))
    }
    val prefs=remember {context.getSharedPreferences("workbench",android.content.Context.MODE_PRIVATE)}
    val pickScope=rememberCoroutineScope()
    val visibleLibrary=library
    val recentKey="recent/${catalog?.region?.name}/$visibleLibrary"
    var recentRevision by remember {mutableIntStateOf(0)}
    fun readRecent(key:String)=prefs.getString(key,"").orEmpty().lines().filter(String::isNotEmpty)
    val recent=remember(recentKey,recentRevision){readRecent(recentKey)}
    // Only a committed request updates its own history. The opposite tab, or a new
    // library, may already be visible by then. Disposal cancels this UI delivery.
    fun completion(side:String,id:String?):()->Unit {
        val request=ActorPickerRequest(side,recentKey,id)
        return {
            pickScope.launch {
                request.deliver(liveSlot(),::readRecent,{key,items->
                    prefs.edit().putString(key,items.joinToString("\n")).apply()
                    recentRevision++
                },selected)
            }
        }
    }
    fun mayChangeTab()=allowInteraction() && studio.canChangeActorTab && (!studio.busy || mayQueue())
    fun pick(id:String,row:JSONObject?){
        if(!mayPick || !allowInteraction() || !studio.canSelect || library!=visibleLibrary || studio.active!==catalog)return
        if(catalog==null){resources();return}
        // The tab click writes left synchronously; this card can arrive before recomposition.
        val side=actorPickerTarget(slot,liveSlot(),mayChangeTab() && !priorStage) ?: return
        val commit=completion(side,id)
        when(visibleLibrary){
            "本机"->studio.select(id,groups.getValue(id),side=="A",side=="C",fresh,commit)
            "EX"->studio.website(requireNotNull(row),side=="A",side=="C",fresh,commit)
            else->studio.wiki(requireNotNull(row),side=="A",!row.has("file"),side=="C",fresh,commit)
        }
    }
    fun openDocument(uri:android.net.Uri){
        if(slot!=liveSlot() || !allowInteraction())return
        studio.importGlb(uri,slot=="A",slot=="C",completion(slot,null))
    }
    val importer=rememberLauncherForActivityResult(LocalDocumentPicker()){uri->
        if(uri!=null)openDocument(uri)
    }
    val c=MaterialTheme.colorScheme
    val grid=rememberLazyGridState()
    LaunchedEffect(library,school,variant,search){grid.scrollToItem(0)}
    fun assigned(key:String?):String {
        if(key==null || catalog==null)return ""
        val origin="${catalog.region.name}/${catalog.version}"
        fun same(rig:NativeActor?)=rig?.origin==origin && key.equals(rig.key,true)
        return listOfNotNull("A".takeIf {same(studio.actor)},"B".takeIf {same(studio.driver)}).joinToString("/")
    }
    val footerHeight=48.dp
    LazyVerticalGrid(GridCells.Fixed(2),Modifier.fillMaxSize().padding(bottom=footerHeight),state=grid,contentPadding=PaddingValues(horizontal=10.dp,vertical=6.dp),
        horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        item(span={GridItemSpan(maxLineSpan)}){Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
            Row(Modifier.fillMaxWidth().height(44.dp).background(c.surfaceVariant,MaterialTheme.shapes.small).padding(3.dp),
                horizontalArrangement=Arrangement.spacedBy(3.dp)){
                if(slot=="C")Label("借用角色 C",Modifier.padding(8.dp),style=MaterialTheme.typography.titleSmall)
                else for(id in listOf("A","B")){
                    val chosen=id==slot
                    Column(Modifier.weight(1f).fillMaxHeight().clip(MaterialTheme.shapes.small)
                        .background(if(chosen)c.surface else Color.Transparent).clickable(enabled=mayChangeTab()){
                            if(mayChangeTab())changeSlot(id)
                        }
                        .padding(horizontal=8.dp),verticalArrangement=Arrangement.Center){
                        Text(labels.text(if(id=="A")"角色 A" else "动作 B"),fontWeight=FontWeight.Bold,fontSize=11.sp,lineHeight=14.sp,
                            color=if(chosen)c.primary else c.onSurfaceVariant,maxLines=1)
                        Text(labels.actorName(if(id=="A")studio.actor else studio.driver),style=MaterialTheme.typography.labelSmall,
                            color=c.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
            if(priorStage){
                Label("舞台来自其他服或版本，请先在角色 A 中选择新建舞台",style=MaterialTheme.typography.bodySmall)
                if(slot=="A"){
                    Chip("用下一位本服角色新建舞台",{startNew=!startNew},startNew,!studio.busy,Modifier.fillMaxWidth())
                    if(startNew)Label("载入成功后才替换整组角色和道具。",style=MaterialTheme.typography.labelSmall)
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StudioSearch(search,{search=it},"搜索角色、学院或服装…",Modifier.weight(1.7f))
                if(listed)Box(Modifier.weight(1f)){
                    MenuChoice("",schools,school,{school=it}){
                        if(it=="全部")labels.text("全部学院") else source.schools.optJSONObject(it)?.optString(language) ?: labels.text(it)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    if(listed)for(value in featured)FilterPill(tagName(value),variant==value){variant=value}
                    else{
                        FilterPill("角色",false){library="角色"}
                        FilterPill(if(library=="EX")"EX技能动画" else "本机",true){library="角色"}
                    }
                }
                Box{
                    Row(Modifier.clickable{more=true}.padding(horizontal=4.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(if(listed && variant !in featured)tagName(variant) else labels.text("更多"),fontSize=10.sp,fontWeight=FontWeight.Bold,color=c.primary)
                        Glyph(Mark.DOWN,c.primary,size=12.dp)
                    }
                    DropdownMenu(more,{more=false}){
                        DropdownMenuItem(text={Label("本机游戏资源")},onClick={more=false;resources()})
                        DropdownMenuItem(text={Label("导入 GLB")},enabled=studio.canSelect && (slot!="B" || studio.actor!=null),
                            onClick={more=false;importer.launch(arrayOf("*/*"))})
                        val local=studio.localDocuments.filter {slot=="B" || it.body}
                        if(local.isNotEmpty()){
                            HorizontalDivider()
                            Label("本次导入",Modifier.padding(horizontal=12.dp,vertical=4.dp),
                                style=MaterialTheme.typography.labelSmall)
                            local.forEachIndexed {i,doc->
                                DropdownMenuItem(text={Text("${i+1} · "+doc.label,maxLines=1,overflow=TextOverflow.Ellipsis)},
                                    enabled=studio.canSelect && (slot!="B" || studio.actor!=null),
                                    onClick={more=false;openDocument(doc.document)})
                            }
                            DropdownMenuItem(text={Label("清除本次导入列表")},enabled=!studio.busy,
                                onClick={studio.clearLocalDocuments();more=false})
                            HorizontalDivider()
                        }
                        for((key,title) in listOf("角色" to "角色","EX" to "EX 角色速选","本机" to "其他内部资源")){
                            DropdownMenuItem(text={Label(title)},onClick={more=false;library=key;search=""})
                        }
                        HorizontalDivider()
                        for(value in listOf("换装")+dresses)DropdownMenuItem(text={Text(tagName(value))},
                            onClick={library="角色";variant=value;more=false})
                    }
                }
            }
            if(catalog==null)Chip("连接本机游戏资源",resources,modifier=Modifier.fillMaxWidth())
            if(if(library=="本机")localMatches.isEmpty() else matches.isEmpty())Label("没有匹配的模型",style=MaterialTheme.typography.bodySmall)
        }}
        if(library=="本机")items(localMatches,key={it}){key->
            GalleryRow(labels.actorName(key),studio.actorHint(key)?.let(labels::text) ?: key,
                atlas,names.optJSONArray(key)?.optInt(3,-1) ?: -1,
                mayPick,assigned(key)){pick(key,null)}
        }else items(matches,key={it.getString("id")}){row->
            val id=row.getString("id")
            val key=localNames[id]
            val title=row.optJSONObject("names")?.optString(language) ?: labels.studentName(row)
            val index=names.optJSONArray(key.orEmpty().lowercase())?.optInt(3,-1) ?: -1
            val detail=studio.actorHint(key)?.let(labels::text) ?: when{
                catalog!=null && key==null->labels.text(catalog.modelStatus(source.actorKey(row)).hint)
                key in recentAdditions->labels.text(FRESH_TAG)+" · "+key
                row.has("deviceKey")->labels.text(DISCOVERED_TAG)+" · "+key
                !listed->row.getString("dev")
                else->row.optString("student",id.removePrefix("NPC "))+" · "+tagName(row.getJSONArray("tags").optString(0))
            }
            GalleryRow(title,detail,atlas,index,mayPick,assigned(key),!listed || id in exSources){pick(id,row)}
        }
    }
    // These sibling areas never cover the grid or replace a recent card with Cancel.
    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(footerHeight).clipToBounds().padding(horizontal=8.dp),
        verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.weight(1f).clipToBounds().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
            Label("最近选择",style=MaterialTheme.typography.labelSmall)
            for(id in recent){
                val row=rows.firstOrNull {it.getString("id")==id}
                if(row!=null || (library=="本机" && id in groups)){
                    val key=localNames[id] ?: id
                    val name=if(row==null)labels.actorName(id) else row.optJSONObject("names")?.optString(language) ?: labels.studentName(row)
                    Row(Modifier.clickable(enabled=mayPick){pick(id,row)}.padding(horizontal=4.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Portrait(atlas,names.optJSONArray(key)?.optInt(3,-1) ?: -1,23)
                        Text(name,style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Row(Modifier.weight(1f).fillMaxHeight().clipToBounds(),verticalAlignment=Alignment.CenterVertically){
            if(studio.busy){
                Column(Modifier.weight(1f)){
                    Label(studio.message,style=MaterialTheme.typography.bodySmall,maxLines=1)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                IconButton(studio::cancelLoad){Icon(Icons.Default.Close,labels.text("取消加载"))}
            }
        }
    }
}

@Composable
internal fun <T> MenuChoice(label:String,values:List<T>,selected:T,change:(T)->Unit,display:(T)->String){
    var open by remember {mutableStateOf(false)}
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        if(label.isNotEmpty())Label(label,Modifier.widthIn(max=116.dp),style=MaterialTheme.typography.labelMedium,maxLines=2)
        Box(Modifier.weight(1f)){
            Row(Modifier.fillMaxWidth().heightIn(min=33.dp).clip(MaterialTheme.shapes.small)
                .border(1.dp,c.outlineVariant,MaterialTheme.shapes.small).clickable(enabled=values.isNotEmpty()){open=true}
                .padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                Label(display(selected),Modifier.weight(1f),style=MaterialTheme.typography.labelSmall,maxLines=1)
                Glyph(Mark.DOWN,c.onSurfaceVariant,13.dp)
            }
            if(values.size<=16)DropdownMenu(open,{open=false}){
                values.forEach {value->DropdownMenuItem(text={Label(display(value))},onClick={change(value);open=false})}
            }else if(open)androidx.compose.ui.window.Dialog(onDismissRequest={open=false}){
                Glass(Modifier.fillMaxWidth()){
                    LazyColumn(Modifier.heightIn(max=420.dp).padding(8.dp)){
                        items(values.size){i->
                            val value=values[i]
                            DropdownMenuItem(text={Label(display(value))},onClick={change(value);open=false},
                                trailingIcon={if(value==selected)Text("✓",color=c.primary)})
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> Choice(label:String,values:List<T>,selected:T,change:(T)->Unit,display:(T)->String){
    if(values.size in 2..4 || label in listOf("倍速","长边"))StudioSegmented(label,values,selected,change,display)
    else MenuChoice(label,values,selected,change,display)
}

@Composable
private fun CropGuide(crop:ExportCrop,modifier:Modifier) {
    Canvas(modifier) {
        val left=crop.left.toFloat()
        val top=crop.top.toFloat()
        val width=crop.width.toFloat()
        val height=crop.height.toFloat()
        val bottom=top+height
        val right=left+width
        val shade=Color.Black.copy(alpha=.30f)
        drawRect(shade,size=Size(size.width,top))
        drawRect(shade,Offset(0f,bottom),Size(size.width,top))
        drawRect(shade,Offset(0f,top),Size(left,height))
        drawRect(shade,Offset(right,top),Size(left,height))
        val border=1.dp.toPx()
        val edge=Color(0xff9ee3ff)
        drawRect(Color.Black.copy(alpha=.55f),Offset(left,top),Size(width,height),style=Stroke(border*3))
        drawRect(edge,Offset(left,top),Size(width,height),style=Stroke(border))
        for(i in 1..2) {
            val x=left+width*i/3
            val y=top+height*i/3
            drawLine(edge.copy(alpha=.65f),Offset(x,top),Offset(x,bottom),border)
            drawLine(edge.copy(alpha=.65f),Offset(left,y),Offset(right,y),border)
        }
    }
}

@Composable
private fun ExportPanel(playback:RigPlayback,members:List<StageMember>,camera:RigCamera,crop:ExportCrop,
                        optionsFor:(OutputKind)->ExportOptions,ready:Boolean,selected:(OutputKind)->Unit,
                        session:ExportSession,matteValid:Boolean,settings:@Composable ()->Unit) {
    val context=LocalContext.current
    val labels=LocalLabels.current
    fun start(options:ExportOptions){
        if(session.start(context,labels,playback,members,camera,crop,options))selected(options.kind)
    }
    val enabled=ready && session.available
    val message=session.delivery.message
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(4.dp)){
        settings()
        if(!ready)Label("请等待所有角色与道具载入，并选择有时长的动作。",style=MaterialTheme.typography.labelSmall)
        Button({start(optionsFor(OutputKind.GIF))},Modifier.fillMaxWidth(),enabled=enabled,
            shape=MaterialTheme.shapes.small,contentPadding=PaddingValues(8.dp)){
            Glyph(Mark.EXPORT,MaterialTheme.colorScheme.onPrimary)
            Label("导出 GIF",Modifier.padding(start=5.dp),style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold)
        }
        val movie=optionsFor(OutputKind.MP4)
        val webm=optionsFor(OutputKind.WEBM)
        val mp4Supported=rememberVideoSupport(movie)
        val webmSupported=rememberVideoSupport(webm)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Chip("PNG ZIP",{start(optionsFor(OutputKind.PNG))},enabled=enabled,modifier=Modifier.weight(1f))
            Chip("WebM",{start(webm)},enabled=enabled && webmSupported==VideoSupport.READY,modifier=Modifier.weight(1f))
            Chip("MP4",{start(movie)},enabled=enabled && mp4Supported==VideoSupport.READY && matteValid,modifier=Modifier.weight(1f))
        }
        for(state in VideoSupport.entries){
            if(state==VideoSupport.READY)continue
            val disabled=listOfNotNull("WebM".takeIf {webmSupported==state},"MP4".takeIf {mp4Supported==state})
            if(disabled.isNotEmpty())Label(disabled.joinToString(" / ")+" · "+labels.text(state.message),
                style=MaterialTheme.typography.labelSmall)
        }
        if(movie.background!=optionsFor(OutputKind.GIF).background)Label("导出 H.264 视频，透明区域使用所选底色",style=MaterialTheme.typography.labelSmall)
        if(message.isNotBlank() && session.available)Label(message,style=MaterialTheme.typography.bodySmall)
    }
}
