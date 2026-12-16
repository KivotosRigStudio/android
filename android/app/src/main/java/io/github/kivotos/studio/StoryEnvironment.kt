package io.github.kivotos.studio

import java.util.concurrent.CancellationException

// Only display preferences live in the shelf. An explicit on/off selection
// belongs to this scene (or this exact lineup), never to the next request.
internal fun RecastIndex.wantsStorySet(id:String,lineup:List<String>,current:RecastRequest?,next:Boolean):Boolean {
    val show=byShow[id] ?: if(id==RECAST_LINEUP){
        if(lineup.any {it !in byId})return false
        sharedSet(lineup.map {byId.getValue(it)})?.first
    }else sharedSet(listOfNotNull(byId[id]))?.first
    val eligible=show?.story==true && !show.supplemental
    return eligible && if(current?.id==id && current.lineup==lineup)current.includeBackground else next
}

internal inline fun <T> optionalStorySet(read:()->T):T?=try {read()}catch(e:Exception){
    if(e is CancellationException || e is InterruptedException || e is java.io.InterruptedIOException || e is SecurityException ||
        Thread.currentThread().isInterrupted)throw e
    null
}

internal enum class StorySetIssue(val label:String) {
    PARENT_NOT_FOUND("未找到本机剧情父场景"),
    UNBOUND_PARENT("本机剧情父场景未绑定所选时间轴"),
    AMBIGUOUS_PARENT("本机剧情父导演绑定不唯一"),
    NO_SCENERY_MESH("本机剧情场景没有可渲染的布景网格"),
    UNREADABLE_SCENERY("本机剧情布景依赖或渲染数据不可读"),
    ALTERNATE_CAMERA("备选剧情的原镜头不可用，保留当前演出"),
}

private class StorySetUnavailable(val issue:StorySetIssue):IllegalStateException(issue.label)

/** A failed optional set must not abort the played cast. Keep only a fixed
 * diagnostic label: no raw archive name, object fields, or exception data. */
internal fun <T:Any> readStorySet(read:()->T):Pair<T?,StorySetIssue?> {
    var reason=StorySetIssue.UNREADABLE_SCENERY
    val stage=optionalStorySet {
        try {read()} catch(e:StorySetUnavailable){reason=e.issue;throw e}
    }
    return stage to if(stage==null)reason else null
}

// Even if two timelines have the same basename, only identical serialized
// objects establish a relationship. Local time is inverted across the edit.
internal class StoryTimeLink(val source:StoryEdit,val target:StoryEdit) {
    fun sourceTime(t:Float):Float? {
        if(t<source.start || t>=source.end)return null
        val clock=source.offset+(t-source.start)*source.speed
        return (target.start+(clock-target.offset)/target.speed).coerceIn(target.start,Math.nextDown(target.end))
    }
}
private fun DirectorClip.edit()=StoryEdit(start,length,offset,speed)
internal class StoryStageTime(
    private val offset:Float=0f, private val scale:Float=1f,
    private val links:List<StoryTimeLink> = emptyList(),
    private val endExclusive:Float?=null,
    private val startBound:Float?=null,
) {
    fun source(t:Float):Float {
        for(i in links.indices.reversed())links[i].sourceTime(t)?.let {return it}
        val time=offset+t*scale
        val capped=endExclusive?.let {time.coerceAtMost(Math.nextDown(it))} ?: time
        return startBound?.let {capped.coerceAtLeast(it)} ?: capped
    }
}
private data class StoryDirector(val root:UnityObject,val director:UnityObject,val playable:UnityObject,
                                 val tracks:List<DirectorTrack>) {
    val controls=tracks.flatMap {it.clips}.filter {it.controlAsset!=null}
    val cameras=tracks.filter {it.kind=="镜头"}.flatMap {it.clips}.filter {it.animation!=null}
}
internal fun isNativeStory01a(name:String)=name.equals("ScCutScene_13000_01a",true)

// The retained playback uses this stamp only within the current local
// installation/library route. It never allows another physical owner.
internal data class StoryPlayableKey(val owner:String,val cab:String,val path:Long)
internal fun DirectorAsset.storyPlayableKey()=playable?.let {StoryPlayableKey(it.asset.sourceBundle,it.asset.name.lowercase(),it.id)}

internal class PreparedStory01a(val cut:DirectorAsset,
    val materialize:(String,Set<UnityObject>)->Pair<NativeActor,StoryEnvironment>)

private data class StoryParent(val director:StoryDirector,val parts:List<Pair<DirectorClip,StoryDirector>>,
                               val selected:DirectorClip,val selectedCut:DirectorAsset)
private data class StoryPointer(val cab:String,val path:Long)
private fun UnityObject.storyPointer()=StoryPointer(asset.name.lowercase(),id)
private data class StoryChildPointer(val owner:UnityAsset,val field:Map<String,Any>,val target:StoryPointer)

private data class StoryLayer(val first:Int,val end:Int,val parent:Int,val cue:StoryEdit?,
                              val gates:Map<Int,List<StoryEdit>>,val exposures:Map<Int,List<StoryEdit>>,
                              val localNodes:List<RigNode>,val curves:List<StoryCurve>)
private data class StoryRange(val start:Float,val end:Float) {
    init {check(start.isFinite() && end.isFinite() && start<end)}
    fun touches(clip:StoryEdit)=clip.start<end && clip.end>start
    fun follow(clip:StoryEdit):StoryRange {
        check(touches(clip))
        val lower=clip.offset+(maxOf(start,clip.start)-clip.start)*clip.speed
        val upper=clip.offset+(minOf(end,clip.end)-clip.start)*clip.speed
        // Cover rounding at nested clocks; never narrow the proof window.
        return StoryRange(Math.nextDown(lower),Math.nextUp(upper))
    }
}

private enum class StoryPrefab { RESOLVED, PREPLACED, UNRESOLVED }
private fun DirectorClip.storyPrefab():StoryPrefab {
    if(control!=null)return StoryPrefab.RESOLVED
    val ref=controlAsset?.fields()?.get("prefabGameObject") as? Map<*,*>
    return if(ref!=null && ref["m_FileID"]==0 && ref["m_PathID"]==0L)StoryPrefab.PREPLACED else StoryPrefab.UNRESOLVED
}

private data class StoryCurve(val clip:UnityAnimation,val edit:StoryEdit?,val offset:Float,val root:Int,
                              val origin:StoryRecordingOrigin?)

internal class StoryRecordingOrigin(private val translation:FloatArray,angles:FloatArray){
    private val rotation=eulerRotation(angles)
    fun apply(pose:LocalPose){
        val p=pose.position
        val delta=rotate(rotation,Point3(p[0],p[1],p[2]))
        pose.position=floatArrayOf(translation[0]+delta.x,translation[1]+delta.y,translation[2]+delta.z)
        pose.rotation=qmul(rotation,pose.rotation)
    }
}
private fun StoryEdit.time(t:Float)=if(t>=start && t<end)offset+(t-start)*speed else null

/** Activation is inherited; a MeshRenderer switch belongs to one node.
 * Null means this channel was not authored in any currently sampled lane. */
internal class StorySwitches(size:Int) {
    val active=arrayOfNulls<Boolean>(size)
    val enabled=arrayOfNulls<Boolean>(size)
    private val hierarchy=BooleanArray(size)
    fun draw(i:Int,node:RigNode,cue:Boolean?,exposure:Boolean?,finite:Boolean):Boolean {
        val own=if(cue==null && exposure==null)active[i] ?: node.activeSelf
            else cue!=false && exposure!=false && active[i]!=false
        hierarchy[i]=finite && own && (node.parent<0 || hierarchy[node.parent])
        return hierarchy[i] && (enabled[i] ?: node.rendererEnabled)
    }
}

/** Retain poses and timing only, never UnityLibrary, Shizuku or an Activity.
 * Parent nodes precede children. A sampled transform chain also preserves
 * non-uniform scales (no lossy decomposition of world matrices). */
internal class StoryEnvironment private constructor(
    private val length:Float,
    private val stageTime:StoryStageTime,
    private val layers:List<StoryLayer>,
    val sky:FloatArray,
    private val clock:StoryClock?=null,
):SampledAnimation {
    // A short solo's own motion owns its playhead. Do not extend it to the
    // duration of the whole scene just because its scenery is visible.
    override val duration=if(clock==null)length else 0f
    fun forTake(timing:StoryClock)=StoryEnvironment(length,stageTime,layers,sky,timing)
    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val t=stageTime.source((clock?.source(seconds) ?: seconds).coerceIn(0f,Math.nextDown(length)))
        val poses=nodes.map {LocalPose(it.position,it.rotation,it.scale,visible=false)}
        val times=FloatArray(layers.size){Float.NaN}
        val switches=StorySwitches(nodes.size)
        for((index,layer) in layers.withIndex()){
            val global=if(layer.parent<0)t else times[layer.parent]
            if(!global.isFinite())continue
            val local=if(layer.cue==null)global else layer.cue.time(global) ?: continue
            times[index]=local
            val range=layer.first until layer.end
            val source=layer.localNodes
            var sampled:List<LocalPose>?=null
            for(curve in layer.curves){
                val at=if(curve.edit==null)local+curve.offset else curve.edit.time(local) ?: continue
                sampled=curve.clip.sampleOver(source,at,sampled)
                curve.clip.sampleStorySwitches(at,layer.first,switches)
                curve.origin?.apply(sampled[curve.root])
            }
            for(i in range){
                val n=nodes[i]
                val p=poses[i]
                val anim=sampled?.get(i-layer.first)
                if(anim!=null){p.position=anim.position;p.rotation=anim.rotation;p.scale=anim.scale}
                val gate=layer.gates[i]?.any {it.time(local)!=null}
                val exposure=layer.exposures[i]?.any {it.time(local)!=null}
                p.visible=switches.draw(i,n,gate,exposure,
                    p.position.all(Float::isFinite) && p.scale.all(Float::isFinite) && p.rotation.all(Float::isFinite))
            }
        }
        return poses
    }

    companion object {
        fun load(lib:UnityLibrary,show:RecastShow,cut:DirectorAsset,prefabs:List<Pair<String,UnityObject>>,
                 origin:String,actorClips:Set<UnityObject>,ownerAssets:()->List<UnityAsset> = {emptyList()}):Pair<NativeActor,StoryEnvironment> {
            val builder=StoryBuilder(lib,cut,actorClips)
            val root=builder.choose(show,prefabs,ownerAssets)
            // The street set is a sibling prefab, not a child of the shot director.
            if(show.name.equals("Timeline_Rakshir_Part1_OP",true)){
                val street=prefabs.filter {it.first.equals("sb_01_hyakkiyakomoviestreet_p01_d_1",true)}
                    .map {it.second}.distinct().singleOrNull()
                if(street!=null)builder.visit(street,null,-1,-1,null)
            }
            return finish(show,origin,builder,root)
        }

        // Only pre-decoded matching addresses from the very same local
        // library are admitted. A locator record by itself is not a source.
        fun prepare01a(lib:UnityLibrary,show:RecastShow,cuts:List<DirectorAsset>,
                       prefabs:List<Pair<String,UnityObject>>,ownerAssets:()->List<UnityAsset>):PreparedStory01a {
            check(isNativeStory01a(show.name) && cuts.isNotEmpty())
            val builder=StoryBuilder(lib,cuts.first(),emptySet())
            val root=builder.choose(show,prefabs,ownerAssets,cuts)
            return PreparedStory01a(builder.cut){origin,actors->
                builder.actorMotions=actors
                finish(show,origin,builder,root)
            }
        }

        private fun finish(show:RecastShow,origin:String,builder:StoryBuilder,root:StoryDirector):Pair<NativeActor,StoryEnvironment> {
            builder.visit(root.root,root,-1,-1,null)
            if(builder.meshes.isEmpty())throw StorySetUnavailable(StorySetIssue.NO_SCENERY_MESH)
            val model=NativeActor(show.name,builder.nodes,builder.meshes,emptyMap(),origin)
            val colors=when{
                show.name.contains("Rakshir",true)->intArrayOf(0x4192ce,0xffe8ca,0x876875)
                "90002000" in show.name->intArrayOf(0x705a81,0xffc581,0x7f4a43)
                "52000_03" in show.name->intArrayOf(0x100f27,0x50314e,0x211326)
                "52000" in show.name->intArrayOf(0x7465af,0xffb77e,0x854951)
                else->intArrayOf(0x151c4c,0x747cc8,0x30274b)
            }
            val sky=FloatArray(9){i->
                val channel=colors[i/3] ushr (16-i%3*8) and 255
                Math.pow(channel/255.0,2.2).toFloat()
            }
            return model to StoryEnvironment(builder.cut.duration,builder.time,builder.layers,sky)
        }
    }
}

// Names can exclude actor/effect branches, but cannot authorize a set.
// Positive proof always comes from the local Director, resolved CAB + PPtr,
// and (for a split take) its editor-authored child control/camera links.
private val storyPerformer=Regex("""^(?:ScCutScene_(?:CH\d|NP\d|Hina|EN\d)|EN0012NPC|CH\d+_Cutin_Mesh|Bip001|HaloRoot|.*(?:_Cam(?:era)?|_Halo|_Body|_Weapon|_Outline)$|Camera\d|Haunted_Cutin|FX_Mirror|DOF_|PPV_)""",RegexOption.IGNORE_CASE)
private val storyFx=Regex("""^FX_(?:ScCutScene|Rakshir).*?_(?:Extra|train|BGPorp_01|BG_Ani|BG\w*?_(?:Destroy_)?Prop_\d+|BGProp_\d+|BG03(?:_Aura_Start)?|BG_?\d+(?:_\d+)?|BG_Mesh_\d+|Sky(?:box)?(?:_\d+)?|BG_Back_\d+|BG10_Controlstation_01|BG_Prop|BG_Light_\d+|B01_(?:Small)?Screen_0[123])$""",RegexOption.IGNORE_CASE)
private val parentChapter=Regex("""^(ScCutScene_13000_0[123])([ab]?)$""",RegexOption.IGNORE_CASE)
internal val originalCut=Regex("""_(?:Original|Orginal)$""",RegexOption.IGNORE_CASE)
internal const val STORY_OWNER_EXPANDED=48*1024*1024

/** The bundle of an exact prefab key is its first Addressables dependency.
 * Do not treat other entries in a dependency bucket as possible scene
 * owners, even when their bundle name looks like this chapter. */
internal fun storyPrefabOwners(catalog:GameCatalog,initial:List<GameBundle>,name:String,
                               routes:Map<String,List<String>>):List<GameBundle> {
    val chapter=storyChapter(name) ?: return emptyList()
    val stems=linkedSetOf(chapter,name.lowercase())
    parentChapter.matchEntire(name.replace(originalCut,""))?.let {
        val parent=it.groupValues[1].lowercase()
        stems.addAll(listOf(parent+"a",parent+"b"))
    }
    val keys=stems.mapTo(hashSetOf()){"/$it.prefab"}
    val initialNames=initial.mapTo(hashSetOf()){it.name}
    val names=routes.entries.asSequence().filter {it.key.lowercase() in keys}.mapNotNull {it.value.firstOrNull()}
        .filter {it.endsWith(".bundle",true) && it !in initialNames}.toSet()
    if(names.isEmpty())return emptyList()
    val groups=catalog.bundles.asSequence().filter {it.name in names}.groupBy {it.name}
    val owners=names.mapNotNull {groups[it]?.singleOrNull()?.takeIf {b->b.available && b.region==catalog.region}}
    // An exotic pack with large or numerous alternate owners should be
    // reported as unverified rather than unpacked beside an active scene.
    require(owners.size<=4 && owners.all {it.size in 1L..(24L*1024*1024)} && owners.sumOf {it.size}<=64L*1024*1024)
    return owners
}

private fun UnityObject.goName()=fields().getValue("m_Name") as String

internal fun UnityLibrary.storyDirector(go:UnityObject):Pair<UnityObject,UnityObject>? {
    val component=go.fields()["m_Component"].rows().mapNotNull {resolve(go.asset,it["component"].fields())}
        .singleOrNull {it.classId==320} ?: return null
    val owner=component.fields()["m_GameObject"]
    if(owner!=null)require(resolve(component.asset,owner.fields())===go)
    val playable=component.fields()["m_PlayableAsset"]?.fields()?.let {resolve(component.asset,it)}
        ?.takeIf {it.classId==114} ?: return null
    return component to playable
}

private class StoryBuilder(private val lib:UnityLibrary,var cut:DirectorAsset,
                           var actorMotions:Set<UnityObject>) {
    val nodes=mutableListOf<RigNode>()
    val meshes=mutableListOf<RigMesh>()
    val layers=mutableListOf<StoryLayer>()
    var time=StoryStageTime()
    private var stageWindow:StoryRange?=null
    private val reader=ActorReader(lib)
    private val ancestry=mutableSetOf<UnityObject>()
    private val cache=mutableMapOf<UnityObject,StoryDirector>()
    private val children=mutableSetOf<UnityObject>()
    private fun components(go:UnityObject)=go.fields()["m_Component"].rows().mapNotNull {lib.resolve(go.asset,it["component"].fields())}
    private fun director(go:UnityObject):StoryDirector? {
        if(go in cache)return cache[go]
        val (component,tl)=lib.storyDirector(go) ?: return null
        val tracks=tl.fields()["m_Tracks"].rows().mapNotNull {ref->
            lib.readDirectorTrack(requireNotNull(lib.resolve(tl.asset,ref)))
        }.flatMap {it.flatten()}
        return StoryDirector(go,component,tl,tracks).also {cache[go]=it}
    }

    fun choose(show:RecastShow,prefabs:List<Pair<String,UnityObject>>,ownerAssets:()->List<UnityAsset>,
               candidates:List<DirectorAsset> = listOf(cut)):StoryDirector {
        check(candidates.isNotEmpty() && candidates.all {it.playable!=null && it.name.equals(show.name,true)})
        val chapter=requireNotNull(storyChapter(show.name))
        val listed=prefabs.map {it.second}.distinct().filter {storyChapter(it.goName())==chapter}
        fun internalRoots(scope:Collection<UnityAsset>,externalOwner:Boolean=false):List<UnityObject> {
            val byName=if(externalOwner)scope.associateBy {it.name.lowercase()} else emptyMap()
            return scope.asSequence().flatMap {it.objects.values.asSequence()}.filter {it.classId==4}.mapNotNull {tr->
                val f=tr.fields()
                if(f["m_Father"].fields()["m_PathID"]!=0L)return@mapNotNull null
                val ref=f["m_GameObject"].fields()
                // Enumeration must not follow arbitrary links out of a
                // newly opened owner. Only proven Director links below use
                // the ordinary lazy dependency resolver.
                val go=if(!externalOwner)lib.resolve(tr.asset,ref) else {
                    val index=ref.i("m_FileID")
                    val cab=if(index==0)tr.asset else tr.asset.externals.getOrNull(index-1)?.lowercase()?.let(byName::get)
                    cab?.objects?.get(ref["m_PathID"] as Long)
                }
                go?.takeIf {it.classId==1 && storyChapter(it.goName())==chapter}
            }.distinct().toList()
        }
        val short=show.name.replace(originalCut,"")
        val split=parentChapter.matchEntire(short)
        // An alternate edit can share the exact camera and actor clips at different times.
        fun sameShots(d:StoryDirector)=cut.cameraClips.isNotEmpty() &&
            cut.cameraClips.all {shot->shot.animation!=null && d.cameras.count {it.animation===shot.animation}==1} &&
            d.tracks.any {lane->lane.clips.any {it.animation in actorMotions}}
        if(split==null){
            val matched=uniqueStoryBinding(sequenceOf({listed},{internalRoots(lib.assets.values)},
                {internalRoots(ownerAssets(),externalOwner=true)})) {go->
                director(go)?.takeIf {it.playable===cut.playable || show.name!=short && sameShots(it)}
            }
            if(matched.playable!==cut.playable){
                time=StoryStageTime(links=cut.cameraClips.map {shot->
                    val linked=matched.cameras.single {it.animation===shot.animation}
                    StoryTimeLink(shot.edit(),linked.edit())
                })
            }
            return matched
        }
        val parent=split.groupValues[1]
        val original=split.groupValues[2].isEmpty() && show.name!=short
        fun named(roots:List<UnityObject>)=roots.filter {it.goName().equals(parent,true)}
        // Listed aliases and internal prefab roots are the same authority
        // tier: they are already parsed local archives. Do not let a named
        // decoy suppress the real parent or accept two genuine parents.
        val (d,parts,selected,selectedCut)=uniqueStoryBinding(sequenceOf(
            {named(listed+internalRoots(lib.assets.values,externalOwner=true))},
            {named(internalRoots(ownerAssets(),externalOwner=true))}
        )) {go->
            val parentDirector=director(go) ?: return@uniqueStoryBinding null
            if(isNativeStory01a(show.name))return@uniqueStoryBinding prove01a(parentDirector,short,candidates)
            val controls=parentDirector.controls.mapNotNull {cue->
                val child=cue.control ?: return@mapNotNull null
                val match=parentChapter.matchEntire(child.goName()) ?: return@mapNotNull null
                if(!match.groupValues[1].equals(parent,true) || match.groupValues[2].isEmpty())return@mapNotNull null
                cue.edit()
                cue to requireNotNull(director(child))
            }.sortedBy {it.first.start}
            if(controls.isEmpty())return@uniqueStoryBinding null
            val segment=if(original){
                val references=controls.flatMap {(_,child)->child.tracks.flatMap {it.clips}.mapNotNull {it.animation}}.toSet()
                if(cut.cameraClips.none {it.animation in references} && actorMotions.none {it in references})
                    return@uniqueStoryBinding null
                controls.first().first
            }else {
                val direct=controls.singleOrNull {(clip,child)->
                    child.playable===cut.playable && clip.control?.goName().equals(short,true)
                }
                // The platform also has a re-recorded first camera. Its actor clips and
                // remaining camera belong to the longer carriage Director.
                val platform=if(short.endsWith("_03b",true))controls.singleOrNull {(_,child)->
                    val refs=child.tracks.flatMap {it.clips}.mapNotNull {it.animation}.toSet()
                    actorMotions.isNotEmpty() && refs.containsAll(actorMotions) && cut.cameraClips.any {it.animation in refs}
                }else null
                (direct ?: platform)?.first ?: return@uniqueStoryBinding null
            }
            StoryParent(parentDirector,controls,segment,cut)
        }
        cut=selectedCut
        val maps=mutableListOf<StoryTimeLink>()
        if(parent.endsWith("_03") && !short.endsWith("a",true)) {
            // The long train edit and the platform cut have different edits.
            // Match the actual camera clip objects, never labels or indexes.
            val (carriage,child)=parts.first()
            val motions=if(short.endsWith("_03b",true))cut.actorClips.filter {it.animation in actorMotions} else emptyList()
            val targets=child.tracks.flatMap {it.clips}
            for(shot in motions+cut.cameraClips.sortedBy {it.start}){
                val animation=shot.animation ?: continue
                val other=targets.singleOrNull {it.animation===animation} ?: continue
                val placed=other.within(carriage) ?: continue
                maps+=StoryTimeLink(shot.edit(),placed.edit())
            }
        }
        stageWindow=if(isNativeStory01a(show.name))parentStorySpan(selected,cut.duration) else null
        time=StoryStageTime(selected.start-selected.offset/selected.speed,1f/selected.speed,maps,stageWindow?.end,stageWindow?.start)
        children.addAll(parts.map {it.second.root})
        return d
    }

    private fun pointer(go:UnityObject):StoryChildPointer? {
        val director=components(go).singleOrNull {it.classId==320} ?: return null
        val fields=director.fields()
        if(lib.resolve(director.asset,fields["m_GameObject"].fields())!==go)return null
        val ref=fields["m_PlayableAsset"].fields()
        val path=ref["m_PathID"] as Long
        val file=ref.i("m_FileID")
        if(path==0L || file<0)return null
        val cab=if(file==0)director.asset.name else director.asset.externals.getOrNull(file-1) ?: return null
        return StoryChildPointer(director.asset,ref,StoryPointer(cab.lowercase(),path))
    }

    private fun parentStorySpan(cue:DirectorClip,length:Float):StoryRange {
        cue.edit()
        val start=cue.start-cue.offset/cue.speed
        val end=start+length*(1f/cue.speed)
        // Standalone playback can extend before/after this Control clip.
        // Only hold a frame that the selected edit actually authorizes.
        return StoryRange(maxOf(start,cue.start),minOf(end,cue.start+cue.length))
    }

    private fun prove01a(d:StoryDirector,name:String,candidates:List<DirectorAsset>):StoryParent? {
        val siblings=d.controls.mapNotNull {cue->
            val child=cue.control ?: return@mapNotNull null
            val n=child.goName()
            if(!n.equals(name,true) && !n.equals("ScCutScene_13000_01b",true))null else Triple(cue,child,n)
        }
        val possible=siblings.mapNotNull { (cue,child,n)->
            if(!n.equals(name,true))return@mapNotNull null
            val ptr=optionalStorySet {pointer(child)} ?: return@mapNotNull null
            val candidate=candidates.singleOrNull {it.playable?.storyPointer()==ptr.target} ?: return@mapNotNull null
            if(lib.resolve(ptr.owner,ptr.field)!==candidate.playable)return@mapNotNull null
            Triple(cue,child,candidate)
        }
        if(possible.size>1)throw StorySetUnavailable(StorySetIssue.AMBIGUOUS_PARENT)
        val (selected,primary,verified)=possible.singleOrNull() ?: return null
        val window=parentStorySpan(selected,verified.duration)
        if(d.controls.any {it.storyPrefab()==StoryPrefab.UNRESOLVED && window.touches(it.edit())})
            throw StorySetUnavailable(StorySetIssue.UNREADABLE_SCENERY)
        val exact=requireNotNull(verified.playable).storyPointer()
        val parts=mutableListOf(selected to requireNotNull(director(primary)))
        // Ignore a known different sibling only if its half-open authored
        // window falls outside this cut. Unknown or identical identities
        // can be a duplicate authoring reference and must not be guessed.
        for((cue,child,_) in siblings)if(cue!==selected){
            val ptr=optionalStorySet {pointer(child)}
            if(ptr==null || ptr.target==exact)throw StorySetUnavailable(StorySetIssue.AMBIGUOUS_PARENT)
            val span=cue.edit()
            if(window.touches(span)){
                parts+=cue to (director(child) ?: throw StorySetUnavailable(StorySetIssue.UNREADABLE_SCENERY))
            }
        }
        return StoryParent(d,parts,selected,verified)
    }

    private fun <T:Any> uniqueStoryBinding(tiers:Sequence<()->List<UnityObject>>,proof:(UnityObject)->T?):T {
        var seen=false
        for(load in tiers){
            val roots=load().distinct() // several container aliases may share the same object
            seen=seen || roots.isNotEmpty()
            var verified:T?=null
            for(root in roots){
                val admitted=try {proof(root)} catch(e:StorySetUnavailable){throw e}
                catch(e:Exception){optionalStorySet {throw e}} ?: continue
                if(verified!=null)throw StorySetUnavailable(StorySetIssue.AMBIGUOUS_PARENT)
                verified=admitted
            }
            if(verified!=null)return verified // extra archives remain unopened
        }
        throw StorySetUnavailable(if(seen)StorySetIssue.UNBOUND_PARENT else StorySetIssue.PARENT_NOT_FOUND)
    }

    private fun boundTarget(d:StoryDirector,clip:DirectorClip):UnityObject? {
        val owner=requireNotNull(clip.controlAsset)
        val source=owner.fields().getValue("sourceGameObject").fields()
        val name=source["exposedName"]
        val named=name!=null && name!=0 && name!=0L && name!="" && name!="0"
        val table=d.director.fields()["m_ExposedReferences"]?.fields()?.get("m_References")?.rows().orEmpty()
        val entries=if(named)table.filter {it["first"]==name} else emptyList()
        require(entries.size<=1)
        val row=entries.singleOrNull()
        val (asset,ref)=if(row!=null)d.director.asset to row["second"].fields()
            else owner.asset to source["defaultValue"].fields()
        if(ref["m_PathID"]==0L && ref["m_FileID"]==0)return null
        return requireNotNull(lib.resolve(asset,ref)?.takeIf {it.classId==1})
    }

    fun visit(root:UnityObject,d:StoryDirector?,owner:Int,parent:Int,edit:StoryEdit?,
              window:StoryRange?=stageWindow) {
        check(ancestry.size<6 && ancestry.add(root) && layers.size<96)
        val first=nodes.size
        val ids=linkedMapOf<UnityObject,Int>()
        val gates=mutableMapOf<Int,MutableList<StoryEdit>>()
        val exposures=mutableMapOf<Int,MutableList<StoryEdit>>()
        val curves=mutableListOf<StoryCurve>()
        val bindings=d?.director?.fields()?.get("m_SceneBindings")?.rows().orEmpty()
        val tracks=d?.tracks.orEmpty().associateBy {it.sourceCab to it.pathId}
        val bound=bindings.mapNotNull {b->
            val a=requireNotNull(d).director.asset
            val track=lib.resolve(a,b["key"].fields()) ?: return@mapNotNull null
            val target=lib.resolve(a,b["value"].fields()) ?: return@mapNotNull null
            val lane=tracks[track.asset.name to track.id] ?: return@mapNotNull null
            val go=when(target.classId){
                1->target.takeIf {lane.activation}
                95->lib.resolve(target.asset,target.fields()["m_GameObject"].fields())
                else->null
            } ?: return@mapNotNull null
            Triple(lane,go,track)
        }
        val actorRoots=bound.filter {(track,_)->track.clips.any {it.animation in actorMotions}}.map {it.second}.toSet()
        val mounted=d?.controls.orEmpty().mapNotNull {cue->
            when(cue.storyPrefab()){
                StoryPrefab.UNRESOLVED->{
                    if(window!=null && window.touches(cue.edit()))throw StorySetUnavailable(StorySetIssue.UNREADABLE_SCENERY)
                    return@mapNotNull null
                }
                StoryPrefab.RESOLVED->{
                    val go=requireNotNull(cue.control)
                    if(go !in children && !storyFx.matches(go.goName()))return@mapNotNull null
                    if(window!=null && !window.touches(cue.edit()))return@mapNotNull null
                }
                // Keep inactive intervals as explicit gates as well. Removing
                // their record would turn a hidden preplaced object back on.
                StoryPrefab.PREPLACED->Unit
            }
            cue to boundTarget(requireNotNull(d),cue)
        }
        // A stage socket may sit under a camera or actor. Retain the exact
        // local transforms needed by the socket, never its owner's meshes.
        val required=mutableSetOf<UnityObject>()
        for((cue,anchor) in mounted){
            if(cue.control==null || anchor==null)continue
            var go:UnityObject=anchor
            val branch=mutableSetOf<UnityObject>()
            while(go!==root){
                check(branch.size<96 && branch.add(go))
                val transform=components(go).single {it.classId==4}
                val parentTr=requireNotNull(lib.resolve(transform.asset,transform.fields()["m_Father"].fields()))
                go=requireNotNull(lib.resolve(parentTr.asset,parentTr.fields()["m_GameObject"].fields()))
            }
            required.addAll(branch)
        }
        fun walk(go:UnityObject,above:Int,depth:Int,draw:Boolean){
            if(Thread.currentThread().isInterrupted)throw CancellationException("已取消加载")
            require(depth<96 && nodes.size<16000 && go.classId==1)
            val g=go.fields()
            val name=g["m_Name"] as String
            val parts=components(go)
            val drawable=draw && go !in actorRoots && (go===root || !storyPerformer.containsMatchIn(name)) &&
                parts.none {it.classId==137 || it.classId==20}
            if(!drawable && go !in required && go!==root)return
            val transform=parts.single {it.classId==4}
            val tr=transform.fields()
            require(lib.resolve(transform.asset,tr["m_GameObject"].fields())===go)
            if(depth==0)require(tr["m_Father"].fields()["m_PathID"]==0L)
            val index=nodes.size
            check(ids.put(go,index)==null)
            val renderer=if(drawable)parts.singleOrNull {it.classId==23} else null
            val enabled=renderer?.fields()?.get("m_Enabled")
            val active=g["m_IsActive"]
            val on=go===root || (active!=false && active!=0)
            val path=if(above<0)name else nodes[above].path+"/"+name
            nodes+=RigNode(name,above,path,tr.vector("m_LocalPosition","xyz"),tr.vector("m_LocalRotation","xyzw"),
                tr.vector("m_LocalScale","xyz"),on,activeSelf=on,rendererEnabled=enabled!=false && enabled!=0)
            if(renderer!=null && (d!=null || nodes[index].rendererEnabled) &&
                (renderer.fields()["m_CastShadows"] as? Number)?.toInt()!=3){
                val filter=parts.singleOrNull {it.classId==33}
                if(filter!=null)reader.storyMesh(index,renderer,filter)?.let {meshes+=it}
            }
            for(p in tr["m_Children"].rows()){
                val child=requireNotNull(lib.resolve(transform.asset,p))
                val data=child.fields()
                require(child.classId==4 && lib.resolve(child.asset,data["m_Father"].fields())===transform)
                walk(requireNotNull(lib.resolve(child.asset,data["m_GameObject"].fields())),index,depth+1,drawable)
            }
        }
        walk(root,parent,0,true)
        check(required.all {it in ids})
        check(first<nodes.size)
        val local=nodes.subList(first,nodes.size).mapIndexed {i,n->n.copy(parent=if(i==0)-1 else n.parent-first)}
        val skeleton by lazy { NativeActor("scene",local,emptyList(),emptyMap()) }
        for((lane,go,track) in bound){
            val node=ids[go] ?: continue
            if(lane.activation){
                gates.getOrPut(node){mutableListOf()}.addAll(lane.clips.map {it.edit()})
                continue
            }
            val mapping=skeleton.pathMap(node-first)
            // Only a locally resolved Animator can affect this subtree. Never
            // animate a whole environment using an actor's bare clip name.
            for(clip in lane.clips){
                val obj=clip.animation ?: continue
                val anim=UnityAnimation(skeleton,obj,mapping)
                if(!anim.hasPoseChannels)continue
                check(clip.blendIn==0f && clip.blendOut==0f)
                val origin=if(!clip.noOffset){
                    check(lane.simpleRecording)
                    val part=track.fields()["m_Clips"].rows().single {it.f("m_Start")==clip.start}
                    val options=requireNotNull(lib.resolve(track.asset,part["m_Asset"].fields())).fields()
                    check(options["m_RemoveStartOffset"].directorFlag()==false)
                    StoryRecordingOrigin(options.vector("m_Position","xyz"),options.vector("m_EulerAngles","xyz"))
                }else if(lane.simpleRecording)null else {
                    val fields=track.fields()
                    check(lane.recordingCab!=null && fields.i("m_TrackOffset")==0 &&
                        fields.vector("m_Position","xyz").all {it==0f} && fields.vector("m_EulerAngles","xyz").all {it==0f})
                    StoryRecordingOrigin(fields.vector("m_InfiniteClipOffsetPosition","xyz"),
                        fields.vector("m_InfiniteClipOffsetEulerAngles","xyz"))
                }
                curves+=StoryCurve(anim,if(lane.recordingCab==null)clip.edit() else null,clip.offset,node-first,origin)
            }
        }
        val layer=layers.size
        layers+=StoryLayer(first,nodes.size,owner,edit,gates,exposures,local,curves)
        for((cue,socket) in mounted){
            val go=cue.control
            if(go==null){
                val target=ids[socket] ?: continue
                exposures.getOrPut(target){mutableListOf()}.add(cue.edit())
            }else{
                val anchor=if(socket==null)parent else ids.getValue(socket)
                val local=cue.edit()
                visit(go,director(go),layer,anchor,local,window?.follow(local))
            }
        }
        ancestry.remove(root)
    }
}

// These are local serialized shader slot names, not texture files.
internal val storyTextureSlots=listOf("_MainTex","_BaseMap","_Texture","_Tex_Main","_Main_TexRGBA","_BaseColorMap")
internal fun storyAlphaBlend(keywords:List<*>?,floats:List<Map<String,Any>>):Boolean {
    if(keywords?.any { it=="_SURFACE_TYPE_TRANSPARENT" || it=="_ENV_ALPHA_MODE" }==true)return true
    return floats.any {it["first"]=="_DstBlend" && it.f("second")!=0f} &&
        !floats.any {it["first"]=="_ZWrite" && it.f("second")!=0f}
}

internal fun List<StageMember>.withoutStorySet()=filterNot {it.playback.animation is StoryEnvironment}
