package io.github.kivotos.studio

import android.opengl.Matrix
import kotlin.math.max
import kotlin.math.min

private typealias Window=Pair<Float,Float>
private fun DirectorClip.window():Window=start to start+length
private fun merged(windows:List<Window>):List<Window> {
    val out=mutableListOf<Window>()
    for((start,end) in windows.sortedBy {it.first}){
        if(!start.isFinite() || !end.isFinite() || start>=end)continue
        val last=out.lastOrNull()
        if(last==null || start>last.second)out+=start to end
        else out[out.lastIndex]=last.first to max(last.second,end)
    }
    return out
}

private fun intersect(first:List<Window>,second:List<Window>):List<Window> {
    val result=mutableListOf<Window>()
    var i=0;var j=0
    while(i<first.size && j<second.size){
        val a=first[i];val b=second[j]
        val l=max(a.first,b.first);val r=min(a.second,b.second)
        if(l<r)result+=l to r
        if(a.second<=b.second)i++ else j++
    }
    return result
}

private fun NativeActor.relativeNodes(root:Int):Map<String,Int> {
    val start=nodes[root].path
    val map=linkedMapOf<String,Int>()
    for((i,n) in nodes.withIndex()){
        if(n.path!=start && !n.path.startsWith(start+"/"))continue
        val path=n.path.removePrefix(start).removePrefix("/")
        require(map.put(path,i)==null)
    }
    require(map[""]==root)
    return map
}

private fun head(name:String)=name=="bip001_head"
private fun trunk(name:String)=name=="bip001_pelvis" || name.startsWith("bip001_spine")
private fun limb(name:String)=(name.startsWith("bip001_l_") || name.startsWith("bip001_r_")) &&
    listOf("hand","upperarm","forearm","foot","thigh","calf").any {name.endsWith("_"+it)}

/** A visibly enabled body skin must share the exact original mesh PPtr and
 * the same ordered material references. A projection material on the same
 * mesh is a different surface and must not turn into a normal character. */
private fun NativeActor.bodyMeshes(root:Int):List<RigMesh> = meshes.filter {m->
    m.sourceSkin!=null && m.sourceSkin.second!=0L && m.bones.isNotEmpty() &&
        (m.node==root || nodes[m.node].path.startsWith(nodes[root].path+"/")) &&
        nodes[m.node].visible && nodes[m.node].rendererEnabled && m.parts.isNotEmpty() &&
        m.parts.all {it.nativeRenderer==137 && it.jpMaterial.isNotEmpty()} &&
        m.parts.any {it.texture!=null && it.indices.isNotEmpty()} &&
        m.bones.any {i->val n=canonical(nodes[i].name);head(n) || trunk(n)}
}

private fun NativeActor.bodyWindows(motion:DirectorMotion,meshes:List<RigMesh>,root:Int):List<Window> {
    val branches=mutableSetOf<Int>()
    for(mesh in meshes){
        var n=mesh.node
        while(n>=0){
            if(!branches.add(n) || n==root)break
            n=nodes[n].parent
        }
    }
    // Preserve the original control for a mesh with its own visibility track.
    if(motion.localBodyLayers.any {(_,a)->a.changesVisibility(branches)})return emptyList()
    val clips=motion.localBodyLayers.mapNotNull {(clip,anim)->
        if(clip.animation?.classId!=74 || clip.speed<=0f || !clip.speed.isFinite() ||
            !clip.offset.isFinite() || clip.offset<0f || clip.length<=0f || !clip.length.isFinite())return@mapNotNull null
        val animated=anim.animatedNodes.map {canonical(nodes[it].name)}
        if(animated.any(::head) && animated.any(::trunk) && animated.any(::limb))clip.window() else null
    }
    return merged(clips)
}

internal fun DirectorMotion.eligibleLocalCopies(actors:List<BoundCutActor>):List<LocalDirectorCopyTrack> {
    if(actors.isEmpty() || timeline.bodyPreview!=null || performers.isNotEmpty() ||
        timeline.performers.isNotEmpty() || timeline.authoredMotionIssue!=null || sourceActor.origin.isBlank() ||
        sourceActor.origin=="外部 GLB" || sourceActor.nodes.isEmpty())return emptyList()
    val source=sourceActor
    val primary=optionalLampInfo {source.relativeNodes(0)} ?: return emptyList()
    val root=primary.entries.singleOrNull {(_,i)->source.nodes[i].parent==0 && canonical(source.nodes[i].name)=="bone_root"}
        ?.key ?: return emptyList()
    val meshes=source.bodyMeshes(0)
    if(meshes.isEmpty())return emptyList()
    val master=source.bodyWindows(this,meshes,0)
    if(master.isEmpty())return emptyList()
    val result=mutableListOf<LocalDirectorCopyTrack>()
    for(bound in actors){
        val candidate=optionalLampInfo {
            val child=bound.animation
            val rig=child.sourceActor
            val parent=bound.control
            if(parent.control?.classId!=1 || parent.controlAsset?.classId!=114 || child===this ||
                child.controlWarnings.isNotEmpty() || child.performers.isNotEmpty() ||
                rig===source || rig.origin!=source.origin || bound.root !in rig.nodes.indices)return@optionalLampInfo null
            val local=rig.relativeNodes(bound.root)
            val bones=primary.filterKeys {it==root || it.startsWith(root+"/")}
            require(bones.isNotEmpty() && bones.keys.all {it in local})
            val skins=rig.bodyMeshes(bound.root)
            require(skins.isNotEmpty())
            val meshPairs=skins.map {other->
                val m=meshes.single {it.sourceSkin==other.sourceSkin &&
                    it.parts.map {p->p.jpMaterial}==other.parts.map {p->p.jpMaterial}}
                val key=source.nodes[m.node].path.removePrefix(source.nodes[0].path).removePrefix("/")
                require(local[key]==other.node && m.bones.size==other.bones.size)
                for(i in m.bones.indices){
                    val relative=source.nodes[m.bones[i]].path.removePrefix(source.nodes[0].path).removePrefix("/")
                    require(local[relative]==other.bones[i])
                }
                m to other
            }
            val names=meshPairs.flatMap {it.first.bones.toList()}.map {canonical(source.nodes[it].name)}
            require(names.any(::head) && names.any(::trunk))
            var windows=intersect(master,rig.bodyWindows(child,skins,bound.root))
            windows=intersect(windows,merged(listOf(parent.window())))
            for(gates in bound.gates)windows=intersect(windows,merged(gates.map {it.window()}))
            windows=intersect(windows,listOf(0f to duration))
            if(windows.isEmpty())return@optionalLampInfo null
            val binding=linkedMapOf<Int,Int>()
            for((path,index) in bones)binding[index]=local.getValue(path)
            for((base,copy) in meshPairs)binding[base.node]=copy.node
            val covered=binding.values.toHashSet()
            require(child.animatedNodes.all {it==bound.root || it in covered})
            val body=LocalCopyBody(this,bound,binding)
            LocalDirectorCopyTrack(body,windows)
        }
        if(candidate!=null)result+=candidate
    }
    return result
}

/** Local times here are already in the parent's clock. Child clipIn, speed
 * and activation gates were folded exactly once by controlLanes(). */
internal class LocalCopyBody(
    val owner:DirectorMotion,val bound:BoundCutActor,private val binding:Map<Int,Int>
):SampledAnimation {
    private val nested=bound.animation
    private val child=nested.sourceActor
    override val duration=owner.duration
    override val animatedNodes=owner.animatedNodes+binding.keys
    override fun mouthTile(seconds:Float)=nested.mouthTile(seconds) ?: owner.mouthTile(seconds)
    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        require(nodes===owner.sourceActor.nodes)
        val base=owner.sample(nodes,seconds).toMutableList()
        val pose=nested.sample(child.nodes,seconds)
        val root=nodes.first()
        base[0]=LocalPose(root.position,root.rotation,root.scale,root.morphWeights)
        for((i,j) in binding){
            val p=pose[j]
            val same=nodes[i].shapeIds.contentEquals(child.nodes[j].shapeIds)
            base[i]=LocalPose(p.position,p.rotation,p.scale,if(same)p.morphWeights ?: base[i].morphWeights else base[i].morphWeights,p.visible)
        }
        return base
    }

    fun placement(seconds:Float,actor:NativeActor):FloatArray {
        val pose=nested.sample(child.nodes,seconds)
        var n=bound.root
        var matrix=localMatrix(pose[n])
        while(child.nodes[n].parent>=0){
            n=child.nodes[n].parent
            matrix=matrixProduct(localMatrix(pose[n]),matrix)
        }
        // Keep the authored affine chain intact, including nonuniform parent
        // scales, without baking the mounted actor's own rest root twice.
        val root=actor.nodes.first()
        val bind=localMatrix(LocalPose(root.position,root.rotation,root.scale))
        val inverse=FloatArray(16)
        if(!Matrix.invertM(inverse,0,bind,0) || matrix.any {!it.isFinite()})
            return FloatArray(16).also {it[15]=1f}
        return matrixProduct(matrix,inverse)
    }
}

internal class LocalDirectorCopyTrack(
    private val body:LocalCopyBody,windows:List<Window>
):RecastTrack(windows.map {(a,b)->RecastPart(body,at=a,span=b-a,offset=a)},body.duration) {
    val owner get()=body.owner
    val embedded get()=body.bound
    override fun partAt(seconds:Float):RecastPart? =
        if(seconds>=0f && seconds<duration)super.partAt(seconds) else null
    fun placement(time:Float,actor:NativeActor)=partAt(time)?.let {body.placement(it.local(time),actor)}
}
