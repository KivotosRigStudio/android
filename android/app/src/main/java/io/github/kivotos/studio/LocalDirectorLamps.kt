package io.github.kivotos.studio

import java.util.concurrent.CancellationException

/** Keys of the two PPtr sides need their own CAB. The game also supplies a
 * localId table without a CAB; use it only if it identifies a unique target. */
private data class LampKey(val cab:String,val id:Long)
private fun UnityObject.key()=LampKey(asset.name.lowercase(),id)
private fun UnityObject.pointer(raw:Any?):LampKey? {
    val ref=raw as? Map<*,*> ?: return null
    val id=ref["m_PathID"] as? Long ?: return null
    if(id==0L)return null
    val index=ref["m_FileID"] as? Int ?: return null
    val cab=if(index==0)asset.name else asset.externals.getOrNull(index-1) ?: return null
    return LampKey(cab.lowercase(),id)
}

internal fun <T> optionalLampInfo(block:()->T):T?=try {block()}catch(e:Exception){
    if(e is CancellationException || e is InterruptedException)throw e
    null
}

internal fun isLightRecording(rows:List<Map<String,Any>>):Boolean =
    rows.any {it["typeID"]==108} && rows.all {it["path"]==0 && it["typeID"] in listOf(1,4,108)}

internal fun Map<String,Any>.simpleLampOffsets():Boolean {
    for(name in listOf("m_Position","m_EulerAngles","m_InfiniteClipOffsetPosition","m_InfiniteClipOffsetEulerAngles")){
        if(name !in this)continue
        val vector=get(name) as? Map<*,*> ?: return false
        if(listOf("x","y","z").any {(vector[it] as? Number)?.toFloat()!=0f})return false
    }
    return true
}

internal class LocalEnvironment(val main:Int,val character:Int?,val fixtures:Set<Int>,val cameraRig:Set<Int>)
internal class LocalLampLinks {
    private data class Environment(val root:Int,val main:LampKey,val character:LampKey?,
                                   val camera:LampKey?,val implicitCamera:Boolean)
    private val animators=mutableMapOf<LampKey,Int>()
    private val objects=mutableMapOf<LampKey,Int>()
    private val cameras=mutableMapOf<LampKey,Int>()
    private val lights=mutableMapOf<LampKey,Int>()
    private val enabledScripts=mutableMapOf<LampKey,Int>()
    private val environments=mutableListOf<Environment>()
    private val direct=mutableMapOf<LampKey,MutableSet<LampKey?>>()
    private val indexed=mutableMapOf<Long,MutableSet<LampKey?>>()
    private val sequences=mutableListOf<List<Pair<Int,LampKey>>>()
    private val exposed=mutableMapOf<Any,MutableMap<LampKey?,MutableSet<LampKey?>>>()

    fun visit(node:Int,item:UnityObject){
        when(item.classId){
            1->objects[item.key()]=node
            20->cameras[item.key()]=node
            95->animators[item.key()]=node
            108->lights[item.key()]=node
            320->optionalLampInfo {
                val data=item.fields()
                for(binding in data["m_SceneBindings"]?.rows().orEmpty()){
                    val track=item.pointer(binding["key"]) ?: continue
                    direct.getOrPut(track){linkedSetOf()}.add(item.pointer(binding["value"]))
                }
                val playable=item.pointer(data["m_PlayableAsset"])
                for(row in data["m_ExposedReferences"]?.fields()?.get("m_References")?.rows().orEmpty()){
                    val name=row["first"] ?: continue
                    exposed.getOrPut(name){mutableMapOf()}.getOrPut(playable){linkedSetOf()}.add(item.pointer(row["second"]))
                }
            }
            114->optionalLampInfo {
                val data=item.fields()
                if(data["m_Enabled"].directorFlag()==true){
                    enabledScripts[item.key()]=node
                    val main=item.pointer(data["TimelineLight"])
                    if(main!=null && "TimelineCharLight" in data){
                        val camera=data["TimelineCamera"]
                        environments+=Environment(node,main,item.pointer(data["TimelineCharLight"]),item.pointer(camera),
                            camera==null || camera.fields()["m_PathID"]==0L)
                    }
                }
                if(node==0)for(set in data["exSkillCutInBindingData"]?.rows().orEmpty()){
                    val rows=set["valueList"]?.rows().orEmpty()
                    val order=set["keyList"] as? IntArray
                    val pairs=mutableListOf<Pair<Int,LampKey>>()
                    for((i,row) in rows.withIndex()){
                        val binding=item.pointer(row["binding"])
                        val id=row["localId"] as? Long
                        if(id!=null && id!=0L)indexed.getOrPut(id){linkedSetOf()}.add(binding)
                        if(binding!=null && order?.size==rows.size)pairs+=order[i] to binding
                    }
                    if(pairs.isNotEmpty() && pairs.size==rows.size && pairs.size<=4096 &&
                        pairs.map {it.first}.distinct().size==pairs.size)sequences+=pairs
                }
            }
        }
    }

    fun environment(nodes:List<RigNode>,camera:Int):LocalEnvironment? {
        val env=environments.singleOrNull {e->
            if(e.implicitCamera)cameras.values.singleOrNull {under(it,e.root,nodes)}==camera else cameras[e.camera]==camera
        } ?: return null
        val main=lights[env.main] ?: return null
        val character=enabledScripts[env.character]?.takeIf {under(it,env.root,nodes)}
        val path=mutableSetOf<Int>()
        var n=camera
        while(n>=0){
            path+=n
            if(n==env.root)break
            n=nodes[n].parent
        }
        if(env.root !in path)return null
        return LocalEnvironment(main,character,lights.values.filterTo(hashSetOf(main)){under(it,env.root,nodes)},path)
    }

    /** Existing scene control with no instantiated prefab. Never turn the
     * mount of a spawned FX into a visibility gate for the entire performer. */
    fun sceneControl(clip:DirectorClip,timeline:DirectorAsset):Int?=optionalLampInfo {
        val item=clip.controlAsset ?: return@optionalLampInfo null
        val data=item.fields()
        val prefab=data["prefabGameObject"].fields()
        if(prefab["m_PathID"]!=0L || prefab["m_FileID"]!=0 || data["active"].directorFlag()!=true)
            return@optionalLampInfo null
        val source=data["sourceGameObject"].fields()
        val name=source["exposedName"]
        val options=if(name==null || name==0 || name==0L || name=="" || name=="0")null else exposed[name]
        val target=if(options!=null)
            (options[timeline.playable?.key()] ?: options.values.flatten().distinct()).singleOrNull()
            else item.pointer(source["defaultValue"])
        objects[target]
    }

    private fun under(node:Int,root:Int,nodes:List<RigNode>):Boolean {
        var n=node
        while(n>=0){
            if(n==root)return true
            n=nodes[n].parent
        }
        return false
    }

    /** Direct Unity bindings take priority, then unique localId, and only
     * then verified output ordinals. A conflicting direct PPtr is evidence
     * of ambiguity, not permission to guess a different target. */
    fun resolver(timeline:DirectorAsset):(DirectorTrack)->Set<Int?> {
        val table=matchLocalOutputs(timeline.outputSlots,sequences){key,type->
            when(type){
                "AnimationTrack"->key in animators
                "ActivationTrack"->key in objects
                else->false
            }
        }
        return resolve@{track->
            val cab=track.sourceCab?.lowercase() ?: return@resolve emptySet()
            val key=LampKey(cab,track.pathId)
            val targets=direct[key] ?: indexed[key.id] ?: setOf(table[cab to key.id])
            val source=if(track.activation)objects else animators
            targets.mapTo(linkedSetOf()){source[it]}
        }
    }
}

internal class LocalLampSample(private val animation:UnityAnimation,private val time:Float,val pose:LocalPose) {
    fun value(type:Int,key:Int):Float?=animation.scalar(0,type,key,time)
}

internal class LocalLampLane(private val actor:NativeActor,private val segments:List<Pair<DirectorClip,UnityAnimation>>,
                            private val volume:Boolean) {
    fun sample(t:Float,under:LocalPose):LocalLampSample? {
        val (clip,animation)=segments.lastOrNull {it.first.activeAt(t,true)}
            ?: if(volume)segments.singleOrNull {(c,_)->t>=c.start-c.preHold && t<=c.start+c.length+c.postHold}
                ?: return null else return null
        val local=clip.local(t).coerceIn(0f,animation.duration)
        return LocalLampSample(animation,local,animation.sampleOver(actor.nodes,local,listOf(under)).single())
    }
}

internal class LocalLampPlan(val tracks:Set<DirectorTrack>,val lanes:Map<Int,LocalLampLane>,
                            private val gates:Map<Int,List<DirectorClip>>,val unsupported:Set<Int>,
                            private val cameraRig:Set<Int>) {
    fun active(node:Int,t:Float):Boolean?=gates[node]?.any {it.activeAt(t)}
    fun defaultActive(node:Int,active:Boolean)=active || node in cameraRig
}

internal fun buildLampPlan(timeline:DirectorAsset,nodes:List<RigNode>,lamps:Map<Int,Map<String,Any>>,
                           links:LocalLampLinks,warn:(String)->Unit,env:LocalEnvironment?=null,
                           volumes:Map<Int,Pair<String,Long>> = emptyMap()):LocalLampPlan {
    val groups=linkedMapOf<Int,MutableList<DirectorTrack>>()
    val gates=linkedMapOf<Int,MutableList<DirectorClip>>()
    val controls=linkedMapOf<Int,MutableList<DirectorClip>>()
    val excluded=mutableSetOf<DirectorTrack>()
    val unsafe=mutableSetOf<Int>()
    val resolve=links.resolver(timeline)
    for(lane in timeline.tracks){
        for(clip in lane.clips)if(clip.control==null && clip.controlAsset!=null){
            val obj=links.sceneControl(clip,timeline) ?: continue
            controls.getOrPut(obj){mutableListOf()}.add(clip)
        }
        if(lane.sourceCab==null)continue
        if(lane.activation){
            val obj=resolve(lane).singleOrNull() ?: continue
            gates.getOrPut(obj){mutableListOf()}.addAll(lane.clips)
            continue
        }
        if(lane.kind!="灯光" && lane.kind!="角色" && lane.kind!="后处理")continue
        val targets=resolve(lane)
        val valid=targets.filterNotNull().filter {it in lamps || it==env?.character || it>0 && it in volumes}
        val target=targets.singleOrNull()
        if(target==null || target !in valid){
            if(valid.isNotEmpty()){
                excluded+=lane
                unsafe.addAll(valid)
            }
            if(lane.kind=="灯光" || valid.isNotEmpty())warn("灯光轨道缺少明确的本机 Animator 绑定 · "+lane.name)
            continue
        }
        groups.getOrPut(target){mutableListOf()}.add(lane)
        excluded+=lane
    }
    val decoded=mutableMapOf<Int,LocalLampLane>()
    for((node,lanes) in groups){
        val decodedLane=optionalLampInfo {
            val lane=lanes.single()
            require(lane.simpleRecording && lane.avatarMask==null && lane.clips.isNotEmpty() && node !in unsafe)
            val target=nodes[node]
            val actor=NativeActor(target.name,listOf(target.copy(parent=-1,path=target.name)),emptyList(),emptyMap())
            val script=volumes[node]
            var end=Float.NEGATIVE_INFINITY
            val segments=lane.clips.sortedBy {it.start}.map {clip->
                require(clip.noOffset && clip.start.isFinite() && clip.start>=end && clip.speed.isFinite() && clip.speed>0f &&
                    clip.offset.isFinite() && clip.length.isFinite() && clip.length>0f && clip.blendIn<=0f && clip.blendOut<=0f)
                end=clip.start+clip.length
                val source=requireNotNull(clip.animation)
                val channels=source.fields()["m_ClipBindingConstant"].fields()["genericBindings"].rows()
                if(script!=null){
                    require(isVolumeRecording(channels))
                    require(channels.filter {it["typeID"]==114}.all {
                        source.pointer(it["script"])==LampKey(script.first,script.second)
                    })
                }
                val ids=mutableSetOf<Pair<Int,Int>>()
                require(channels.isNotEmpty() && channels.all {
                    val type=it.i("typeID"); val key=it.i("attribute")
                    it.i("path")==0 && it["isPPtrCurve"].directorFlag()!=true &&
                        (type==1 || type==108 && node in lamps || type==4 && key in 1..4 || type==114 && script!=null) &&
                        ids.add(type to key)
                })
                clip to UnityAnimation(actor,source,mapOf(0 to 0))
            }
            LocalLampLane(actor,segments,script!=null)
        }
        if(decodedLane!=null)decoded[node]=decodedLane
        else {
            unsafe+=node
            warn((if(node in volumes)"独立景深权重轨道" else "独立灯光轨道")+"需原包演出 · "+lanes.joinToString {it.name})
        }
    }
    // Even unsupported independent tracks must never rewrite actor root.
    return LocalLampPlan(excluded,decoded,controls+gates,unsafe,env?.cameraRig.orEmpty())
}
