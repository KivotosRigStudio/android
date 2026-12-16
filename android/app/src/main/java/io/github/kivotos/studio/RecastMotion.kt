package io.github.kivotos.studio

import kotlin.math.max
import kotlin.math.min

/** Native timeline clips use seconds from the installed game's PlayableAsset.
 * Never use a duration from the UI lookup to sample or retime a clip. */
internal data class RecastPart(
    val motion:SampledAnimation,val at:Float=0f,val span:Float=motion.duration,
    val offset:Float=0f,val speed:Float=1f,val hold:Boolean=false,
) {
    val end=at+span
    init {
        require(at.isFinite() && at>=0f && span.isFinite() && span>0f && end.isFinite() &&
            offset.isFinite() && offset>=0f && speed.isFinite() && speed>0f &&
            motion.duration.isFinite() && motion.duration>=0f){"本机动画时间无效"}
    }
    fun local(time:Float)=if(hold)offset.coerceIn(0f,motion.duration)
        else (offset+(time-at).coerceIn(0f,span)*speed).coerceIn(0f,motion.duration)
}

/** A seek chooses the last take starting at/before the requested instant.
 * We never interpolate across a cut. Gaps intentionally hide this seat. */
internal open class RecastTrack(val parts:List<RecastPart>,override val duration:Float):SampledAnimation {
    init {
        require(duration.isFinite() && duration>0f && parts.isNotEmpty())
        require(parts.zipWithNext().all {(a,b)->a.at<=b.at})
        require(parts.all {it.end<=duration+.001f})
    }
    override val animatedNodes=parts.flatMapTo(mutableSetOf()){it.motion.animatedNodes}
    open fun partAt(seconds:Float):RecastPart? {
        val t=seconds.coerceIn(0f,duration)
        return parts.lastOrNull {p->p.at<=t && (t<p.end || t==duration && p.end>=duration-.00001f)}
    }
    override fun mouthTile(seconds:Float):Int?=partAt(seconds)?.let {it.motion.mouthTile(it.local(seconds))}
    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val active=partAt(seconds)
        return active?.motion?.sample(nodes,active.local(seconds))
            ?: nodes.map {LocalPose(it.position,it.rotation,it.scale,it.morphWeights,visible=false)}
    }
    fun jumpWithin(current:Float,start:Float,end:Float):Float? {
        if(!current.isFinite() || start>=end || start>=duration || end<=0f)return null
        val t=current.coerceIn(start,end)
        if(t<end && partAt(t)!=null)return t
        return firstVisible(t,end) ?: firstVisible(start,end)
    }
    fun firstVisible(start:Float,end:Float):Float?=parts.firstNotNullOfOrNull {
        val point=max(start,it.at)
        point.takeIf {p->p<min(end,it.end)}
    }
}

internal class RecastCameraTrack(
    parts:List<RecastPart>,duration:Float,private val cameras:Map<DirectorClip,LocalCamera>,
    private val storyClock:StoryClock?=null,
):RecastTrack(parts,duration),ShotCamera {
    val storyMount=cameras.values.firstOrNull()?.storyMount
    override fun camera(seconds:Float,aspect:Float):FloatArray? {
        val local=seconds.coerceIn(0f,duration)
        val t=storyClock?.source(local) ?: local
        val pair=cameras.entries.lastOrNull {t>=it.key.start && t<=it.key.start+it.key.length}
            ?: cameras.entries.firstOrNull {t<it.key.start && t>=it.key.start-it.key.preHold}
            ?: return null
        return pair.value.matrix(pair.key.local(t),aspect)
    }
}

// A short appearance can fall entirely between the five regular camera
// samples. Include one interior frame per otherwise absent active lane,
// without inflating the cost for densely populated / long story timelines.
internal fun framingSamples(start:Float,end:Float,face:Boolean,lanes:List<RecastTrack>):List<Float> {
    if(face || start>=end)return listOf(start)
    val times=mutableListOf(start,start+.25f*(end-start),start+.5f*(end-start),start+.75f*(end-start),end)
    for(lane in lanes.distinct()){
        if(times.any {lane.partAt(it)!=null})continue
        val hit=lane.parts.firstOrNull {it.at<end && it.end>start} ?: continue
        times+=(max(start,hit.at)+min(end,hit.end))*.5f
    }
    return times
}

internal fun StageMember.visibleInPerformance(seconds:Float):Boolean {
    val motion=playback.animation
    val time=if(sync)seconds else 0f
    if(motion is RecastTrack && motion.partAt(time)==null)return false
    if(!motion.cafeActiveAt(time))return false
    return anchor?.host?.visibleInPerformance(seconds)!=false
}

/** Shorter takes stop at the last pose; they never replay or stretch. */
internal fun lineupTracks(rows:List<SampledAnimation>):List<RecastTrack> {
    require(rows.size in 1..4){"同台需要一至四个片段"}
    val duration=rows.maxOf {it.duration}
    return rows.map {RecastTrack(listOf(RecastPart(it,span=duration)),duration)}
}

internal fun sequentialRecast(motions:List<SampledAnimation>):RecastTrack {
    var offset=0f
    val parts=motions.map {motion->RecastPart(motion,at=offset).also {offset=it.end}}
    return RecastTrack(parts,offset)
}

/** The only permitted fallback is a uniquely matching AnimationClip in the same server.
 * In particular "New" cut-ins and regular clips are never substituted for each other. */
internal fun exactRecastClip(names:Collection<String>,requested:String,rig:String,alias:String=rig):String? {
    val key=cleanClip(requested)
    names.singleOrNull {cleanClip(it)==key}?.let {return it}
    val prefixes=listOf(rig,alias).filter {it.isNotBlank()}.distinct().map {cleanClip(it)+"_"}
    val alternatives=prefixes.flatMap {prefix->
        if(key.startsWith(prefix))listOf(key.removePrefix(prefix)) else listOf(prefix+key)
    }.toSet()
    return names.singleOrNull {cleanClip(it) in alternatives}
}

// FX-only and motion-only aliases can be decoded on a mapped source, or, when
// the package has no actor mapping at all, against the selected local rig.
// This only selects the skeleton; take() still requires the authored local clip.
internal fun RecastTake.skeletonFor(catalog:GameCatalog):String?=when{
    driver.isNotBlank() || catalog.hasModel(rig) || catalog.storyPrefab(rig)!=null -> skeleton
    actor.isNotBlank() -> actor
    else -> null
}

internal fun usableRecastNodes(nodes:Set<Int>,parents:List<Int>,requireBone:Boolean)=
    nodes.any {it in parents.indices && (!requireBone || parents[it]>=0)}

internal fun localClipCandidates(catalog:GameCatalog,take:RecastTake):List<GameBundle> {
    val keys=listOf(take.rig,take.skeleton,take.actor,meshBundle(take.skeleton))
        .filter {it.isNotEmpty()}.distinct().map {it.lowercase()}
    val world=take.source.removePrefix("scene/").replace('-','_')
    val chapter=Regex("sccutscene_[0-9]+_[0-9]+").find(world)?.value
    val area=when(take.category){
        "formation","idle"->listOf("formation","fomation")
        "undercover"->listOf("undercover")
        "field"->listOf("field","-field-")
        "cafe"->listOf("field-cafe","defaultroom")
        "gesture","game"->listOf("minigame","mini-game","event")
        "joint"->listOf("joint","interaction")
        "lobby"->listOf("lobby")
        else->emptyList()
    }
    return catalog.bundles.mapNotNull {b->
        val name=b.name.lowercase()
        if(!b.available || b.region!=catalog.region || "-animationclips-" !in name)return@mapNotNull null
        val owner=keys.any {"-$it-" in name || "-$it." in name || "_$it-" in name}
        val chapterMatch=chapter!=null && chapter in name
        val areaMatch=area.any {it in name}
        val score=when {
            chapterMatch->0
            owner && areaMatch->1
            owner->2
            areaMatch && keys.any {it in name}->3
            areaMatch && !name.contains("-characters-") && !name.contains("-npcs-")->4
            else->return@mapNotNull null
        }
        score to b
    }.sortedBy {it.first}.map {it.second}
}
