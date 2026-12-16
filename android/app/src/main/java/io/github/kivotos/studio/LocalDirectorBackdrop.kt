package io.github.kivotos.studio

/** The existing piano path intentionally loads only its Animator's subtree.
 * The installed CH0230 control prefab also owns a sibling room mesh tree.
 * Keep it separate from the editable piano and never manufacture a skybox. */
private const val pianoControlRoot="FX_CH0230_EX1_Cam_Piano_Ani"
private const val pianoRoomRoot="FX_FX_CH0230_EX1_Cam_BG_Sb"
internal const val localPianoControlAddress="/Characters/ch0230/Effect/Prefab/FX_CH0230_EX1_Cam_Piano_Ani.prefab"

private class RoomNode(val objectRef:UnityObject,val transform:UnityObject,val parent:Int,val path:String,
                       val components:List<UnityObject>)

internal data class NativeBackdropMount(val objectKey:Pair<String,Long>,val path:String)

internal fun UnityLibrary.nativeBackdropMount(owner:DirectorMotion,slot:UnityObject,raw:Any?):NativeBackdropMount? {
    if(raw==null)return null
    val source=raw.fields()
    val name=source["exposedName"]
    val named=name!=null && name!=0 && name!=0L && name!="" && name!="0"
    val default=source["defaultValue"].fields()
    val key=owner.sourceActor.key
    if(!named && default["m_PathID"]==0L && default["m_FileID"]==0)return null
    val performer=containers().filter {(uri,obj)->obj.classId==1 && uri.endsWith("/$key/$key.prefab",true)}.map {it.second}
        .distinct().singleOrNull() ?: error("原背景挂点：当前服缺少唯一演员预制体")
    var binding:Pair<UnityObject,Map<String,Any>>?=null
    if(named){
        val playable=requireNotNull(owner.timeline.playable){"原背景挂点：缺少当前时间轴 PPtr"}
        val components=mutableListOf<Pair<String,UnityObject>>()
        visitPrefabComponents(this,listOf(performer)){path,obj->if(obj.classId==320)components+=path to obj}
        val exact=components.filter {(_,obj)->obj.fields()["m_PlayableAsset"]?.fields()?.let {resolve(obj.asset,it)}===playable}
        val selected=when(exact.size){
            1->exact.single()
            0->components.singleOrNull {it.first.substringAfterLast('/').trim().equals("Ex_Root",true)}
            else->null
        } ?: error("原背景挂点：无法核对唯一原 EX 导演")
        val director=selected.second
        val table=director.fields()["m_ExposedReferences"]?.fields()?.get("m_References")?.rows().orEmpty()
        val entries=table.filter {it["first"]==name}
        require(entries.size<=1){"原背景挂点：原导演中重复绑定"}
        binding=entries.singleOrNull()?.let {director to it["second"].fields()}
    }
    // ExposedReference uses the default value when the *selected* resolver
    // has no matching entry. A canonical authored null means no parent,
    // even when the slot has a generated property name.
    val (origin,ref)=binding ?: (slot to default)
    if(ref["m_PathID"]==0L && ref["m_FileID"]==0)return null
    var go=requireNotNull(resolve(origin.asset,ref)){"原背景挂点 PPtr 未解析"}
    require(go.classId==1){"原背景挂点不是 GameObject"}
    val target=go.asset.name.lowercase() to go.id
    val path=mutableListOf<String>()
    val visited=mutableSetOf<UnityObject>()
    while(go!==performer){
        require(visited.add(go) && visited.size<=64){"原背景挂点不在当前演员预制体"}
        val nodeName=go.fields()["m_Name"] as String
        require(canonical(nodeName)!="bone_root" && !canonical(nodeName).startsWith("bip001")){
            "原背景挂点依赖暂未验证的角色骨架"
        }
        path+=nodeName
        val tr=roomTransform(roomComponents(go))
        val parent=requireNotNull(resolve(tr.asset,tr.fields()["m_Father"].fields())){"原背景挂点缺少原父级"}
        go=requireNotNull(resolve(parent.asset,parent.fields()["m_GameObject"].fields()))
    }
    return NativeBackdropMount(target,path.asReversed().joinToString("/"))
}

internal class LocalBackdropRig(
    val actor:NativeActor,private val source:NativeActor,private val gates:Map<Int,List<DirectorClip>>,
    val separatedParticleRenderers:Int,private val roomPose:LocalRoomRecording?
) {
    fun playback(owner:DirectorMotion,control:DirectorClip,mount:NativeBackdropMount?):RigPlayback =
        RigPlayback(actor,actor,LocalBackdropTrack(owner,control,actor,gates,mount,roomPose))
    val actorLayerMask:Int
        get(){
            var mask=0
            val layers=source.localLayers
            layers[0]?.let {mask=mask or (1 shl it)}
            for(mesh in source.meshes){
                val n=source.nodes[mesh.node]
                if(!n.visible || !n.rendererEnabled)continue
                layers[mesh.node]?.let {mask=mask or (1 shl it)}
            }
            return mask
        }
}

internal class LocalRoomRecording(val animation:UnityAnimation,
                                  private val preHold:Boolean,private val postHold:Boolean) {
    fun time(childTime:Float):Float? {
        return when {
            !childTime.isFinite()->null
            childTime<0f && !preHold || childTime>animation.duration && !postHold->null
            else->childTime.coerceIn(0f,animation.duration)
        }
    }
}

internal class LocalBackdropTrack(val owner:DirectorMotion,private val control:DirectorClip,
                                  actor:NativeActor,private val gates:Map<Int,List<DirectorClip>>,
                                  val nativeMount:NativeBackdropMount?,private val roomPose:LocalRoomRecording?):SampledAnimation {
    private val rest=actor.nodes.map {n->LocalPose(n.position,n.rotation,n.scale,n.morphWeights)}
    override val duration=owner.duration
    fun placement(seconds:Float):FloatArray? {
        val mount=nativeMount ?: return null
        val (clip,camera)=owner.cameraEntryAt(seconds) ?: return null
        return camera.nativeSceneMount(mount.objectKey,clip.local(seconds),seconds,owner.lampPlans[camera])
    }
    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val live=control.activeAt(seconds)
        val ownTime=control.local(seconds)
        val poses=roomPose?.let {recording->recording.time(ownTime)?.let {recording.animation.sample(nodes,it)}} ?: rest
        val enabled=BooleanArray(nodes.size)
        val finitePose=poses.all {p->p.position.all(Float::isFinite) && p.rotation.all(Float::isFinite) &&
            p.scale.all(Float::isFinite)}
        return nodes.mapIndexed {i,node->
            val self=gates[i]?.any {it.activeAt(ownTime)} ?: node.activeSelf
            val on=live && finitePose && self && (node.parent<0 || enabled[node.parent])
            enabled[i]=on
            val p=if(finitePose)poses[i] else rest[i]
            LocalPose(p.position,p.rotation,p.scale,p.morphWeights,on && node.rendererEnabled)
        }
    }
}

internal class LocalDirectorBackdrop(val control:DirectorClip,val playback:RigPlayback,private val actorMask:Int) {
    fun member(host:StageMember,camera:LocalCamera,seconds:Float):StageMember? {
        if(!control.activeAt(seconds))return null
        val track=playback.animation as LocalBackdropTrack
        if(track.nativeMount!=null && track.placement(seconds)==null)return null
        val actor=playback.actor
        val excluded=actor.meshes.indices.filterTo(mutableSetOf()){i->
            val layer=actor.localLayers[actor.meshes[i].node]
            layer==null || !camera.acceptsSceneLayer(layer,actorMask)
        }
        if(excluded.size==actor.meshes.size)return null
        return StageMember(playback,host.place,host.anchor,exclude=excluded,sync=host.sync)
    }
}

internal fun DirectorMotion.localBackdropMember(host:StageMember,seconds:Float):StageMember? {
    if(!seconds.isFinite() || seconds<0f || seconds>=duration || host.only!=null ||
        !host.playback.edits.exEffects || !host.playback.edits.exCamera)return null
    val active=localControls.backdrops.filter {it.control.activeAt(seconds)}.maxByOrNull {it.control.start} ?: return null
    val camera=cameraEntryAt(seconds)?.value ?: return null
    return active.member(host,camera,seconds)
}

internal fun canDrawLocalBackdrop(hasCamera:Boolean,style:StageStyle,background:Int):Boolean=
    hasCamera && style.background=="工作室" && (background ushr 24)==255 &&
        (background==style.backgroundColor(false) || background==style.backgroundColor(true))

/** An explicitly verified performer camera may add the original actor
 * layers, as CutInPlayer does. Unknown masks or out-of-range layers never
 * become permission to draw an otherwise culled native scene mesh. */
internal fun localBackdropLayerVisible(rawMask:Int?,cameraEnabled:Boolean,actorMask:Int,layer:Int):Boolean =
    rawMask!=null && layer in 0..31 &&
        ((rawMask or if(cameraEnabled)actorMask else 0) and (1 shl layer))!=0

private fun UnityLibrary.roomComponents(go:UnityObject)=go.fields()["m_Component"].rows().map {
    requireNotNull(resolve(go.asset,it["component"].fields())){"本机场景组件未解析"}
}
private fun UnityLibrary.roomChildren(transform:UnityObject)=transform.fields()["m_Children"].rows().map {
    val tr=requireNotNull(resolve(transform.asset,it)){"本机场景 Transform 未解析"}
    require(tr.classId==4)
    requireNotNull(resolve(tr.asset,tr.fields()["m_GameObject"].fields())){"本机场景节点未解析"}
}
private fun UnityLibrary.roomTransform(items:List<UnityObject>)=items.single {it.classId==4}

private fun authoredBackdropNull(raw:Any?):Boolean=(raw as? Map<*,*>)?.let {
    it["m_FileID"]==0 && it["m_PathID"]==0L
}==true

/** This exact installed room root has an internally paired ParticleSystem
 * and disabled Renderer. It paints no pixels and cannot be turned into an
 * exclusion of the sibling actual MeshRenderers. Require authored nulls,
 * no secondary callback/emission modules, and no live driver. */
private fun pianoRoomParticlePair(components:List<UnityObject>,requireDormant:Boolean):Boolean {
    val system=components.singleOrNull {it.classId==198} ?: return false
    val renderer=components.singleOrNull {it.classId==199} ?: return false
    if(system.serializedBytes>1_048_576 || renderer.serializedBytes>524_288)return false
    val r=renderer.fields()
    val enabled=r["m_Enabled"].directorFlag() ?: return false
    if(requireDormant && enabled || !authoredBackdropNull(r["m_Mesh"]))return false
    if(listOf("m_Mesh1","m_Mesh2","m_Mesh3").any {it in r && !authoredBackdropNull(r[it])})return false
    val fields=system.fields()
    return listOf("SubModule","SubEmittersModule","CollisionModule","TriggerModule").all {name->
        val module=fields[name] ?: return@all true
        (module as? Map<*,*>)?.let {(it["enabled"] ?: it["m_Enabled"]).directorFlag()==false}==true
    }
}

/** The installed room has a dedicated direct "FX" child. Keep its real
 * particle passes on the particle path, not as frozen architecture. Only a
 * complete Transform/ParticleSystem/ParticleSystemRenderer subtree without
 * sub-emitters, collision or trigger callbacks is independent of the room.
 * A script, skin, mesh or unresolved component is not proof of disjointness. */
private fun isIndependentPianoParticleNode(components:List<UnityObject>):Boolean =
    components.all {it.classId in setOf(4,198,199)} &&
        (components.size==1 || (components.size==3 && pianoRoomParticlePair(components,requireDormant=false)))

private class RoomTimeline(val gates:Map<Int,List<DirectorClip>>,val recording:LocalRoomRecording?)

/** Only actual animated targets need unique relative paths. A serialized
 * prefab may repeat names on inactive, unrelated static/FX objects. Walk by
 * verified parent pointers and keep *all* candidates for each used CRC;
 * Unity's hash alone cannot disambiguate repeated names or true collisions. */
private fun UnityLibrary.roomRecordingTargets(nodes:List<RoomNode>,root:Int,
                                               requested:Set<Int>):Map<Int,Int> {
    val prefix=nodes[root].path
    val descendants=BooleanArray(nodes.size)
    val candidates=mutableMapOf<Int,MutableList<Int>>()
    val crc=java.util.zip.CRC32()
    for((i,n) in nodes.withIndex()){
        if(i!=root && (n.parent<0 || !descendants[n.parent]))continue
        descendants[i]=true
        val relative=if(i==root)"" else n.path.removePrefix("$prefix/")
        crc.reset()
        crc.update(relative.toByteArray(Charsets.UTF_8))
        val hash=crc.value.toInt()
        if(hash in requested)candidates.getOrPut(hash){mutableListOf()}.add(i)
    }
    return requested.associateWith {hash->
        val choices=candidates[hash].orEmpty()
        require(choices.isNotEmpty()){"原房间录制目标 CRC32 未解析 · ${hash.toUInt()}"}
        require(choices.size==1){
            "本机房间录制路径不唯一 · CRC32 ${hash.toUInt()} · "+choices.take(4).joinToString {i->
                val node=nodes[i]
                "${node.path} [${node.objectRef.asset.name}/${node.objectRef.id}; ${node.transform.asset.name}/${node.transform.id}]"
            }
        }
        val idx=choices.single()
        val node=nodes[idx]
        require(resolve(node.transform.asset,node.transform.fields()["m_GameObject"].fields())===node.objectRef){
            "本机场景节点未解析 · ${node.path}"
        }
        idx
    }
}

/** Original CH0230 BG_Position binds the room Animator, and Recorded_2
 * moves its real desk/tree by child-relative CRC paths. Unsupported offset,
 * script, material or side-effect bindings are not a frozen room pose. */
private fun UnityLibrary.roomRecording(track:UnityObject,actor:NativeActor,index:Int,nodes:List<RoomNode>,
                                        separatedFx:Set<Int>):LocalRoomRecording {
    val flags=track.fields()
    val script=flags["m_Script"]?.let {resolve(track.asset,it.fields())}
    require(script?.classId==115 && script.fields()["m_ClassName"]=="AnimationTrack"){"房间录制轨不是原生 AnimationTrack"}
    require(flags["m_Clips"].rows().isEmpty() && flags["m_Children"].rows().isEmpty() && flags.simpleLampOffsets() &&
        (flags["m_TrackOffset"] as? Number)?.toInt()==0 && flags["m_InfiniteClipRemoveOffset"].directorFlag()!=true &&
        ((flags["m_InfiniteClipTimeOffset"] as? Number)?.toFloat() ?: 0f)==0f){
        "房间录制轨含独立混合或非默认位置偏移"
    }
    require(flags["m_ApplyAvatarMask"].directorFlag()!=true || authoredBackdropNull(flags["m_AvatarMask"])){
        "房间录制轨需要 AvatarMask"
    }
    for(key in listOf("m_InfiniteClipOffsetRotation","m_Rotation")){
        val raw=flags[key] ?: continue
        val q=raw.fields()
        require(listOf("x","y","z").all {q.f(it)==0f} && q.f("w")==1f){"房间录制轨含旋转偏移"}
    }
    val pre=(flags["m_InfiniteClipPreExtrapolation"] as? Number)?.toInt() ?: 1
    val post=(flags["m_InfiniteClipPostExtrapolation"] as? Number)?.toInt() ?: 1
    require(pre in 0..1 && post in 0..1 && flags["m_InfiniteClipLoop"].directorFlag()!=true &&
        "m_InfiniteClipLoopMode" !in flags){"房间录制轨需原生外推"}
    val clip=requireNotNull(resolve(track.asset,flags["m_InfiniteClip"].fields())){"原房间录制片段未解析"}
    require(clip.classId==74 && clip.serializedBytes<=524_288){"原房间录制片段类型或大小异常"}
    val fields=clip.fields()
    require(fields["m_Events"]?.rows().orEmpty().isEmpty() && fields["m_Legacy"].directorFlag()!=true &&
        fields["m_HasGenericRootTransform"].directorFlag()!=true && fields["m_HasMotionFloatCurves"].directorFlag()!=true){
        "原房间录制含事件或旧版动画语义"
    }
    require(fields["m_MuscleClip"].fields()["m_LoopTime"].directorFlag()!=true){"房间录制轨需原生外推"}
    val rows=fields["m_ClipBindingConstant"].fields()["genericBindings"].rows()
    require(rows.size in 1..128){"本机房间录制曲线数量异常"}
    val paths=roomRecordingTargets(nodes,index,rows.mapTo(mutableSetOf()){it.i("path")})
    val mapped=paths.filterValues {it !in separatedFx}
    val seen=mutableSetOf<Triple<Int,Int,Int>>()
    var architecture=0
    for(row in rows){
        val path=row.i("path")
        val target=paths.getValue(path)
        if(target in separatedFx)continue
        architecture++
        val kind=row.i("typeID");val attribute=row.i("attribute")
        require(row["isPPtrCurve"].directorFlag()!=true && row["isSerializeReferenceCurve"].directorFlag()!=true &&
            row["isDiscreteCurve"].directorFlag()!=true && seen.add(Triple(target,kind,attribute)) &&
            kind==4 && attribute in 1..4 && (attribute!=4 || row.i("customType") in 0..5)){
            "原房间录制有尚未支持的属性 class$kind/${attribute.toUInt()} · ${nodes[target].path}"
        }
    }
    require(architecture>0){"原房间录制没有实际建筑曲线"}
    val animation=UnityAnimation(actor,clip,mapped)
    require(animation.duration.isFinite() && animation.duration>=0f && animation.hasPoseChannels){
        "原房间录制采样时长或曲线无效"
    }
    return LocalRoomRecording(animation,pre==1,post==1)
}

private fun UnityLibrary.sceneActivation(root:UnityObject,components:List<UnityObject>,
                                          nodes:List<RoomNode>,separatedFx:Set<Int>,actor:NativeActor):RoomTimeline {
    val index=nodes.mapIndexed {i,n->n.objectRef to i}.toMap()
    val cuts=linkedMapOf<Int,MutableList<DirectorClip>>()
    var recording:LocalRoomRecording?=null
    for(item in components.filter {it.classId==320}){
        val data=item.fields()
        if(data["m_Enabled"].directorFlag()==false)continue
        val ref=data["m_PlayableAsset"].fields()
        if(ref["m_PathID"]==0L)continue
        val timeline=requireNotNull(resolve(item.asset,ref))
        val slots=linkedSetOf<UnityObject>()
        fun walk(asset:UnityObject,field:String,depth:Int) {
            require(depth<=48)
            for(ptr in asset.fields()[field]?.rows().orEmpty()){
                val obj=requireNotNull(resolve(asset.asset,ptr))
                require(slots.add(obj) && slots.size<=1024)
                walk(obj,"m_Children",depth+1)
            }
        }
        walk(timeline,"m_Tracks",0)
        for(b in data["m_SceneBindings"]?.rows().orEmpty()){
            val track=resolve(item.asset,b["key"].fields())?.takeIf {it in slots} ?: continue
            val bound=resolve(item.asset,b["value"].fields()) ?: continue
            val obj=when(bound.classId){
                1->bound
                4,20,23,33,95,108,111,114,137,198,199,320,1183024399->
                    bound.fields()["m_GameObject"]?.let {resolve(bound.asset,it.fields())}
                else->null
            }
            val target=index[obj] ?: continue
            // Outputs scoped to the independent particle subtree must not
            // disable the unrelated architecture. Its effects still require
            // authored control playback (not a frozen room mesh).
            if(target in separatedFx)continue
            val fields=track.fields()
            if(fields["m_Muted"].directorFlag()==true)continue
            if(bound.classId==1 && "m_PostPlaybackState" in fields){
                val trackData=requireNotNull(readDirectorTrack(track,false))
                cuts.getOrPut(target){mutableListOf()}.addAll(trackData.clips)
            }else if(bound.classId==95 && target==1 && fields["m_Name"]=="BG_Position" &&
                nodes[target].components.singleOrNull {it.classId==95}===bound){
                require(recording==null){"本机房间存在不唯一的原录制绑定"}
                recording=roomRecording(track,actor,target,nodes,separatedFx)
            }else{
                val still=fields["m_Clips"]?.rows().orEmpty().isEmpty() &&
                    (fields["m_InfiniteClip"]?.fields()?.get("m_PathID") ?: 0L)==0L
                require(still){"原场景存在非刚体导演轨道 · "+(nodes[target].path.ifEmpty {root.name})}
            }
        }
    }
    return RoomTimeline(cuts,recording)
}

private class RoomTextures {
    val seen=mutableSetOf<UnityObject>()
    var texels=0L
    var bytes=0L
}

private fun UnityLibrary.verifyRoomMaterial(material:UnityObject,textures:RoomTextures):Boolean {
    require(material.classId==21 && material.serializedBytes<=524_288){"本机场景材质引用异常"}
    val saved=material.fields()["m_SavedProperties"].fields()
    val envs=saved["m_TexEnvs"].rows()
    val base=listOf("_MainTex","_BaseMap","_BaseColorMap").asSequence().mapNotNull {key->
        envs.singleOrNull {it["first"]==key}?.get("second")?.fields()?.get("m_Texture")?.fields()?.takeUnless {it["m_PathID"]==0L}
    }.firstOrNull() ?: return false
    val texture=requireNotNull(resolve(material.asset,base)){"本机场景贴图引用未解析"}
    require(texture.classId==28 && texture.serializedBytes<=34_000_000){"本机场景贴图体积超出预算"}
    if(textures.seen.add(texture)){
        require(textures.seen.size<=24){"本机场景贴图数量超出预算"}
        val t=texture.fields()
        val width=t.i("m_Width");val height=t.i("m_Height")
        require(width in 1..4096 && height in 1..4096 && width.toLong()*height<=8_388_608)
        val stream=t["m_StreamData"].fields().i("size")
        val bytes=if(stream>0)stream else (t["image data"] as ByteArray).size
        require(bytes>0)
        textures.texels+=width.toLong()*height
        textures.bytes+=bytes.toLong()
        require(textures.texels<=12_582_912L && textures.bytes<=50_331_648L){"本机场景贴图总量超出预算"}
    }
    return true
}

internal fun UnityLibrary.loadLocalPianoBackdrop(owner:DirectorMotion,control:DirectorClip,origin:String):LocalBackdropRig {
    check(owner.sourceActor.key.equals("ch0230",true))
    val root=requireNotNull(control.control)
    val slot=requireNotNull(control.controlAsset)
    require(root.classId==1 && root.fields()["m_Name"].toString().equals(pianoControlRoot,true)){"未找到本机钢琴控制根"}
    val opts=slot.fields()
    require(slot.classId==114 && resolve(slot.asset,opts["prefabGameObject"].fields())===root &&
        opts["active"].directorFlag()==true && opts["updateDirector"].directorFlag()==true){"本机钢琴 Control 绑定不完整"}
    val rootItems=roomComponents(root)
    val rootTransform=roomTransform(rootItems)
    val branch=roomChildren(rootTransform).singleOrNull {it.fields()["m_Name"].toString().equals(pianoRoomRoot,true)}
        ?: error("本机钢琴控制缺少明确的背景分支")
    val fxRoots=roomChildren(roomTransform(roomComponents(branch))).filter {it.fields()["m_Name"]=="FX"}
    require(fxRoots.size<=1){"本机房间存在多个同名粒子分支"}
    val isolatedRoot=fxRoots.singleOrNull()
    val rootName=root.fields()["m_Name"] as String
    val nodes=mutableListOf(RoomNode(root,rootTransform,-1,rootName,rootItems))
    val seen=hashSetOf(root)
    val textures=RoomTextures()
    val drawable=mutableSetOf<Int>()
    val separatedFx=mutableSetOf<Int>()
    var separatedParticleRenderers=0
    fun visit(go:UnityObject,parent:Int,depth:Int,insideFx:Boolean) {
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        require(depth<=40 && nodes.size<384 && seen.add(go)){"本机场景层级重复或超出工作台预算"}
        val objectData=go.fields()
        val name=objectData["m_Name"] as String
        val comps=roomComponents(go)
        val t=roomTransform(comps)
        val parentBinding=resolve(t.asset,t.fields()["m_Father"].fields())
        require(parentBinding===nodes[parent].transform){"本机场景父变换引用不匹配"}
        val i=nodes.size
        nodes+=RoomNode(go,t,parent,nodes[parent].path+"/"+name,comps)
        val independentFx=insideFx || go===isolatedRoot
        if(independentFx){
            require(isIndependentPianoParticleNode(comps) && comps.all {obj->
                obj.fields()["m_GameObject"]?.let {resolve(obj.asset,it.fields())}===go
            }){
                val classes=comps.map {it.classId}.sorted().joinToString(",")
                "本机背景粒子分支并非独立 · class $classes · ${nodes[i].path}"
            }
            separatedFx+=i
            if(comps.any {it.classId==199 && it.fields()["m_Enabled"].directorFlag()==true})
                separatedParticleRenderers++
        }
        val dormantRootParticles=go===branch && pianoRoomParticlePair(comps,requireDormant=true)
        val moving=comps.firstOrNull {
            when(it.classId){
                95->it.fields().let {data->!authoredBackdropNull(data["m_Controller"]) ||
                    !authoredBackdropNull(data["m_Avatar"]) || data["m_ApplyRootMotion"].directorFlag()!=false}
                320->(it.fields()["m_PlayableAsset"]?.fields()?.get("m_PathID") ?: 0L)!=0L
                114->(it.fields()["FollowTarget"]?.fields()?.get("m_PathID") ?: 0L)!=0L
                198,199->!dormantRootParticles && !independentFx
                111,137,1183024399->true
                else->false
            }
        }
        require(moving==null){"本机背景需独立动态组件 class${moving?.classId} · ${nodes[i].path}"}
        val renderer=comps.singleOrNull {it.classId==23}
        if(renderer!=null){
            val render=renderer.fields()
            val geo=comps.single {it.classId==33}
            val shape=geo.fields()["m_Mesh"].fields()
            val mesh=resolve(geo.asset,shape)
            require(mesh?.classId==43 && mesh.serializedBytes<=16_777_216 ||
                shape["m_PathID"]==10210L && geo.asset.externals.getOrNull(shape.i("m_FileID")-1)=="unity default resources"
            ){"本机场景网格引用未解析或超出预算 · $name"}
            val slots=render["m_Materials"].rows()
            require(slots.isNotEmpty() && slots.size<=24)
            var textured=false
            for(ref in slots){
                val material=requireNotNull(resolve(renderer.asset,ref)){"本机场景材质引用未解析 · $name"}
                textured=verifyRoomMaterial(material,textures) || textured
            }
            val layer=objectData["m_Layer"] as? Int
            if(render["m_Enabled"].directorFlag()==true && render["m_CastShadows"]!=3 &&
                layer!=null && layer in 0..31 && textured)drawable+=i
        }
        for(child in roomChildren(t))visit(child,i,depth+1,independentFx)
    }
    visit(branch,0,0,false)
    require(drawable.isNotEmpty()){"本机背景没有可解析的带贴图网格"}
    val room=ActorReader(this).load(branch.fields()["m_Name"] as String,rootObject=branch)
    val transform=rootTransform.fields()
    val base=RigNode(rootName,-1,rootName,transform.vector("m_LocalPosition","xyz"),
        transform.vector("m_LocalRotation","xyzw"),transform.vector("m_LocalScale","xyz"),true)
    val composed=listOf(base)+room.nodes.map {n->n.copy(parent=n.parent+1,path="$rootName/${n.path}")}
    require(composed.map {it.path}==nodes.map {it.path}){"本机背景层级和网格坐标不一致"}
    require(composed.all {n->n.position.all {it.isFinite()} && n.rotation.all {it.isFinite()} &&
        n.scale.all {it.isFinite()}}){"本机背景变换无效"}
    val render=room.meshes.filter {it.node+1 in drawable}.map {m->m.copy(node=m.node+1,skinRoot=m.skinRoot+1)}
    require(render.isNotEmpty() && render.all {it.bones.isEmpty()} &&
        render.sumOf {it.positions.size/3}<=320_000 && render.sumOf {m->m.parts.sumOf {it.indices.size}}<=1_500_000){
        "本机背景模型不适合工作台刚体预览"
    }
    val actor=NativeActor(pianoRoomRoot,composed,render,emptyMap(),origin).also {out->
        out.localLayers=room.localLayers.mapKeys {it.key+1}
    }
    val scene=sceneActivation(root,rootItems,nodes,separatedFx,actor)
    return LocalBackdropRig(actor,owner.sourceActor,scene.gates,separatedParticleRenderers,scene.recording)
}
