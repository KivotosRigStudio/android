package io.github.kivotos.studio

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

internal data class ClipChain(
    val clips:List<SampledAnimation>,
    val joint:Boolean=false,
    val enabled:Boolean=false,
    val startWindow:Float=0f
) : SampledAnimation {
    val hasFollowing get()=clips.size>1
    private val active=if(enabled)clips else clips.take(1)
    private val firstSpan=if(enabled && hasFollowing)maxOf(clips.first().duration,startWindow) else clips.first().duration
    override val animatedNodes=active.flatMapTo(mutableSetOf()) {it.animatedNodes}
    override val duration=active.drop(1).fold(firstSpan){total,clip->total+clip.duration}

    private inline fun <T> at(seconds:Float,run:(SampledAnimation,Float)->T):T {
        var local=seconds.coerceAtLeast(0f)
        for((i,clip) in active.withIndex()){
            val span=if(i==0)firstSpan else clip.duration
            if(local<span)return run(clip,minOf(local,clip.duration))
            local-=span
        }
        return active.last().let {run(it,it.duration)}
    }
    internal fun ordinarySegment(seconds:Float):UnityAnimation? =
        if(joint)null else at(seconds){clip,_->clip as? UnityAnimation}
    override fun sample(nodes:List<RigNode>,seconds:Float)=at(seconds){clip,t->clip.sample(nodes,t)}
    override fun mouthTile(seconds:Float)=at(seconds){clip,t->clip.mouthTile(t)}
}

private val clipSeparator=Regex("[\\s-]+")
internal fun cleanClip(value:String)=value.trim().lowercase().replace(clipSeparator,"_")
    .replace("fomation","formation").replace("callsigh","callsign")

internal fun NativeActor.matchingClip(requested:String):String? {
    val name=cleanClip(requested)
    val owned=cleanClip(key)+"_"+name
    return clips.keys.firstOrNull {cleanClip(it)==name}
        ?: clips.keys.firstOrNull {cleanClip(it)==owned}
        ?: clips.keys.singleOrNull {cleanClip(it).endsWith("_$name")}
}

internal fun NativeActor.initialClip():RigClip? =
    matchingClip("Cafe_Reaction")?.let(clips::get)
        ?: matchingClip("Normal_Idle")?.let(clips::get)
        ?: clips.values.firstOrNull {!it.name.contains("cutin",true)}

internal fun followingClips(name:String,available:Collection<String>,driver:String):List<String>{
    val raw=cleanClip(name)
    val start=Regex("(^|_)start(?=_|$)").find(raw)
    val candidates=when {
        start!=null -> listOf("ing","end").map {phase -> raw.replaceRange(start.range,start.groupValues[1]+phase)}
        raw.removePrefix(cleanClip(driver)+"_").replaceFirst(Regex("^(?:(?:[0-9]{2}|tank|sm[0-9]+)_)+"),"")=="formation_pickup" ->
            listOf(raw.removeSuffix("pickup")+"idle")
        else -> return emptyList()
    }
    return candidates.mapNotNull {key-> available.firstOrNull {cleanClip(it)==key}}
}

internal fun updateClipChains(slots:List<ActorSlot>,enabled:Boolean){
    val window=slots.mapNotNull {it.playback?.animation as? ClipChain}
        .filter {it.joint && it.hasFollowing}.maxOfOrNull {it.clips.first().duration} ?: 0f
    for(slot in slots){
        val playback=slot.playback ?: continue
        val chain=playback.animation as? ClipChain ?: continue
        val startWindow=if(enabled && chain.joint && chain.hasFollowing)window else 0f
        if(chain.enabled!=enabled || chain.startWindow!=startWindow){
            slot.playback=RigPlayback(playback.actor,playback.driver,chain.copy(enabled=enabled,startWindow=startWindow),playback.edits)
        }
    }
}

internal fun jointSlug(name:String)=Normalizer.normalize(name.replace(Regex("(?:\\.joint\\.br|\\.glb)$",RegexOption.IGNORE_CASE),""),Normalizer.Form.NFKC)
    .lowercase().replace(Regex("[^a-z0-9]+"),"-").trim('-')

/** Some releases keep the interaction outside the character package.
 * Only use same-server, exact actor-prefixed clips, never generic Victory. */
internal fun jointClipName(actor:String,request:String):String {
    val prefix=cleanClip(actor)+"_";val key=cleanClip(request)
    return if(key.startsWith(prefix))key else prefix+key
}
private fun StudioWeb.supplementJoint(rig:NativeActor,request:String):Pair<String,RigClip> {
    val names=jointClipName(rig.key,request)
    val path="/$names.anim"
    val source=unityDependencyIndex(files.playerCatalog(catalog.region),catalog.region,listOf(path))[path].orEmpty()
    val owner=source.firstOrNull()?.let {name->
        requireNotNull(catalog.byName[name]?.takeIf {it.available && it.region==catalog.region}){
            "${catalog.region.label} · ${rig.key} · $request · 缺少依赖包 $name"
        }
    }
    val hint=RecastTake(names,"joint",names,rig.key,rig.key,rig.key)
    val candidates=(listOfNotNull(owner)+localClipCandidates(catalog,hint)).distinctBy {it.path}
    for(bundle in candidates){
        if(Thread.currentThread().isInterrupted)throw kotlinx.coroutines.CancellationException("已取消加载")
        val clips=files.library(catalog,listOf(bundle)){source}.animationClips()
        val match=clips.keys.singleOrNull {cleanClip(it)==names} ?: continue
        val exact=clips.getValue(match)
        require(exact.open(rig).animatedNodes.isNotEmpty()){"${catalog.region.label} · ${rig.key} · $request · 本机动画缺少可用轨道"}
        return match to exact
    }
    val reason=if(source.isEmpty())"本服目录没有匹配的联合动作" else "本服动作包没有精确匹配的片段"
    error("${catalog.region.label} · ${rig.key} · 缺少联合片段 $request · $reason · $names")
}

// A locally resolved interaction is part of the authored driver, not a
// user-imported GLB. Treating it as an import disables joint synchronization
// when the user reselects Start and can lose the paired End after changing A.
internal fun NativeActor.withJointTakes(extra:Map<String,RigClip>):NativeActor {
    if(extra.isEmpty())return this
    require(origin.isNotBlank() && origin!="外部 GLB"){"联合补片缺少本服来源"}
    val names=clips.keys.mapTo(mutableSetOf(),::cleanClip)
    for((name,clip) in extra){
        val normalized=cleanClip(name)
        require(normalized==cleanClip(clip.name) && normalized.startsWith(cleanClip(key)+"_") &&
            names.add(normalized)){"联合补片与动作源不匹配 · $name"}
    }
    return NativeActor(key,nodes,meshes,clips+extra,origin).also {out->
        out.localLayers=localLayers
        out.detachedHalo=detachedHalo;out.linkedHaloSocket=linkedHaloSocket
        out.exDrawOrder=exDrawOrder
        out.exMaterials=exMaterials
        out.exFaces.clear();out.exFaces.putAll(exFaces)
        out.face=face;out.motionFace=motionFace
        out.loadModel=loadModel
    }
}

internal fun JSONObject.jointMembers():List<String> {
    val members=getJSONArray("members")
    return List(members.length()){i->jointSlug(members.getJSONObject(i).getString("model"))}
}

/** A missing first animation must not obscure another seat's absent model.
 * Query only the selected in-memory index. No clip is declared playable here. */
internal data class JointSeatIndex(val key:String,val status:LocalModelStatus)
internal fun GameCatalog?.jointSeatIndex(model:String,documentsOnly:Boolean,lookup:(String)->String):JointSeatIndex? {
    if(documentsOnly || this==null)return null
    val key=lookup(model)
    return JointSeatIndex(key,modelStatus(key))
}

/** A full local set is an independent path: no catalog, consent or fallback.
 * An animation-only document needs a model from a user-selected game source. */
internal fun readJointSlots(ctx:Context,web:StudioWeb,combo:JSONObject,overrides:Map<String,Uri>,
                            documentsOnly:Boolean=false):List<ActorSlot> {
    val rows=combo.getJSONArray("members")
    require(rows.length() in 1..4){"请选择联合成员"}
    if(documentsOnly){
        val gaps=combo.jointMembers().filterNot(overrides::containsKey)
        require(gaps.isEmpty()){"请选择每名成员的完整 GLB · "+gaps.joinToString(" / ")}
    }
    val slots=ArrayList<ActorSlot>()
    for(i in 0 until rows.length()) {
        val member=rows.getJSONObject(i)
        val file=member.getString("model")
        val name=file.removeSuffix(".glb")
        try {
            val local=overrides[jointSlug(file)]
            val fromFile=local?.let {document->
                require(document.isLocalDocumentResult()){"请选择本机文件"}
                val reader=openGlbDocument(ctx.cacheDir,joint=true){requireNotNull(ctx.contentResolver.openInputStream(document))}
                try {
                    reader.read(name,!documentsOnly).apply {origin="外部 GLB"}
                } catch(e:IllegalArgumentException) {
                    if(documentsOnly && e.message=="GLB 未包含角色网格")
                        throw IllegalArgumentException("仅动作文件需要本机游戏模型，或改选带模型的 GLB",e)
                    throw e
                }
            }
            val actor=if(documentsOnly)requireNotNull(fromFile) else web.wikiActor(file,false)
            val driver=fromFile ?: actor
            val extra=mutableMapOf<String,RigClip>()
            fun resolve(request:String):String {
                driver.matchingClip(request)?.let {return it}
                if(local!=null)error("外部 GLB · ${driver.key} · 缺少联合片段 $request")
                val (clipName,clip)=web.supplementJoint(driver,request)
                extra[clipName]=clip
                return clipName
            }
            val start=resolve(member.getString("start"))
            val end=member.getString("end").takeIf {it.isNotBlank()}?.let(::resolve).orEmpty()
            val source=driver.withJointTakes(extra)
            val target=if(actor===driver)source else actor
            val chain=ClipChain(listOf(start,end).filter {it.isNotBlank()}.distinct().map {source.clips.getValue(it).open(source)},joint=true,enabled=true)
            slots+=ActorSlot(Placement(x= -member.getDouble("x").toFloat(),z=member.getDouble("z").toFloat(),yaw= -member.getDouble("deg").toFloat(),flipX=member.optBoolean("flip"))).also { slot->
                if(combo.getString("id")=="toramaru" && i==1) {
                    slot.socket=slots.first() to "St_point"
                    slot.place=slot.place.copy(pitch=90f)
                }
                slot.actor=target;slot.driver=source;slot.clipName=start;slot.jointClips=start to end
                slot.jointIdentity=combo.getString("id")
                if(actor===driver){
                    val instrument=cafePresets.firstOrNull {it.donor==name && it.source==member.getString("start")}
                    if(instrument!=null)slot.jointInstruments=actor.presetMeshes(instrument)
                }
                // Imported tracks must bind actual bones. A native one-frame hold
                // may contain only authored constant channels, not animated nodes.
                require(chain.clips.all {it.duration.isFinite() && it.duration>0f &&
                    (local==null || it.animatedNodes.isNotEmpty())}){"本机动画缺少可用轨道"}
                slot.playback=RigPlayback(target,source,chain).also {it.pose(0f)}
            }
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(e:Exception){throw IllegalArgumentException("联合成员 ${i+1} · $name · ${e.localizedMessage}",e)}
    }
    updateClipChains(slots,true)
    return slots
}
