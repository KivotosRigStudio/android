package io.github.kivotos.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

internal data class RigOffset(val placement:Placement=Placement(),val source:String="",val muted:Boolean=false){
    fun json(key:String)=with(placement){
        JSONObject().put("name",key).put("x",x).put("y",y).put("z",z)
            .put("pitch",pitch).put("yaw",yaw).put("roll",roll)
            .put("sx",axisScale(0)).put("sy",axisScale(1)).put("sz",axisScale(2))
            .put("source",source).put("muted",muted)
    }
}

internal data class RigTune(val grip:Boolean=true,val arm:Float=0f,val locked:Boolean=false,
    val showBag:Boolean=false,val anchor:String="",val adjustments:Map<String,RigOffset> = emptyMap()) {
    fun json()=JSONObject().put("grip",grip).put("arm",arm).put("locked",locked).put("showBag",showBag)
        .put("anchor",anchor).put("adjustments",JSONArray(adjustments.map{it.value.json(it.key)}))
    companion object {
        fun from(j:JSONObject?):RigTune {
            if(j==null)return RigTune()
            val offsets=j.items("adjustments").associate {v->
                val pose=Placement(v.value("x"),v.value("y"),v.value("z"),v.value("yaw"),
                    pitch=v.value("pitch"),roll=v.value("roll"),scaleX=v.value("sx"),scaleY=v.value("sy"),scaleZ=v.value("sz"))
                v.getString("name") to RigOffset(pose,v.optString("source"),v.optBoolean("muted"))
            }
            return RigTune(j.optBoolean("grip",true),j.value("arm"),j.optBoolean("locked"),
                j.optBoolean("showBag"),j.optString("anchor"),offsets)
        }
    }
}

internal fun PhoneStudio.adjust(next:RigTune,continuous:Boolean=false) {
    if(!ready || next==role.tune || loading && (!continuous || tuningSeat!=seat))return
    val embedded=stage!=null || cut!=null && seat>0
    val needsSeat=embedded && role==CastRole(role.source,role.source,role.clip) && bones.isEmpty()
    editRole(role.copy(tune=next),continuous)
    if(loading)return
    if(needsSeat){
        open()
        // Embedded actors acquire their editable rig asynchronously on the first gesture.
        if(continuous && loading)tuningSeat=seat
    }else applyRigEdit(seat)
}

private val targets=linkedMapOf(
    "身体" to "@body","头部" to "@head","武器" to "@weapon","光环" to "@halo","道具" to "@prop",
    "左手" to "Bip001 L Hand","右手" to "Bip001 R Hand","颈部" to "Bip001 Neck",
    "左肩" to "Bip001 L Clavicle","右肩" to "Bip001 R Clavicle","骨骼" to "")

@Composable internal fun AdvancedRig(s:PhoneStudio) {
    val tune=s.role.tune
    val actor=s.index?.actors?.get(s.role.body)
    var tab by remember(s.seat) {mutableStateOf("身体")}
    var query by remember(s.seat){mutableStateOf("")}
    var custom by remember(s.seat){mutableStateOf("")}
    val key=targets.getValue(tab).ifEmpty {custom}
    val offset=tune.adjustments[key]?:RigOffset()
    fun change(o:RigOffset,continuous:Boolean=false) {
        val next=if(o==RigOffset())tune.adjustments-key else tune.adjustments+(key to o)
        s.adjust(tune.copy(adjustments=next),continuous)
    }
    val c=MaterialTheme.colorScheme
    val focus=LocalFocusManager.current
    val solo=s.stage==null && s.cut==null && s.group==null
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
        InsetGroup(verticalPadding=8.dp,spacing=0.dp){
            Label("基础姿态",Modifier.padding(vertical=5.dp),style=studioType.titleSmall)
            StudioSwitchRow("握持修正",tune.grip){s.adjust(tune.copy(grip=it))}
            if(solo){
                HorizontalDivider(Modifier.padding(start=12.dp),thickness=.5.dp,color=c.outlineVariant)
                StudioSwitchRow("镜像",s.role.flip){if(!s.loading){s.editRole(s.role.copy(flip=it));s.open()}}
            }
            HorizontalDivider(Modifier.padding(start=12.dp),thickness=.5.dp,color=c.outlineVariant)
            StudioSwitchRow("锁定根骨位置",tune.locked){s.adjust(tune.copy(locked=it))}
            if(actor?.optString("code").equals("CH0251",true))
                StudioSwitchRow("保留动作原有背包",tune.showBag){s.adjust(tune.copy(showBag=it))}
            HorizontalDivider(Modifier.padding(start=12.dp),thickness=.5.dp,color=c.outlineVariant)
            AdjustRow("手臂展开",tune.arm,-35f..35f,0f,s::finishEdit){s.adjust(tune.copy(arm=it),continuous=true)}
        }
        InsetGroup(verticalPadding=12.dp,spacing=8.dp){
            val sections=remember(s.seatParts,s.seat){s.bones.groupBy {rigBoneGroup(canonical(it))}}
            if(sections.isNotEmpty()){
                Label("分区混合",style=studioType.titleSmall)
                var section by remember(sections){mutableStateOf(sections.keys.first())}
                ChoiceLine(sections.keys.map {it.label},section.label){label->
                    section=sections.keys.first {it.label==label}
                }
                val names=sections.getValue(section)
                val sources=mapOf("动作 B" to "","演员 A" to "@idle","绑定姿态" to "@rest")
                val active=names.map {tune.adjustments[it]?.source.orEmpty()}.distinct().singleOrNull()
                ChoiceLine(sources.keys.toList(),sources.entries.firstOrNull {it.value==active}?.key.orEmpty()){label->
                    val changes=tune.adjustments.toMutableMap()
                    for(name in names){
                        val edit=(changes[name]?:RigOffset()).copy(source=sources.getValue(label))
                        if(edit==RigOffset())changes.remove(name) else changes[name]=edit
                    }
                    s.adjust(tune.copy(adjustments=changes))
                }
                HorizontalDivider(Modifier.padding(start=12.dp),thickness=.5.dp,color=c.outlineVariant)
            }
            Label("武器挂点",style=studioType.titleSmall)
            val anchors=mapOf("自动" to "","右手" to "Bip001 R Hand","左手" to "Bip001 L Hand","背部" to "Bip001 Spine1")
            ChoiceLine(anchors.keys.toList(),anchors.entries.first {it.value==tune.anchor}.key){
                s.adjust(tune.copy(anchor=anchors.getValue(it)))
            }
        }
        InsetGroup(verticalPadding=12.dp,spacing=5.dp){
            Label("位置、旋转与缩放",style=studioType.titleSmall)
            ChoiceLine(targets.keys.toList(),tab){tab=it}
            if(tab=="骨骼"){
                StudioSearch(query,{query=it},"搜索骨骼")
                ChoiceLine(s.bones.filter {it.contains(query,true)},custom){custom=it}
            }
            if(key.isNotEmpty()){
                if(!key.startsWith("@")){
                    StudioSwitchRow("隐藏骨骼",offset.muted){change(offset.copy(muted=it))}
                    val choices=listOf("动作 B","演员 A","绑定姿态")
                    val origins=listOf("","@idle","@rest")
                    ChoiceLine(choices,choices.getOrNull(origins.indexOf(offset.source)).orEmpty()){v->
                        change(offset.copy(source=origins[choices.indexOf(v)]))
                    }
                    var filter by remember(key){mutableStateOf("")}
                    StudioSearch(filter,{filter=it},"重映射动作骨骼")
                    if(filter.isNotBlank())ChoiceLine(s.motionBones.filter {it.contains(filter,true)},offset.source){
                        change(offset.copy(source=it))
                    }
                }
                key(key){
                    PlacementFields(offset.placement,independent=true,showReset=false,finish=s::finishEdit){
                        change(offset.copy(placement=it),continuous=true)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top=6.dp),thickness=.5.dp,color=c.outlineVariant)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                TextButton({
                    focus.clearFocus()
                    change(offset.copy(placement=Placement()))
                },Modifier.weight(1f),enabled=key.isNotEmpty() && !s.loading,contentPadding=PaddingValues(horizontal=4.dp)){
                    Label("重置当前变换",maxLines=1)
                }
                VerticalDivider(Modifier.height(18.dp),thickness=.5.dp,color=c.outlineVariant)
                TextButton({
                    focus.clearFocus()
                    if(solo && s.role.flip){
                        s.editRole(s.role.copy(flip=false,tune=RigTune()))
                        s.open()
                    }else s.adjust(RigTune())
                },Modifier.weight(1f),enabled=!s.loading,colors=ButtonDefaults.textButtonColors(contentColor=c.error),
                    contentPadding=PaddingValues(horizontal=4.dp)){
                    Label("全部重置",maxLines=1)
                }
            }
        }
    }
}
