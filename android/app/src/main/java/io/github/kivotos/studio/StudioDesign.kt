package io.github.kivotos.studio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal val Sky=Color(0xff00a2ff)
internal val Emerald=Color(0xff0fa968)
internal val Amber=Color(0xffe59500)
internal fun studioColors(dark:Boolean):ColorScheme {
    val base=if(dark) darkColorScheme() else lightColorScheme()
    fun shade(light:Long,night:Long)=Color(if(dark)night else light)
    val ink=shade(0xff0f1b2d,0xfff1f6ff)
    val muted=shade(0xff4e627e,0xff92a6c4)
    val control=shade(0xffedf2f8,0xff1d2b40)
    val solid=shade(0xffffffff,0xff1c293b)
    val pale=shade(0xffddf1ff,0xff173247)
    return base.copy(primary=shade(0xff0089db,0xff0ea5e9),onPrimary=shade(0xffffffff,0xff081928),
        primaryContainer=pale,onPrimaryContainer=shade(0xff007abd,0xff68d1ff),secondary=muted,
        secondaryContainer=control,onSecondaryContainer=ink,background=shade(0xffeef4fc,0xff0f1624),onBackground=ink,
        surface=solid,onSurface=ink,surfaceVariant=control,onSurfaceVariant=muted,
        surfaceContainerLowest=solid,surfaceContainerLow=shade(0xfff8faff,0xff0e1726),
        surfaceContainer=control,surfaceContainerHigh=solid,surfaceContainerHighest=control,
        outline=shade(0xff8598b2,0xff5e7394),outlineVariant=shade(0x170f264a,0x1f94c3ff),
        error=Color(0xffe54865))
}
internal val studioShapes=Shapes(small=RoundedCornerShape(10.dp),medium=RoundedCornerShape(12.dp),large=RoundedCornerShape(16.dp))
private val t=Typography()
internal val studioType=t.copy(titleLarge=t.titleLarge.copy(fontWeight=FontWeight.Bold),titleMedium=t.titleMedium.copy(fontWeight=FontWeight.Bold),
    titleSmall=t.titleSmall.copy(fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.Bold),
    bodyMedium=t.bodyMedium.copy(fontSize=12.sp,lineHeight=17.sp),
    labelMedium=t.labelMedium.copy(fontSize=11.sp,lineHeight=15.sp),
    labelSmall=t.labelSmall.copy(fontSize=10.sp,lineHeight=14.sp,fontFeatureSettings="tnum"),
    bodySmall=t.bodySmall.copy(fontSize=11.sp,lineHeight=16.sp,fontFeatureSettings="tnum"))

@Composable internal fun Glass(modifier:Modifier=Modifier,radius:Int=16,content:@Composable ()->Unit){
    val c=MaterialTheme.colorScheme
    Surface(modifier,shape=RoundedCornerShape(radius.dp),color=c.surfaceContainerLow.copy(alpha=.98f),contentColor=c.onSurface,
        border=BorderStroke(1.dp,c.outlineVariant),shadowElevation=3.dp,content=content)
}

@Composable internal fun SheetHeader(title:String,close:()->Unit,icon:ImageVector=Icons.Default.Settings,action:@Composable ()->Unit={}){
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(32.dp).background(c.primaryContainer,MaterialTheme.shapes.small),contentAlignment=Alignment.Center){
            Icon(icon,null,Modifier.size(18.dp),tint=c.onPrimaryContainer)
        }
        Label(title,Modifier.weight(1f).padding(start=10.dp),style=MaterialTheme.typography.titleMedium,maxLines=2)
        action()
        IconButton(close){Icon(Icons.Default.Close,LocalLabels.current.text("关闭"),Modifier.size(19.dp))}
    }
}

@Composable private fun SheetBody(title:String,close:()->Unit,fraction:Float,icon:ImageVector,
    action:@Composable ()->Unit,content:@Composable ColumnScope.()->Unit){
    val c=MaterialTheme.colorScheme
    Surface(Modifier.widthIn(max=600.dp).fillMaxWidth().fillMaxHeight(fraction),
        shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),color=c.surface,
        border=BorderStroke(1.dp,c.outlineVariant),shadowElevation=6.dp){
        Column(Modifier.navigationBarsPadding().imePadding()){
            Spacer(Modifier.align(Alignment.CenterHorizontally).padding(top=8.dp,bottom=3.dp)
                .size(36.dp,4.dp).background(c.outline.copy(alpha=.48f),CircleShape))
            SheetHeader(title,close,icon,action)
            HorizontalDivider(color=c.outlineVariant)
            content()
        }
    }
}

@Composable internal fun StudioModalSheet(title:String,close:()->Unit,icon:ImageVector=Icons.Default.List,
    fraction:Float=.89f,action:@Composable ()->Unit={},content:@Composable ColumnScope.()->Unit){
    BackHandler(onBack=close)
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.BottomCenter){
        Box(Modifier.fillMaxSize().background(Color(0xff10253c).copy(alpha=.26f)).clickable(onClick=close))
        SheetBody(title,close,fraction,icon,action,content)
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
            Box(Modifier.size(19.dp).background(Color(rgb),RoundedCornerShape(4.dp)))
            Text(" #",style=MaterialTheme.typography.labelSmall)
            BasicTextField(hex,{s->
                hex=s.take(6)
                if(hex.length==6)hex.toIntOrNull(16)?.let {setColor(0xff000000.toInt() or it)}
            },Modifier.width(59.dp),textStyle=MaterialTheme.typography.labelMedium.copy(color=if(hex.toIntOrNull(16)==null)c.error else c.onSurface),
                cursorBrush=SolidColor(c.primary),singleLine=true)
        }
    }
}

@Composable internal fun Axes(label:String,values:List<Float>,limit:Float,change:(Int,Float)->Unit){
    val c=MaterialTheme.colorScheme
    Label(label,Modifier.padding(top=6.dp,bottom=3.dp),style=MaterialTheme.typography.labelMedium)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        for(i in 0..2){
            var editing by remember {mutableStateOf(false)}
            var input by remember {mutableStateOf("")}
            val display=values[i].toString().removeSuffix(".0")
            val valid=input.toFloatOrNull()?.let {it in -limit..limit}==true
            Row(Modifier.weight(1f).height(34.dp).border(1.dp,if(editing && !valid)c.error else c.outlineVariant,MaterialTheme.shapes.small)
                .padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                Text("XYZ"[i].toString(),fontWeight=FontWeight.Bold,fontSize=10.sp,
                    color=when(i){0->Color(0xffe35471);1->Emerald;else->Sky})
                BasicTextField(if(editing)input else display,{value->
                    input=value
                    value.toFloatOrNull()?.takeIf {it in -limit..limit}?.let {change(i,it)}
                },Modifier.weight(1f).padding(start=5.dp).onFocusChanged {state->
                    if(state.isFocused && !editing)input=display
                    editing=state.isFocused
                },singleLine=true,cursorBrush=SolidColor(c.primary),textStyle=MaterialTheme.typography.labelMedium.copy(color=c.onSurface))
            }
        }
    }
}

@Composable internal fun Chip(label:String,onClick:()->Unit,selected:Boolean=false,enabled:Boolean=true,modifier:Modifier=Modifier,swatch:String?=null){
    val c=MaterialTheme.colorScheme
    val shape=RoundedCornerShape(9.dp)
    Row(modifier.clip(shape).background(if(selected)c.primaryContainer else c.surfaceVariant)
        .border(1.dp,if(selected)c.primary.copy(alpha=.62f) else c.outlineVariant,shape)
        .clickable(enabled,role=Role.Button,onClick=onClick).heightIn(min=28.dp).padding(horizontal=7.dp,vertical=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
        if(swatch!=null){
            Canvas(Modifier.size(12.dp).border(1.dp,c.outlineVariant)){
                drawRect(if(swatch=="色键")Color.Green else if(swatch=="纯色")Color.White else c.outline)
                if(swatch=="透明"){val half=Size(size.width/2,size.height/2);drawRect(Color.White,size=half);drawRect(Color.White,Offset(half.width,half.height),half)}
                if(swatch=="工作室" || swatch=="舞台")drawRect(Brush.linearGradient(listOf(Color.White,Color(0xff9ebdd9))))
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(LocalLabels.current.text(label),style=MaterialTheme.typography.labelSmall.copy(fontWeight=FontWeight.SemiBold),
            color=(if(selected)c.onPrimaryContainer else c.onSurfaceVariant).copy(alpha=if(enabled)1f else .46f),
            maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
@Composable internal fun <T> StudioSegmented(label:String,values:List<T>,selected:T,change:(T)->Unit,display:(T)->String){
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(label.isNotEmpty())Label(label,style=MaterialTheme.typography.labelMedium)
        val scroll=values.size>4
        Row(if(scroll)Modifier.horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            for(v in values)Chip(display(v),{change(v)},selected==v,modifier=if(scroll)Modifier else Modifier.weight(1f),
                swatch=if(label=="背景" || v=="舞台")v.toString() else null)
        }
    }
}

@Composable internal fun StudioSearch(value:String,update:(String)->Unit,label:String,modifier:Modifier=Modifier){
    val c=MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().background(c.surfaceContainerLow,MaterialTheme.shapes.small)
        .border(1.dp,c.outlineVariant,MaterialTheme.shapes.small).height(33.dp).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Default.Search,null,Modifier.size(16.dp),tint=c.onSurfaceVariant)
        BasicTextField(value,update,Modifier.weight(1f).padding(horizontal=5.dp),singleLine=true,
            textStyle=MaterialTheme.typography.bodyMedium.copy(color=c.onSurface,fontSize=14.sp),
            cursorBrush=SolidColor(c.primary),decorationBox={inner->Box{
                if(value.isEmpty())Text(LocalLabels.current.text(label),color=c.onSurfaceVariant.copy(alpha=.75f),
                    fontSize=14.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                inner()
            }})
        if(value.isNotEmpty())ToolButton(Mark.CLOSE,"清理",{update("")},size=26.dp)
    }
}
@Composable internal fun StudioSwitchRow(label:String,value:Boolean,change:(Boolean)->Unit){
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().toggleable(value,role=Role.Switch,onValueChange=change).heightIn(min=39.dp),verticalAlignment=Alignment.CenterVertically){
        Label(label,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
        Box(Modifier.size(27.dp,16.dp).background(if(value)Sky else c.outline,CircleShape).padding(2.dp)){
            Box(Modifier.align(if(value)Alignment.CenterEnd else Alignment.CenterStart).size(12.dp).background(Color.White,CircleShape))
        }
    }
}
@Composable internal fun StudioDisclosure(label:String,initial:Boolean=false,content:@Composable ()->Unit){
    var open by rememberSaveable {mutableStateOf(initial)}
    val c=MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(MaterialTheme.shapes.small)
        .border(1.dp,c.outlineVariant,MaterialTheme.shapes.small)) {
        Row(Modifier.fillMaxWidth().clickable{open=!open}.heightIn(min=32.dp).padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically){
            Glyph(if(open)Mark.DOWN else Mark.NEXT,c.primary,13.dp)
            Label(label,Modifier.weight(1f).padding(start=4.dp),style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold)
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


@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun StudioSliderRow(title:String,reading:String,value:Float,change:(Float)->Unit,valueRange:ClosedFloatingPointRange<Float>){
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min=34.dp),verticalAlignment=Alignment.CenterVertically){
        Label(title,Modifier.widthIn(max=108.dp).padding(end=5.dp),style=MaterialTheme.typography.labelMedium,maxLines=2)
        Slider(value,change,Modifier.weight(1f).height(32.dp),valueRange=valueRange,
            thumb={Box(Modifier.size(14.dp).background(c.primary,CircleShape))},
            track={s->
                val fraction=((s.value-valueRange.start)/(valueRange.endInclusive-valueRange.start)).coerceIn(0f,1f)
                Canvas(Modifier.fillMaxWidth().height(3.dp)){
                    drawRect(c.outlineVariant)
                    drawRect(c.primary,size=Size(size.width*fraction,size.height))
                }
            })
        Label(reading,Modifier.padding(start=6.dp),style=MaterialTheme.typography.labelSmall)
    }
}
