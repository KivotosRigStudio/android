package io.github.kivotos.studio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.input.pointer.pointerInput
import java.util.Locale

@Composable internal fun CropEditor(s:PhoneStudio) {
    val e=s.export
    val spec=e.options()
    val originalScale=remember {e.cropScale}
    val originalOffset=remember {e.cropOffset}
    fun cancel(){
        e.cropScale=originalScale
        e.cropOffset=originalOffset
        e.cropping=false
    }
    BackHandler(onBack=::cancel)
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing).background(Color.Black))
        val aspect=spec.width.toFloat()/spec.height
        Box(Modifier.weight(1f).fillMaxWidth().drawBehind {
            val w=minOf(size.width,size.height*aspect)
            val h=w/aspect
            clipRect((size.width-w)/2,(size.height-h)/2,(size.width+w)/2,(size.height+h)/2,ClipOp.Difference){
                drawRect(Color.Black)
            }
        },contentAlignment=Alignment.Center){
            Canvas(Modifier.aspectRatio(aspect).studioViewport(s).pointerInput(spec.width,spec.height){
                detectTransformGestures {_,pan,zoom,_->
                    e.cropScale=(e.cropScale/zoom).coerceIn(1f,4f)
                    e.cropOffset+=Offset(pan.x/size.width,pan.y/size.height)
                    e.cropOffset=e.crop().center-Offset(.5f,.5f)
                }
            }){
                val r=e.crop()
                val x=r.left*size.width
                val y=r.top*size.height
                val w=r.width*size.width
                val h=r.height*size.height
                val shade=Color.Black.copy(alpha=.58f)
                drawRect(shade,Offset.Zero,Size(size.width,y))
                drawRect(shade,Offset(0f,y+h),Size(size.width,(size.height-y-h).coerceAtLeast(0f)))
                drawRect(shade,Offset(0f,y),Size(x,h))
                drawRect(shade,Offset(x+w,y),Size((size.width-x-w).coerceAtLeast(0f),h))
                drawRect(Color.White,Offset(x,y),Size(w,h),style=Stroke(1.4.dp.toPx()))
                val guide=Color.White.copy(alpha=.38f)
                for(i in 1..2){
                    drawLine(guide,Offset(x+i*w/3,y),Offset(x+i*w/3,y+h))
                    drawLine(guide,Offset(x,y+i*h/3),Offset(x+w,y+i*h/3))
                }
            }
        }
        val c=MaterialTheme.colorScheme
        Surface(Modifier.fillMaxWidth(),color=c.surface){
            BoxWithConstraints(Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))
                .padding(horizontal=12.dp,vertical=7.dp),contentAlignment=Alignment.Center){
                TextButton(::cancel,Modifier.align(Alignment.CenterStart),contentPadding=PaddingValues(horizontal=5.dp)){Label("取消")}
                if(maxWidth>=340.dp)Label(if(maxWidth>=440.dp)"拖动取景，双指缩放" else "裁剪画面",
                    Modifier.padding(horizontal=138.dp),style=studioType.bodySmall,maxLines=1)
                Row(Modifier.align(Alignment.CenterEnd),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    TextButton(e::resetCrop,contentPadding=PaddingValues(horizontal=5.dp)){Label("重置")}
                    Button({e.cropping=false},Modifier.height(38.dp),shape=CircleShape,contentPadding=PaddingValues(horizontal=13.dp),
                        colors=ButtonDefaults.buttonColors(containerColor=c.primary,contentColor=c.onPrimary)){
                        Label("确认裁剪",style=studioType.titleSmall,maxLines=1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ExportPane(s:PhoneStudio) {
    val e=s.export
    val portrait=LocalPortrait.current
    val c=MaterialTheme.colorScheme
    val delivery=e.session.delivery
    val draft=delivery.draft
    val key=delivery.key
    val labels=LocalLabels.current
    val editing=WindowInsets.ime.getBottom(LocalDensity.current)>0 && draft==null && !e.busy
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){answer->
        e.session.save(s.activity,key,answer.data.singleExportReply(answer.resultCode))
    }
    fun close(){
        when {
            e.busy->e.stop.cancel()
            delivery.saving || delivery.waiting->e.session.dismiss()
            else->{e.session.dismiss();e.close()}
        }
    }
    BackHandler(onBack=::close)
    // A separate dialog window pauses Unity when the Activity loses focus.
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.48f)).pointerInput(Unit){detectTapGestures{}}.safeDrawingPadding(),
        contentAlignment=if(portrait)Alignment.BottomCenter else Alignment.Center){
        val size=when {
            !portrait->Modifier.widthIn(max=680.dp).fillMaxWidth(.96f).heightIn(max=455.dp).padding(vertical=5.dp)
            e.busy->Modifier.fillMaxWidth().wrapContentHeight()
            editing->Modifier.fillMaxSize()
            draft!=null->Modifier.fillMaxWidth().fillMaxHeight(.90f)
            else->Modifier.fillMaxWidth().heightIn(max=maxHeight*.84f).wrapContentHeight()
        }
        val action=ButtonDefaults.filledTonalButtonColors(containerColor=c.primary,contentColor=c.onPrimary)
        val option=ButtonDefaults.filledTonalButtonColors(containerColor=c.surface,contentColor=c.primary)
        Surface(size,shape=if(portrait)SheetShape else studioShapes.large,color=c.surfaceContainerLow) {
            val options=draft==null && !e.busy
            val inset=Modifier.padding(horizontal=12.dp)
            Column((if(options)Modifier else inset).padding(bottom=9.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                if(!editing || portrait)SheetHeader(if(draft==null)"导出" else "预览成品",::close,
                    modifier=if(options)inset else Modifier,grabber=portrait && !editing)
                if((e.busy || draft!=null) && e.route.isNotEmpty())Label(e.route,style=studioType.bodySmall)
                if(e.busy){
                    LinearProgressIndicator(progress={e.progress.toFloat()/e.count},modifier=Modifier.fillMaxWidth())
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Label(if(e.mixing)"混合音频 · AAC" else e.format+" · ${e.progress} / ${e.count} 帧",Modifier.weight(1f),studioType.bodyMedium)
                        TextButton({e.stop.cancel()}){Label("取消导出")}
                    }
                }else if(draft!=null){
                    Label(draft.title+" · "+draft.summary,style=studioType.bodyMedium)
                    if(draft.kind!=OutputKind.PNG)AndroidView(
                        factory={ExportPreview(it,Uri.fromFile(draft.file),draft.kind,labels,draft.bookmark)},
                        update={it.blockMedia(delivery.saving || delivery.waiting)},
                        modifier=if(portrait)Modifier.weight(1f).fillMaxWidth() else Modifier.weight(1f,false).fillMaxWidth().height(200.dp))
                    else if(e.still){
                        val picture by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null,draft.file){
                            value=withContext(Dispatchers.IO){
                                val options=android.graphics.BitmapFactory.Options().apply {inSampleSize=if(e.pixels>=2560)2 else 1}
                                android.graphics.BitmapFactory.decodeFile(draft.file.path,options)?.asImageBitmap()
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()){picture?.let {Image(it,null,Modifier.fillMaxSize())}}
                    }
                    Label(if(delivery.saving)"正在保存" else delivery.message.ifEmpty {"Download/KivotosStudio"},style=studioType.bodySmall)
                    val canSave=!delivery.saving && !delivery.waiting
                    val save=@Composable {modifier:Modifier->
                        FilledTonalButton({e.session.saveDownloads(s.activity,key)},modifier,enabled=canSave,colors=action){Label("保存到本机下载")}
                    }
                    if(portrait)save(Modifier.fillMaxWidth().heightIn(min=48.dp))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                        val secondary=if(portrait)Modifier.weight(1f).heightIn(min=48.dp) else Modifier
                        FilledTonalButton({
                            val item=delivery.begin(key)?:return@FilledTonalButton
                            try {picker.launch(item.createDocumentIntent())}catch(_:android.content.ActivityNotFoundException){delivery.rejectPicker(key,SAF_FAILED)}
                        },secondary,enabled=canSave,colors=option,contentPadding=PaddingValues(horizontal=10.dp)){Label("选择保存位置")}
                        FilledTonalButton(e.session::dismiss,secondary,enabled=canSave,colors=option,contentPadding=PaddingValues(horizontal=10.dp)){Label("重新导出")}
                        if(!portrait)save(Modifier.weight(1f))
                    }
                }else{
                    val o=e.options()
                    val available=remember(o.width,o.height,o.fps,o.background,o.kind){o.canEncode()}
                    val grid=SampleGrid(o)
                    val rangeOk=e.still || e.end>e.start
                    Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
                        ChoiceLine(listOf("MP4","WebM","GIF","当前 PNG","PNG ZIP","PNG 序列"),e.format,12.dp){
                            e.format=it
                            if(it=="MP4" && e.matte=="透明")e.matte="原画面"
                            if(it=="GIF" && e.fps==60)e.fps=50
                            if(it!="GIF" && e.fps==50)e.fps=60
                        }
                        val resolution=@Composable {modifier:Modifier->
                            Column(modifier,verticalArrangement=Arrangement.spacedBy(7.dp)){
                                Label("分辨率",style=studioType.labelMedium)
                                val res=mapOf(1280 to "720p",1920 to "1080p",2560 to "2K",3840 to "4K")
                                ChoiceLine(res.values.toList(),res.getValue(e.pixels)){value->e.pixels=res.entries.first {it.value==value}.key}
                                ChoiceLine(listOf("9:16","16:9","1:1","4:3","屏幕"),e.ratio,select=e::reframe)
                                if(!e.still)ChoiceLine(listOf("24 FPS","30 FPS",if(e.format=="GIF")"50 FPS" else "60 FPS"),"${e.fps} FPS"){e.fps=it.substringBefore(' ').toInt()}
                                Chip("裁剪画面",{e.cropping=true},e.cropScale>1f || e.cropOffset!=Offset.Zero)
                            }
                        }
                        val background=@Composable {modifier:Modifier->
                            Column(modifier,verticalArrangement=Arrangement.spacedBy(7.dp)){
                                Label("背景",style=studioType.labelMedium)
                                val bg=listOf("原画面","纯色","绿幕")+(if(o.kind==OutputKind.MP4)emptyList() else listOf("透明"))
                                ChoiceLine(bg,e.matte){e.matte=it}
                                if(e.matte=="纯色")ColorField("颜色",e.rgb or -0x1000000){e.rgb=it}
                                if(o.kind==OutputKind.GIF)ChoiceLine(listOf("快速","均衡","高质量"),e.quality){e.quality=it}
                                if(!e.still){
                                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                        val focus=LocalFocusManager.current
                                        for(first in listOf(true,false)){
                                            val time=if(first)e.start else e.end
                                            var input by remember {mutableStateOf<String?>(null)}
                                            val value=input?.replace(',','.')?.toFloatOrNull()
                                            val ok=input==null || (value!=null && value in 0f..s.duration)
                                            TextField(input?:"%.3f".format(Locale.ROOT,time),{v->
                                                input=v
                                                val t=v.replace(',','.').toFloatOrNull()
                                                if(t!=null && t in 0f..s.duration) {
                                                    if(first)e.start=t.coerceAtMost(e.end) else e.end=t.coerceAtLeast(e.start)
                                                }
                                            },Modifier.weight(1f).onFocusChanged {if(!it.isFocused)input=null},
                                                shape=studioShapes.small,colors=TextFieldDefaults.colors(
                                                    focusedContainerColor=c.surface,unfocusedContainerColor=c.surface,
                                                    focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent),
                                                singleLine=true,isError=!ok,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
                                                keyboardActions=KeyboardActions(onDone={focus.clearFocus()}),
                                                label={Label(if(first)"起点 (s)" else "终点 (s)",style=studioType.labelSmall)},
                                                textStyle=studioType.bodySmall)
                                        }
                                    }
                                    RangeSlider(e.start..e.end,{e.start=it.start;e.end=it.endInclusive},
                                        modifier=Modifier.fillMaxWidth().padding(horizontal=4.dp).height(36.dp),valueRange=0f..s.duration,
                                        startThumb={ScrubThumb()},endThumb={ScrubThumb()},
                                        track={ScrubTrack(e.end/s.duration,e.start/s.duration)})
                                }
                            }
                        }
                        if(portrait){
                            resolution(inset.fillMaxWidth())
                            background(inset.fillMaxWidth())
                        }else Row(inset,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            resolution(Modifier.weight(1f))
                            background(Modifier.weight(1f))
                        }
                        if(o.kind==OutputKind.MP4)Row(inset,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Chip("音效和语音",{e.includeFx=!e.includeFx},e.includeFx)
                            val track=s.music.track
                            if(track!=null)Chip("BGM · "+s.music.catalog.resolve(track).title,{e.includeMusic=!e.includeMusic},e.includeMusic,modifier=Modifier.weight(1f))
                            else Label("从音乐面板选择 BGM",Modifier.weight(1f),style=studioType.bodySmall)
                        }
                    }
                    if(e.result.isNotBlank()){
                        val hint=if(e.failed && o.kind==OutputKind.MP4)" · "+labels.text("可降低分辨率或帧率") else ""
                        Text(labels.text(e.result)+hint,modifier=inset,color=if(e.failed)c.error else c.onSurface,style=studioType.bodyMedium,maxLines=3)
                    }
                    if(!editing || portrait)Row(inset,verticalAlignment=Alignment.CenterVertically) {
                        val spec=if(!available)"当前编码器不支持此规格，可降低分辨率或帧率" else if(!rangeOk)"请选择导出区间" else
                            "${o.width} × ${o.height} · "+(if(e.still)"当前帧" else "${grid.count} 帧 · %.2f s".format(Locale.ROOT,grid.duration))
                        Text(labels.text(spec),Modifier.weight(1f).padding(end=8.dp),color=if(!available || !rangeOk)c.error else c.onSurface,style=studioType.bodyMedium)
                        FilledTonalButton(e::render,enabled=available && rangeOk,colors=action){Label("开始导出")}
                    }
                }
            }
        }
    }
}
