package io.github.kivotos.studio

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun View.studioTick(){performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)}
internal fun View.studioConfirm(){performHapticFeedback(HapticFeedbackConstants.CONFIRM)}

internal val Sky=Color(0xff007aff)
internal val Emerald=Color(0xff34c759)
internal val Amber=Color(0xffffb000)
internal val SheetShape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp)
internal fun studioColors(dark:Boolean):ColorScheme {
    val base=if(dark) darkColorScheme() else lightColorScheme()
    fun shade(light:Long,night:Long)=Color(if(dark)night else light)
    val ink=shade(0xff1c1c1e,0xffffffff)
    val muted=shade(0xff6c6c70,0xff98989f)
    val control=shade(0xffe5e5ea,0xff2c2c2e)
    val card=shade(0xffffffff,0xff1c1c1e)
    val blue=shade(0xff007aff,0xff0a84ff)
    val separator=if(dark)Color(0xff545458).copy(alpha=.45f) else Color(0xff3c3c43).copy(alpha=.14f)
    return base.copy(primary=blue,onPrimary=Color.White,surfaceTint=blue,
        primaryContainer=shade(0x1f007aff,0x290a84ff),onPrimaryContainer=shade(0xff007aff,0xff409cff),
        secondary=muted,secondaryContainer=control,onSecondaryContainer=ink,
        background=shade(0xfff2f2f7,0xff000000),onBackground=ink,
        surface=card,onSurface=ink,surfaceVariant=control,onSurfaceVariant=muted,
        surfaceContainerLowest=card,surfaceContainerLow=shade(0xfff2f2f7,0xff121214),
        surfaceContainer=control,surfaceContainerHigh=shade(0xffffffff,0xff3a3a3c),surfaceContainerHighest=control,
        outline=Color(0xff8e8e93),outlineVariant=separator,error=shade(0xffff3b30,0xffff453a))
}
internal val studioShapes=Shapes(small=RoundedCornerShape(11.dp),medium=RoundedCornerShape(14.dp),large=RoundedCornerShape(18.dp))
private val t=Typography()
internal val studioType=t.copy(
    titleLarge=t.titleLarge.copy(fontWeight=FontWeight.Bold,fontFeatureSettings="tnum"),
    titleMedium=t.titleMedium.copy(fontWeight=FontWeight.SemiBold,fontFeatureSettings="tnum"),
    titleSmall=t.titleSmall.copy(fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,fontFeatureSettings="tnum"),
    bodyMedium=t.bodyMedium.copy(fontSize=13.sp,lineHeight=18.sp,fontFeatureSettings="tnum"),
    labelLarge=t.labelLarge.copy(fontWeight=FontWeight.SemiBold,fontFeatureSettings="tnum"),
    labelMedium=t.labelMedium.copy(fontSize=12.sp,lineHeight=16.sp,fontFeatureSettings="tnum"),
    labelSmall=t.labelSmall.copy(fontSize=11.sp,lineHeight=14.sp,fontFeatureSettings="tnum"),
    bodySmall=t.bodySmall.copy(fontSize=11.sp,lineHeight=16.sp,fontFeatureSettings="tnum"))

@Composable internal fun SheetGrabber(){
    val dark=MaterialTheme.colorScheme.background==Color.Black
    val tint=if(dark)Color(0xffebebf5).copy(alpha=.30f) else Color(0xff3c3c43).copy(alpha=.28f)
    Spacer(Modifier.size(36.dp,5.dp).background(tint,CircleShape))
}

@Composable internal fun SheetClose(close:()->Unit,modifier:Modifier=Modifier){
    val c=MaterialTheme.colorScheme
    IconButton(close,modifier.size(44.dp)){
        Icon(Icons.Default.Close,LocalLabels.current.text("关闭"),Modifier.size(28.dp)
            .background(c.surfaceVariant,CircleShape).padding(5.dp),tint=c.onSurfaceVariant)
    }
}

@Composable internal fun Glass(modifier:Modifier=Modifier,radius:Int=16,content:@Composable ()->Unit){
    val c=MaterialTheme.colorScheme
    Surface(modifier,shape=RoundedCornerShape(radius.dp),color=c.surfaceContainerLow.copy(alpha=.98f),contentColor=c.onSurface,
        border=BorderStroke(.5.dp,c.outlineVariant),shadowElevation=3.dp,content=content)
}

@Composable internal fun SheetHeader(title:String,close:()->Unit,modifier:Modifier=Modifier,grabber:Boolean=true){
    Column(modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
        if(grabber)Box(Modifier.padding(top=8.dp)){SheetGrabber()}
        Box(Modifier.fillMaxWidth().height(46.dp)){
            Label(title,Modifier.align(Alignment.Center).padding(horizontal=48.dp),style=studioType.titleMedium,maxLines=1)
            SheetClose(close,Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable internal fun StudioModalSheet(title:String,close:()->Unit,fraction:Float=.89f,wrap:Boolean=false,
    content:@Composable ColumnScope.()->Unit){
    BackHandler(onBack=close)
    val c=MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.BottomCenter){
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.30f)).clickable(onClick=close))
        val height=if(wrap)Modifier.heightIn(max=maxHeight*fraction) else Modifier.fillMaxHeight(fraction)
        Surface(Modifier.widthIn(max=600.dp).fillMaxWidth().then(height),
            shape=SheetShape,color=c.surfaceContainerLow,shadowElevation=10.dp){
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))){
                SheetHeader(title,close,Modifier.padding(horizontal=12.dp))
                HorizontalDivider(thickness=.5.dp,color=c.outlineVariant)
                content()
            }
        }
    }
}

private val LocalInsetGroup=staticCompositionLocalOf {false}

@Composable internal fun InsetGroup(verticalPadding:Dp=8.dp,spacing:Dp=5.dp,content:@Composable ColumnScope.()->Unit){
    CompositionLocalProvider(LocalInsetGroup provides true){
        Column(Modifier.fillMaxWidth().clip(studioShapes.medium).background(MaterialTheme.colorScheme.surface)
            .padding(horizontal=14.dp,vertical=verticalPadding),verticalArrangement=Arrangement.spacedBy(spacing),content=content)
    }
}

@Composable internal fun StudioHeading(text:String,mark:Mark){
    Row(Modifier.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Glyph(mark,MaterialTheme.colorScheme.primary,size=15.dp)
        Label(text,style=MaterialTheme.typography.titleSmall)
    }
}

@Composable internal fun ColorField(label:String,rgb:Int,setColor:(Int)->Unit){
    val c=MaterialTheme.colorScheme
    var hex by remember {mutableStateOf("%06X".format(rgb and 0xffffff))}
    Row(Modifier.fillMaxWidth().height(36.dp),verticalAlignment=Alignment.CenterVertically){
        Label(label,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
        Row(Modifier.background(c.surfaceVariant,MaterialTheme.shapes.small).padding(5.dp),verticalAlignment=Alignment.CenterVertically){
            val swatch=RoundedCornerShape(4.dp)
            Box(Modifier.size(19.dp).background(Color(rgb),swatch).border(.5.dp,c.outlineVariant,swatch))
            Text(" #",style=MaterialTheme.typography.labelSmall)
            BasicTextField(hex,{s->
                hex=s.take(6)
                if(hex.length==6)hex.toIntOrNull(16)?.let {setColor(0xff000000.toInt() or it)}
            },Modifier.width(59.dp),textStyle=MaterialTheme.typography.labelMedium.copy(color=if(hex.toIntOrNull(16)==null)c.error else c.onSurface),
                cursorBrush=SolidColor(c.primary),singleLine=true)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun Axes(label:String,values:List<Float>,limit:Float,finish:(()->Unit)?=null,change:(Int,Float)->Unit){
    val c=MaterialTheme.colorScheme
    val view=LocalView.current
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=LocalFocusManager.current
    val home=if(label=="缩放")1f else 0f
    val rate=if(limit==180f).5f else .005f
    val done by rememberUpdatedState(finish)
    Label(label,Modifier.padding(top=6.dp,bottom=3.dp),style=MaterialTheme.typography.labelMedium)
    val row=remember {BringIntoViewRequester()}
    Row(Modifier.fillMaxWidth().bringIntoViewRequester(row),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        for(i in 0..2){
            val request=remember {FocusRequester()}
            var editing by remember {mutableStateOf(false)}
            if(editing){
                val ime=WindowInsets.ime.getBottom(LocalDensity.current)
                LaunchedEffect(ime){if(ime>0)row.bringIntoView()}
            }
            var sliding by remember {mutableStateOf(false)}
            var input by remember {mutableStateOf(TextFieldValue())}
            var layout by remember {mutableStateOf<TextLayoutResult?>(null)}
            val current by rememberUpdatedState(values[i])
            val update by rememberUpdatedState(change)
            val display=values[i].toString().removeSuffix(".0")
            val invalid=editing && input.text.toFloatOrNull()?.let {it in -limit..limit}!=true
            val field=if(LocalInsetGroup.current)Modifier.height(40.dp)
                .background(when{sliding->c.primaryContainer;invalid->c.error.copy(alpha=.12f);else->c.surfaceVariant},studioShapes.small)
                else Modifier.height(34.dp).border(1.dp,if(invalid)c.error else c.outlineVariant,studioShapes.small)
            val ring=if(sliding)Modifier.border(1.dp,c.primary,studioShapes.small) else Modifier
            DisposableEffect(Unit){onDispose {if(editing || sliding)done?.invoke()}}
            Box(Modifier.weight(1f).then(field).then(ring)){
                Row(Modifier.fillMaxSize().padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("XYZ"[i].toString(),Modifier.width(12.dp),fontWeight=FontWeight.Bold,fontSize=10.sp,
                        color=when(i){0->Color(0xffe35471);1->Emerald;else->Sky})
                    BasicTextField(if(editing)input else TextFieldValue(display),{value->
                        input=value
                        value.text.toFloatOrNull()?.takeIf {it in -limit..limit}?.let {update(i,it)}
                    },Modifier.weight(1f).padding(start=5.dp).focusRequester(request).onFocusChanged {state->
                        if(state.isFocused && !editing)input=TextFieldValue(display,TextRange(0,display.length))
                        if(!state.isFocused && editing)done?.invoke()
                        editing=state.isFocused
                    },singleLine=true,onTextLayout={layout=it},
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal,imeAction=ImeAction.Done),
                        keyboardActions=KeyboardActions(onDone={focus.clearFocus()}),
                        cursorBrush=SolidColor(c.primary),textStyle=studioType.labelMedium.copy(color=if(invalid)c.error else c.onSurface))
                }
                Box(Modifier.matchParentSize().pointerInput(home){
                    detectTapGestures(onDoubleTap={
                        focus.clearFocus()
                        if(current!=home)update(i,home)
                        done?.invoke()
                        view.studioConfirm()
                    },onTap={at->
                        if(!editing)request.requestFocus()
                        else layout?.let {
                            val cursor=it.getOffsetForPosition(Offset(at.x-24.dp.toPx(),0f))
                            input=input.copy(selection=TextRange(cursor))
                        }
                        keyboard?.show()
                    })
                }.pointerInput(home,limit){
                    val point=Detent(home,4f*rate)
                    var raw=0f
                    fun release(){sliding=false;done?.invoke()}
                    detectHorizontalDragGestures(onDragStart={
                        focus.clearFocus()
                        raw=current
                        point.begin(raw)
                        sliding=true
                    },onDragCancel=::release,onDragEnd=::release){_,dx->
                        raw=(raw+dx/density*rate).coerceIn(-limit,limit)
                        val precision=if(limit==180f)10f else 1000f
                        val next=point.snap((raw*precision).roundToInt()/precision,view,detectCrossing=true)
                        if(next!=current)update(i,next)
                    }
                })
            }
        }
    }
}

@Composable internal fun Chip(label:String,onClick:()->Unit,selected:Boolean=false,enabled:Boolean=true,modifier:Modifier=Modifier,swatch:String?=null,icon:Mark?=null){
    val c=MaterialTheme.colorScheme
    val dark=c.background==Color.Black
    val fill=when{
        selected->c.primaryContainer
        dark->c.surfaceVariant
        LocalInsetGroup.current->c.surfaceContainerLow
        else->c.surface
    }
    val ink=when{
        selected->c.primary
        dark->c.onSurface.copy(alpha=.86f)
        else->c.onSurfaceVariant
    }
    Row(modifier.semantics {this.selected=selected}.clip(MaterialTheme.shapes.small).background(fill)
        .clickable(enabled,role=Role.Button,onClick=onClick).heightIn(min=34.dp).padding(horizontal=10.dp,vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
        if(icon!=null){
            Glyph(icon,if(enabled)ink else ink.copy(alpha=.46f),14.dp)
            Spacer(Modifier.width(4.dp))
        }
        if(swatch!=null){
            Canvas(Modifier.size(12.dp).border(1.dp,c.outlineVariant)){
                drawRect(if(swatch=="色键")Color.Green else if(swatch=="纯色")Color.White else c.outline)
                if(swatch=="透明"){val half=Size(size.width/2,size.height/2);drawRect(Color.White,size=half);drawRect(Color.White,Offset(half.width,half.height),half)}
                if(swatch=="工作室" || swatch=="舞台")drawRect(Brush.linearGradient(listOf(Color.White,Color(0xff9ebdd9))))
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(LocalLabels.current.text(label),style=MaterialTheme.typography.labelMedium.copy(fontWeight=FontWeight.SemiBold),
            color=if(enabled)ink else ink.copy(alpha=.46f),
            maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
@Composable internal fun <T> StudioSegments(values:List<T>,selected:T,change:(T)->Unit,display:(T)->String){
    val c=MaterialTheme.colorScheme
    val view=LocalView.current
    val slider=if(c.background==Color.Black)Color(0xff636366) else Color.White
    val shape=RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().height(34.dp).background(c.surfaceVariant,RoundedCornerShape(10.dp)).padding(2.5.dp)){
        for(v in values){
            val active=selected==v
            val tab=if(active)Modifier.shadow(1.5.dp,shape).background(slider,shape) else Modifier.clip(shape)
            Box(Modifier.weight(1f).fillMaxHeight().then(tab).selectable(active,role=Role.Tab){
                if(!active)view.studioTick()
                change(v)
            },
                contentAlignment=Alignment.Center){
                Text(display(v),style=studioType.titleSmall,color=c.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis,
                    fontWeight=if(active)FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable internal fun <T> StudioSegmented(label:String,values:List<T>,selected:T,change:(T)->Unit,display:(T)->String){
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(label.isNotEmpty())Label(label,style=MaterialTheme.typography.labelMedium)
        val scroll=values.size>4
        if(!scroll && label=="语言")StudioSegments(values,selected,change,display)
        else Row(if(scroll)Modifier.horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            for(v in values)Chip(display(v),{change(v)},selected==v,modifier=if(scroll)Modifier else Modifier.weight(1f),
                swatch=if(label=="背景" || v=="舞台")v.toString() else null)
        }
    }
}

@Composable internal fun StudioSearch(value:String,update:(String)->Unit,label:String,modifier:Modifier=Modifier){
    val c=MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().height(42.dp).background(c.surfaceVariant,RoundedCornerShape(11.dp))
        .padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Default.Search,null,Modifier.size(19.dp),tint=c.onSurfaceVariant)
        BasicTextField(value,update,Modifier.weight(1f).padding(horizontal=5.dp),singleLine=true,
            textStyle=MaterialTheme.typography.bodyMedium.copy(color=c.onSurface,fontSize=14.sp),
            cursorBrush=SolidColor(c.primary),decorationBox={inner->Box{
                if(value.isEmpty())Text(LocalLabels.current.text(label),color=c.onSurfaceVariant,
                    fontSize=14.sp,fontWeight=FontWeight.Normal,maxLines=1,overflow=TextOverflow.Ellipsis)
                inner()
            }})
        if(value.isNotEmpty())ToolButton(Mark.CLOSE,"清理",{update("")},size=36.dp)
    }
}
@Composable internal fun StudioSwitchRow(label:String,value:Boolean,change:(Boolean)->Unit){
    val c=MaterialTheme.colorScheme
    val view=LocalView.current
    Row(Modifier.fillMaxWidth().toggleable(value,role=Role.Switch){
        view.studioTick()
        change(it)
    }.heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically){
        Label(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        val offset by animateDpAsState(if(value)20.dp else 0.dp,tween(170),label="switch")
        Box(Modifier.size(49.dp,29.dp).background(if(value)Emerald else c.outline.copy(alpha=.38f),CircleShape).padding(2.dp)){
            Spacer(Modifier.offset(x=offset).size(25.dp).shadow(2.dp,CircleShape).background(Color.White,CircleShape))
        }
    }
}
@Composable internal fun StudioDisclosure(label:String,initial:Boolean=false,content:@Composable ()->Unit){
    var open by rememberSaveable {mutableStateOf(initial)}
    val c=MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(MaterialTheme.shapes.small)
        .background(c.surface,MaterialTheme.shapes.small)) {
        Row(Modifier.fillMaxWidth().clickable{open=!open}.heightIn(min=32.dp).padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically){
            Glyph(if(open)Mark.DOWN else Mark.NEXT,c.primary,13.dp)
            Label(label,Modifier.weight(1f).padding(start=4.dp),style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.SemiBold)
        }
        if(open)Column(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=4.dp)){content()}
    }
}


@Composable internal fun StudioCover(dark:Boolean,catalog:String?,select:()->Unit,ex:()->Unit,connect:()->Unit){
    val colors=if(dark)listOf(Color(0xff182235),Color(0xff0f1624),Color(0xff090e18)) else listOf(Color(0xfffafdfe),Color(0xffeef4fc),Color(0xffdfeafa))
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.radialGradient(colors))){
        val safe=Modifier.align(Alignment.Center).fillMaxWidth().fillMaxHeight(.62f)
        Canvas(safe){
            if(!dark)drawRect(Brush.radialGradient(listOf(Color(0x4492b6d9),Color.Transparent),Offset(size.width*.5f,size.height*.30f),size.minDimension*.49f))
            val y=size.height*.87f
            val center=Offset(size.width*.5f,y)
            scale(1f,.09f,center){drawCircle(Brush.radialGradient(listOf(Color(0x34416895),Color.Transparent),center,size.width*.23f),size.width*.23f,center)}
        }
        Image(painterResource(R.drawable.studio_placeholder),null,Modifier.align(Alignment.Center).offset(y=(-28).dp).fillMaxWidth(.76f).fillMaxHeight(.57f))
        Glass(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).widthIn(max=400.dp).fillMaxWidth(),20){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
                Label(catalog ?: "选择角色与动作",style=MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(select,Modifier.weight(1f)){Label("选择角色 A")}
                    FilledTonalButton(ex,Modifier.weight(1f)){Label("EX Cut-in")}
                }
                if(catalog==null)TextButton(connect){Label("连接本机游戏资源")}
            }
        }
    }
}


@Composable internal fun ScrubThumb(held:Boolean=false){
    val diameter by animateDpAsState(if(held)16.dp else 12.dp,tween(120),label="thumb")
    Box(Modifier.size(16.dp),contentAlignment=Alignment.Center){
        Spacer(Modifier.size(diameter).shadow(2.dp,CircleShape).background(Color.White,CircleShape)
            .border(.5.dp,Color.Black.copy(alpha=.06f),CircleShape))
    }
}

@Composable internal fun ScrubTrack(end:Float,start:Float=0f,marker:Float?=null){
    val c=MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxWidth().height(4.dp)){
        val radius=androidx.compose.ui.geometry.CornerRadius(size.height/2)
        drawRoundRect(c.surfaceVariant,cornerRadius=radius)
        if(end!=start)drawRoundRect(c.primary,Offset(size.width*minOf(start,end),0f),
            Size(size.width*abs(end-start),size.height),radius)
        if(marker!=null)drawCircle(c.onSurface.copy(alpha=.65f),1.dp.toPx(),Offset(size.width*marker,center.y))
    }
}

private class Detent(val home:Float,val tolerance:Float){
    private var armed=false
    private var previous=home
    fun begin(value:Float){armed=value!=home;previous=value}
    fun snap(value:Float,view:View,detectCrossing:Boolean=false):Float {
        val distance=abs(value-home)
        val near=distance<=tolerance
        if(armed && (near || detectCrossing && (previous-home)*(value-home)<0f)){
            view.studioTick()
            armed=false
        }
        if(distance>tolerance*1.25f)armed=true
        previous=value
        return if(near)home else value
    }
}

@Composable private fun ScrubReadout(held:Boolean,fraction:Float,reading:String){
    val opacity by animateFloatAsState(if(held)1f else 0f,tween(if(held)65 else 125),label="readout")
    if(!held && opacity==0f)return
    val position=remember(fraction){object:PopupPositionProvider{
        override fun calculatePosition(anchorBounds:IntRect,windowSize:IntSize,layoutDirection:LayoutDirection,popupContentSize:IntSize):IntOffset {
            val half=popupContentSize.width/2
            val center=anchorBounds.left+(anchorBounds.width*fraction).roundToInt()
            val x=(center-half).coerceIn(anchorBounds.left,maxOf(anchorBounds.left,anchorBounds.right-popupContentSize.width))
            val y=anchorBounds.top-popupContentSize.height-anchorBounds.height/4
            return IntOffset(x,if(y>=0)y else anchorBounds.bottom)
        }
    }}
    Popup(position,properties=PopupProperties(focusable=false,dismissOnBackPress=false,dismissOnClickOutside=false)){
        Text(reading,Modifier.graphicsLayer {alpha=opacity}.background(Color(0xef27272a),CircleShape)
            .padding(horizontal=11.dp,vertical=5.dp),color=Color.White,style=studioType.titleSmall,maxLines=1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun StudioScrubber(value:Float,change:(Float)->Unit,modifier:Modifier,
    range:ClosedFloatingPointRange<Float>,enabled:Boolean=true,finish:(()->Unit)?=null,
    defaultValue:Float?=null,title:String?=null,reading:String?=null){
    val input=remember {MutableInteractionSource()}
    val drag by input.collectIsDraggedAsState()
    val press by input.collectIsPressedAsState()
    var sliding by remember {mutableStateOf(false)}
    val held=drag || press || sliding
    val view=LocalView.current
    val scope=rememberCoroutineScope()
    val current by rememberUpdatedState(value)
    val update by rememberUpdatedState(change)
    val done by rememberUpdatedState(finish)
    var resetJob by remember {mutableStateOf<Job?>(null)}
    val span=range.endInclusive-range.start
    fun fraction(v:Float)=((v-range.start)/span).coerceIn(0f,1f)
    val bipolar=range.start<0f && range.endInclusive>0f
    fun reset(){
        val target=defaultValue?:return
        view.studioConfirm()
        resetJob?.cancel()
        if(current==target)return
        resetJob=scope.launch {
            try {
                animate(current,target,animationSpec=tween(170)){v,_->update(v)}
            }finally{done?.invoke()}
        }
    }
    val resetTarget=if(defaultValue!=null && enabled)Modifier.pointerInput(defaultValue){
        detectTapGestures(onDoubleTap={reset()})
    }else Modifier
    Row(modifier.heightIn(min=36.dp),verticalAlignment=Alignment.CenterVertically){
        if(title!=null)Box(resetTarget.widthIn(min=36.dp,max=108.dp).heightIn(min=36.dp).padding(end=6.dp),
            contentAlignment=Alignment.CenterStart){
            Label(title,style=studioType.labelMedium,maxLines=2)
        }
        Box(Modifier.weight(1f).height(36.dp),contentAlignment=Alignment.Center){
            Slider(value,change,Modifier.fillMaxSize(),enabled=enabled,valueRange=range,onValueChangeFinished=finish,
                interactionSource=input,thumb={ScrubThumb(held)},track={s->
                    ScrubTrack(fraction(s.value),if(bipolar)fraction(0f) else 0f,defaultValue?.let(::fraction))
                })
            if(enabled && defaultValue!=null){
                val point=remember(defaultValue,span){Detent(defaultValue,span*.02f)}
                fun release(){sliding=false;done?.invoke()}
                // A double tap must not commit a first, intermediate seek.
                Box(Modifier.matchParentSize().pointerInput(range,defaultValue){
                    detectTapGestures(onDoubleTap={reset()},onTap={p->
                        resetJob?.cancel()
                        val edge=8.dp.toPx()
                        val f=((p.x-edge)/(size.width-2*edge)).coerceIn(0f,1f)
                        point.begin(current)
                        update(point.snap(range.start+span*f,view))
                        done?.invoke()
                    })
                }.pointerInput(range,defaultValue){
                    detectHorizontalDragGestures(onDragStart={
                        resetJob?.cancel()
                        point.begin(current)
                        sliding=true
                    },onDragCancel=::release,onDragEnd=::release){event,_->
                        val edge=8.dp.toPx()
                        val f=((event.position.x-edge)/(size.width-2*edge)).coerceIn(0f,1f)
                        update(point.snap(range.start+span*f,view))
                    }
                })
            }
            Box(Modifier.fillMaxSize().padding(horizontal=8.dp)){
                ScrubReadout(held,fraction(value),reading?:"%.2fs".format(value))
            }
        }
        if(reading!=null)Box(resetTarget.widthIn(min=48.dp).heightIn(min=36.dp).padding(start=5.dp),
            contentAlignment=Alignment.CenterEnd){
            Text(reading,style=studioType.labelMedium,maxLines=1)
        }
    }
}

@Composable internal fun StudioSliderRow(title:String,reading:String,value:Float,change:(Float)->Unit,
    valueRange:ClosedFloatingPointRange<Float>,defaultValue:Float?=null,finish:(()->Unit)?=null){
    StudioScrubber(value,change,Modifier.fillMaxWidth(),valueRange,finish=finish,
        defaultValue=defaultValue,title=title,reading=reading)
}
