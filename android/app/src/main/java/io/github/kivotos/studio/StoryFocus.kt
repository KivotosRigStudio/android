package io.github.kivotos.studio

import kotlin.math.abs

/** Only local Director timing is admissible. A partial take is viewed in the
 * coordinate system of its actual scene, not stretched over a complete cut. */
internal data class StoryEdit(val start:Float,val span:Float,val offset:Float,val speed:Float){
    val end=start+span
    init {
        require(start.isFinite() && start>=0f && span.isFinite() && span>0f && end>start && end.isFinite())
        require(speed.isFinite() && speed>0f && offset.isFinite() && (offset+span*speed).isFinite())
    }
    fun same(other:StoryEdit)=abs(other.start-start)<.00001f && abs(other.span-span)<.00001f &&
        abs(other.offset-offset)<.00001f && abs(other.speed-speed)<.00001f
}

internal class StoryClock(val edits:List<StoryEdit>){
    init {require(edits.isNotEmpty() && edits.zipWithNext().all {(a,b)->a.start<=b.start})}
    /** Prefer the first occurrence of a repeated take. The incoming cut owns
     * a shared boundary. During trimmed gaps hold the closest valid position,
     * strictly before the exit so the next unrelated camera cannot leak in. */
    fun source(time:Float):Float {
        require(time.isFinite())
        var nearest=edits.first().start
        var best=Double.POSITIVE_INFINITY
        for(edit in edits) {
            val local=(time.toDouble()-edit.offset)/edit.speed
            val limit=edit.span.toDouble()
            val clamped=local.coerceIn(0.0,limit)
            val inside=local>=0.0 && local<limit
            val distance=abs(local-clamped)*edit.speed
            val value=(edit.start+clamped).toFloat().coerceIn(edit.start,Math.nextDown(edit.end))
            if(inside)return value
            if(distance<best-.000001){nearest=value;best=distance}
        }
        return nearest
    }
    companion object {
        fun shared(roles:List<List<StoryEdit>>):StoryClock? {
            val first=roles.firstOrNull()?.takeIf {it.isNotEmpty()} ?: return null
            if(roles.any {it.size!=first.size || it.indices.any {n->!first[n].same(it[n])}})return null
            return StoryClock(first)
        }
    }
}

internal fun RecastIndex.sharedSet(takes:List<RecastTake>):Pair<RecastShow,List<RecastTake>>? {
    if(takes.isEmpty())return null
    val roles=takes.map {item->
        val take=if(item.category=="aliases")byId[item.source] ?: return null else item
        if(take.category!="takes" || take.source.isEmpty())return null
        take
    }
    if(roles.map {it.rig}.toSet().size!=roles.size || roles.any {it.source!=roles.first().source})return null
    val show=byShow[roles.first().source]?.takeIf {it.story} ?: return null
    if(roles.any {take->show.seats.none {it.role==take.rig}})return null
    return show to roles
}

internal fun LocalStory.clockFor(takes:List<RecastTake>)=StoryClock.shared(takes.map {take->
    lanes[take.rig].orEmpty().filter {it.second.id==take.id}.map {(part,_)->
        StoryEdit(part.start,part.length,part.offset,part.speed)
    }
})

/** Small, immutable, no actor or Bitmap retained across a recast. */
data class FollowMark(val key:String,val node:Int,val originX:Float,val originY:Float,val originZ:Float)

internal fun followJoint(names:List<String>):Int {
    val normalized=names.map {it.lowercase().replace(Regex("[^0-9a-z]"),"")}
    for(group in listOf(setOf("bip001pelvis","bip01pelvis","hips","pelvis","bonehip"),
        setOf("bip001spine","bip01spine","spine","bonespine"),setOf("bip001","bip01","boneroot","root"))) {
        val found=normalized.indexOfFirst {it in group}
        if(found>=0)return found
    }
    return if(names.isEmpty())-1 else 0
}

internal fun StagePose.followOrigin(member:StageMember):FollowMark? {
    val actor=member.playback.actor
    val node=followJoint(actor.nodes.map {it.name})
    val joint=world(member).getOrNull(node) ?: return null
    val v=matrixProduct(model(member),joint)
    if((12..14).any {!v[it].isFinite()})return null
    return FollowMark(actor.key,node,v[12],v[13],v[14])
}

internal fun RigCamera.tracked(mark:FollowMark,at:FloatArray):RigCamera {
    if(at.size!=16 || (12..14).any {!at[it].isFinite()})return this
    // The editor projection mirrors native world X. Never accumulate deltas
    // in the last frame's camera; seeking backward must be deterministic.
    return copy(panX=panX-(at[12]-mark.originX),panY=panY+(at[13]-mark.originY),panZ=panZ+(at[14]-mark.originZ))
}

internal fun RigCamera.trackAt(pose:StagePose,member:StageMember?,seconds:Float):RigCamera {
    val mark=follow ?: return this
    if(member==null || member.playback.actor.key!=mark.key || !member.visibleInPerformance(seconds))return this
    val joint=pose.world(member).getOrNull(mark.node) ?: return this
    return tracked(mark,matrixProduct(pose.model(member),joint))
}
