package io.github.kivotos.studio

import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.min

/** Absolute Timeline clock. Hold extends the visibility window but freezes the clip's endpoint. */
internal data class CafeTiming(
    val start:Float,val length:Float,val input:Float=0f,val speed:Float=1f,
    val preHold:Float=0f,val postHold:Float=0f,val next:Float=Float.POSITIVE_INFINITY
) {
    val end get()=start+length
    val from get()=start-preHold.coerceAtLeast(0f)
    val until get()=min(end+postHold.coerceAtLeast(0f),next)
    fun local(t:Float)=input+(t-start).coerceIn(0f,length)*speed
    fun intersects(window:CafeWindow)=from<window.end && until>window.start
    fun includes(t:Float)=t>=from-1e-6f && if(next.isFinite())t<until-1e-6f else t<=until+1e-6f
}

private val furnitureBranch=Regex("""FurnitureControl_(\d+)""",RegexOption.IGNORE_CASE)
internal fun cafeBranchMatches(main:CafeWindow,group:String,label:String,parts:List<CafeTiming>):Boolean {
    if(group!=main.track && group!="Object_Idle")return false
    val branch=furnitureBranch.matchEntire(label)?.groupValues?.get(1) ?: return true
    main.branch?.let {return it==branch}
    // Different student choices may share a track and the same furniture Animator.
    // Check each control track's authored clip (not its extrapolated hold) independently.
    val cursor=main.start+.04f
    return parts.any {it.start<=cursor && cursor<it.end}
}

internal enum class CafeChannel { ACTIVE,RENDERER,MORPH }
internal class CafeProperty(val node:Int,val kind:CafeChannel,val shape:Int=-1,val read:(Float)->Float)
internal class CafeLayer(val timing:CafeTiming,val idle:Boolean,val animation:SampledAnimation,
                         val properties:List<CafeProperty> = emptyList()) {
    val transforms=animation.animatedNodes
}
internal data class CafeGate(val node:Int,val periods:List<CafeTiming>)

private fun propertyId(name:String)=CRC32().apply {update(name.toByteArray(Charsets.UTF_8))}.value.toInt()
private val activeId=propertyId("m_IsActive")
private val enabledId=propertyId("m_Enabled")

/** UnityAnimation.animatedNodes contains Transform curves only. A drawer, curtain or cushion
 * may instead key a parent GameObject, a Renderer or just one blend shape. */
internal fun UnityAnimation.cafeProperties(nodes:List<RigNode>)=cafeScalars.mapNotNull { (node,type,attribute)->
    fun read(t:Float)=requireNotNull(scalar(node,type,attribute,t))
    when {
        type==1 && attribute==activeId->CafeProperty(node,CafeChannel.ACTIVE,read=::read)
        (type==23 || type==137) && attribute==enabledId->CafeProperty(node,CafeChannel.RENDERER,read=::read)
        type==137->nodes[node].shapeIds.indexOf(attribute).takeIf {it>=0}?.let {shape->
            CafeProperty(node,CafeChannel.MORPH,shape,::read)
        }
        else->null
    }
}

internal class CafeAttachmentTrack(
    private val main:CafeWindow,layers:List<CafeLayer>,private val gates:List<CafeGate>
):SampledAnimation {
    private val ordered=layers.sortedBy {!it.idle}
    private val hasVisibility=gates.isNotEmpty() || ordered.any {layer->layer.properties.any {it.kind!=CafeChannel.MORPH}}
    override val duration=main.duration
    override val animatedNodes=buildSet {
        for(layer in ordered){
            addAll(layer.transforms)
            for(property in layer.properties)add(property.node)
        }
        for(gate in gates)add(gate.node)
    }

    /** A disabled Renderer is not an inactive GameObject. Mounted effects inherit
     * only actual activation channels, including ancestor gates after rewinds. */
    internal fun activeHierarchy(nodes:List<RigNode>,seconds:Float):BooleanArray {
        val t=main.start+seconds.coerceIn(0f,duration)
        val active=BooleanArray(nodes.size){nodes[it].activeSelf}
        for(layer in ordered){
            if(!layer.idle && !layer.timing.includes(t))continue
            for(property in layer.properties)if(property.kind==CafeChannel.ACTIVE)
                active[property.node]=property.read(layer.timing.local(t))>.5f
        }
        // Activation playable intervals are half-open. For a stopped timeline
        // sample the last instant of this take, never the next one's first frame.
        val gateTime=if(t==main.end)Math.nextDown(t) else t
        for(gate in gates)active[gate.node]=gate.periods.any {gateTime>=it.from && gateTime<it.until}
        for((i,node) in nodes.withIndex())if(node.parent>=0)active[i]=active[i] && active[node.parent]
        return active
    }

    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val t=main.start+seconds.coerceIn(0f,duration)
        val result=nodes.map {LocalPose(it.position,it.rotation,it.scale,it.morphWeights)}
        val active=if(hasVisibility)activeHierarchy(nodes,seconds) else null
        val enabled=if(hasVisibility)BooleanArray(nodes.size){nodes[it].rendererEnabled} else null
        for(layer in ordered){
            if(!layer.idle && !layer.timing.includes(t))continue
            val local=layer.timing.local(t)
            if(layer.transforms.isNotEmpty()){
                val frame=layer.animation.sample(nodes,local)
                for(i in layer.transforms){
                    val pose=frame[i]
                    // UnityAnimation returns the original array for an unkeyed transform channel.
                    // Retain keys from idle/earlier layers, including intentionally zero scale.
                    if(pose.position!==nodes[i].position)result[i].position=pose.position
                    if(pose.rotation!==nodes[i].rotation)result[i].rotation=pose.rotation
                    if(pose.scale!==nodes[i].scale)result[i].scale=pose.scale
                }
            }
            for(property in layer.properties){
                val i=property.node
                when(property.kind){
                    CafeChannel.ACTIVE->Unit // already applied by activeHierarchy
                    CafeChannel.RENDERER->requireNotNull(enabled)[i]=property.read(local)>.5f
                    CafeChannel.MORPH->{
                        val pose=result[i]
                        if(pose.morphWeights===nodes[i].morphWeights)pose.morphWeights=pose.morphWeights?.copyOf()
                        pose.morphWeights?.set(property.shape,property.read(local)/100f)
                    }
                }
            }
        }
        if(active!=null && enabled!=null){
            for(i in nodes.indices)result[i].visible=active[i] && enabled[i]
        }
        return result
    }
}

/** Drop only non-colour passes. In particular, the Ice Pool's untextured glow quad
 * must not become a solid blue card, and textured screens must stay visible. */
internal fun RigMesh.cafeDrawable(furniture:String):RigMesh? {
    val visible=parts.filterNot {it.shaderId==-8245771139842610876L ||
        (it.shaderId==3898777625326355543L && it.texture==null)}
    if(visible.isEmpty())return null
    val drawable=if(visible.size==parts.size)this else copy(parts=visible)
    if(bones.isEmpty())return drawable
    val count=positions.size/3
    val label="家具 $furniture · $group"
    require(count>0 && bones.size==inverseBind.size && indices.size%count==0 && weights.size%count==0){
        "$label · 蒙皮数据不完整"
    }
    val lanes=indices.size/count
    val channels=weights.size/count
    require(lanes in 1..4 && (channels==lanes || channels==0 && lanes==1)){"$label · 蒙皮权重与索引不匹配"}
    // Raw one- and two-bone meshes need four lanes in the native skinning loop too.
    // Never mutate the source arrays, which can be shared across instances of a prop.
    var normalized:FloatArray?=if(lanes!=4)FloatArray(count*4) else null
    val padded=if(lanes==4)indices else IntArray(count*4)
    for(vertex in 0 until count){
        var total=0f
        for(lane in 0 until lanes){
            val i=vertex*lanes+lane
            val w=if(channels==0)1f else weights[i]
            require(w.isFinite() && w>=0f && (w==0f || indices[i] in bones.indices)){"$label · 蒙皮骨骼或权重无效"}
            total+=w
        }
        require(total>0f && total.isFinite()){"$label · 顶点没有有效蒙皮权重"}
        if(lanes==4 && abs(total-1f)<1e-5f)continue
        if(normalized==null)normalized=weights.copyOf()
        for(lane in 0 until lanes){
            val i=vertex*lanes+lane
            val j=vertex*4+lane
            normalized[j]=(if(channels==0)1f else weights[i])/total
            if(lanes!=4)padded[j]=if(normalized[j]>0f)indices[i] else 0
        }
    }
    return if(normalized==null)drawable else drawable.copy(weights=normalized,indices=padded)
}
