package io.github.kivotos.studio

import org.json.JSONObject
import kotlin.math.*

internal data class CafePreset(val title:String,val donor:String,val source:String,val clip:String,val meshes:Set<String>)
internal val cafePresets=listOf(
    CafePreset("键盘","Airi (Band)","NonWeapon_Keyboard","NonWeapon_Keyboard",setOf("CH0251_Instrument_Mesh","CH0251_Prop_Mesh")),
    CafePreset("架子鼓","Natsu (Band) (No Weapon)","Drum","Drum",setOf("my_event067_banddrumset","CH0155_Star")),
    CafePreset("贝斯","Kazusa (Band)","NonWeapon_Bass","Cafe_Bass",setOf("Bass","Mike","Amp","Kazusa_Original_Cake")),
    CafePreset("吉他","Yoshimi (Band)","NonWeapon_Guitar","Cafe_Guitar",setOf("CH0220_Guitar_Outline","CH0220_Mike","CH0220_Amp")),
    CafePreset("麻将桌","Kisaki","Exs_Cutin","Cafe_Mahjong",setOf("CH139_Cutin_table","CH139_Cutin_chair","CH0139_Prop_Mahjong"))
)

internal data class CafeCast(val actor:NativeActor,val driver:NativeActor,val clip:String,val animation:SampledAnimation,val offset:Placement=Placement())
internal data class CafeScene(val lead:CafeCast,val prop:SceneProp?,val partners:List<CafeCast> = emptyList(),
                             val locked:Boolean=true,val exclude:Set<Int> = emptySet(),val warnings:List<String> = emptyList()) {
    val status get()=if(warnings.isEmpty())lead.clip else lead.clip+" · "+warnings.distinct().joinToString("；")
}
internal data class CafeSelection(val choice:String,val variant:Int,val partnerIds:Map<String,String>,val roles:List<String> = emptyList())
internal fun cafeSelection(entry:JSONObject?,preset:CafePreset?,pack:Furniture?,packs:List<Furniture>,variant:Int,partnerIds:Map<String,String>)=
    CafeSelection(entry?.getString("id") ?: preset?.title ?: pack?.let {"pack:${packs.indexOf(it)}"}.orEmpty(),
        variant,partnerIds.toMap(),entry?.cafeWindows()?.let {rows->rows.party(rows[variant]).keys.toList()}.orEmpty())
private val cafeRecastPartnerRole=Regex("partner[1-3]")
internal data class CafeMount(val prop:SceneProp?,val partners:List<Pair<ActorSlot,NativeActor>>,val origin:Placement,
                             val applied:Placement,val exclude:Set<Int>,val selection:CafeSelection?=null,
                             // Copying a mount to upgrade B must not adopt a repurposed sibling's new track.
                             private val mountedTracks:List<SampledAnimation?> = partners.map {it.first.playback?.animation},
                             private val mountedRoles:List<RecastRole?> = partners.map {it.first.recast}) {
    /** Drop strong references to a removed slot, its driver and its track together. Keep the
     * original seat-to-role alignment and never take a fresh snapshot of a reused sibling. */
    fun withoutCafePartner(removed:ActorSlot):CafeMount {
        val i=partners.indexOfFirst {it.first===removed}
        if(i<0)return this
        fun <T> remaining(items:List<T>)=items.filterIndexed {j,_->j!=i}
        val saved=selection?.let {
            val role=it.roles.getOrNull(i)
            it.copy(roles=remaining(it.roles),partnerIds=if(role==null)it.partnerIds else it.partnerIds-role)
        }
        return copy(partners=remaining(partners),mountedTracks=remaining(mountedTracks),
            mountedRoles=remaining(mountedRoles),selection=saved)
    }
    fun ownsCafePartner(index:Int):Boolean {
        val (slot,driver)=partners.getOrNull(index) ?: return false
        val playback=slot.playback ?: return false
        val recorded=mountedRoles.getOrNull(index)
        val current=slot.recast
        val seat=selection?.takeIf {it.roles.getOrNull(index)!=null}
        // Standalone Café has no RecastRole. A Recast Café slot is owned only by the
        // exact role it had at mount time, even after an earlier partner is removed.
        val sameRole=if(recorded==null)current==null else current===recorded && seat!=null &&
            recorded.scene=="furniture/${seat.choice}/${seat.variant}" && cafeRecastPartnerRole.matches(recorded.role)
        return slot.driver===driver && playback.driver===driver && playback.actor===slot.actor &&
            slot.cafe==null && sameRole && slot.socket==null && playback.animation is CafeTrack &&
            playback.animation===mountedTracks.getOrNull(index)
    }
}
/** Mesh indices belong to the currently visible actor, never the donor. Recompute on
 * Actor A swaps to prevent an instrument exclusion from hiding an unrelated body part. */
internal fun CafeMount.forCafeActor(target:NativeActor,driver:NativeActor):CafeMount {
    val preset=cafePresets.find {it.title==selection?.choice} ?: return this
    val next=if(target.key==driver.key && target.origin==driver.origin)target.presetMeshes(preset) else emptySet()
    return if(next==exclude)this else copy(exclude=next)
}

private fun NativeActor.cafeClip(name:String)=requireNotNull(clips[name]){"缺少角色或家具动作 · $key / $name"}.open(this)
internal fun cafePlacement(base:Placement,relative:Placement):Placement {
    val angle=Math.toRadians(base.yaw.toDouble())
    // Match placementMatrix: the reflection acts on local X before the furniture yaw.
    // Keep the inherited scales/flipX; only reflect the offset and the relative heading here.
    val sx=if(base.flipX)-base.axisScale(0) else base.axisScale(0)
    val sz=base.axisScale(2)
    val x=relative.x*sx;val z=relative.z*sz
    val heading=if((sx<0f)!=(sz<0f))-relative.yaw else relative.yaw
    return base.copy(x=base.x+(x*cos(angle)+z*sin(angle)).toFloat(),y=base.y+relative.y*base.axisScale(1),
        z=base.z+(-x*sin(angle)+z*cos(angle)).toFloat(),yaw=base.yaw+heading,pitch=0f,roll=0f)
}
internal fun NativeActor.presetMeshes(preset:CafePreset)=meshes.indices.filterTo(mutableSetOf()) {i->
    val mesh=meshes[i]
    val path=nodes[mesh.node].path.split('/')
    preset.meshes.any {name->mesh.group.removePrefix("OL_").equals(name,true) || path.any {it.equals(name,true)}}
}
internal const val cafeImported="外部 GLB"
private val GameCatalog.cafeOrigin get()="${region.name}/${version}"

/** A local pack's B and furniture are supplied by the user, not a game server. Keep an already
 * loaded A usable after disconnecting, and never combine two different game versions. */
internal fun NativeActor.canRecastCafeWith(driver:NativeActor,source:GameCatalog?,current:NativeActor?=null):Boolean =
    origin==cafeImported || origin.isNotBlank() && if(driver.origin==cafeImported){
        origin==source?.cafeOrigin || this===current || (source==null && origin==current?.origin)
    } else origin==driver.origin

internal fun NativeActor.requireCafeSource(catalog:GameCatalog,resource:String){
    require(origin==cafeImported || origin==catalog.cafeOrigin){
        "${catalog.region.label} · $key · $resource · 请选择当前服演员"
    }
}
internal fun StudioWeb.cafePreset(actor:NativeActor,preset:CafePreset):CafeScene {
    actor.requireCafeSource(catalog,preset.title)
    val row=wiki.first {it.getString("id")==preset.donor}
    val key=localKey(row)
    val model=if(actor.key==key && actor.origin=="${catalog.region.name}/${catalog.version}")actor else loadLocalActor(key)
    val selected=model.presetMeshes(preset)
    val source="${catalog.region.label} · $key · ${preset.source}"
    require(selected.isNotEmpty()){"$source · 缺少内置家具 ${preset.title}"}
    val original=model.cafeClip(requireNotNull(model.matchingClip(preset.source)){"$source · 缺少动作"})
    val fixed=if(preset.clip in listOf("Cafe_Bass","Cafe_Guitar"))
        model.nodes.indices.filter {model.nodes[it].name.matches(Regex("bone_Amp_(Root|01|02)",RegexOption.IGNORE_CASE))}
        else emptyList()
    val tables=if(preset.clip=="Cafe_Mahjong")selected.map {model.meshes[it]}.filter {
        it.group.removePrefix("OL_").equals("CH139_Cutin_table",true)
    }.map {it.node} else emptyList()
    val anim=object:SampledAnimation by original {
        override val duration=if(preset.clip=="Cafe_Mahjong")5.4f else original.duration
        override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose>{
            val pose=original.sample(nodes,seconds.coerceIn(0f,duration))
            for(i in tables)if(pose[i].morphWeights?.size==1)pose[i].morphWeights=floatArrayOf(0f)
            if(fixed.isEmpty())return pose
            return pose.toMutableList().also {out->for(i in fixed){val n=nodes[i];out[i]=LocalPose(n.position,n.rotation,n.scale)}}
        }
    }
    val clip=RigClip(preset.clip){anim}
    val driver=NativeActor(model.key,model.nodes,model.meshes,model.clips+(preset.clip to clip),model.origin).also {it.localLayers=model.localLayers}
    val exclude=if(actor===model)selected else emptySet()
    val rig=NativeActor(preset.title,model.nodes,selected.map(model.meshes::get),mapOf(preset.clip to clip),model.origin).also {it.localLayers=model.localLayers}
    return CafeScene(CafeCast(actor,driver,preset.clip,anim),SceneProp(rig,preset.title,preset.clip),exclude=exclude)
}
internal data class CafeSegment(val animation:SampledAnimation,val at:Float,val input:Float,val length:Float,val speed:Float) {
    fun local(t:Float)=input+(t-at).coerceIn(0f,length)*speed
}
internal fun SampledAnimation.cafeActiveAt(time:Float):Boolean = this !is CafeTrack || activeAt(time)
internal class CafeTrack(override val duration:Float,val segments:List<CafeSegment>,
                         private val gateToSegments:Boolean=true):SampledAnimation {
    init {require(segments.isNotEmpty()){"缺少咖啡厅动作片段"}}
    fun activeAt(time:Float):Boolean=!gateToSegments || segments.any {
        val end=it.at+it.length
        time+.000001f>=it.at && (time<end-.000001f || end>=duration-.00001f && time<=duration+.00001f)
    }
    val firstEntry get()=if(gateToSegments)segments.first().at else 0f

    /** Recast can inspect a seat that joins late; seek only within the current trim. */
    fun jumpWithin(current:Float,start:Float,end:Float):Float? {
        if(!current.isFinite() || !start.isFinite() || !end.isFinite())return null
        val from=max(0f,start)
        val to=min(duration,end)
        if(from>=to)return null
        val now=current.coerceIn(from,to)
        if(now<to && activeAt(now))return now
        if(!gateToSegments)return from
        fun firstVisible(at:Float)=segments.firstNotNullOfOrNull {s->
            val point=max(at,s.at)
            point.takeIf {it<min(to,s.at+s.length)}
        }
        return firstVisible(now) ?: firstVisible(from)
    }

    /** Include a brief entry missed by regular framing samples, without scanning every frame. */
    fun framingSample(start:Float,end:Float,current:List<Float>):Float? {
        if(!gateToSegments || start>=end || current.any(::activeAt))return null
        return segments.firstNotNullOfOrNull {s->
            val from=max(start,s.at)
            val to=min(end,s.at+s.length)
            if(to>from)from+(to-from)*.5f else null
        }
    }

    override val animatedNodes=segments.flatMapTo(mutableSetOf()){it.animation.animatedNodes}
    override fun mouthTile(seconds:Float):Int? {
        val t=seconds.coerceIn(0f,duration)
        val active=segments.lastOrNull {it.at<=t} ?: segments.first()
        return active.animation.mouthTile(active.local(t))
    }
    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val t=seconds.coerceIn(0f,duration)
        val i=segments.indexOfLast {it.at<=t}.coerceAtLeast(0)
        val now=segments[i]
        fun sample(s:CafeSegment)=s.animation.sample(nodes,s.local(t))
        val current=sample(now)
        val prior=segments.getOrNull(i-1) ?: return current
        val overlap=prior.at+prior.length-now.at
        if(overlap<=0f || t>=prior.at+prior.length)return current
        val alpha=(t-now.at)/overlap
        val before=sample(prior)
        return current.mapIndexed {j,p->
            fun mix(a:FloatArray,b:FloatArray)=FloatArray(a.size){a[it]+(b[it]-a[it])*alpha}
            val a=before[j];val qa=a.rotation;val qb=p.rotation
            val dot=qa.indices.sumOf {(qa[it]*qb[it]).toDouble()}.coerceIn(-1.0,1.0)
            val angle=acos(abs(dot))
            val q=if(angle<1e-5)qa else FloatArray(4){k->
                ((qa[k]*sin((1-alpha)*angle)+qb[k]*(if(dot<0)-1 else 1)*sin(alpha*angle))/sin(angle)).toFloat()
            }
            val wa=a.morphWeights;val wb=p.morphWeights
            LocalPose(mix(a.position,p.position),q,mix(a.scale,p.scale),if(wa!=null && wb!=null)mix(wa,wb) else wb ?: wa,
                if(alpha>=.5f)p.visible else a.visible)
        }
    }
}
/** Recast resolves the full performance before its caller replaces the stage. Its public
 * seat names remain stable while the physical student IDs select local motion tracks. */
internal fun StudioWeb.cafeRecast(entry:JSONObject,index:Int,lang:String,
                                  actors:Map<String,NativeActor> = emptyMap()):CafeScene {
    val rows=entry.cafeWindows()
    val physical=rows.party(rows[index]).keys.toList()
    require(actors.keys.all {it=="main" || physical.indices.any {i->it=="partner"+(i+1)}}){
        "搭档不属于当前互动动作"
    }
    val replacements=physical.mapIndexedNotNull {i,seat->actors["partner"+(i+1)]?.let {seat to it}}.toMap()
    return cafeOfficial(actors["main"],entry,index,lang,partnerActors=replacements)
}

internal fun StudioWeb.cafeOfficial(actor:NativeActor?,entry:JSONObject,index:Int,lang:String,
                                   partnerIds:Map<String,String> = emptyMap(),
                                   partnerActors:Map<String,NativeActor> = emptyMap()):CafeScene {
    val local=catalog
    val id=entry.getString("id")
    val motions=entry.getJSONArray("motions")
    val requested=motions.getJSONObject(index)
    val name=requested.getString("clip")
    val group=requested.getString("track")
    val role=requested.getString("role")
    val info="${local.region.label} · ${actor?.key ?: role} · 家具 $id · $name"
    actor?.requireCafeSource(local,"家具 $id · $name")
    val windows=entry.cafeWindows()
    val seats=windows.party(windows[index])
    CafeSeatState(partnerIds,partnerActors).requireFor(seats.keys,local,info)
    val (lib,root)=files.prefab(local,cafePrefabAddress(cafeKey(id)))
    val model=ActorReader(lib,cafe=true).load(id,rootObject=root)
    val timeline=lib.cafeTimeline(root,model,group)
    val cues=timeline.cues
    val occurrence=(0 until index).count {i->
        val item=motions.getJSONObject(i)
        item.getString("track")==group && item.getString("role")==role && item.getString("clip")==name
    }
    val main=cues.filter {it.group==group && it.role==role && it.clip.name.equals(name,true)}
        .sortedBy {it.start}.getOrNull(occurrence)
        ?: error("$info · 缺少角色轨道 $group / $role")
    // Untimed variants must not borrow a nearby variant's track (e.g. the cedar bath).
    val propTrack=if(requested.has("furnitureClip"))furnitureTrack(model,timeline,main) else null
    require(propTrack!=null || !requested.has("furnitureClip")){"$info · 缺少家具动画 ${requested.optString("furnitureClip")}"}
    val propClip=if(propTrack==null)"" else requested.getString("furnitureClip")
    val clips=if(propTrack==null)emptyMap() else mapOf(propClip to RigClip(propClip,{main.length}){propTrack})
    val origin="${local.region.name}/${local.version}"
    val nodes=model.nodes.toMutableList()
    nodes[0]=nodes[0].copy(position=FloatArray(3))
    val meshes=model.meshes.mapNotNull {it.cafeDrawable(id)}
    require(meshes.isNotEmpty()){"$info · 缺少可见家具网格"}
    val rig=NativeActor(id,nodes,meshes,clips,origin).also {it.localLayers=model.localLayers}
    val prop=SceneProp(rig,entry.getJSONObject("names").getString(lang),propClip).apply {mirror=id=="210366"}
    // A geometrically static stage can have a full independent FX timeline.
    val effects=lib.cafeExternalParticles(root,rig,timeline,main.window,propTrack)
    prop.installCafeParticles(effects,main.length)
    fun cast(target:NativeActor?,rows:List<CafeCue>):CafeCast {
        val first=rows.first()
        val sid=first.role.substringBefore('_')
        val row=requireNotNull(students.find {it.getString("id")==sid}){"$info · 缺少角色映射 $sid"}
        val key=localKey(row)
        val b=if(target!=null && target.origin==origin && target.key==key)target else loadLocalActor(key,motionOnly=target!=null)
        val segments=rows.map {cue->
            val from=max(main.start,cue.start)
            val to=min(main.end,cue.end)
            val animation=UnityAnimation(b,cue.clip)
            require(animation.animatedNodes.isNotEmpty()){"$info · 缺少动作骨架 $key / ${cue.clip.name}"}
            CafeSegment(animation,from-main.start,cue.local(from),to-from,cue.speed)
        }
        val track=CafeTrack(main.length,segments,gateToSegments=first.role!=main.role)
        val clip=first.clip.name
        var offset=first.offset
        if(id=="9302" && clip=="CH0180_my_seahouse_01_table_05_01")offset=offset.copy(x=offset.x+0.32f)
        val driver=b.withCafeMotion(id,clip,track)
        return CafeCast(target ?: b,driver,clip,track,offset)
    }
    // Display order comes from the bundled index, not the traversal order of the current
    // region's timeline. Resolve by role so swapping seats or choosing the same actor twice
    // never swaps a motion, a clip-in point or the original placement.
    val window=main.window
    val siblings=cues.filter {it.anchor==null && window.sharesStage(it.window)}
        .groupBy {it.role}
    val partners=seats.keys.map {seat->
        val parts=requireNotNull(siblings[seat]){"$info · 缺少搭档轨道 $group / $seat"}
        val target=partnerActors[seat] ?: partnerIds[seat]?.let {picked->
            val row=requireNotNull(wikiCatalog.find {it.getString("id")==picked}){"$info · 缺少搭档模型 $picked"}
            catalogActor(row)
        }
        cast(target,parts.sortedBy {it.start})
    }
    return CafeScene(cast(actor,listOf(main)),prop,partners,warnings=effects.warnings)
}
internal fun Furniture.cafeCustom(actor:NativeActor):CafeScene {
    val source=requireNotNull(student){"自定义家具包缺少学生动作"}
    val animation=source.cafeClip(clip)
    require(animation.duration.isFinite() && animation.duration>=0f && animation.animatedNodes.isNotEmpty()){
        "自定义家具包缺少学生动作"
    }
    return CafeScene(CafeCast(actor,source,clip,animation,place),SceneProp(prop.rig,prop.label,prop.clip),locked=locked)
}
