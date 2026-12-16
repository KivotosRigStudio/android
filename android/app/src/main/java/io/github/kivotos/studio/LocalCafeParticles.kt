package io.github.kivotos.studio

import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import kotlin.math.abs

/** Owned by the parsed timeline only. No Unity object, archive, director or original
 * PPtr is retained by a finished particle clock, including repeated prefab targets. */
internal class CafeExternalSlot(val track:UnityObject,val ordinal:Int,val owner:UnityObject,
                                val director:UnityObject,val part:Map<String,Any>)

internal class CafeParticlePlan(val emitters:List<LocalParticleEmitter>,val warnings:List<String>)

/** The same immutable model/animation pairing is used by stage previews and exports.
 * A prop clock is not a student clock; no partner or similarly named actor can own it. */
internal class CafeParticleMotion(val owner:NativeActor,val base:SampledAnimation,
                                  override val duration:Float,val emitters:List<LocalParticleEmitter>
):SampledAnimation by base {
    fun activeAt(seconds:Float,hidden:Set<String>):BooleanArray {
        val nodes=owner.nodes
        val active=(base as? CafeAttachmentTrack)?.activeHierarchy(nodes,seconds)
            ?: BooleanArray(nodes.size){nodes[it].activeSelf}
        for((i,node) in nodes.withIndex()){
            if(node.name in hidden || node.parent>=0 && !active[node.parent])active[i]=false
        }
        return active
    }
}

internal fun SceneProp.installCafeParticles(plan:CafeParticlePlan,duration:Float) {
    if(plan.emitters.isEmpty())return
    val p=motion
    require(p.actor===rig && p.driver===rig && p.animation !is CafeParticleMotion)
    motion=RigPlayback(rig,rig,CafeParticleMotion(rig,p.animation,duration,plan.emitters),p.edits)
}

internal fun SceneProp.releaseCafeParticles() {
    val p=motion
    val fx=p.animation as? CafeParticleMotion ?: return
    if(fx.owner===rig && p.actor===rig && p.driver===rig)motion=RigPlayback(rig,rig,fx.base,p.edits)
}

internal fun StageMember.cafeParticlesAt(time:Float):CafeParticleMotion? {
    val fx=playback.animation as? CafeParticleMotion ?: return null
    return fx.takeIf {only==null && anchor==null && playback.edits.exEffects &&
        it.owner===playback.actor && it.owner===playback.driver && time>=0f && time<it.duration}
}

private fun ensureRunning() {
    if(Thread.currentThread().isInterrupted)throw InterruptedException()
}

private fun UnityLibrary.exact(owner:UnityObject,raw:Any?,type:Int?=null):UnityObject {
    val ref=raw.fields()
    require(ref["m_FileID"] is Int && ref["m_PathID"] is Long && ref["m_PathID"]!=0L)
    val target=requireNotNull(resolve(owner.asset,ref))
    require(type==null || target.classId==type)
    return target
}

private fun UnityLibrary.components(go:UnityObject):List<UnityObject> {
    val parts=go.fields()["m_Component"].rows()
    particleBudget(parts.size in 1..64)
    return parts.map {row->exact(go,row["component"])}
}

private fun Map<String,Any>.nilRef()=this["m_FileID"]==0 && this["m_PathID"]==0L

/** Resolve only the selected furniture's exact ExposedReference. Neither an
 * unresolved named entry nor a null default means "put it at the stage origin". */
private fun UnityLibrary.anchor(slot:CafeExternalSlot,opts:Map<String,Any>):UnityObject {
    val declaration=opts["sourceGameObject"].fields()
    val key=requireNotNull(declaration["exposedName"])
    val table=slot.director.fields()["m_ExposedReferences"]
    val refs=(if(table is Map<*,*>)table["m_References"] else table).rows()
    require(refs.all {"first" in it && "second" in it})
    val hits=refs.filter {it["first"]==key}
    require(hits.size<=1)
    return if(hits.isEmpty())exact(slot.owner,declaration["defaultValue"],1)
        else exact(slot.director,hits.single()["second"],1)
}

/** A staged particle can be mounted only to a verified Transform chain. In
 * particular, static variants do not acquire an adjacent take's matching name. */
private class CafeParticleReader(val lib:UnityLibrary,val root:UnityObject,val rig:NativeActor,
                                 val timeline:CafeTimeline,val window:CafeWindow,val track:SampledAnimation?) {
    private val ids by lazy {lib.cafeNodeIds(root,rig).also {require(it.size==rig.nodes.size)}}
    private val director by lazy {
        val obj=lib.components(root).single {it.classId==320}
        require(lib.exact(obj,obj.fields()["m_GameObject"],1)===root)
        obj
    }
    private val materials=LocalParticleMaterials(lib)
    private val mounts=mutableMapOf<UnityObject,Int>()
    private var visited=0

    private fun mount(go:UnityObject):Int {
        val index=ids.getValue(go)
        var cursor=go
        var i=index
        while(true){
            ensureRunning()
            require(ids[cursor]==i)
            val components=lib.components(cursor)
            val tr=components.single {it.classId==4}
            val fields=tr.fields()
            require(lib.exact(tr,fields["m_GameObject"],1)===cursor)
            // Independent animated ancestors cannot be substituted by a bind pose.
            for(component in components)when(component.classId){
                320->require(component===director)
                95->require(component.fields()["m_Controller"].fields().nilRef())
                111,1183024399->require(component.fields()["m_Enabled"].directorFlag()==false)
                114->{
                    val data=component.fields()
                    require(data["m_Enabled"].directorFlag()==false || "FollowTarget" !in data)
                }
            }
            val parent=rig.nodes[i].parent
            if(parent<0){
                require(cursor===root && fields["m_Father"].fields().nilRef())
                break
            }
            require(parent<i)
            val up=lib.exact(tr,fields["m_Father"],4)
            val next=lib.exact(up,up.fields()["m_GameObject"],1)
            require(lib.components(next).single {it.classId==4}===up)
            cursor=next
            i=parent
        }
        if(track==null){
            // A static catalogue row has no sampled furniture pose. If a matching
            // control/animation could change this mount, do not freeze it instead.
            fun ancestor(node:Int?):Boolean {
                var n=index
                while(n>=0){if(n==node)return true;n=rig.nodes[n].parent}
                return false
            }
            require(timeline.controls.none {it.node!=null && ancestor(it.node) &&
                cafeBranchMatches(window,it.group,it.label,it.periods) && it.periods.any {p->p.intersects(window)}})
            require(timeline.cues.none {it.anchor!=null && ancestor(it.anchor) &&
                cafeBranchMatches(window,it.group,it.role,listOf(it.timing)) &&
                (it.group=="Object_Idle" || it.timing.intersects(window))})
        }else require(track is CafeAttachmentTrack)
        return index
    }

    fun read(control:CafeControl):List<LocalParticleEmitter> {
        val slot=requireNotNull(control.external)
        require(slot.director===director && slot.track.classId==114 && slot.owner.classId==114 &&
            lib.exact(slot.track,slot.part["m_Asset"],114)===slot.owner && control.node==null)
        val opts=slot.owner.fields()
        require(opts["active"].directorFlag()==true && opts["updateParticle"].directorFlag()==true)
        val search=requireNotNull(opts["searchHierarchy"].directorFlag())
        val target=lib.exact(slot.owner,opts["prefabGameObject"],1)
        require(target !in ids)
        val holder=lib.anchor(slot,opts)
        val node=mounts.getOrPut(holder){mount(holder)}
        val timing=control.periods.single()
        require(window.start.isFinite() && window.duration.isFinite() && window.duration>0f &&
            timing.start.isFinite() && timing.end.isFinite() && timing.length>0f && timing.preHold==0f &&
            timing.postHold==0f && timing.input.isFinite() && timing.input>=0f && timing.speed.isFinite() && timing.speed>0f)
        for(side in listOf("Pre","Post"))require((slot.part["m_"+side+"ExtrapolationMode"] ?: 0)==0)
        // Timeline's ControlPlayableAsset has no blend or extrapolation support.
        // Retain negative starts when the interaction begins part-way into the FX.
        val identity=slot.track.asset.name.lowercase()+"/"+slot.track.id+"/"+slot.ordinal
        val clock=DirectorClip(control.label,timing.start-window.start,timing.length,timing.input,timing.speed,
            0f,0f,null,identity)
        val anchor=LocalParticleAnchor.Actor(node)
        val found=mutableListOf<LocalParticleEmitter>()
        val seen=mutableSetOf<UnityObject>()
        fun walk(go:UnityObject,parent:UnityObject?,matrix:FloatArray?,depth:Int){
            ensureRunning()
            particleBudget(++visited<=4096 && depth<=48 && seen.size<512)
            require(go !in ids && seen.add(go))
            val data=go.fields()
            val parts=lib.components(go)
            require(parts.all {part->part.classId in setOf(4,198,199) && part.serializedBytes<=1_048_576})
            val tr=parts.single {it.classId==4}
            val fields=tr.fields()
            require(lib.exact(tr,fields["m_GameObject"],1)===go)
            if(parent==null)require(fields["m_Father"].fields().nilRef())
            else {
                require(lib.exact(tr,fields["m_Father"],4)===parent)
                if(!requireNotNull(data["m_IsActive"].directorFlag()))return
            }
            // ControlPlayableAsset.GetControllableParticleSystems visits descendants
            // even if searchHierarchy=false when the root itself is a particle system.
            val system=parts.singleOrNull {it.classId==198}
            require(search || parent!=null || system!=null)
            val scale=fields.vector("m_LocalScale","xyz")
            val pos=fields.vector("m_LocalPosition","xyz")
            val q=fields.vector("m_LocalRotation","xyzw")
            require(pos.all(Float::isFinite) && scale.all {it.isFinite() && it>0f} &&
                q.all(Float::isFinite) && abs(q.sumOf {(it*it).toDouble()}-1.0)<.005)
            val local=localMatrix(LocalPose(pos,qnorm(q),scale))
            val world=if(matrix==null)local else particleMatrix(matrix,local)
            require(world.all(Float::isFinite))
            if(system!=null){
                val renderer=parts.single {it.classId==199}
                require(parts.size==3)
                val ps=system.fields()
                val state=renderer.fields()
                require(state["m_Enabled"].directorFlag()!=null && state["m_Materials"].rows().all {
                    it.nilRef() || it["m_FileID"] is Int && it["m_PathID"] is Long && it["m_PathID"]!=0L
                })
                require(lib.exact(system,ps["m_GameObject"],1)===go && lib.exact(renderer,state["m_GameObject"],1)===go)
                // Never simulate a subemitter a second time as a free-running child.
                require(ps.none {(key,v)->key.startsWith("Sub",true) && key.endsWith("Module") &&
                    v.fields()["enabled"].directorFlag()!=false})
                val layer=data.i("m_Layer")
                require(layer in 0..31)
                val e=LocalParticleEmitter.read(clock,anchor,layer,ps,renderer,state,world,scale,materials,cafe=true)
                if(e!=null)found+=e
            }else require(parts.size==1)
            val children=fields["m_Children"].rows()
            particleBudget(children.size<=512)
            for(child in children){
                val transform=lib.exact(tr,child,4)
                val childGo=lib.exact(transform,transform.fields()["m_GameObject"],1)
                require(lib.components(childGo).single {it.classId==4}===transform)
                walk(childGo,tr,world,depth+1)
            }
        }
        walk(target,null,null,0)
        require(found.isNotEmpty())
        return found
    }
}

internal fun UnityLibrary.cafeExternalParticles(root:UnityObject,rig:NativeActor,timeline:CafeTimeline,
                                              window:CafeWindow,track:SampledAnimation?):CafeParticlePlan {
    val controls=timeline.controls.filter {it.external!=null &&
        cafeBranchMatches(window,it.group,it.label,it.periods) && it.periods.any {part->part.intersects(window)}}
    if(controls.isEmpty() || controls.size>64)return CafeParticlePlan(emptyList(),timeline.warnings(window))
    val reader=CafeParticleReader(this,root,rig,timeline,window,track)
    val accepted=mutableSetOf<CafeControl>()
    val out=mutableListOf<LocalParticleEmitter>()
    val slots=controls.groupingBy {it.external!!.track to it.external.ordinal}.eachCount()
    for(control in controls){
        ensureRunning()
        val external=requireNotNull(control.external)
        if(slots[external.track to external.ordinal]!=1)continue
        try {
            val batch=reader.read(control)
            particleBudget(out.size+batch.size<=256)
            // Repeated targets are distinct clips. Budget concurrently active
            // emitters, not every historical clip on a ninety-second stage.
            val combined=out+batch
            val starts=combined.map {maxOf(0f,it.control.start)}.distinct()
            particleBudget(starts.all {t->combined.count {it.control.activeAt(t)}<=128})
            out+=batch
            accepted+=control
        }catch(e:Exception){
            if(e is CancellationException || e is InterruptedException || e is InterruptedIOException)throw e
            // Keep the exact per-control warning. Never hide the furniture or
            // leave a half-loaded hierarchy if a child's material failed.
        }
    }
    val warnings=timeline.copy(controls=timeline.controls.filterNot {it in accepted}).warnings(window)
    return CafeParticlePlan(out.sortedBy {it.order},warnings)
}
