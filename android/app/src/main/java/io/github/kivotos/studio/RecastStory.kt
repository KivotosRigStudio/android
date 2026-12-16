package io.github.kivotos.studio


/** Bind only a named, installed PlayableAsset; the UI list is deliberately
 * insufficient to reconstruct a missing game timeline. */
internal class LocalStory(
    val lanes:Map<String,List<Pair<DirectorClip,RecastTake>>>,
    val duration:Float,val cameras:Map<DirectorClip,LocalCamera>,val notes:List<String>,
    val background:SceneProp?,val storyPlayable:StoryPlayableKey?,private val lib:UnityLibrary,private val roots:Map<String,UnityObject>,
) {
    fun hasRig(key:String)=key in roots
    fun rig(key:String,identity:String,skeletonOnly:Boolean=true)=
        ActorReader(lib).load(key,skeletonOnly=skeletonOnly,rootObject=roots.getValue(key)).apply {origin=identity}
}

internal fun storyChapter(name:String):String? {
    val key=name.lowercase()
    if(key.contains("rakshir"))return "rakshir"
    return Regex("""sccutscene_\d+_\d+""").find(key)?.value
}

/** Chapter fallback is limited to source lookup. All eventual objects must
 * match either the exact timeline name or a role present in that timeline. */
internal fun storySources(catalog:GameCatalog,show:RecastShow,deps:List<String>):Pair<List<GameBundle>,List<String>> {
    val chapter=storyChapter(show.name)
    val same=catalog.bundles.filter {b->b.available && b.region==catalog.region &&
        chapter!=null && chapter in b.name.lowercase()}
    fun source(name:String)=catalog.byName[name]?.takeIf {it.available && it.region==catalog.region}
    val owner=deps.firstOrNull()?.let {name->
        requireNotNull(source(name)){"${catalog.region.label} · ${show.name} · 缺少依赖包 $name"}
    }
    val timelines=if(owner!=null)listOf(owner) else same.filter {it.name.contains("timeline",true) || it.name.contains("playable",true)}
    require(timelines.isNotEmpty()){"${catalog.region.label} · 未找到本机剧情场景 · ${show.name}"}
    // Keep textures, actor clips and meshes lazy. Opening every bundle in
    // the chapter would exceed the app heap before the first frame on 32-bit.
    val prefab=(same+deps.mapNotNull(::source)).filter {
        it.name.contains("-prefabs-",true) && (chapter!=null && chapter in it.name.lowercase())
    }
    // Some chapter bundles contain the animator but reference the cast's own mesh CABs.
    val extras=show.seats.flatMap {seat->
        listOf(seat.role,seat.original,seat.role+"_cutin")
    }.distinct().flatMap {catalog.actors[it].orEmpty()}.filter {it.available && it.region==catalog.region}
    // The city uses the NPC cut's building and the obelisk's ground mesh.
    val city=if(chapter=="sccutscene_90002000_01")catalog.bundles.filter {
        it.available && it.region==catalog.region && ("-scenes-skillcut-npc0001-_mxdependency-meshes-" in it.name ||
            "-npcs-en0008_obelisk-_mxdependency-meshes-" in it.name)
    } else emptyList()
    return (timelines+prefab).distinctBy {it.path} to (deps.filter {source(it)!=null}+(same+extras+city).map {it.name}).distinct()
}

internal fun RecastIndex.storyAction(show:RecastShow,name:String):RecastTake? {
    val matches=storyClips[cleanClip(name)].orEmpty().filter {take->show.seats.any {it.role==take.rig}}
    return matches.singleOrNull {it.source==show.id} ?: matches.singleOrNull()
}

// An original edit may contain empty body tracks. Borrow only a complete
// uncovered shot of the same rig and map its trimmed camera clock to the take.
internal fun completeStoryLane(lane:List<Pair<DirectorClip,RecastTake>>,reference:List<Pair<DirectorClip,RecastTake>>,
                               links:List<Pair<DirectorClip,DirectorClip>>):List<Pair<DirectorClip,RecastTake>>{
    val result=lane.toMutableList()
    for((target,source) in links){
        val end=target.start+target.length
        if(result.any {(part,_)->part.start+part.length>target.start+1e-5f && part.start<end-1e-5f})continue
        val at=source.start+(target.offset-source.offset)/source.speed
        val rate=target.speed/source.speed
        val (part,take)=reference.firstOrNull {(part,take)->
            take.skeleton==lane.first().second.skeleton && part.start<=at+1e-5f &&
                part.start+part.length>=at+target.length*rate-1e-5f
        } ?: continue
        result+=part.copy(start=target.start,length=target.length,offset=part.local(at),speed=part.speed*rate) to take
    }
    return result.sortedBy {it.first.start}
}

internal data class StoryPlayback<C:Any,S:Any>(val cut:DirectorAsset,val cameras:Map<DirectorClip,C>,
                                               val backdrop:S?,val issue:StorySetIssue?)

private fun <C:Any> matchesStoryCameras(cut:DirectorAsset,cameras:Map<DirectorClip,C>)=
    cameras.isNotEmpty() && cameras.size==cut.cameraClips.size && cut.cameraClips.all {it in cameras}

/** The first timeline is already used for normal Story. A replacement is
 * optional and may only commit its own decoded camera and set together. */
internal fun <C:Any,S:Any> readStoryPlayback(
    baseline:DirectorAsset,alternate:DirectorAsset?,selectIssue:StorySetIssue?,requireCamera:Boolean,missingCamera:String,
    lenses:(DirectorAsset)->Map<DirectorClip,C>,scenery:((DirectorAsset)->S)?
):StoryPlayback<C,S> {
    var failure=selectIssue
    if(failure==null && alternate!=null && alternate!==baseline && scenery!=null){
        val camera=optionalStorySet {
            val found=lenses(alternate)
            val genuineFreeCamera=!requireCamera && baseline.cameraClips.isEmpty() && alternate.cameraClips.isEmpty() && found.isEmpty()
            check(genuineFreeCamera || matchesStoryCameras(alternate,found))
            found
        }
        if(camera==null)failure=StorySetIssue.ALTERNATE_CAMERA
        else{
            val (model,issue)=readStorySet {scenery(alternate)}
            if(model!=null)return StoryPlayback(alternate,camera,model,null)
            failure=issue
        }
    }
    val original=lenses(baseline).takeIf {matchesStoryCameras(baseline,it)}
    check(original!=null || !requireCamera){missingCamera}
    val (model,issue)=if(failure!=null || scenery==null)null to failure else readStorySet {scenery(baseline)}
    return StoryPlayback(baseline,original.orEmpty(),model,issue)
}

internal fun readLocalStory(
    device:GameFiles,catalog:GameCatalog,show:RecastShow,index:RecastIndex,dependencies:List<String>,
    requireCamera:Boolean,includeBackground:Boolean,
    selected:Set<String> = show.seats.mapTo(mutableSetOf()){it.role},
    exactStorySource:Boolean=false,expectedPlayable:StoryPlayableKey?=null,
    stageDependencies:()->Map<String,List<String>> = {emptyMap()},
):LocalStory {
    val detail="${catalog.region.label} · ${show.name}"
    val (bundles,lazy)=storySources(catalog,show,dependencies)
    // The street camera is embedded in the scene prefab, outside the timeline bundle.
    val embeddedCamera=storyChapter(show.name)=="rakshir"
    val stage=if(includeBackground || embeddedCamera)optionalStorySet(stageDependencies).orEmpty() else emptyMap()
    val owners=if(embeddedCamera)storyPrefabOwners(catalog,bundles,show.name,stage) else emptyList()
    val lib=device.library(catalog,bundles+owners){lazy+stage.values.flatten()}
    val useNative=exactStorySource && isNativeStory01a(show.name)
    // The CN city entrance wraps one scene Director for the full duration.
    fun decode(cut:DirectorAsset):Pair<DirectorAsset,DirectorClip?> {
        val wrapper=cut.effects.singleOrNull()?.takeIf {cue->
            cut.actorClips.isEmpty() && cut.cameraClips.isEmpty() && cue.prefabName.equals(show.name,true) &&
                cue.start==0f && cue.offset==0f && cue.speed==1f && cue.length==cut.duration
        } ?: return cut to null
        val child=requireNotNull(lib.storyDirector(requireNotNull(wrapper.control))).second
        fun placed(track:DirectorTrack):DirectorTrack=track.copy(
            clips=track.clips.mapNotNull {it.within(wrapper)},children=track.children.map(::placed))
        val tracks=child.fields()["m_Tracks"].rows().mapNotNull {ref->
            lib.readDirectorTrack(requireNotNull(lib.resolve(child.asset,ref)))?.let(::placed)
        }
        return cut.copy(roots=tracks,playable=child) to wrapper
    }
    val choices=localStoryDirectorCandidates(lib,show.name)
    val decoded=choices.mapNotNull {if(choices.size==1)decode(it) else optionalStorySet {decode(it)}}
    val allowed=decoded.map {it.first}.filter {expectedPlayable==null || it.storyPlayableKey()==expectedPlayable}
    check(allowed.isNotEmpty()){"$detail · 未找到本机剧情场景"}
    val prefabs=lib.containers().filter {(path,obj)->obj.classId==1 && path.endsWith(".prefab",true)}
        .map {(path,obj)->path.substringAfterLast('/').substringBeforeLast('.') to obj}
        .toList()
    fun lanesFor(cut:DirectorAsset)=cut.tracks.flatMap {it.clips}.filter {it.animation!=null && it.length>0f}
        .mapNotNull {clip->index.storyAction(show,requireNotNull(clip.animation).name)?.let {clip to it}}
        .groupBy {it.second.rig}.mapValues {(_,v)->v.sortedBy {it.first.start}}
    val needed=show.seats.filter {it.role in selected}
    val cache=mutableMapOf<DirectorAsset,Map<String,List<Pair<DirectorClip,RecastTake>>>>()
    fun motions(cut:DirectorAsset)=cache.getOrPut(cut){lanesFor(cut)}
    val ownerAssets by lazy {
        val extra=storyPrefabOwners(catalog,bundles+owners,show.name,stage)
        device.BundleReader(catalog.region.packageId).use {reader->
            extra.flatMap {bundle->optionalStorySet {
                lib.storyOwnerAssets(bundle.name){UnityArchive(bundle.name,reader.read(bundle),STORY_OWNER_EXPANDED)}
            }.orEmpty()}
        }
    }
    val viable=allowed.filter {cut->cut.duration.isFinite() && cut.duration>0f &&
        needed.all {motions(cut)[it.role]?.isNotEmpty()==true} &&
        (!requireCamera || cut.cameraClips.isNotEmpty())}
    // A directory owner or the authored 01a parent link can disambiguate
    // two playable cuts. Never select a shadow by container iteration order.
    val ordinary=allowed.singleOrNull() ?: viable.singleOrNull()
        ?: viable.singleOrNull {it.addressBundle==dependencies.firstOrNull()}
    val (prepared,selectIssue)=if(useNative && includeBackground)readStorySet {
        val playable=viable.filter {ordinary?.cameraClips.isNullOrEmpty() || it.cameraClips.isNotEmpty()}
        StoryEnvironment.prepare01a(lib,show,playable,prefabs){ownerAssets}
    }else null to null
    val baseline=ordinary ?: prepared?.cut ?: error("$detail · 剧情时间轴不唯一或缺少匹配轨道")
    val wrapper=decoded.singleOrNull {it.first===baseline}?.second
    fun boundActors(cut:DirectorAsset,clips:List<DirectorClip>):List<UnityObject>{
        val scenes=prefabs.filter {it.first.equals(show.name,true)}.map {it.second}+listOfNotNull(wrapper?.control)
        val director=scenes.distinct().mapNotNull {lib.storyDirector(it)}.singleOrNull {it.second===cut.playable}?.first
        if(director==null)return emptyList()
        val tracks=cut.tracks.filter {t->t.clips.any {c->clips.any {it===c}}}
        return director.fields()["m_SceneBindings"].rows().mapNotNull {binding->
            val track=lib.resolve(director.asset,binding["key"].fields()) ?: return@mapNotNull null
            if(tracks.none {it.sourceCab==track.asset.name && it.pathId==track.id})return@mapNotNull null
            val animator=lib.resolve(director.asset,binding["value"].fields())?.takeIf {it.classId==95}
                ?: return@mapNotNull null
            lib.resolve(animator.asset,animator.fields()["m_GameObject"].fields())
        }.distinct()
    }
    val baseName=show.name.replace(originalCut,"")
    val cameraObjects=prefabs.filter {(key,_)->key.contains("cam",true) || key.equals(show.name,true) ||
        key.contains("director",true) || storyChapter(key)==storyChapter(show.name)}
    fun camerasFor(cut:DirectorAsset):Map<DirectorClip,LocalCamera> = buildMap {
        for(clip in cut.cameraClips.sortedBy {it.start}) {
            val anim=clip.animation ?: continue
            val preferred=if(prefabs.any {it.first.equals(show.name,true)})show.name else baseName
            // Main and render-texture cameras can have identical relative paths.
            val lens=matchingCamera(lib,cameraObjects,anim,preferred)
                ?: boundActors(cut,listOf(clip)).singleOrNull()?.let {bound->
                    matchingCamera(lib,cameraObjects,anim,preferred,bound)
                }
            if(lens!=null)put(clip,lens)
        }
    }
    fun sceneryFor(cut:DirectorAsset):SceneProp {
        val actors=motions(cut).values.flatten().mapNotNullTo(mutableSetOf()){it.first.animation}
        val origin="${catalog.region.name}/${catalog.version}"
        val (model,track)=prepared?.takeIf {it.cut===cut}?.materialize?.invoke(origin,actors)
            ?: StoryEnvironment.load(lib,show,cut,prefabs,origin,actors){ownerAssets}
        return SceneProp(model,show.name,"").apply {motion=RigPlayback(model,model,track)}
    }
    val playback=readStoryPlayback(baseline,prepared?.cut,selectIssue,requireCamera,"$detail · 原服没有匹配的剧情镜头",
        ::camerasFor,if(includeBackground)::sceneryFor else null)
    val cut=playback.cut
    val base=if(baseName==show.name)null else localStoryDirectorCandidates(lib,baseName).singleOrNull()
    val lanes=if(base==null)motions(cut) else {
        val links=cut.cameraClips.mapNotNull {shot->
            val lens=shot.animation ?: return@mapNotNull null
            base.cameraClips.singleOrNull {it.animation===lens}?.let {shot to it}
        }
        motions(cut).mapValues {(role,lane)->completeStoryLane(lane,motions(base)[role].orEmpty(),links)}
    }
    for(seat in needed)require(!lanes[seat.role].isNullOrEmpty()){
        "$detail · ${seat.role} · 本机动画缺少可用轨道"
    }
    // Audio and control tracks can outlast the last visible shot.
    val mainCameras=playback.cameras.filterValues {!it.storyInset}
    val shots=if(playback.cameras.isEmpty())cut.cameraClips else mainCameras.keys
    val duration=(lanes.values.flatten().map {it.first}+shots).maxOf {it.start+it.length}
    require(duration.isFinite() && duration>0f){"$detail · 本机动画时间无效"}
    val roots=mutableMapOf<String,UnityObject>()
    for(seat in needed){
        val lane=lanes.getValue(seat.role)
        val key=lane.first().second.skeleton
        if(seat.original.isEmpty()){
            // The loose EN0012 prefab has empty material slots. Its scene Animator
            // points to the instance with the actual renderer assignments.
            val bound=boundActors(cut,lane.map {it.first})
            if(bound.isNotEmpty()){
                val model=bound.singleOrNull() ?: bound.singleOrNull {it.fields()["m_Name"].toString().equals("ScCutScene_$key",true)}
                if(model!=null){roots[key]=model;continue}
            }
        }
        for(alias in listOf(key,seat.role).distinct()){
            val accepted=setOf(alias,"${alias}_mesh","sccutscene_$alias","sccutscene_${alias}_mesh")
            val root=prefabs.singleOrNull {it.first.lowercase() in accepted}?.second
            if(root!=null){roots[key]=root;break}
        }
    }
    val notes=mutableListOf<String>()
    if(mainCameras.isEmpty())notes+="原服没有匹配的剧情镜头"
    playback.issue?.let {notes+="背景 · "+it.label}
    val retained=if(useNative)cut.storyPlayableKey() else null
    return LocalStory(lanes,duration,mainCameras,notes,playback.backdrop,retained,lib,roots)
}
