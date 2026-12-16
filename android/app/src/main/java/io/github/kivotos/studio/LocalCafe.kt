package io.github.kivotos.studio

import java.util.zip.CRC32
import kotlin.math.cos
import kotlin.math.sin

internal data class CafeCue(
    val group:String,val role:String,val clip:UnityObject,val timing:CafeTiming,
    val offset:Placement,val anchor:Int?,val trackId:Long
) {
    val start get()=timing.start
    val length get()=timing.length
    val speed get()=timing.speed
    val end get()=timing.end
    fun local(t:Float)=timing.local(t)
    val window get()=CafeWindow(group,role,start,length)
}

internal data class CafeControl(
    val group:String,val label:String,val node:Int?,val periods:List<CafeTiming>,val unsupported:String?=null,
    val external:CafeExternalSlot?=null
)
internal data class CafeTimeline(val cues:List<CafeCue>,val controls:List<CafeControl>) {
    fun warnings(main:CafeWindow):List<String> = controls.mapNotNull {control->
        control.unsupported?.takeIf {
            cafeBranchMatches(main,control.group,control.label,control.periods) &&
                control.periods.any {it.intersects(main)}
        }
    }.distinct()
}

// ActorReader walks each prefab in Transform order. Bind by object identity in that
// order, not by node name: cabinets can have two children with the same name/path.
internal fun UnityLibrary.cafeNodeIds(root:UnityObject,rig:NativeActor):Map<UnityObject,Int> {
    val ids=mutableMapOf<UnityObject,Int>()
    fun visit(go:UnityObject,transform:UnityObject,parent:Int){
        val index=ids.size
        val node=rig.nodes.getOrNull(index)
        require(node!=null && node.parent==parent && node.name==go.fields()["m_Name"] && go !in ids){
            "家具 ${rig.key} · 附件节点层次不匹配 · $index"
        }
        ids[go]=index
        for(child in transform.fields()["m_Children"].rows()){
            val tr=requireNotNull(resolve(transform.asset,child))
            val next=requireNotNull(resolve(tr.asset,tr.fields()["m_GameObject"].fields()))
            visit(next,tr,index)
        }
    }
    val transform=root.fields()["m_Component"].rows().firstNotNullOf {row->
        resolve(root.asset,row["component"].fields())?.takeIf {it.classId==4}
    }
    visit(root,transform,-1)
    return ids
}

/** Unity hashes paths relative to the bound Animator. Two distinct Animator roots
 * can have identical full paths. Restrict hashes to the root's actual subtree. */
internal fun NativeActor.cafePathMap(anchor:Int):Map<Int,Int> {
    val prefix=nodes[anchor].path
    val paths=mutableMapOf(0 to anchor)
    // ActorReader emits a depth-first pre-order; the next sibling closes this subtree.
    for(i in anchor+1 until nodes.size){
        if(nodes[i].parent<anchor)break
        val relative=nodes[i].path.removePrefix(prefix).removePrefix("/")
        val hash=CRC32().apply {update(relative.toByteArray(Charsets.UTF_8))}.value.toInt()
        paths.putIfAbsent(hash,i)
    }
    return paths
}

private fun cafeOffset(track:Map<String,Any>,asset:Map<String,Any>):Placement {
    fun Map<String,Any>.value(field:String,axis:String)=((get(field)?.fields()?.get(axis)) as? Number)?.toFloat() ?: 0f
    val yaw=track.value("m_EulerAngles","y")
    val r=Math.toRadians(yaw.toDouble())
    val x=asset.value("m_Position","x")
    val z=asset.value("m_Position","z")
    return Placement(
        track.value("m_Position","x")+(x*cos(r)+z*sin(r)).toFloat(),
        track.value("m_Position","y")+asset.value("m_Position","y"),
        track.value("m_Position","z")+(z*cos(r)-x*sin(r)).toFloat(),
        yaw+asset.value("m_EulerAngles","y"))
}

private fun Map<String,Any>.cafeTiming(next:Float):CafeTiming {
    fun hold(side:String)=if((get("m_${side}ExtrapolationMode") as? Number)?.toInt()==1)
        (get("m_${side}ExtrapolationTime") as? Number)?.toFloat() ?: 0f else 0f
    return CafeTiming(f("m_Start"),f("m_Duration"),f("m_ClipIn"),f("m_TimeScale"),hold("Pre"),hold("Post"),next)
}
private fun Map<String,Any>.enabled(field:String)=get(field)==true || (get(field) as? Number)?.toInt()==1

// Every lookup is resolved against the selected regional prefab and its local dependencies.
internal fun UnityLibrary.cafeTimeline(root:UnityObject,rig:NativeActor,group:String):CafeTimeline {
    val director=root.fields()["m_Component"].rows().firstNotNullOfOrNull {row->
        resolve(root.asset,row["component"].fields())?.takeIf {it.classId==320}
    } ?: error("缺少家具导演 · ${rig.key}")
    val settings=director.fields()
    val timeline=requireNotNull(resolve(director.asset,settings["m_PlayableAsset"].fields())){"缺少家具时间轴 · ${rig.key}"}
    val nodes by lazy {cafeNodeIds(root,rig)}
    fun boundNode(component:UnityObject?):Int? {
        if(component==null)return null
        if(component.classId==1)return nodes[component]
        val ref=component.fields()["m_GameObject"]?.fields() ?: return null
        return resolve(component.asset,ref)?.let(nodes::get)
    }
    val bindings=settings["m_SceneBindings"].rows().associate {row->
        val key=row["key"].fields()
        val file=key.i("m_FileID")
        val cab=if(file==0)director.asset.name.lowercase() else director.asset.externals[file-1]
        (cab to key["m_PathID"] as Long) to row["value"].fields()
    }
    val exposed by lazy {
        val table=settings["m_ExposedReferences"]
        val rows=if(table is Map<*,*>)table["m_References"] else table
        if(rows is List<*>)rows.rows().associate {it["first"] to it["second"]} else emptyMap()
    }
    fun controlNode(owner:UnityObject,source:Map<String,Any>):Int? {
        val field=source["sourceGameObject"]?.fields() ?: return null
        val exposedRef=exposed[field["exposedName"]]
        val value=if(exposedRef is Map<*,*>)resolve(director.asset,exposedRef.fields())
            else field["defaultValue"]?.fields()?.let {resolve(owner.asset,it)}
        return boundNode(value)
    }

    val roles=Regex("""\d+(?:_\d+)?""")
    val branchLabel=Regex("""(?:Only|Required|Add|Make|Bgm)Track(?:_.+)?""")
    val cues=mutableListOf<CafeCue>()
    val controls=mutableListOf<CafeControl>()
    val visited=mutableSetOf<UnityObject>()
    fun walk(track:UnityObject,parent:String) {
        if(!visited.add(track))return
        val data=track.fields()
        val label=data["m_Name"].toString()
        val branch=if(label=="Object_Idle" || label==group || branchLabel.matches(label))label else parent
        if(branch==group || branch=="Object_Idle"){
            val student=roles.matches(label)
            // Student tracks start muted in some prefabs and are enabled by the game per take.
            if(student || !data.enabled("m_Muted")){
                val clips=data["m_Clips"]?.rows().orEmpty().sortedBy {it.f("m_Start")}
                val times=clips.mapIndexed {i,part->part.cafeTiming(clips.getOrNull(i+1)?.f("m_Start") ?: Float.POSITIVE_INFINITY)}
                val target by lazy {
                    bindings[track.asset.name.lowercase() to track.id]?.let {boundNode(resolve(director.asset,it))}
                }
                val animation="m_TrackOffset" in data
                if(!student && "m_PostPlaybackState" in data && clips.isNotEmpty()){
                    val node=target
                    controls+=CafeControl(branch,label,node,times,if(node==null)"缺少附件开关 · $label" else null)
                }else for((i,part) in clips.withIndex()){
                    val timing=times[i]
                    val asset=part["m_Asset"].fields()
                    if(asset["m_PathID"]==0L)continue
                    val owner=resolve(track.asset,asset)
                    if(owner==null){
                        if(student || animation)error("家具 ${rig.key} · 缺少轨道片段 $branch / $label")
                        controls+=CafeControl(branch,label,null,listOf(timing),"缺少附件控制片段 · $label")
                        continue
                    }
                    val source=owner.fields()
                    if(!student && !animation){
                        // Source-activation controls are safe to drive on this rig. An external
                        // spawn is not an activation of the parent and must never hide the prop.
                        val prefab=source["prefabGameObject"]?.fields()?.get("m_PathID") as? Long
                        if(prefab!=null && prefab!=0L){
                            val display=part["m_DisplayName"] ?: label
                            // Preserve the original PPtr owner. Do not open unrelated variants'
                            // FX dependencies or treat the ExposedReference as a visibility gate.
                            controls+=CafeControl(branch,label,null,listOf(timing),"未播放外部预制体 · $display",
                                CafeExternalSlot(track,i,owner,director,part))
                        }else if("sourceGameObject" in source && source.enabled("active")){
                            val node=controlNode(owner,source)
                            controls+=CafeControl(branch,label,node,listOf(timing),if(node==null)"缺少附件绑定 · $label" else null)
                        }
                        continue
                    }
                    val ref=source["m_Clip"]?.fields() ?: continue
                    if(ref["m_PathID"]==0L)continue
                    val anchor=if(student)null else target
                    if(!student && anchor==null){
                        controls+=CafeControl(branch,label,null,listOf(timing),"缺少家具动画绑定 · $label")
                        continue
                    }
                    val clip=requireNotNull(resolve(owner.asset,ref)?.takeIf {it.classId==74}){
                        "家具 ${rig.key} · 缺少动画 $branch / $label · ${ref["m_PathID"]}"
                    }
                    cues+=CafeCue(branch,label,clip,timing,cafeOffset(data,source),anchor,track.id)
                }
            }
        }
        for(field in listOf("m_Tracks","m_Children"))for(ref in data[field]?.rows().orEmpty()){
            resolve(track.asset,ref)?.let {walk(it,branch)}
        }
    }
    walk(timeline,"")
    return CafeTimeline(cues,controls)
}

internal fun furnitureTrack(rig:NativeActor,timeline:CafeTimeline,main:CafeCue):SampledAnimation? {
    val window=main.window
    val mappings=mutableMapOf<Int,Map<Int,Int>>()
    val layers=timeline.cues.filter {it.anchor!=null}.groupBy {it.trackId}.values.flatMap {parts->
        val track=parts.first()
        if(!cafeBranchMatches(window,track.group,track.role,parts.map {it.timing}))return@flatMap emptyList()
        val idle=track.group=="Object_Idle"
        parts.filter {idle || it.timing.intersects(window)}.map {cue->
            val anchor=requireNotNull(cue.anchor)
            val animation=UnityAnimation(rig,cue.clip,mappings.getOrPut(anchor){rig.cafePathMap(anchor)})
            CafeLayer(cue.timing,idle,animation,animation.cafeProperties(rig.nodes))
        }
    }
    val gates=timeline.controls.filter {it.node!=null && cafeBranchMatches(window,it.group,it.label,it.periods)}
        .groupBy {requireNotNull(it.node)}.map {(node,rows)->CafeGate(node,rows.flatMap {it.periods})}
    return CafeAttachmentTrack(window,layers,gates).takeIf {it.animatedNodes.isNotEmpty()}
}
