package io.github.kivotos.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.unity3d.player.UnityPlayer
import org.json.JSONObject

internal class PhoneLook(private val s:PhoneStudio) {
    val presets=listOf("流畅","标准","高画质")
    var panel by mutableStateOf(false)
    private val values=JSONObject(s.prefs.getString("picture","{}")!!)
    private val state=mutableStateMapOf<String,Any>()

    init {
        val quality=values.optInt("quality",if(s.performance.light)0 else 1)
        preset(quality)
        for(k in listOf("light","brightness","saturation","contrast","edge","lens","fade","background","particles","shake","lights","scene","grid"))
            if(!values.has(k))values.put(k,when(k){
                "particles","shake","scene","lights"->true
                "grid"->false
                "light"->1
                "lens"->29
                "edge"->.85
                "background"->-1
                else->0
            })
        for(k in values.keys())state[k]=values.get(k)
    }
    private fun preset(i:Int){
        val q=JSONObject().put("quality",i).put("fps",if(i==0)30 else 60)
            .put("resolution",listOf(.65,.85,1.0)[i]).put("aa",i>0).put("shadows",i>0)
            .put("post",i>0).put("depth",i>0).put("bloom",listOf(0.0,.12,.24)[i])
        for(k in q.keys())if(state.isNotEmpty() || !values.has(k))values.put(k,q.get(k))
    }
    fun select(i:Int){
        preset(i)
        for(k in values.keys())state[k]=values.get(k)
        apply()
    }
    fun flag(k:String)=state[k] as Boolean
    fun value(k:String)=(state[k] as Number).toFloat()
    fun set(k:String,v:Any){
        state[k]=v
        values.put(k,v)
        apply()
        if(k=="lens")s.control("lens",value(k))
    }
    val background:Int get()=when(val rgb=value("background").toInt()){
        -1->if(s.dark)0x141519 else 0xe8ecf2
        else->rgb
    }
    // SetLook converts Color32 to linear. Encode the display color once at that boundary.
    private val cameraRgb:Int get(){
        val rgb=Color(background or -0x1000000)
        return Color(rgb.red,rgb.green,rgb.blue,colorSpace=ColorSpaces.LinearSrgb).toArgb()
    }
    val backdrop:Color get(){
        val clear=Color(cameraRgb).convert(ColorSpaces.LinearSrgb)
        return Color(clear.red,clear.green,clear.blue)
    }
    fun apply(){
        if(s.graphics.isEmpty())return
        val preview=JSONObject(state).put("background",cameraRgb and 0xffffff)
        UnityPlayer.UnitySendMessage("Studio","SetLook",preview.toString())
    }
    fun save(){
        val copy=JSONObject(values.toString()).apply {remove("fade");remove("scene");remove("lights")}
        s.prefs.edit().putString("picture",copy.toString()).apply()
    }
}

@Composable internal fun QualityRow(look:PhoneLook){
    ChoiceLine(look.presets,look.presets[look.value("quality").toInt()]){look.select(look.presets.indexOf(it))}
}

@Composable internal fun LookPane(s:PhoneStudio) {
    val look=s.look
    val labels=LocalLabels.current
    val c=MaterialTheme.colorScheme
    @Composable fun slider(k:String,title:String,range:ClosedFloatingPointRange<Float>,defaultValue:Float=0f){
        AdjustRow(title,look.value(k),range,defaultValue){look.set(k,it)}
    }
    @Composable fun toggle(k:String,title:String){
        StudioSwitchRow(title,look.flag(k)){look.set(k,it)}
    }
    LazyColumn(contentPadding=PaddingValues(start=12.dp,end=12.dp,top=4.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item {InsetGroup(spacing=3.dp){
            Label("摄像机",style=studioType.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Chip("原始镜头",{s.control("camera")},selected=s.camera==0,enabled=s.ready&&!s.loading)
                Chip("自由镜头",{s.control("camera",3f)},selected=s.camera==3,enabled=s.ready&&!s.loading)
                Chip("跟随演员",{s.control("camera",4f,x=s.seat.toFloat())},selected=s.camera==4,enabled=s.ready&&!s.loading)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Chip("近景",{s.control("camera",1f)},selected=s.camera==1,enabled=s.ready&&!s.loading)
                Chip("侧面",{s.control("camera",2f)},selected=s.camera==2,enabled=s.ready&&!s.loading)
                Chip("重置镜头",{look.set("lens",29f);s.control("camera")})
            }
            HorizontalDivider(thickness=.5.dp)
            slider("lens","视野",10f..100f,29f)
            if(s.stage!=null)toggle("scene","场景布景")
            toggle("lights","场景灯光")
        }}
        item {InsetGroup(spacing=3.dp){
            Label("预览背景",style=studioType.titleSmall)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                val selected=look.value("background").toInt()
                Chip("默认",{look.set("background",-1)},selected==-1,modifier=Modifier.height(30.dp))
                BoxWithConstraints(Modifier.weight(1f)){
                    val cell=(maxWidth/6).coerceIn(38.dp,48.dp)
                    Row(Modifier.horizontalScroll(rememberScrollState())){
                        for(rgb in listOf(0xffffff,0x1a2131,0x000000,0x61bbff,0x00ff00,0xffdce8)){
                            val active=selected==rgb
                            Box(Modifier.size(cell,44.dp).clip(CircleShape).semantics {contentDescription="#%06X".format(rgb)}
                                .selectable(active){look.set("background",rgb)},contentAlignment=Alignment.Center){
                                if(active)Spacer(Modifier.size(38.dp).border(2.dp,c.primary,CircleShape))
                                val edge=if(rgb==0xffffff)Modifier.border(.5.dp,c.outlineVariant,CircleShape) else Modifier
                                Spacer(Modifier.size(30.dp).background(Color(rgb or -0x1000000),CircleShape).then(edge))
                            }
                        }
                    }
                }
            }
            val color=look.background
            key(color){ColorField("颜色",color or -0x1000000){look.set("background",it and 0xffffff)}}
            HorizontalDivider(thickness=.5.dp)
            toggle("grid","地面网格")
        }}
        item {InsetGroup(spacing=3.dp){
            Label("画质",style=studioType.titleSmall)
            QualityRow(look)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(n in listOf(30,60))Chip("$n FPS",{look.set("fps",n)},look.value("fps").toInt()==n)
                Text(s.graphics,style=studioType.labelSmall,modifier=Modifier.align(Alignment.CenterVertically))
            }
            HorizontalDivider(thickness=.5.dp)
            slider("resolution","渲染比例",.5f..1.25f,1f)
            toggle("aa","抗锯齿")
            toggle("shadows","实时阴影")
            toggle("particles","粒子效果")
            toggle("shake","镜头震动")
            toggle("post","演出后处理")
            toggle("depth","景深")
        }}
        item {InsetGroup(spacing=3.dp){
            Label("光影调色",style=studioType.titleSmall)
            slider("bloom","Bloom",0f..1.5f,.12f)
            slider("edge","描边",0f..2f,.85f)
            slider("light","主光",0f..2f,1f)
            slider("brightness","曝光",-2f..2f)
            slider("contrast","对比度",-100f..100f)
            slider("saturation","饱和度",-100f..100f)
            slider("fade","转暗 / 闪白",-1f..1f)
            HorizontalDivider(thickness=.5.dp)
            TextButton({
                for((key,v) in mapOf("light" to 1f,"brightness" to 0f,"contrast" to 0f,
                    "saturation" to 0f,"particles" to true,"shake" to true,"scene" to true,"lights" to true,"edge" to .85f,
                    "background" to -1,"grid" to false,"fade" to 0f))look.set(key,v)
                look.select(1)
            },Modifier.fillMaxWidth()){Text(labels.text("恢复默认画面"))}
        }}
    }
}
