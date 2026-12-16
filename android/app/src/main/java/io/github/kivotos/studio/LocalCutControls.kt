package io.github.kivotos.studio

import java.util.concurrent.CancellationException

/** Native workbench companions, not Unity player replacements. Each Animator
 * must have an actual track and a self-contained hierarchy in this local cut. */
internal data class BoundCutControls(val members:List<BoundCutActor> = emptyList(),val warnings:List<String> = emptyList(),
                                     val emitters:List<LocalParticleEmitter> = emptyList(),
                                     val copies:List<LocalDirectorCopyTrack> = emptyList(),
                                     val backdrops:List<LocalDirectorBackdrop> = emptyList())

/** This only mounts verified independent stage rigs. It is neither an
 * actor bone attachment nor a world-origin guess for a missing binding. */
internal class NativeStageControl(val owner:DirectorMotion,private val mount:NativeBackdropMount?,
                                  private val cinematicOnly:Boolean=true) {
    fun modelAt(t:Float):FloatArray? {
        // A confirmed serialized null is Unity's original unparented prefab.
        if(mount==null)return floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val entry=owner.cameraEntryAt(t) ?: return null
        return entry.value.nativeSceneMount(mount.objectKey,entry.key.local(t),t,owner.lampPlans[entry.value])
    }
    fun allows(host:StageMember,t:Float,cinematicStudio:Boolean):Boolean =
        (!cinematicOnly || cinematicStudio && host.playback.edits.exCamera) &&
            host.sync && host.only==null && host.playback.edits.exEffects &&
            host.playback.animation.localDirector===owner && modelAt(t)!=null
}

internal class MountedNativeStageTrack(animation:DirectorMotion,private val stage:NativeStageControl):SampledAnimation by animation {
    fun modelAt(t:Float)=stage.modelAt(t)
}

private const val mountedBandControl="FX_CH0220_EX01_Cutin_Band_Dummy_01"
private const val mountedBandCompanion="$mountedBandControl/FX_CH0221_NonWeapon_CuyIn_Dummy_01"
private const val mountedBandInertWeapon="$mountedBandCompanion/CH0155_Weapon"
private const val mountedBandInertStar="$mountedBandCompanion/CH0155_Star"

/** These exact original construction meshes are not drawable. The Weapon
 * has two canonical null slots and the resolved OL_CH0155_Star has one.
 * Similar names, broken external PPtrs and mixed slots are not exceptions.
 * ActorReader still checks the selected prefab material override separately. */
internal fun UnityLibrary.originalBandNullRenderers(prefab:UnityObject):Set<UnityObject> {
    val found=linkedMapOf<String,MutableList<UnityObject>>()
    visitPrefabComponents(this,listOf(prefab)){path,item->
        if((path==mountedBandInertWeapon || path==mountedBandInertStar) && item.classId in setOf(23,137))
            found.getOrPut(path){mutableListOf()}.add(item)
    }
    return found.mapNotNullTo(mutableSetOf()){(path,items)->
        val item=items.singleOrNull()?.takeIf {it.classId==137} ?: return@mapNotNullTo null
        val data=item.fields()
        val slots=data["m_Materials"]?.rows().orEmpty()
        val star=path==mountedBandInertStar
        if(slots.size!=(if(star)1 else 2) || !slots.all {it["m_FileID"]==0 && it["m_PathID"]==0L})
            return@mapNotNullTo null
        if(star){
            val mesh=optionalLampInfo {resolve(item.asset,data["m_Mesh"].fields())}
            if(mesh?.classId!=43 || optionalLampInfo {mesh.fields()["m_Name"]}!="OL_CH0155_Star")
                return@mapNotNullTo null
        }
        item
    }
}

internal fun UnityLibrary.originalBandStageControl(motion:DirectorMotion,control:DirectorClip):NativeStageControl? {
    if(!motion.sourceActor.key.equals("ch0220",true) || !motion.timeline.name.equals("CH0220_EX_Cutin",true) ||
        control.prefabName!=mountedBandControl)return null
    val prefab=requireNotNull(control.control)
    val slot=requireNotNull(control.controlAsset)
    val fields=slot.fields()
    require(slot.classId==114 && prefab.classId==1 && prefab.fields()["m_Name"]==mountedBandControl &&
        fields["active"].directorFlag()==true && fields["updateDirector"].directorFlag()==true &&
        resolve(slot.asset,fields["prefabGameObject"].fields())===prefab){"原舞台控制绑定不完整"}
    val source=requireNotNull(fields["sourceGameObject"]){"原舞台控制缺少挂点声明"}
    val ref=source.fields()["defaultValue"].fields()
    require(ref["m_FileID"] is Int && ref["m_PathID"] is Long){"原舞台控制挂点引用异常"}
    return NativeStageControl(motion,nativeBackdropMount(motion,slot,source))
}

internal class BoundCutActor(val control:DirectorClip,val animation:DirectorMotion,
                             actor:NativeActor,val gates:List<List<DirectorClip>>,val root:Int=0,
                             val sceneControl:NativeStageControl?=null) {
    private val playback=RigPlayback(actor,actor,sceneControl?.let {MountedNativeStageTrack(animation,it)} ?: animation)
    fun member(host:StageMember,t:Float,allowSceneControl:Boolean=false):StageMember? {
        if(!control.activeAt(t) || !animation.onStage(t) || gates.any {windows->windows.none {it.activeAt(t)}})return null
        if(sceneControl!=null && !sceneControl.allows(host,t,allowSceneControl))return null
        return StageMember(playback,host.place,host.anchor)
    }
}

internal fun SampledAnimation.directorProps(host:StageMember,seconds:Float,allowSceneControl:Boolean=false):List<StageMember> {
    val shot=localDirector ?: return emptyList()
    if(!host.playback.edits.exEffects || seconds<0f || seconds>=shot.duration)return emptyList()
    return buildList {
        shot.prop?.member(host,seconds)?.let(::add)
        for(child in shot.localControls.members)child.member(host,seconds,allowSceneControl)?.let(::add)
    }
}

private fun Map<String,Any>.flag(name:String,otherwise:Boolean=false):Boolean=when(val value=get(name)){
    null->otherwise
    is Number->value.toInt()!=0
    else->value==true
}

private fun UnityLibrary.controlTransform(go:UnityObject):UnityObject =
    go.fields()["m_Component"].rows().firstNotNullOfOrNull {row->
        resolve(go.asset,row["component"].fields())?.takeIf {it.classId==4}
    } ?: error("缺少 Transform · "+go.fields()["m_Name"])

/** Root through the parent of target. Never substitute the scene origin for
 * a missing anchor or try matching a sibling by display name. */
internal fun UnityLibrary.controlParents(target:UnityObject,root:UnityObject):List<UnityObject> {
    val result=linkedSetOf<UnityObject>()
    var node=target
    while(node!==root){
        val transform=controlTransform(node)
        val parent=resolve(transform.asset,transform.fields()["m_Father"].fields()) ?: error("绑定对象不在原控制预制体内")
        node=resolve(parent.asset,parent.fields()["m_GameObject"].fields()) ?: error("缺少父节点")
        require(result.add(node)){"控制层级循环"}
    }
    return result.toList().asReversed()
}

internal data class BoundRig(val actor:NativeActor,val paths:Map<Int,Int>)

/** Include the authored ancestors instead of flattening a rotated/nonuniformly
 * scaled control into a guessed Placement. Skin palette indices remain local. */
internal fun UnityLibrary.boundRig(target:UnityObject,parents:List<UnityObject>,origin:String,
                                  provenNullRenderers:Set<UnityObject>,identity:String?=null):BoundRig {
    val name=target.fields()["m_Name"] as String
    val original=ActorReader(this).load(name,rootObject=target,haloPrefab=target,provenNullRenderers=provenNullRenderers)
    require(original.meshes.any {m->m.parts.any {it.texture!=null}}){"缺少已解析的本机贴图 · $name"}
    val anchor=parents.size
    val nodes=mutableListOf<RigNode>()
    for((index,go) in parents.withIndex()){
        val field=go.fields()
        val label=field["m_Name"] as String
        val tr=controlTransform(go).fields()
        require(index==0 || field.flag("m_IsActive",true)){"控制父节点停用 · $label"}
        nodes+=RigNode(label,index-1,if(index==0)label else nodes.last().path+"/"+label,
            tr.vector("m_LocalPosition","xyz"),tr.vector("m_LocalRotation","xyzw"),tr.vector("m_LocalScale","xyz"),true)
    }
    val prefix=nodes.lastOrNull()?.let {it.path+"/"}.orEmpty()
    require(original.nodes.first().activeSelf){"角色根节点停用 · $name"}
    for(node in original.nodes)nodes+=node.copy(parent=node.parent+anchor,path=prefix+node.path)
    val meshes=if(anchor==0)original.meshes else original.meshes.map {mesh->
        mesh.copy(node=mesh.node+anchor,bones=IntArray(mesh.bones.size){mesh.bones[it]+anchor},
            skinRoot=if(mesh.skinRoot<0)mesh.skinRoot else mesh.skinRoot+anchor)
    }
    val actor=NativeActor(identity ?: name,nodes,meshes,emptyMap(),origin).also {
        it.localLayers=original.localLayers.mapKeys {entry->entry.key+anchor}
    }
    val paths=actor.pathMap(anchor)
    require(paths.size==original.nodes.size){"控制骨架存在重复路径 · $name"}
    return BoundRig(actor,paths)
}

private data class ActorLanes(val actor:UnityObject,val tracks:List<DirectorTrack>,val gates:List<List<DirectorClip>>,
                              val parents:List<UnityObject>)

private fun UnityLibrary.controlLanes(director:UnityObject,asset:UnityObject,root:UnityObject,
                                      parent:DirectorClip,performers:Set<UnityObject>,
                                      reservedTarget:UnityObject?=null,warn:(String)->Unit):List<ActorLanes> {
    // SceneBindings is a lookup table, not an ordered list of animation
    // layers. The actual Timeline tree supplies ordering and parent bindings.
    val bindings=mutableMapOf<UnityObject,MutableList<Map<String,Any>>>()
    for(binding in director.fields()["m_SceneBindings"]?.rows().orEmpty()){
        val key=resolve(director.asset,binding["key"].fields()) ?: continue
        bindings.getOrPut(key){mutableListOf()}.add(binding["value"].fields())
    }
    val tracks=linkedMapOf<UnityObject,MutableList<DirectorTrack>>()
    val gates=linkedMapOf<UnityObject,MutableList<List<DirectorClip>>>()
    val seen=mutableSetOf<UnityObject>()
    fun walk(obj:UnityObject,parentAnimator:UnityObject?){
        val fields=obj.fields()
        if(fields.flag("m_Muted"))return
        val name=fields["m_Name"] ?: obj.id
        require(seen.add(obj)){"子动画轨道重复或循环 · $name"}
        val animation="m_TrackOffset" in fields || "m_InfiniteClip" in fields
        val refs=bindings[obj].orEmpty()
        require(refs.size<=1){"子动画轨道绑定不唯一 · $name"}
        // Override AnimationTracks have no separate scene binding. Explicit
        // bindings, including broken ones, must never adopt a sibling or parent.
        val bound=if(refs.isEmpty())parentAnimator?.takeIf {animation}
            else resolve(director.asset,refs.single())
        val animator=bound?.takeIf {it.classId==95}
        if(animator!=null || (bound?.classId==1 && "m_PostPlaybackState" in fields)){
            val lane=readDirectorTrack(obj,includeChildren=false)
            if(lane!=null){
                val clips=lane.clips.mapNotNull {it.within(parent)}
                if(animator==null){
                    gates.getOrPut(requireNotNull(bound)){mutableListOf()}.add(clips)
                }else if(lane.kind=="角色" && clips.isNotEmpty()){
                    val target=resolve(animator.asset,animator.fields()["m_GameObject"].fields())
                        ?: error("缺少 Animator 对象")
                    if(lane.avatarMask!=null && clips.any {it.animation==null}){
                        warn("未应用 AvatarMask 动画层 · $name · 子动画片段未解析")
                    }else{
                        require(clips.all {it.animation!=null}){"子动画片段未解析 · $name"}
                        tracks.getOrPut(target){mutableListOf()}.add(lane.copy(clips=clips))
                    }
                }
            }
        }
        for(ref in fields["m_Children"]?.rows().orEmpty())resolve(obj.asset,ref)?.let {
            walk(it,animator?.takeIf {animation})
        }
    }
    for(ref in asset.fields()["m_Tracks"]?.rows().orEmpty())resolve(asset.asset,ref)?.let {walk(it,null)}
    return tracks.mapNotNull {(target,lanes)->
        if(target===reservedTarget || lanes.any {lane->lane.clips.any {it.animation in performers}})return@mapNotNull null
        val parents=controlParents(target,root)
        require(parents.none {it in tracks}){"父级另有动画绑定"}
        val chain=parents+target
        // A descendant activation needs node-level support, not an on/off
        // toggle on the entire companion. Reject it instead of guessing.
        for(node in gates.keys)if(node !in chain){
            require(target !in controlParents(node,root)){"角色内部存在独立显隐轨道"}
        }
        ActorLanes(target,lanes,chain.flatMap {gates[it].orEmpty()},parents)
    }
}

internal fun DirectorMotion.bindLocalControls(lib:UnityLibrary,origin:String,shotStages:Map<DirectorClip,NativeStageControl> = emptyMap()) {
    val attached=mutableListOf<BoundCutActor>()
    val warnings=linkedSetOf<String>()
    val performers=timeline.performers.flatMap {role->role.clips.mapNotNull {it.animation}}.toSet()
    val cache=mutableMapOf<Pair<UnityObject,Set<UnityObject>>,BoundRig>()
    val backdrops=mutableListOf<LocalDirectorBackdrop>()
    val rooms=mutableMapOf<Pair<UnityObject,UnityObject>,LocalBackdropRig>()
    fun attempt(label:String,block:()->Unit){
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        try {block()}catch(e:Exception){
            if(e is InterruptedException || e is CancellationException)throw e
            warnings+="$label · "+(e.message ?: e.javaClass.simpleName)
        }
    }
    for(control in timeline.effects){
        val root=control.control ?: continue
        val owner=control.controlAsset ?: continue
        val label=control.prefabName ?: control.label
        // The piano is already loaded. Add its separate native room branch,
        // never another copy of the piano or a stand-in for the old player.
        if(prop!=null && label.endsWith("Piano_Ani",true)){
            if(sourceActor.key.equals("ch0230",true))attempt("$label · 背景"){
                val mount=lib.nativeBackdropMount(this,owner,owner.fields()["sourceGameObject"])
                val room=rooms.getOrPut(root to owner){lib.loadLocalPianoBackdrop(this,control,origin)}
                backdrops+=LocalDirectorBackdrop(control,room.playback(this,control,mount),room.actorLayerMask)
                if(room.separatedParticleRenderers>0)
                    warnings+="本机房间独立粒子发射器 ${room.separatedParticleRenderers} 个；完整特效请用原包演出"
            }
            continue
        }
        attempt(label){
            val opts=owner.fields()
            if(!opts.flag("updateDirector"))return@attempt
            val directors=mutableListOf<Pair<UnityObject,UnityObject>>()
            visitPrefabComponents(lib,listOf(root)){_,item->
                if(item.classId==320){
                    val data=item.fields()
                    val ref=data["m_PlayableAsset"]?.fields()
                    if(data.flag("m_Enabled",true) && ref!=null && ref["m_PathID"]!=0L){
                        val child=requireNotNull(lib.resolve(item.asset,ref)){"子导演资源未解析"}
                        if(child.classId==114 && "m_Tracks" in child.fields())directors+=item to child
                    }
                }
            }
            if(directors.isEmpty())return@attempt
            val anchor=opts["sourceGameObject"]?.fields()
            val exposed=anchor?.get("exposedName")?.toString().orEmpty()
            val primary=verifiedPrimary?.takeIf {it.control===control}
            val bandControl=lib.originalBandStageControl(this,control)
            val sceneControl=primary?.stageControl() ?: bandControl ?: shotStages[control]
            if(sceneControl==null)require((exposed.isBlank() || exposed=="0") &&
                (anchor?.get("defaultValue")?.fields()?.get("m_PathID") ?: 0L)==0L){"需要独立挂点，使用原包演出"}
            require(opts.flag("active",true)){"控制片段不管理显隐"}
            val provenNullRenderers=if(bandControl==null)emptySet() else lib.originalBandNullRenderers(root)
            val seen=mutableSetOf<UnityObject>()
            for((component,asset) in directors){
                val lanes=lib.controlLanes(component,asset,root,control,performers,
                    primary?.takeIf {it.director===component}?.target){warnings+="$label · $it"}
                for(lane in lanes)attempt(label){
                    require(seen.add(lane.actor)){"多个子导演绑定同一对象"}
                    val rig=cache.getOrPut(lane.actor to provenNullRenderers){
                        lib.boundRig(lane.actor,lane.parents,origin,provenNullRenderers)
                    }
                    val child=DirectorAsset(label,lane.tracks,asset.asset.name+"/"+asset.id)
                    val motion=DirectorMotion(child,rig.actor,emptyMap(),rig.paths)
                    for(warning in motion.controlWarnings)warnings+="$label · $warning"
                    require(motion.animatedNodes.isNotEmpty()){"动画与配角或道具骨架不匹配"}
                    attached+=BoundCutActor(control,motion,rig.actor,lane.gates,rig.paths.getValue(0),sceneControl)
                }
            }
        }
    }
    val emitters=localParticleEmitters(lib,this){warnings+=it}
    val copies=if(verifiedPrimary==null)eligibleLocalCopies(attached.filter {it.sceneControl==null}) else emptyList()
    val props=attached.filterNot {actor->copies.any {it.embedded===actor}}
    localControls=BoundCutControls(props,warnings.toList(),emitters,copies,backdrops)
}
