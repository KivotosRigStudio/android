package io.github.kivotos.studio

import android.content.pm.ActivityInfo
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.SaveableStateHolder
import kotlinx.coroutines.delay
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.util.Locale
import kotlin.math.roundToInt

private val modes=listOf("角色","动作","EX 演出","同台","咖啡厅","家具与道具","三维演出","音乐","资源与设置")

internal val stageTabs=listOf("三维演出","同台","咖啡厅","家具与道具","音乐")
internal val CinemaBlack=Color(0xff0d0e12)
private const val CinemaAspect=16f/9f
internal val LocalPortrait=staticCompositionLocalOf {false}
internal val LocalWorkSheet=staticCompositionLocalOf<MutableState<(@Composable ()->Unit)?>> {error("Missing workbench")}

@Composable internal fun PhoneWorkbench(s:PhoneStudio) {
    val labels=remember(s.language){StudioLabels(s.activity,s.language,"phone-labels.tsv")}
    val pages=rememberSaveableStateHolder()
    val sheet=remember {mutableStateOf<(@Composable ()->Unit)?>(null)}
    LaunchedEffect(s.musicRequest){if(s.musicRequest>0)sheet.value=null}
    val photo=if(s.music.track!=null)s.index?.actors?.get(s.role.body)?.optInt("portrait")?:0 else 0
    val artwork=s.portraits[photo]
    LaunchedEffect(photo,artwork,s.language,s.graphics,s.music.track!=null){
        if(photo!=0 && artwork==null)s.portrait(photo,512)
        s.music.updateMetadata(artwork,s.language)
    }
    CompositionLocalProvider(LocalLabels provides labels) {
        MaterialTheme(colorScheme=studioColors(s.dark),typography=studioType,shapes=studioShapes) {
            val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0
            // Unity draws behind the display cutout. Only the controls avoid that area.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val portrait = maxHeight >= maxWidth
                val compact=maxWidth<780.dp
                val overlay=sheet.value!=null || s.export.visible || s.export.cropping || s.help || s.full || s.left || s.right ||
                    portrait && (s.drawer>0 || s.pickingPart)
                // Unity registers above Activity's default callback. Give open layers first refusal.
                if(Build.VERSION.SDK_INT>=33 && !typing && overlay){
                    DisposableEffect(s.activity){
                        val dispatcher=s.activity.onBackInvokedDispatcher
                        val back=OnBackInvokedCallback {s.activity.onBackPressedDispatcher.onBackPressed()}
                        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY,back)
                        onDispose {dispatcher.unregisterOnBackInvokedCallback(back)}
                    }
                }
                LaunchedEffect(portrait){
                    if(!portrait && !s.full && s.panel!="换件")s.left=true
                }
                LaunchedEffect(portrait,compact,s.left,s.right,s.panel) {
                    if(s.full)return@LaunchedEffect
                    if(portrait){
                        s.left=false
                        s.right=false
                    }else if(s.panel=="换件"){
                        s.panel="角色";s.right=true;s.look.panel=false
                        if(compact)s.left=false
                    }else if(compact && s.left && s.right)s.right=false
                }
                CompositionLocalProvider(LocalPortrait provides portrait,LocalWorkSheet provides sheet,
                    LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    when {
                        s.export.cropping->CropEditor(s)
                        s.full->FullStage(s)
                        else->{
                            if(portrait)PortraitWorkbench(s,pages,typing)
                            else LandscapeWorkbench(s,pages,typing,compact)
                            sheet.value?.invoke()
                            if(s.help)StudioHelp({s.help=false},"phone-guide.json"){topic->
                                s.help=false
                                s.right=false
                                when(topic){
                                    "timing","trim"->if(!s.ready)s.browse("动作") else {s.left=false;s.drawer=0}
                                    "save"->if(s.ready && !s.loading)s.export.show() else s.browse("资源与设置")
                                    "adjust"->if(s.ready && !s.fixed){
                                        if(portrait)s.browse("换件") else {s.left=false;s.right=true;s.look.panel=false}
                                    }else s.browse("角色")
                                    else->s.browse(when(topic){
                                        "file","device"->"资源与设置"
                                        "motion","pickup"->"动作"
                                        "exPlay"->"EX 演出"
                                        "furniture","partner"->"咖啡厅"
                                        "story"->"三维演出"
                                        "slots","pair"->"同台"
                                        "attach"->"家具与道具"
                                        else->"角色"
                                    })
                                }
                            }
                            if(s.export.visible)ExportPane(s)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun Modifier.studioViewport(s:PhoneStudio):Modifier {
    val view=LocalView.current
    val graphics=s.graphics
    return onGloballyPositioned { p->
        val root=view.rootView
        if(graphics.isNotEmpty() && p.size.width>0 && p.size.height>0){
            val at=p.positionInWindow()
            val w=root.width.toFloat()
            val h=root.height.toFloat()
            s.setViewport(at.x/w,1f-(at.y+p.size.height)/h,p.size.width/w,p.size.height/h)
        }
    }
}

@Composable internal fun StageView(s:PhoneStudio,modifier:Modifier,cinema:Boolean=false,onTap:()->Unit) {
    val tap by rememberUpdatedState(onTap)
    val view=LocalView.current
    Box(modifier.pointerInput(s.full){
        detectTapGestures(onTap={tap()},onDoubleTap={
            if(s.ready && !s.loading){s.control("camera");view.studioConfirm()}
        })
    }.pointerInput(Unit){awaitEachGesture {
        val press=awaitFirstDown(requireUnconsumed=false)
        val pickup=s.formationClip!=0
        if(pickup)s.control("grab",x=press.position.x/size.width,y=1-press.position.y/size.height)
        do {
            val e=awaitPointerEvent()
            val pan=e.calculatePan()
            if(e.changes.size>1)s.control("zoom",e.calculateZoom(),x=-pan.x/size.height*.52f,y=pan.y/size.height*.52f)
            else if(pan.getDistance()>0f)s.control("orbit",x=-pan.x/density*.42f,y=pan.y/density*.42f)
            if(pan.getDistance()>1f || e.changes.size>1)e.changes.forEach {it.consume()}
        } while(e.changes.any {it.pressed})
        if(pickup)s.control("drop")
    }},contentAlignment=Alignment.Center){
        // Unity is a separate SurfaceView. Paint only outside the centered camera rect.
        if(cinema)Spacer(Modifier.matchParentSize().drawBehind {
            val w=minOf(size.width,(size.height*CinemaAspect).roundToInt().toFloat())
            val h=minOf(size.height,(size.width/CinemaAspect).roundToInt().toFloat())
            val x=((size.width-w)/2).roundToInt().toFloat()
            val y=((size.height-h)/2).roundToInt().toFloat()
            clipRect(x,y,x+w,y+h,ClipOp.Difference){drawRect(CinemaBlack)}
        })
        val frame=if(cinema)Modifier.aspectRatio(CinemaAspect) else Modifier.fillMaxSize()
        Box(frame.studioViewport(s))
    }
}

@Composable internal fun StageStatus(s:PhoneStudio) {
    if(s.status.isNotBlank())Glass(Modifier.padding(horizontal=8.dp)){
        Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            if(s.loading)CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp)
            Label(s.status,Modifier.weight(1f,false),style=studioType.bodyMedium,maxLines=4)
            if(!s.loading)ToolButton(Mark.CLOSE,"关闭",{s.status=""},size=40.dp)
        }
    }
}

@Composable private fun FullStage(s:PhoneStudio) {
    val initialLandscape=!LocalPortrait.current || s.cut!=null || s.stage!=null
    var landscape by remember {mutableStateOf(initialLandscape)}
    DisposableEffect(landscape){
        s.activity.requestedOrientation=if(landscape)ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        onDispose {s.activity.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED}
    }
    var shown by remember {mutableStateOf(true)}
    var touch by remember {mutableIntStateOf(0)}
    BackHandler {s.full=false}
    LaunchedEffect(shown,touch){if(shown){delay(2000);shown=false}}
    Box(Modifier.fillMaxSize()){
        StageView(s,Modifier.fillMaxSize(),cinema=s.cinema){shown=!shown}
        androidx.compose.animation.AnimatedVisibility(shown,Modifier.align(Alignment.BottomCenter),
            enter=androidx.compose.animation.fadeIn(),exit=androidx.compose.animation.fadeOut()){
            Glass(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))
                .padding(16.dp),28){
                Row(Modifier.padding(5.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    PlayButton(s){touch++}
                    ToolButton(Mark.ROTATE,"切换横竖屏",{touch++;landscape=!landscape},size=48.dp)
                    ToolButton(Mark.FIT,"退出全屏",{s.full=false},size=48.dp,caption=LocalLabels.current.text("退出全屏"))
                }
            }
        }
    }
}

@Composable internal fun LibraryPage(s:PhoneStudio,pages:SaveableStateHolder){
    val lib=s.index
    val name=s.panel
    val paired=name=="角色" || name=="动作" || name=="EX 演出"
    if(name=="资源与设置" || lib==null){
        SettingsPane(s)
        return
    }
    Column(Modifier.fillMaxSize()){
        if(paired)PairSlots(s)
        if(LocalPortrait.current && (name=="动作" || name=="EX 演出"))
            SwitchTabs(listOf("EX 演出","动作"),name){s.browse(it)}
        if(LocalPortrait.current && name in stageTabs)StageTabs(s)
        Box(Modifier.weight(1f)){
            pages.SaveableStateProvider(lib.region.slug+"/"+name+"/"+s.side){
                when(name){
                    "角色"->ActorPane(s,lib)
                    "动作"->ActionPane(s,lib)
                    "EX 演出"->CutPane(s,lib)
                    "换件"->if(s.fixed || s.role.body==0)EmptyCast(s) else CastPane(s)
                    "三维演出"->StagePane(s,lib)
                    "同台"->JointPane(s,lib)
                    "咖啡厅","家具与道具"->FurniturePane(s,lib)
                    "音乐"->MusicPane(s,lib)
                }
            }
        }
    }
}

@Composable private fun LandscapeWorkbench(s:PhoneStudio,pages:SaveableStateHolder,typing:Boolean,compact:Boolean) {
    val showRight=s.right && (!compact || !s.left)
    BackHandler(!typing && (showRight || s.left)){
        if(showRight)s.right=false else {s.left=false;s.pickingPart=false;s.side="身体"}
    }
    BoxWithConstraints(Modifier.fillMaxSize()){
        val width=(maxWidth*.33f).coerceIn(248.dp,346.dp)
        StageView(s,Modifier.fillMaxSize(),cinema=s.cinema){if(s.ready){s.left=false;s.right=false}}
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(7.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(!typing)PhoneBar(s,compact,showRight)
            Row(Modifier.fillMaxWidth().weight(1f)) {
                if(s.left)Glass(Modifier.fillMaxHeight().width(width)){ LibraryPage(s,pages) }
                Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.BottomCenter) {
                    Column(horizontalAlignment=Alignment.CenterHorizontally){
                        StageStatus(s)
                        if(s.hasSeats)SeatStrip(s)
                        if(s.ready && !s.playing && !typing)StepTools(s)
                    }
                }
                if(showRight)Glass(Modifier.fillMaxHeight().width(width)){
                    if(s.look.panel || s.fixed)LookPane(s) else CastPane(s)
                }
            }
            if(s.ready && !typing)Playback(s)
        }
    }
}

internal fun PhoneStudio.title(labels:StudioLabels):String {
    imports.firstOrNull()?.let {return it.name.substringBeforeLast('.').replace('_',' ')}
    stage?.let {return it.title(language).removePrefix("Timeline_").replace('_',' ').ifBlank {labels.text("三维演出")}}
    group?.let {
        val name=it.title(language)
        if(name.isNotBlank() && '_' !in name)return labels.text(name)
        return labels.text(when(groupKind){"cafe"->"咖啡厅";"prop","object"->"家具与道具";else->"同台"})
    }
    val r=role
    if(r.body==0)return "Kivotos Rig Studio"
    fun actor(id:Int)=actorName(id).substringBefore(" · ").replace('_',' ')
    val source=cut?.optInt("root")?:r.source
    if(cut!=null && cast.size>1)return actor(source)+" EX"
    val pair=if(source==r.body || source==0)actor(r.body) else actor(r.body)+" × "+actor(source)
    if(cut!=null)return "$pair EX"
    val clip=index?.clips?.get(formationClip.takeIf {it!=0}?:r.clip)?:return pair
    val motion=if(clip.getString("name").endsWith("Formation_Idle",true)){
        val space=if(language=="ko" || language=="en")" " else ""
        labels.text("编队")+space+labels.text("待机").lowercase(Locale.ROOT)
    }else labels.text(motionKind(clip))
    return "$pair · $motion"
}

@Composable private fun PhoneBar(s:PhoneStudio,compact:Boolean,showRight:Boolean) {
    var menu by remember {mutableStateOf(false)}
    val labels=LocalLabels.current
    val r=s.role
    Glass {
        Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            Box {
                Row(Modifier.clip(studioShapes.small).clickable {menu=true}.padding(4.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Image(painterResource(R.drawable.studio_mark),null,Modifier.size(28.dp))
                    Label(s.panel,Modifier.widthIn(max=if(compact)96.dp else 158.dp),style=studioType.titleSmall,maxLines=1)
                    Glyph(Mark.DOWN)
                }
                DropdownMenu(menu,{menu=false}){
                    for(name in modes) DropdownMenuItem(text={Label(name,style=studioType.titleSmall)},
                        leadingIcon={if(name==s.panel)Glyph(Mark.NEXT,Sky)}, onClick={
                            menu=false;s.browse(name)
                        })
                }
            }
            ToolButton(Mark.LEFT,"资源库",{s.left=!s.left},active=s.left,size=40.dp)
            Column(Modifier.weight(1f)) {
                Text(s.title(labels),style=studioType.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                val detail=when {
                    s.imports.isNotEmpty()->s.imports.joinToString(" · "){it.clip.ifEmpty {"GLB"}}
                    s.fixed->labels.text("固定演员 · 原始阵容")
                    r.body==0->labels.text(s.region.label+" · "+s.service)+" · "+s.graphics
                    compact && r.body==r.source->"A = B  "+s.actorName(r.body)
                    else->"A  "+s.actorName(r.body)+"  /  B  "+s.actorName(r.source)
                }
                Text(detail,color=MaterialTheme.colorScheme.secondary,style=studioType.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            ToolButton(Mark.CLIP,"动作",{s.browse("动作")},active=s.panel=="动作",size=40.dp)
            ToolButton(Mark.CUBE,"镜头与画面",{
                if(compact)s.left=false
                s.right=!showRight || !s.look.panel;s.look.panel=true
            },active=showRight&&s.look.panel,size=40.dp)
            ToolButton(Mark.INSPECTOR,"换人",{
                if(compact)s.left=false
                s.right=!showRight || s.look.panel;s.look.panel=false
            },enabled=!s.fixed && s.ready && !s.loading && s.role.body!=0,active=showRight&&!s.look.panel,size=40.dp,caption=if(compact)"" else labels.text("换人"))
            ToolButton(Mark.EXPORT,"导出",{s.export.show()},enabled=s.ready&&!s.loading,strong=true,size=40.dp,caption=if(compact)"" else labels.text("导出"))
            ToolButton(Mark.BOOK,"使用说明",{s.help=true},size=40.dp)
            IconButton({s.browse("资源与设置")},modifier=Modifier.size(40.dp)){
                Icon(Icons.Default.Settings,labels.text("资源与设置"),Modifier.size(18.dp))
            }
        }
    }
}

@Composable internal fun PlayButton(s:PhoneStudio,touched:()->Unit={}) {
    val c=MaterialTheme.colorScheme
    val enabled=s.ready&&!s.loading
    val flat=LocalPortrait.current && !s.full
    IconButton({touched();s.control("play",enabled=!s.playing)},Modifier.size(if(flat)44.dp else 48.dp),enabled=enabled) {
        val button=if(flat)Modifier else Modifier.size(44.dp).background(c.surface,CircleShape)
        Box(button,contentAlignment=Alignment.Center){
            Icon(painterResource(if(s.playing)R.drawable.studio_pause else R.drawable.studio_play),
                LocalLabels.current.text(if(s.playing)"暂停" else "播放"),Modifier.size(20.dp),
                tint=if(enabled)c.onSurface else c.outline)
        }
    }
}

@Composable internal fun StepTools(s:PhoneStudio) {
    val labels=LocalLabels.current
    val ink=if(s.cinema)Color.White else MaterialTheme.colorScheme.onSurface
    Row(Modifier.stageGlass(s.dark || s.cinema).padding(horizontal=4.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        IconButton({s.control("seek")},Modifier.size(44.dp).semantics {contentDescription=labels.text("回到开头")},enabled=!s.loading){
            Glyph(Mark.ROTATE,ink,18.dp)
        }
        IconButton({s.control("step",-1f)},Modifier.size(44.dp),enabled=!s.loading){
            Icon(Icons.Default.KeyboardArrowLeft,labels.text("上一帧"),tint=ink)
        }
        IconButton({s.control("step",1f)},Modifier.size(44.dp),enabled=!s.loading){
            Icon(Icons.Default.KeyboardArrowRight,labels.text("下一帧"),tint=ink)
        }
    }
}

@Composable internal fun Playback(s:PhoneStudio) {
    val portrait=LocalPortrait.current
    var speeds by remember {mutableStateOf(false)}
    val c=MaterialTheme.colorScheme
    val enabled=s.ready&&!s.loading
    val duration=maxOf(.001f,s.duration)
    DisposableEffect(Unit){onDispose {s.dragging=false}}
    val loopLabel=LocalLabels.current.text("循环")
    val shape=RoundedCornerShape(8.dp)
    val time="%.2f / %.2f".format(Locale.ROOT,s.now,s.duration)
    Surface(Modifier.fillMaxWidth(),color=if(portrait)c.surfaceContainerLow else c.surface,
        shape=if(portrait)androidx.compose.ui.graphics.RectangleShape else studioShapes.large){
        Box{
            Row(Modifier.fillMaxWidth().height(if(portrait)PortraitPlaybackHeight else 48.dp).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                PlayButton(s)
                Text(time,style=studioType.bodySmall,color=c.onSurfaceVariant,maxLines=1)
                StudioScrubber(s.now.coerceIn(0f,duration),{s.dragging=true;s.now=it},Modifier.weight(1f).padding(horizontal=4.dp),
                    0f..duration,enabled,finish={s.control("seek",s.now);s.dragging=false})
                Box(Modifier.size(40.dp,44.dp).semantics {contentDescription=loopLabel}.clip(shape)
                    .clickable(enabled,role=Role.Button){s.looping=!s.looping;s.control("loop",enabled=s.looping)},contentAlignment=Alignment.Center){
                    Box(Modifier.size(40.dp,30.dp).background(if(s.looping)c.primaryContainer else c.surfaceVariant,shape),
                        contentAlignment=Alignment.Center){
                        Glyph(Mark.LOOP,if(!enabled)c.outline else if(s.looping)c.primary else c.onSurface,17.dp)
                    }
                }
                Box {
                    val speed=s.speed.toString().removeSuffix(".0")+"×"
                    val active=s.speed!=1f
                    Box(Modifier.size(44.dp).clip(shape).clickable(enabled,role=Role.Button){speeds=true},contentAlignment=Alignment.Center){
                        Box(Modifier.size(44.dp,30.dp).background(if(active)c.primaryContainer else c.surfaceVariant,shape),
                            contentAlignment=Alignment.Center){
                            Text(speed,style=studioType.labelMedium,maxLines=1,
                                color=if(!enabled)c.outline else if(active)c.primary else c.onSurface)
                        }
                    }
                    DropdownMenu(speeds,{speeds=false}){
                        for(v in listOf(.25f,.5f,.75f,1f,1.25f,1.5f,2f))DropdownMenuItem(text={Text("$v×",style=studioType.titleSmall)},onClick={
                            speeds=false;s.speed=v;s.control("speed",v)
                        })
                    }
                }
                if(!portrait)ToolButton(Mark.FIT,"全屏",{s.full=true},size=44.dp)
            }
            if(portrait)HorizontalDivider(Modifier.align(Alignment.BottomCenter),thickness=.5.dp,color=c.outlineVariant)
        }
    }
}

@Composable internal fun SettingsPane(s:PhoneStudio) {
    var editAddress by remember {mutableStateOf(false)}
    LazyColumn(contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item {InsetGroup{
            StudioSwitchRow("深色模式",s.dark){
                s.dark=it
                s.prefs.edit().putBoolean("dark",it).apply()
                if(s.look.value("background")==-1f)s.look.apply()
            }
            HorizontalDivider(thickness=.5.dp)
            StudioSegmented("语言",listOf("zh","en","ja","ko"),s.language,{
                s.language=it;s.prefs.edit().putString("lang",it).apply()
            }){when(it){"zh"->"中文";"en"->"EN";"ja"->"日本語";else->"한국어"}}
        }}
        item {InsetGroup{
            Row(verticalAlignment=Alignment.CenterVertically){
                Label("本机资源",Modifier.weight(1f),style=studioType.titleMedium)
                if(!s.scanning)TextButton({s.connect(force=true)},enabled=!s.loading,contentPadding=PaddingValues(0.dp)){
                    Label(if(s.files.connected)"刷新资源" else "连接 Shizuku")
                }
            }
            if(s.scanning)LinearProgressIndicator(Modifier.fillMaxWidth())
            HorizontalDivider(thickness=.5.dp)
            val target=s.scanningRegion?:s.region
            val version=if(target==s.region && s.version.isNotBlank())" "+s.version else ""
            Label("Shizuku · "+s.service+" · "+target.label+version,style=studioType.titleSmall)
            Label(s.notice,style=studioType.bodyMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(r in s.installed)Chip(r.label,{s.connect(r)},r==target,enabled=!s.scanning)
            }
        }}
        item {InsetGroup{ImportModels(s)}}
        if(s.gpu.isNotEmpty() || s.index!=null)item {InsetGroup{
            if(s.gpu.isNotEmpty()){
                Label(s.graphics+" · "+s.gpu,style=studioType.bodySmall)
                s.hints?.let {Label(if(it)"调度 · Android 性能提示" else "调度 · 系统默认",style=studioType.bodySmall)}
            }
            s.index?.let {lib->
                if(s.gpu.isNotEmpty())HorizontalDivider(thickness=.5.dp)
                Label("角色 ${lib.actors.size} · 动作 ${lib.clips.size} · EX ${lib.ex.size}\n三维演出 ${lib.scenes.size} · 咖啡厅 ${lib.cafe.size}",style=studioType.bodyMedium)
            }
        }}
        item {InsetGroup{
            Row(verticalAlignment=Alignment.CenterVertically){
                Label("GitHub · "+s.revision,Modifier.weight(1f),style=studioType.titleSmall)
                TextButton({editAddress=!editAddress},contentPadding=PaddingValues(0.dp)){Label("索引地址")}
            }
            if(editAddress){
                OutlinedTextField(s.endpoint,{s.endpoint=it},enabled=!s.updating,modifier=Modifier.fillMaxWidth(),
                    textStyle=studioType.bodySmall,label={Text("HTTPS · manifest.json")})
                TextButton({s.endpoint=indexEndpoint}){Label("恢复默认地址")}
            }
            if(s.updateNote.isNotBlank())Label(s.updateNote,style=studioType.bodySmall)
            HorizontalDivider(thickness=.5.dp)
            TextButton({s.checkUpdate()},Modifier.fillMaxWidth(),enabled=!s.updating&&!s.scanning&&s.endpoint.isNotBlank()){Label("检查索引更新")}
        }}
    }
}
