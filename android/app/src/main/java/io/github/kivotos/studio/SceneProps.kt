package io.github.kivotos.studio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

data class Equipment(val source:String="A",val place:Placement=Placement(),val hand:Boolean=false,val donor:NativeActor?=null,
                     internal val manualSource:Boolean=false) {
    val adjusted get()=source=="C" || hand || place!=Placement()
}
class SceneProp(val rig:NativeActor,val label:String,initial:String) {
    var clip by mutableStateOf(initial)
    var motion by mutableStateOf(propMotion(rig,initial))
    var host by mutableStateOf<ActorSlot?>(null)
    var bone by mutableStateOf("")
    var place by mutableStateOf(Placement())
    var visible by mutableStateOf(true)
    internal var storyOwner:String?=null
    var sync by mutableStateOf(true)
    internal var mirror=false
    internal var mountPivot:FloatArray?=null
}
internal fun propMotion(rig:NativeActor,clip:String):RigPlayback {
    val anim=rig.clips[clip]?.open?.invoke(rig) ?: object:SampledAnimation {
        override val duration=0f
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.map { LocalPose(it.position,it.rotation,it.scale) }
    }
    return RigPlayback(rig,rig,anim)
}

internal fun equipmentMeshes(rig:NativeActor,kind:String)=if(kind=="weapon")rig.propGroups["weapon"].orEmpty().toSet()
    else rig.meshes.indices.filter {rig.nodes[rig.meshes[it].node].path.contains("halo",true) || rig.meshes[it].group.contains("halo",true)}.toSet()

internal fun mountedEquipment(native:StageMember,kind:String,e:Equipment,borrowed:NativeActor?=null):StageMember? {
    val p=native.playback
    val donor=when(e.source){"A"->p.actor;"B"->p.driver;"C"->e.donor ?: borrowed;else->null} ?: return null
    val drawable=equipmentMeshes(donor,kind)
    if(drawable.isEmpty())return null
    fun node(rig:NativeActor,keys:List<String>)=keys.firstNotNullOfOrNull { name->
        rig.nodes.indexOfFirst {it.name.replace(' ','_').equals(name,true)}.takeIf {it>=0}
    }
    val anchors=if(kind=="halo")listOf("HaloRoot","Bip001_Head") else listOf("Bip001_Weapon","Bip001_Weapon_R","Bip001_R_Hand")
    val target=node(p.actor,if(e.hand && kind=="weapon")listOf("Bip001_R_Hand")+anchors else anchors) ?: 0
    val source=node(donor,anchors)
    val driver=if(donor===p.actor)p else RigPlayback(donor,p.driver,p.animation).asEquipmentOnly()
    return StageMember(driver,e.place,StageAnchor(native,target,source),drawable)
}

// A Café partner has a CafeTrack but no CafeMount of its own. Loading B for an explicit
// attachment must not also replace A's other accessories, or change the available controls.
internal fun ActorSlot.usesDriverProps(p:RigPlayback)=cafe==null && p.animation !is CafeTrack &&
    p.animation !is ShotCamera && (p.animation as? ClipChain)?.joint!=true

// This CN73 Chise group is a verified wearable; keep it off by default in borrowed Café takes.
internal fun driverPropEnabled(p:RigPlayback,borrowedOrdinaryCafe:Boolean,group:String,userHidden:Boolean?):Boolean =
    userHidden?.not() ?: !(borrowedOrdinaryCafe && p.actor.key!=p.driver.key &&
        p.driver.key=="ch0178" && p.driver.origin=="CHINA/73" && p.actor.origin==p.driver.origin &&
        group=="CH0178_BeachProp_02")

internal fun ordinaryPropMeshPolicy(p:RigPlayback,borrowedOrdinaryCafe:Boolean,hidden:Map<String,Boolean>):Pair<Set<Int>,Set<Int>> {
    val same=p.actor===p.driver || (p.actor.key==p.driver.key && p.actor.origin==p.driver.origin)
    val origin=p.driver.origin
    // The ordinary picker marks B's local class-74 takes before resolving meshes.
    // Loading B later may add B's props, but must not change A's prop ownership.
    // Keep the separate Café gate for its existing, unmarked standalone clips.
    val localDeferred=(borrowedOrdinaryCafe || p.ordinaryBorrow) &&
        p.driver.loadModel!=null && p.actor.origin==origin &&
        (origin.startsWith("CHINA/") || origin.startsWith("JAPAN/")) && origin.substringAfter('/').isNotBlank() &&
        p.edits.secondary.isBlank() && p.edits.mix[BoneGroup.SECONDARY]!=BoneSource.A
    val useDriver=!same && (p.driver.meshes.isNotEmpty() || localDeferred)
    val excludeA=p.actor.propGroups.filterKeys {it!="weapon" && (hidden[it]==true || useDriver)}.values.flatten().toSet()
    val drawB=if(same)emptySet() else p.driver.propGroups.filterKeys {it!="weapon" && driverPropEnabled(p,borrowedOrdinaryCafe,it,hidden[it])}.values.flatten().toSet()
    return excludeA to drawB
}

internal fun stageMembers(slots:List<ActorSlot>,props:List<SceneProp>):List<StageMember> {
    val output=mutableListOf<StageMember>()
    val hosts=mutableMapOf<ActorSlot,StageMember>()
    for(slot in slots) {
        val p=slot.playback ?: continue
        val mounted=slot.socket?.let { (parent,name)->
            val host=hosts[parent] ?: return@let null
            val bone=host.playback.actor.nodes.indexOfFirst {it.name.equals(name,true)}
            if(bone>=0) StageAnchor(host,bone) else null
        }
        val native=StageMember(p,slot.place,mounted,driverGrip=p.animation is ShotCamera &&
            slot.weapon.source=="B" && "weapon" in p.driver.propGroups)
        hosts[slot]=native
        val excluded=slot.cafe?.exclude.orEmpty().toMutableSet()
        val extras=mutableListOf<StageMember>()
        p.jointVehicle?.let {mesh->
            // Ibuki's St_point belongs to the carrier, not the replacement actor.
            val carrier=StageMember(RigPlayback(p.driver,p.driver,p.animation),slot.place,mounted,only=setOf(mesh))
            hosts[slot]=carrier
            extras+=carrier
        }
        if(slot.usesDriverProps(p)){
            val (hideA,drawB)=ordinaryPropMeshPolicy(p,slot.borrowedOrdinaryCafe(p),slot.hiddenProps)
            excluded+=hideA
            // B's existing native playback still resolves the current clip's
            // GameObject/Renderer visibility (including for the shadow pass).
            if(drawB.isNotEmpty())extras+=StageMember(RigPlayback(p.driver,p.driver,p.animation),slot.place,mounted,only=drawB)
        }
        for((kind,e) in listOf("weapon" to slot.weapon,"halo" to slot.halo)) {
            if(e.source=="A" && !e.adjusted)continue
            if(e.source!="隐藏")extras+=mountedEquipment(native,kind,e,slot.borrowed) ?: continue
            excluded+=equipmentMeshes(p.actor,kind)
        }
        if((p.animation as? ClipChain)?.joint==true && slot.jointInstruments.isNotEmpty() &&
            (p.actor.key!=p.driver.key || p.actor.origin!=p.driver.origin)){
            extras+=StageMember(RigPlayback(p.driver,p.driver,p.animation),slot.place,mounted,only=slot.jointInstruments)
        }
        val autoWeapon=if(slot.borrowedOrdinaryCafe(p))OrdinaryCafeWeaponGate.from(p,slot.weapon) else null
        output+=native.copy(exclude=excluded,detachedCafeWeapons=autoWeapon?.let {it::detached})
        output+=extras
    }
    for(prop in props)if(prop.visible){
        val host=hosts[prop.host]
        val bone=host?.playback?.actor?.nodes?.indexOfFirst {it.name==prop.bone} ?: -1
        output+=StageMember(prop.motion,prop.place,if(host!=null && bone>=0)StageAnchor(host,bone,pivot=prop.mountPivot) else null,sync=prop.sync,mirror=prop.mirror)
    }
    return output
}

internal fun displayName(context:Context,uri:Uri):String =
    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst())it.getString(0) else null
    } ?: uri.lastPathSegment ?: "GLB"

data class Furniture(val prop:SceneProp,val student:NativeActor?,val clip:String,val place:Placement,val locked:Boolean)

internal fun readFurniture(files:Map<String,ByteArray>):Furniture {
    val models=cafeDocuments(files)
    val data=models.entries.firstOrNull {it.key.substringAfterLast('/').equals("pack.json",true)}?.value
    val manifest=data?.let {JSONObject(it.toString(Charsets.UTF_8).removePrefix("\uFEFF"))} ?: JSONObject()
    for(key in listOf("name","student","furniture","studentClip","furnitureClip","rootMode")){
        require(!manifest.has(key) || manifest.opt(key) is String){"家具包参数无效"}
    }
    val rootMode=manifest.optString("rootMode","prop-locked")
    require(rootMode=="prop-locked" || rootMode=="ground-scaled"){"家具包参数无效"}
    val offset=manifest.optJSONArray("offset")
    require(!manifest.has("offset") || offset?.length()==3){"家具包参数无效"}
    fun coordinate(axis:Int)=if(offset==null)0f else cafePackNumber(offset.opt(axis))
    val yaw=if(manifest.has("yaw"))cafePackNumber(manifest.opt("yaw")) else 0f
    val place=Placement(-coordinate(0),coordinate(1),coordinate(2),-yaw)
    val studentClip=manifest.optString("studentClip")
    val (model,student)=cafePackModels(models.keys,manifest.optString("furniture"),manifest.optString("student"),studentClip){
        cafeModelInfo(models.getValue(it))
    }
    val rig=GlbReader(models.getValue(model)).read(model.substringAfterLast('/').substringBeforeLast('.'))
        .also {it.origin=cafeImported}
    val propClip=manifest.optString("furnitureClip",rig.clips.keys.firstOrNull().orEmpty())
    require(propClip.isEmpty() || propClip in rig.clips){"家具包缺少片段 · $propClip"}
    val prop=SceneProp(rig,manifest.optString("name").ifBlank {rig.key},propClip)
    val other=student?.let {GlbReader(models.getValue(it)).read(it.substringAfterLast('/'),true).also {it.origin=cafeImported}}
    val name=studentClip.ifEmpty {other?.clips?.keys?.firstOrNull().orEmpty()}
    require(if(other==null)name.isEmpty() else name.isNotBlank() && name in other.clips){"家具包缺少角色片段 · $name"}
    return Furniture(prop,other,name,place,rootMode=="prop-locked")
}

@Composable
internal fun PlacementFields(p:Placement,independent:Boolean=false,showReset:Boolean=true,finish:(()->Unit)?=null,change:(Placement)->Unit) {
    Axes("位置",listOf(p.x,p.y,p.z),3f,finish){i,v->change(when(i){0->p.copy(x=v);1->p.copy(y=v);else->p.copy(z=v)})}
    Axes("旋转",listOf(p.pitch,p.yaw,p.roll),180f,finish){i,v->change(when(i){0->p.copy(pitch=v);1->p.copy(yaw=v);else->p.copy(roll=v)})}
    if(independent)Axes("缩放",List(3){p.axisScale(it)},3f,finish){i,v->change(p.withAxisScale(i,v))}
    else StudioSliderRow("缩放","%.2f".format(p.scale),p.scale,{change(p.copy(scale=it))},valueRange=.01f..4f,defaultValue=1f)
    if(showReset)TextButton({change(Placement(flipX=p.flipX))}){Label("重置变换")}
}


internal fun Placement.axisScale(axis:Int):Float=(when(axis){0->scaleX;1->scaleY;else->scaleZ}) ?: scale
internal fun Placement.withAxisScale(axis:Int,value:Float):Placement {
    val next=if(kotlin.math.abs(value)<.001f){if(value<0f)-.001f else .001f} else value.takeUnless {it==scale}
    return when(axis){0->copy(scaleX=next);1->copy(scaleY=next);else->copy(scaleZ=next)}
}

@Composable
internal fun PropPanel(studio:ResourceModel,borrow:()->Unit,library:()->Unit,selected:SceneProp?,select:(SceneProp?)->Unit,tools:@Composable ()->Unit,close:()->Unit) {
    val picker=rememberLauncherForActivityResult(LocalDocumentsPicker()) {uris->if(uris.isNotEmpty())studio.furniture(uris)}
    val slot=studio.currentSlot
    val labels=LocalLabels.current
    var expandedProp by remember(selected){mutableStateOf(selected)}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)){
        TextButton(close){Label("‹  "+labels.text("调整"))}
        Chip("搜索角色、道具或网格…",library,modifier=Modifier.fillMaxWidth())
        TextButton({studio.borrowTarget=null;borrow()},enabled=!studio.busy){
            Label(labels.text("借用角色 C")+" · "+(slot.borrowed?.let {labels.actorName(it)} ?: labels.text("选择角色")))
        }
        StudioDisclosure("从任意模型借用道具或武器"){
            val needsModel=slot.driver?.let {it.meshes.isEmpty() && it.loadModel!=null}==true
            val donors=listOfNotNull(slot.actor?.let {"A" to it},slot.driver?.takeIf {needsModel || it.meshes.isNotEmpty()}?.let {"B" to it},slot.borrowed?.let {"C" to it}).toMap()
            if(donors.isNotEmpty()){
                var source by remember(slot,donors.keys){mutableStateOf(if("C" in donors)"C" else donors.keys.first())}
                MenuChoice("供体模型",donors.keys.toList(),source,{
                    if(it=="B" && needsModel)studio.loadDriverProps {source="B"} else source=it
                }){it+" · "+labels.actorName(donors.getValue(it))}
                val model=donors.getValue(source)
                val groups=model.propGroups.keys.toList()
                if(groups.isEmpty())Label("此模型没有独立的道具网格。") else {
                    var group by remember(model){mutableStateOf(groups.first())}
                    MenuChoice("网格组",groups,group,{group=it}){if(it=="weapon")"武器" else it}
                    TextButton({studio.borrowMesh(model,group){expandedProp=it;select(it)}},enabled=!studio.busy){Label("仅挂载道具 / 武器")}
                }
            }
        }
        StudioHeading("已挂载道具",Mark.CUBE)
        TextButton({picker.launch(arrayOf("*/*"))},enabled=!studio.busy){Label("打开家具 GLB / ZIP / pack.json")}
        Label(studio.message,style=MaterialTheme.typography.labelSmall)
        for(prop in studio.props){
            TextButton({expandedProp=if(expandedProp===prop)null else prop;select(expandedProp)}){Label(prop.label)}
            if(expandedProp===prop){
                tools()
                Choice("挂载",listOf("场景")+studio.slots.indices.map {"槽 ${it+1}"},prop.host?.let {"槽 ${studio.slots.indexOf(it)+1}"} ?: "场景",{v->
                    prop.host=if(v=="场景")null else studio.slots[v.substringAfter(' ').toInt()-1]
                    prop.bone=prop.host?.actor?.nodes?.firstOrNull()?.name.orEmpty()
                }){it}
                prop.host?.actor?.let { owner ->Choice("骨骼",owner.nodes.map {it.name},prop.bone,{prop.bone=it}){it} }
                if(prop.rig.clips.isNotEmpty())Choice("片段",prop.rig.clips.keys.toList(),prop.clip,{studio.propClip(prop,it)}){it}
                Choice("显隐",listOf(true,false),prop.visible,{prop.visible=it}){if(it)"显示" else "隐藏"}
                Choice("同步",listOf(true,false),prop.sync,{prop.sync=it}){if(it)"跟随时间轴" else "固定起始帧"}
                PlacementFields(prop.place,independent=true){prop.place=it}
                TextButton({studio.props.remove(prop);if(selected===prop)select(null)}){Label("移除")}
            }
        }
        TextButton(close){Label("完成")}
    }
}
