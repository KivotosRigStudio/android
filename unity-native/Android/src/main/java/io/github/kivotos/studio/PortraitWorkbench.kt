package io.github.kivotos.studio

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlin.math.abs

internal val PortraitPlaybackHeight=44.dp
private val NavigationHeight=60.dp
private val HandleHeight=28.dp
private val SeatHeight=44.dp
private val StageHeaderHeight=60.dp
private const val LookFraction=.60f

@Composable internal fun WorkSheet(title:String,close:()->Unit,fraction:Float?=null,content:@Composable ColumnScope.()->Unit){
    // The filter lives in the drawer, but its scrim and panel must cover the whole workbench.
    val host=LocalWorkSheet.current
    val layer by rememberUpdatedState<@Composable ()->Unit> {SheetLayer(title,close,fraction,content)}
    DisposableEffect(host){
        host.value={layer()}
        onDispose {host.value=null}
    }
}

@Composable private fun SheetLayer(title:String,close:()->Unit,fraction:Float?,content:@Composable ColumnScope.()->Unit){
    BackHandler(onBack=close)
    val c=MaterialTheme.colorScheme
    val look=title=="镜头与画面"
    // The actor filter must leave its parent picker and scroll position intact.
    val nested=remember {mutableStateOf<(@Composable ()->Unit)?>(null)}
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.BottomCenter){
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=if(look).08f else .32f))
            .clickable(interactionSource=null,indication=null,onClick=close))
        val safe=WindowInsets.safeDrawing.asPaddingValues()
        val bottom=safe.calculateBottomPadding()
        val available=maxHeight-safe.calculateTopPadding()-bottom
        val size=when {
            fraction!=null->Modifier.height(available*fraction+bottom)
            look->Modifier.height(available*LookFraction+bottom)
            else->Modifier.heightIn(max=available*.85f+bottom)
        }
        Surface(Modifier.fillMaxWidth().then(size),color=c.surfaceContainerLow,shape=SheetShape,shadowElevation=10.dp){
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))){
                var travel by remember {mutableFloatStateOf(0f)}
                val threshold=with(LocalDensity.current){36.dp.toPx()}
                SheetHeader(title,close,Modifier.draggable(rememberDraggableState{travel+=it},Orientation.Vertical,
                    onDragStarted={travel=0f},onDragStopped={if(travel>threshold || it>900f)close()}).padding(horizontal=12.dp))
                CompositionLocalProvider(LocalWorkSheet provides nested){content()}
            }
        }
        nested.value?.invoke()
    }
}

internal fun Modifier.stageGlass(dark:Boolean):Modifier {
    val fill=if(dark)Color(0xff2c2c2e).copy(alpha=.76f) else Color.White.copy(alpha=.78f)
    return shadow(2.dp,CircleShape).background(fill,CircleShape)
        .border(.5.dp,Color.White.copy(alpha=if(dark).16f else .74f),CircleShape)
}

@Composable private fun StageHeader(s:PhoneStudio,menu:()->Unit){
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val enabled=s.ready && !s.loading
    val ink=if(s.cinema)Color.White else c.onSurface
    Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))
        .height(StageHeaderHeight).padding(horizontal=12.dp,vertical=8.dp)){
        IconButton(menu,Modifier.align(Alignment.CenterStart).size(44.dp)){
            Box(Modifier.size(36.dp).stageGlass(s.dark || s.cinema),contentAlignment=Alignment.Center){
                Icon(Icons.Default.Menu,labels.text("更多"),Modifier.size(20.dp),tint=ink)
            }
        }
        Text(s.title(labels),Modifier.align(Alignment.Center).padding(horizontal=88.dp)
            .stageGlass(s.dark || s.cinema).padding(horizontal=14.dp,vertical=7.dp),
            style=studioType.titleSmall.copy(fontSize=14.sp,lineHeight=20.sp),color=ink,
            maxLines=1,overflow=TextOverflow.Ellipsis)
        Box(Modifier.align(Alignment.CenterEnd).widthIn(min=44.dp,max=88.dp).height(44.dp)
            .clip(CircleShape).clickable(enabled,role=Role.Button){s.export.show()},contentAlignment=Alignment.Center){
            Box(Modifier.height(34.dp).background(if(enabled)c.primary else c.surface.copy(alpha=.76f),CircleShape)
                .padding(horizontal=14.dp),contentAlignment=Alignment.Center){
                Text(labels.text("导出"),color=if(enabled)c.onPrimary else c.outline,style=studioType.labelLarge,maxLines=1,
                    overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable private fun StageTools(s:PhoneStudio,short:Boolean,modifier:Modifier,look:()->Unit){
    val labels=LocalLabels.current
    val c=MaterialTheme.colorScheme
    val ink=if(s.cinema)Color.White else c.onSurface
    val buttons=@Composable {
        for(lens in listOf(true,false)){
            val enabled=lens || s.ready && !s.loading
            val label=labels.text(if(lens)"镜头与画面" else "全屏")
            IconButton({if(lens)look() else s.full=true},Modifier.size(44.dp).semantics {contentDescription=label},enabled=enabled){
                Box(Modifier.size(36.dp).stageGlass(s.dark || s.cinema),contentAlignment=Alignment.Center){
                    Glyph(if(lens)Mark.CUBE else Mark.FIT,if(enabled)ink else c.outline,19.dp)
                }
            }
        }
    }
    if(short)Row(modifier){buttons()} else Column(modifier){buttons()}
}

@Composable internal fun PortraitWorkbench(s:PhoneStudio,pages:SaveableStateHolder,imeVisible:Boolean) {
    var sheet by remember(s.musicRequest){mutableStateOf("")}
    val view=LocalView.current
    LaunchedEffect(s){snapshotFlow {s.drawer}.drop(1).collect {view.studioTick()}}
    val typing=imeVisible && LocalWorkSheet.current.value==null
    val editingRig=typing && s.panel=="换件" && s.advanced
    val labels=LocalLabels.current
    val c=MaterialTheme.colorScheme
    BackHandler(!typing && (s.drawer>0 || s.pickingPart)){
        when {
            s.pickingPart->s.browse("换件")
            s.side=="动作来源"->s.browse(s.motionTab)
            s.panel=="资源与设置" && s.index!=null->s.browse("角色")
            else->s.drawer=(s.drawer-1).coerceAtLeast(0)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()){
        val density=LocalDensity.current
        val looking=sheet=="镜头与画面"
        val nav=if(typing && !editingRig)0.dp else NavigationHeight
        val safe=WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
        val top=safe.calculateTopPadding()
        val available=maxHeight-top-safe.calculateBottomPadding()
        val height=available-nav
        val header=HandleHeight+PortraitPlaybackHeight
        val seats=s.hasSeats && !looking && !typing
        val seatBar=if(seats || editingRig && s.hasSeats)SeatHeight else 0.dp
        val minPreview=if(s.editable)168.dp else 116.dp
        val expanded=(height-minPreview-seatBar).coerceAtLeast(header)
        val motion=s.panel=="动作" || s.panel=="EX 演出"
        val extraSkills=s.panel=="EX 演出" && (s.cut?.optJSONArray("battles")?.length()?:0)>1
        val listSpace=if(motion)380.dp+(if(extraSkills)37.dp else 0.dp) else 0.dp
        val half=(height-available*.455f).coerceIn(minOf(header+listSpace,expanded),expanded)
        val levels=listOf(header,half,expanded)
        var dragging by remember {mutableStateOf(false)}
        var delta by remember {mutableFloatStateOf(0f)}
        val stop=levels[s.drawer]
        val settled=remember {Animatable(stop,Dp.VectorConverter)}
        LaunchedEffect(stop,dragging){
            if(!dragging)settled.animateTo(stop,spring(dampingRatio=.86f,stiffness=460f))
        }
        // Keep the list no taller than before focus, so its bottom doesn't jump up.
        val aboveIme=if(editingRig)maxHeight-top-with(density){WindowInsets.ime.getBottom(this).toDp()} else 0.dp
        val drawer=when {
            editingRig->minOf(stop-header,aboveIme-(aboveIme*.32f).coerceAtMost(150.dp)).coerceAtLeast(0.dp)
            typing->height
            looking->available*LookFraction-nav
            dragging->(settled.value-with(density){delta.toDp()}).coerceIn(header,expanded)
            else->settled.value.coerceIn(header,expanded)
        }
        val drag=rememberDraggableState {delta+=it}
        val preview=if(editingRig)aboveIme-drawer else height-drawer-seatBar
        val cinema=s.cinema
        val backdrop=if(cinema)CinemaBlack else s.look.backdrop
        // In a narrow studio preview, fit the actor between the title and the drawer.
        val inset=if(s.hasSeats || s.cut!=null || looking)0.dp else ((196.dp-preview)/2).coerceIn(0.dp,40.dp)
        val underlap=if(cinema || looking || seats || editingRig)0.dp else (28.dp-inset).coerceAtLeast(0.dp)
        if(!typing || editingRig){
            val frame=Modifier.fillMaxWidth().height(top+preview+underlap)
            Column(frame){
                val margin=when {
                    editingRig->top
                    cinema->top+StageHeaderHeight
                    seats && s.editable->(top+StageHeaderHeight)*((minPreview+104.dp-preview)/104.dp).coerceIn(0f,1f)
                    else->inset+top*(inset/40.dp)
                }
                Spacer(Modifier.fillMaxWidth().height(margin).background(backdrop))
                StageView(s,Modifier.fillMaxSize(),cinema){if(!typing)s.drawer=if(s.drawer==0)1 else 0}
            }
            if(!s.ready || cinema && s.loading && s.cut==null && s.stage==null)
                Spacer(frame.background(backdrop))
        }
        val controls=when {
            editingRig->Modifier.safeDrawingPadding()
            typing->Modifier.background(c.surfaceContainerLow).safeDrawingPadding()
            else->Modifier
        }
        Column(Modifier.fillMaxSize().then(controls)){
            if(editingRig)Spacer(Modifier.weight(1f))
            if(!typing){
                Box(Modifier.fillMaxWidth().weight(1f)){
                    val short=preview<120.dp
                    if(!s.ready && !s.loading && s.status.isBlank()){
                        Column(Modifier.align(Alignment.Center).padding(top=top+inset),horizontalAlignment=Alignment.CenterHorizontally,
                            verticalArrangement=Arrangement.spacedBy(8.dp)){
                            if(!short)Glyph(Mark.FACE,c.primary,36.dp)
                            Label(if(s.index==null)"连接本机游戏资源" else "选择模型 A",style=studioType.titleMedium)
                        }
                    }
                    StageHeader(s){sheet="更多"}
                    if(!looking){
                        StageTools(s,short,Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                            .padding(end=12.dp,bottom=10.dp)){sheet="镜头与画面"}
                        if(s.ready && !s.playing && !s.loading)
                            Box(Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                .padding(start=12.dp,bottom=10.dp)){StepTools(s)}
                    }
                    Box(Modifier.align(Alignment.Center)){StageStatus(s)}
                }
                if(seats)SeatStrip(s)
            }
            Box(Modifier.fillMaxWidth().height(drawer)){
                if(underlap<28.dp)Spacer(Modifier.fillMaxWidth().height(28.dp).padding(top=underlap)
                    .background(if(seats)c.surface else backdrop))
                Surface(Modifier.fillMaxSize(),shape=if(typing)androidx.compose.ui.graphics.RectangleShape else SheetShape,
                    color=c.surfaceContainerLow,shadowElevation=10.dp){
                    Column(Modifier.fillMaxSize().drawBehind {
                        if(!typing)clipRect(bottom=28.dp.toPx()){
                            drawRoundRect(c.outlineVariant,cornerRadius=CornerRadius(28.dp.toPx()),style=Stroke(1.dp.toPx()))
                        }
                    }){
                        if(!typing){
                            val desc=labels.text(when(s.drawer){0->"打开工作台";1->"展开工作台";else->"收起工作台"})
                            val config=LocalViewConfiguration.current
                            val bounded=remember(config){object:ViewConfiguration by config{
                                override val minimumTouchTargetSize=DpSize(config.minimumTouchTargetSize.width,HandleHeight)
                            }}
                            CompositionLocalProvider(LocalViewConfiguration provides bounded){
                                Box(Modifier.fillMaxWidth().height(HandleHeight).semantics {contentDescription=desc}
                                    .draggable(drag,Orientation.Vertical,onDragStarted={
                                        settled.stop()
                                        delta=0f
                                        dragging=true
                                    },onDragStopped={speed->
                                        val move=with(density){delta.toDp()}
                                        settled.snapTo((settled.value-move).coerceIn(header,expanded))
                                        delta=0f
                                        s.drawer=when {
                                            abs(speed)>900f->s.drawer+if(speed<0)1 else -1
                                            move<(-28).dp->s.drawer+1
                                            move>28.dp->s.drawer-1
                                            else->s.drawer
                                        }.coerceIn(0,2)
                                        dragging=false
                                    }).clickable(role=Role.Button){s.drawer=(s.drawer+1)%3},contentAlignment=Alignment.Center){
                                    SheetGrabber()
                                }
                                Playback(s)
                            }
                        }
                        if(typing || drawer>header)LibraryPage(s,pages)
                    }
                }
            }
            if(!typing)PhoneNavigation(s)
        }
    }
    if(sheet.isNotEmpty())WorkSheet(sheet,{sheet=""}){
        when(sheet){
            "更多"->Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=12.dp).padding(bottom=14.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                s.music.track?.let {song->MiniPlayer(s,song){sheet="";s.showMusic()}}
                InsetGroup(verticalPadding=0.dp,spacing=0.dp){
                    for(name in listOf("资源与设置","使用说明")){
                        if(name=="使用说明")HorizontalDivider(Modifier.padding(start=36.dp),thickness=.5.dp)
                        Row(Modifier.fillMaxWidth().heightIn(min=50.dp).clickable {
                            sheet=""
                            if(name=="使用说明")s.help=true else s.browse(name)
                        },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
                            Glyph(if(name=="使用说明")Mark.BOOK else Mark.INSPECTOR,c.primary,22.dp)
                            Label(name,Modifier.weight(1f),style=studioType.titleSmall)
                            Glyph(Mark.NEXT)
                        }
                    }
                }
                InsetGroup{ImportModels(s)}
            }
            "镜头与画面"->LookPane(s)
        }
    }
}

@Composable private fun PhoneNavigation(s:PhoneStudio) {
    val c=MaterialTheme.colorScheme
    val tabs=listOf("角色" to Mark.FACE,"动作 / EX" to Mark.CLIP,"换件" to Mark.INSPECTOR,"舞台" to Mark.CUBE)
    val active=when {
        s.panel=="换件" || s.pickingPart->2
        s.panel=="动作" || s.panel=="EX 演出" || s.side=="动作来源"->1
        s.panel in stageTabs->3
        s.panel=="角色"->0
        else->-1
    }
    Box(Modifier.background(c.surface).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))){
        Row(Modifier.fillMaxWidth().height(NavigationHeight)){
            tabs.forEachIndexed {i,(label,icon)->
                val selected=active==i
                val ink=if(selected)c.primary else c.outline
                Column(Modifier.weight(1f).fillMaxHeight().selectable(selected,
                    interactionSource=remember{MutableInteractionSource()},indication=null,role=Role.Tab) {
                    s.browse(when(i){1->s.motionTab;2->"换件";3->s.stageTab;else->"角色"})
                },horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    Box{
                        Glyph(icon,ink,23.dp)
                        if(i==3 && s.music.playing && s.panel!="音乐")
                            Spacer(Modifier.align(Alignment.TopEnd).offset(x=4.dp).size(6.dp).background(c.primary,CircleShape))
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(LocalLabels.current.text(label),color=ink,style=studioType.labelSmall,fontWeight=FontWeight.Medium,maxLines=1)
                }
            }
        }
        HorizontalDivider(Modifier.align(Alignment.TopCenter),thickness=.5.dp,color=c.outlineVariant)
    }
}

@Composable internal fun SwitchTabs(items:List<String>,current:String,choose:(String)->Unit) {
    val labels=LocalLabels.current
    Box(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=5.dp)){
        StudioSegments(items,current,choose){labels.text(it)}
    }
}

@Composable internal fun StageTabs(s:PhoneStudio) {
    val list=rememberLazyListState()
    LaunchedEffect(s.panel){
        val i=stageTabs.indexOf(s.panel)
        if(i>0 && list.layoutInfo.visibleItemsInfo.none {it.index==i && it.offset+it.size<=list.layoutInfo.viewportEndOffset})
            list.scrollToItem(i)
    }
    val c=MaterialTheme.colorScheme
    LazyRow(Modifier.fillMaxWidth().padding(top=8.dp),state=list,contentPadding=PaddingValues(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(18.dp)){
        items(stageTabs){key->
            val active=s.panel==key
            Box(Modifier.height(36.dp).widthIn(min=44.dp).selectable(active,role=Role.Tab,
                interactionSource=remember{MutableInteractionSource()},indication=null){s.browse(key)},contentAlignment=Alignment.Center){
                Text(LocalLabels.current.text(if(key=="家具与道具")"道具挂载" else key),maxLines=1,
                    style=studioType.labelLarge,fontWeight=if(active)FontWeight.SemiBold else FontWeight.Medium,
                    color=if(active)c.primary else c.onSurfaceVariant)
                if(active)Spacer(Modifier.align(Alignment.BottomCenter).size(22.dp,2.dp).background(c.primary,CircleShape))
            }
        }
    }
}

@Composable internal fun SeatStrip(s:PhoneStudio) {
    val list=rememberLazyListState()
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val portrait=LocalPortrait.current
    val editing=s.panel=="换件" || s.pickingPart || !portrait && s.right && !s.look.panel
    var pickSeat by remember(s.musicRequest){mutableStateOf(false)}
    LaunchedEffect(s.pickAddedSeat,s.loading){
        if(s.pickAddedSeat && !s.loading){
            s.pickAddedSeat=false
            pickSeat=s.ready && s.editable && s.panel=="同台"
        }
    }
    LaunchedEffect(s.seat){
        if(!s.fixed && !s.propOnly && list.layoutInfo.visibleItemsInfo.none {it.index==s.seat && it.offset>=0 && it.offset+it.size<=list.layoutInfo.viewportEndOffset})
            list.animateScrollToItem(s.seat)
    }
    LaunchedEffect(s.status){
        if(s.status==LockedSeatHint){
            delay(2200)
            if(s.status==LockedSeatHint)s.status=""
        }
    }
    Box{
        Row(Modifier.fillMaxWidth().height(SeatHeight).background(if(portrait)c.surface else c.surface.copy(alpha=.92f)).padding(horizontal=12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            if(s.propOnly){
                Label("道具预览",Modifier.weight(1f).padding(start=6.dp),style=studioType.bodyMedium)
            }else if(s.fixed){
                Text(labels.text("原始阵容 · 不可换人"),Modifier.weight(1f).padding(start=6.dp),color=c.onSurfaceVariant,
                    style=studioType.bodyMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            }else LazyRow(Modifier.weight(1f),state=list,contentPadding=PaddingValues(end=6.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                itemsIndexed(s.cast){i,r->
                    val active=s.seat==i
                    val locked=i in s.lockedSeats
                    Row(Modifier.height(38.dp).clip(studioShapes.small).background(if(active)c.primaryContainer else Color.Transparent)
                        .selectable(active,enabled=!s.loading){
                            s.selectSeat(i)
                            if(!locked && (!editing || active))pickSeat=true
                        }.padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        GamePortrait(s,r.body,Modifier.size(30.dp))
                        val name=s.actorName(r.body)
                        Text("${i+1} · $name",Modifier.widthIn(max=128.dp),style=studioType.titleSmall,maxLines=1,
                            color=if(active)c.onPrimaryContainer else c.onSurface,overflow=TextOverflow.Ellipsis)
                        if(locked)Icon(Icons.Default.Lock,labels.text("锁定席位"),Modifier.size(16.dp))
                        else Icon(Icons.Default.KeyboardArrowDown,labels.text("换人"),Modifier.size(14.dp),
                            tint=if(active)c.primary else c.onSurfaceVariant)
                    }
                }
            }
            if(!s.propOnly)VerticalDivider(Modifier.height(22.dp),thickness=.5.dp,color=c.outline.copy(alpha=.28f))
            TextButton(s::exitPerformance,Modifier.height(44.dp),enabled=!s.loading,contentPadding=PaddingValues(horizontal=8.dp)){
                Label(when{!s.propOnly->"退出演出";s.mountTarget!=null->"返回角色";else->"退出预览"},maxLines=1)
            }
        }
        HorizontalDivider(Modifier.align(Alignment.BottomCenter),thickness=.5.dp,color=c.outlineVariant)
    }
    if(pickSeat && !s.fixed && !s.propOnly)s.index?.let {lib->
        val title="更换 ${s.seat+1} 席 · ${s.actorName(s.role.body)}"
        WorkSheet(title,{pickSeat=false},fraction=.74f){
            s.originalSeat()?.let {original->
                Chip(labels.text("恢复原席位")+" · "+s.actorName(original.body),{
                    s.editRole(original)
                    pickSeat=false
                    s.open()
                },enabled=!s.loading,modifier=Modifier.padding(horizontal=12.dp,vertical=4.dp))
            }
            ActorPane(s,lib){id->
                s.choose(id)
                pickSeat=false
            }
        }
    }
}
