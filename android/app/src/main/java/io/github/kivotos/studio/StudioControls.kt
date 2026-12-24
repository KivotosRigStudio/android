package io.github.kivotos.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.util.Locale

internal enum class Mark(val lines:String) {
    LIBRARY("M4 8v11q0 2 2 2h12q2 0 2-2V8 M2 3h20v5H2z M9 12h6"),
    INSPECTOR("M2 5h20M2 12h20M2 19h20 M7 2v6m10 1v6M5 16v6"),
    LEFT("M4 3h16q2 0 2 2v14q0 2-2 2H4q-2 0-2-2V5q0-2 2-2z M9 3v18 M14 9l3 3-3 3"),
    RIGHT("M4 3h16q2 0 2 2v14q0 2-2 2H4q-2 0-2-2V5q0-2 2-2z M15 3v18 M10 9l-3 3 3 3"),
    BOOK("M12 6q-4-4-10-2v15q6-2 10 2 4-4 10-2V4q-6-2-10 2v15"),
    EXPORT("M12 2v13m-5-5 5 5 5-5M3 15v4q0 2 2 2h14q2 0 2-2v-4"),
    PLUS("M12 4v16M4 12h16"), CLOSE("M5 5l14 14M19 5L5 19"),
    DOWN("M6 9l6 6 6-6"), UP("M6 15l6-6 6 6"), NEXT("M9 6l6 6-6 6"),
    SWAP("M4 8h16l-4-4M20 16H4l4 4"),
    UNDO("M9 4 3 10l6 6M3 10h11a7 7 0 0 1 7 7v2"),
    FRONT("M12 2a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3M4 7l8 2 8-2M12 9v5l-4 7m4-7 4 7"),
    CUBE("M12 2l9 5v10l-9 5-9-5V7z M3 7l9 5 9-5M12 12v10"),
    FACE("M8 3H5Q3 3 3 5v3 M16 3h3q2 0 2 2v3M21 16v3q0 2-2 2h-3M8 21H5q-2 0-2-2v-3M8 9v1m8-1v1m-8 4q4 5 8 0"),
    FIT("M8 3H5Q3 3 3 5v3M16 3h3q2 0 2 2v3M21 16v3q0 2-2 2h-3M8 21H5q-2 0-2-2v-3M12 9a3 3 0 1 1 0 6 3 3 0 0 1 0-6"),
    LOOP("M2 11V8q0-3 3-3h10l-3-3m3 3-3 3M22 13v3q0 3-3 3H9l3 3m-3-3 3-3"),
    CHAIN("M8 7H6a5 5 0 0 0 0 10h2M16 7h2a5 5 0 0 1 0 10h-2M8 12h8"),
    CLIP("M3 10h18v9q0 2-2 2H5q-2 0-2-2z M3 10 2 6l18-4 1 4zM6 5l3 4M12 4l3 4"),
    OFF("M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20M5 5l14 14"),
    MOVE("M12 2v20M2 12h20M9 5l3-3 3 3M9 19l3 3 3-3M5 9l-3 3 3 3M19 9l3 3-3 3"),
    ROTATE("M3 10a9 9 0 1 1 3 9M3 4v6h6M12 6v12M7 12h10"),
    SCALE("M9 4H4v16h16v-5M11 13 21 3m-7 0h7v7"),
    HAND("M6 12V7a1.5 1.5 0 0 1 3 0V4a1.5 1.5 0 0 1 3 0v3-2a1.5 1.5 0 0 1 3 0v3a1.5 1.5 0 0 1 3 0v5l1-2q2-2 3 0-3 11-10 11-5 0-8-6l-2-5q0-2 2-1l2 2")
}

@Composable
internal fun Glyph(mark:Mark,color:Color=MaterialTheme.colorScheme.onSurfaceVariant,size:Dp=16.dp) {
    val path=remember(mark){PathParser().parsePathString(mark.lines).toPath()}
    Canvas(Modifier.size(size)) {
        scale(this.size.width/24f,pivot=Offset.Zero) {
            drawPath(path,color,style=Stroke(1.8f,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}

@Composable
internal fun ToolButton(mark:Mark,label:String,click:()->Unit,enabled:Boolean=true,active:Boolean=false,
                        strong:Boolean=false,size:Dp=32.dp,caption:String=""){
    val c=MaterialTheme.colorScheme
    val tint=when{!enabled->c.outline;strong->c.onPrimary;active->c.onPrimaryContainer;else->c.onSurfaceVariant}
    val desc=LocalLabels.current.text(label)
    Row(Modifier.defaultMinSize(size,size).clip(MaterialTheme.shapes.small)
        .background(when{strong->c.primary;active->c.primaryContainer;else->Color.Transparent})
        .semantics {contentDescription=desc;selected=active}.clickable(enabled,role=Role.Button,onClick=click)
        .padding(horizontal=if(caption.isEmpty())0.dp else 9.dp),
        horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
        Glyph(mark,tint)
        if(caption.isNotEmpty())Text(caption,Modifier.padding(start=5.dp),color=tint,fontSize=11.sp,fontWeight=FontWeight.Bold,maxLines=1)
    }
}

// Optional local Material palette. The default remains the mobile studio palette.
internal data class StudioPalette(val enabled:Boolean,val change:(Boolean)->Unit)
internal val LocalStudioPalette=compositionLocalOf<StudioPalette?> {null}

private val languages=linkedMapOf("auto" to "自动","zh" to "简体中文","ja" to "日本語","ko" to "한국어","en" to "English")
private val shortNames=mapOf("zh" to "中","ja" to "日","ko" to "한","en" to "EN")

@Composable
internal fun StudioTopBar(studio:ResourceModel,width:Dp,dark:Boolean,onTheme:()->Unit,language:String,setLanguage:(String)->Unit,
                          actorName:(NativeActor?)->String,open:(String)->Unit,exporting:Boolean,modifier:Modifier) {
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val phone=width<=640.dp
    val multiple=studio.slots.size>1
    val small=phone || (multiple && width<=800.dp)
    val ready=!studio.busy
    val shape=MaterialTheme.shapes.medium
    var slots by remember {mutableStateOf(false)}
    var menu by remember {mutableStateOf(false)}
    Glass(modifier) {
        Row(Modifier.fillMaxWidth().height(if(phone)46.dp else 52.dp).padding(horizontal=if(phone)5.dp else 9.dp),
            horizontalArrangement=Arrangement.spacedBy(if(phone)2.dp else 5.dp),verticalAlignment=Alignment.CenterVertically){
            if(width>520.dp) Row(Modifier.clickable {open("资源")},verticalAlignment=Alignment.CenterVertically){
                Image(painterResource(R.drawable.studio_mark),labels.text("本机游戏资源"),Modifier.size(if(phone)28.dp else 34.dp))
                if(!small){
                    Column(Modifier.padding(horizontal=7.dp)){
                        Text("KIVOTOS RIG",fontWeight=FontWeight.Black,fontSize=13.sp,lineHeight=14.sp)
                        Text("STUDIO",letterSpacing=3.sp,fontSize=7.sp,lineHeight=9.sp,color=c.onSurfaceVariant)
                    }
                    Box(Modifier.size(7.dp).background(if(studio.connected)Emerald else Amber,CircleShape))
                    if(width>900.dp)Label(studio.active?.region?.label ?: "本机",Modifier.padding(start=4.dp),style=MaterialTheme.typography.labelSmall)
                }
            }
            Box(Modifier.weight(1f),contentAlignment=if(phone)Alignment.CenterStart else Alignment.Center) {
                Row(Modifier.widthIn(max=if(multiple)450.dp else 291.dp).height(38.dp).border(1.dp,c.outlineVariant,shape).padding(3.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    if(phone && multiple) {
                        Box {
                            Row(Modifier.height(32.dp).clickable {slots=true}.padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text((studio.slotIndex+1).toString(),fontSize=12.sp,fontWeight=FontWeight.Bold)
                                Glyph(Mark.DOWN,size=12.dp)
                            }
                            DropdownMenu(slots,{slots=false}) {
                                studio.slots.forEachIndexed { i,slot -> DropdownMenuItem(
                                    text={Text("${i+1} · "+actorName(slot.actor))},onClick={slots=false;studio.changeSlot(i)})
                                }
                                DropdownMenuItem(text={Label("场景槽位与挂载道具")},onClick={slots=false;open("槽位")})
                            }
                        }
                    } else {
                        studio.slots.forEachIndexed {i,slot ->
                            val current=i==studio.slotIndex
                            val title=if(multiple)"${i+1}  "+actorName(slot.actor)
                                else if(slot.actor==null)labels.text("选择角色 A") else actorName(slot.actor)+" ← "+actorName(slot.driver)
                            Row(Modifier.weight(1f,fill=false).fillMaxHeight().clip(MaterialTheme.shapes.small)
                                .background(if(current)c.primaryContainer else Color.Transparent)
                                .clickable(enabled=ready){if(current)open("A") else studio.changeSlot(i)}
                                .padding(horizontal=if(phone)4.dp else 6.dp),verticalAlignment=Alignment.CenterVertically){
                                if(!multiple)Box(Modifier.padding(end=3.dp).size(5.dp).background(c.primary,CircleShape))
                                Text(title,fontWeight=FontWeight.Medium,fontSize=if(width<=370.dp)9.5.sp else 10.sp,
                                    letterSpacing=0.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                                    color=if(current)c.onPrimaryContainer else c.onSurfaceVariant)
                            }
                        }
                    }
                    ToolButton(Mark.SWAP,"交换 A↔B",studio::swap,ready && studio.playback!=null)
                    ToolButton(Mark.PLUS,"添加槽位",{studio.addSlot();if(studio.actor==null)open("A")},ready && studio.slots.size<4)
                    if(multiple)ToolButton(Mark.CLOSE,"移除槽位",studio::removeSlot,ready)
                }
            }
            Box(Modifier.background(c.surfaceVariant,CircleShape)) {
                ToolButton(Mark.BOOK,"使用说明",{open("帮助")},caption=if(width>=812.dp && (!multiple || width>1120.dp))labels.text("使用说明") else "")
            }
            Box {
                val desc=labels.text("语言")
                Row(Modifier.height(34.dp).clip(shape).border(1.dp,c.outlineVariant,shape)
                    .semantics{contentDescription=desc}.clickable{menu=true}.padding(horizontal=5.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    if(small) {
                        Text(shortNames.getValue(labels.language),fontSize=11.sp,fontWeight=FontWeight.Bold)
                        Glyph(Mark.DOWN,size=12.dp)
                    }else for((key,name) in shortNames){
                        val selectedLang=key==labels.language
                        val descLang=languages.getValue(key)
                        Box(Modifier.size(23.dp).clip(CircleShape).background(if(selectedLang)c.surface else Color.Transparent)
                            .semantics{contentDescription=descLang;selected=selectedLang}.clickable{setLanguage(key)},contentAlignment=Alignment.Center){
                            Text(name,color=if(selectedLang)c.primary else c.onSurfaceVariant,fontSize=10.sp,fontWeight=FontWeight.Bold)
                        }
                    }
                }
                val palette=LocalStudioPalette.current
                DropdownMenu(menu,{menu=false}){
                    for((key,name) in languages)DropdownMenuItem(text={Label(name)},onClick={menu=false;setLanguage(key)},
                        trailingIcon={if(key==language)Text("✓",color=c.primary)})
                    HorizontalDivider()
                    if(palette!=null)DropdownMenuItem(
                        text={Label("系统动态配色")},onClick={menu=false;palette.change(!palette.enabled)},
                        trailingIcon={if(palette.enabled)Text("✓",color=c.primary)})
                    DropdownMenuItem(text={Label("本机游戏资源")},onClick={menu=false;open("资源")})
                }
            }
            IconButton(onTheme,Modifier.size(32.dp)){
                Icon(painterResource(if(dark)R.drawable.studio_sun else R.drawable.studio_moon),labels.text(if(dark)"亮色" else "深色"),Modifier.size(17.dp),tint=c.onSurfaceVariant)
            }
            ToolButton(Mark.EXPORT,"导出",{open("导出")},active=exporting,strong=!exporting,caption=if(small)"" else labels.text("导出"))
        }
    }
}

internal val views=listOf("正面" to Mark.FRONT,"3/4" to Mark.CUBE,"面部" to Mark.FACE,"自动取景" to Mark.FIT)
@Composable
internal fun StudioViewTools(preset:String,frame:(String)->Unit,tool:StageTool?,changeTool:(StageTool)->Unit,phone:Boolean,modifier:Modifier,
                             pickupButton:@Composable ()->Unit){
    val camera=LocalLabels.current.text("摄像机")
    @Composable fun cameras(){
        Row {
            for((name,icon) in views)ToolButton(icon,camera+" · "+LocalLabels.current.text(name),{frame(name)},active=preset==name)
            pickupButton()
        }
    }
    @Composable fun tools(){
        if(tool!=null)Row {
            for((item,icon) in StageTool.entries.zip(listOf(Mark.OFF,Mark.MOVE,Mark.ROTATE,Mark.SCALE)))
                ToolButton(icon,item.title,{changeTool(item)},active=tool==item)
        }
    }
    Glass(modifier,12) {
        if(phone)Column(Modifier.padding(3.dp)){cameras();if(tool!=null){HorizontalDivider(Modifier.width(128.dp));tools()}}
        else Row(Modifier.padding(3.dp)){cameras();tools()}
    }
}

@Composable
internal fun WorkbenchDrawer(left:Boolean,active:String,slot:Int,count:Int,compact:Boolean,short:Boolean,
                             select:(String)->Unit,swap:()->Unit,close:()->Unit,modifier:Modifier,content:@Composable ColumnScope.()->Unit){
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val tabs=if(left)listOf("A" to "角色","EX" to "EX技能动画","换人" to "换人","咖啡厅" to "咖啡厅","联合" to "联合","内置道具" to "道具")
        else listOf("调整" to "调整","舞台" to "舞台","导出" to "导出")
    @Composable fun RowScope.controls(){
        if(compact)ToolButton(if(left)Mark.INSPECTOR else Mark.LIBRARY,if(left)"显示检查器" else "显示模型库",swap,active=true,size=36.dp)
        ToolButton(if(left)Mark.RIGHT else Mark.LEFT,"收起",close,size=36.dp)
    }
    Glass(modifier) {
        Column {
            if(!short)Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(24.dp).background(c.primaryContainer,MaterialTheme.shapes.small),contentAlignment=Alignment.Center){
                    Glyph(if(left)Mark.LIBRARY else Mark.INSPECTOR,c.primary)
                }
                Label(if(left)"模型库" else "检查器",Modifier.padding(horizontal=6.dp),style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold)
                Text(if(left)count.toString() else labels.text("槽位")+" "+(slot+1),
                    Modifier.background(c.primaryContainer,CircleShape).padding(horizontal=6.dp,vertical=2.dp),
                    style=MaterialTheme.typography.labelSmall,color=c.onPrimaryContainer,maxLines=1)
                Spacer(Modifier.weight(1f))
                controls()
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=if(short)4.dp else 7.dp).height(if(short)40.dp else 36.dp),verticalAlignment=Alignment.CenterVertically){
                val scrolling=rememberScrollState()
                Row(Modifier.weight(1f).then(if(left)Modifier.horizontalScroll(scrolling) else Modifier)) {
                for((key,title) in tabs) {
                    val selectedTab=active==key || (key=="A" && active in listOf("B","C","片段")) ||
                        (key=="调整" && active in listOf("道具","槽位"))
                    val name=labels.text(title)
                    val width=if(left)Modifier.widthIn(min=44.dp,max=110.dp).padding(horizontal=4.dp) else Modifier.weight(1f)
                    Box(width.fillMaxHeight().semantics{selected=selectedTab}.clickable(role=Role.Tab){select(key)},
                        contentAlignment=Alignment.Center){
                        Text(name,color=if(selectedTab)c.primary else c.onSurfaceVariant,fontSize=if(short || name.length>8)10.sp else 11.sp,
                            lineHeight=13.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis,
                            textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        if(selectedTab)Box(Modifier.align(Alignment.BottomCenter).width(34.dp).height(2.dp).background(c.primary))
                    }
                }
                }
                if(short)controls()
            }
            HorizontalDivider(color=c.outlineVariant)
            content()
        }
    }
}

private fun secondsLabel(seconds:Float)="%.2f".format(Locale.ROOT,seconds)

@Composable
internal fun StudioTimeline(time:Float,duration:Float,trim:ClosedFloatingPointRange<Float>,options:ExportOptions,playing:Boolean,
                             chain:Boolean,play:()->Unit,loop:()->Unit,toggleChain:()->Unit,speed:(Float)->Unit,
                             seek:(Float)->Unit,setTrim:(Float,Float)->Unit,details:()->Unit,modifier:Modifier,besideDrawer:Boolean){
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val available=duration>0f
    val grid=if(available)SampleGrid(options) else null
    val span=grid?.duration?.toFloat() ?: 0f
    val count=grid?.count ?: 0
    val mono=MaterialTheme.typography.labelSmall.copy(fontSize=10.sp,fontFamily=FontFamily.Monospace)
    var menu by remember {mutableStateOf(false)}
    Glass(modifier) {
        Column(Modifier.padding(horizontal=11.dp,vertical=5.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val laneWidth=maxWidth
                val tiny=laneWidth<255.dp
                val side=if(tiny)26.dp else 30.dp
                val chainLabel=labels.text("开始")+" → "+labels.text("结束")
                Row(Modifier.fillMaxWidth().height(32.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(if(tiny)2.dp else 4.dp)){
                    Box(Modifier.size(side).clip(MaterialTheme.shapes.small).background(c.primary).clickable(available,role=Role.Button,onClick=play),
                        contentAlignment=Alignment.Center){
                        val pause=playing && available
                        Icon(painterResource(if(pause)R.drawable.studio_pause else R.drawable.studio_play),
                            labels.text(if(pause)"暂停" else "播放"),Modifier.size(15.dp),tint=c.onPrimary)
                    }
                    Box(Modifier.background(c.surfaceVariant,MaterialTheme.shapes.small)){ToolButton(Mark.LOOP,"循环",loop,active=options.loop,size=side)}
                    Box(Modifier.background(c.surfaceVariant,MaterialTheme.shapes.small)){
                        ToolButton(Mark.CHAIN,chainLabel,toggleChain,active=chain,size=side,caption=if(!besideDrawer && laneWidth>420.dp)chainLabel else "")
                    }
                    Box {
                        Row(Modifier.height(side).clip(MaterialTheme.shapes.small).background(c.surfaceVariant).clickable{menu=true}.padding(horizontal=5.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Text("${options.speed.toString().removeSuffix(".0")}×",style=mono)
                            Glyph(Mark.DOWN,size=12.dp)
                        }
                        DropdownMenu(menu,{menu=false}){
                            for(v in listOf(.25f,.5f,.75f,1f,1.25f,1.5f,2f))DropdownMenuItem(text={Text(v.toString().removeSuffix(".0")+"×")},
                                onClick={menu=false;speed(v)})
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.fillMaxHeight().clickable(onClick=details),verticalAlignment=Alignment.CenterVertically) {
                        Text(secondsLabel(time),style=mono,color=c.primary,fontWeight=FontWeight.Bold)
                        if(!tiny || laneWidth>221.dp)Text(" / "+secondsLabel(duration)+" s",style=mono,color=c.onSurfaceVariant)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                ScrubLane(time,duration,trim,seek,setTrim,Modifier.weight(1f))
                Text(options.kind.name+" · "+secondsLabel(span)+" s · "+count+" "+labels.text("帧"),Modifier.clickable(onClick=details),color=c.onSurfaceVariant,
                    fontSize=10.sp,fontWeight=FontWeight.Medium,maxLines=1)
            }
        }
    }
}

@Composable
private fun ScrubLane(time:Float,duration:Float,trim:ClosedFloatingPointRange<Float>,seek:(Float)->Unit,
                       setTrim:(Float,Float)->Unit,modifier:Modifier) {
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val fraction=if(duration>0f)(time/duration).coerceIn(0f,1f) else 0f
    val seekTo by rememberUpdatedState(seek)
    val currentTrim by rememberUpdatedState(trim)
    val moveTrim by rememberUpdatedState(setTrim)
    val head by rememberUpdatedState(fraction)
    val accent=if(c.background.luminance()>.5f)Sky else Color(0xff29c2ff)
    fun change(index:Int,value:Float){
        val target=value.coerceIn(0f,1f)
        when(index){
            0->moveTrim(target,currentTrim.endInclusive)
            1->seekTo(target*duration)
            2->moveTrim(currentTrim.start,target)
        }
    }
    BoxWithConstraints(modifier.height(27.dp).pointerInput(duration) {
        if(duration<=0f)return@pointerInput
        awaitEachGesture {
            val down=awaitFirstDown()
            val edge=18.dp.toPx()
            val width=(size.width-2*edge).coerceAtLeast(1f)
            val x=down.position.x-edge
            val left=currentTrim.start*width
            val right=currentTrim.endInclusive*width
            val gap=4.dp.toPx()
            val grip=22.dp.toPx()
            val thumb=when{
                x in (left-grip)..(left-gap)->0
                x in (right+gap)..(right+grip)->2
                else->1
            }
            val gripOffset=when(thumb){0->x-left;2->x-right;else->if(kotlin.math.abs(x-head*width)<8.dp.toPx())x-head*width else 0f}
            down.consume()
            if(thumb==1)change(thumb,(x-gripOffset)/width)
            while(true) {
                val point=awaitPointerEvent().changes.firstOrNull {it.id==down.id} ?: break
                point.consume()
                change(thumb,(point.position.x-edge-gripOffset)/width)
                if(!point.pressed)break
            }
        }
    }){
        Canvas(Modifier.matchParentSize()){
            val edge=18.dp.toPx()
            val w=(size.width-2*edge).coerceAtLeast(1f)
            val y=size.height/2
            val start=edge+w*trim.start;val end=edge+w*trim.endInclusive
            drawLine(c.outlineVariant,Offset(edge,y),Offset(edge+w,y),4.dp.toPx())
            drawLine(accent,Offset(start-4.dp.toPx(),y),Offset(end+4.dp.toPx(),y),4.dp.toPx())
            for(x in listOf(start-10.dp.toPx(),end+10.dp.toPx())){
                drawRoundRect(accent,Offset(x-6.dp.toPx(),y-10.dp.toPx()),Size(12.dp.toPx(),20.dp.toPx()),CornerRadius(4.dp.toPx()))
                drawLine(c.surface,Offset(x,y-5.dp.toPx()),Offset(x,y+5.dp.toPx()),1.dp.toPx())
            }
            val center=Offset(edge+w*fraction,y)
            drawCircle(c.surface,7.5.dp.toPx(),center)
            drawCircle(c.onSurface,6.5.dp.toPx(),center)
        }
        if(duration>0f)for((i,value) in listOf(trim.start,fraction,trim.endInclusive).withIndex()){
            val title=labels.text(listOf("入点","拖动时间轴","出点")[i])
            val x=(maxWidth-36.dp)*value+(i*10).dp
            Box(Modifier.offset(x=x).fillMaxHeight().width(17.dp)
                .semantics{
                    contentDescription=title
                    stateDescription=secondsLabel(value*duration)+" s"
                    progressBarRangeInfo=ProgressBarRangeInfo(value,0f..1f)
                    setProgress {change(i,it);true}
                })
        }
    }
}
