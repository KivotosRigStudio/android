package io.github.kivotos.studio

import android.opengl.Matrix
import kotlin.math.*

data class DirectorClip(val label:String,val start:Float,val length:Float,val offset:Float,val speed:Float,
                        val blendIn:Float,val blendOut:Float,val animation:UnityObject?,val asset:String,
                        val prefabName:String?=null,val control:UnityObject?=null,val emptyAnimation:Boolean=false,
                        private val easeStart:Float=start,private val easeEnd:Float=start+length,
                        internal val controlAsset:UnityObject?=null,internal val depth:DirectorDepthClip?=null,
                        internal val noOffset:Boolean=true,internal val preHold:Float=0f,internal val postHold:Float=0f) {
    fun local(t:Float) = offset+(t-start).coerceIn(0f,length)*speed
    internal fun activeAt(time:Float,holdEnd:Boolean=false) =
        time>=start && (time<start+length || holdEnd && time<=start+length)
    fun weight(t:Float):Float {
        fun ease(x:Float):Float {val u=x.coerceIn(0f,1f);return u*u*(3-2*u)}
        return (if(blendIn>0)ease((t-easeStart)/blendIn) else 1f)*(if(blendOut>0)ease((easeEnd-t)/blendOut) else 1f)
    }
    // A nested director runs in the control clip's clock, including clipIn.
    // Keep the original easing window even when only its tail is in view.
    internal fun within(parent:DirectorClip):DirectorClip? {
        if(parent.speed<=0f || !parent.speed.isFinite())return null
        val left=max(parent.offset,start)
        val right=min(parent.offset+parent.length*parent.speed,start+length)
        if(right<=left)return null
        fun global(t:Float)=parent.start+(t-parent.offset)/parent.speed
        return copy(start=global(left),length=(right-left)/parent.speed,offset=local(left),speed=speed*parent.speed,
            blendIn=blendIn/parent.speed,blendOut=blendOut/parent.speed,
            easeStart=global(easeStart),easeEnd=global(easeEnd))
    }
    internal fun mouthCues(events:List<Pair<Float,Int?>>):List<Pair<Float,Int?>> = buildList {
        if(speed<=0f || !speed.isFinite())return@buildList
        // Starting part-way into a clip must restore the last preceding tile
        // (including an explicit reset), not inherit another clip's mouth.
        events.lastOrNull { it.first<offset-1e-6f }?.let {add(start to it.second)}
        for((time,tile) in events){
            val t=start+(time-offset)/speed
            if(t>=start-1e-6f && t<=start+length+1e-6f)add(t.coerceIn(start,start+length) to tile)
        }
    }
}
data class DirectorTrack(val name:String,val kind:String,val clips:List<DirectorClip>,val children:List<DirectorTrack>,val pathId:Long=0L,
                         val avatarMask:DirectorAvatarMask?=null,
                         internal val recordingCab:String?=null,internal val simpleRecording:Boolean=true,
                         internal val sourceCab:String?=recordingCab,internal val activation:Boolean=false) {
    fun flatten():List<DirectorTrack> = listOf(this)+children.flatMap {it.flatten()}
}
data class DirectorAsset(val name:String,val roots:List<DirectorTrack>,val assetPath:String,val bindings:String="",
                         val performers:List<DirectorTrack> = emptyList(),internal val playable:UnityObject?=null,
                         internal val outputSlots:List<LocalOutputSlot> = emptyList(),
                         internal val addressBundle:String="",internal val sourceOrigin:String="") {
    internal fun unityCutReceipt():DecodedUnityCut {
        val asset=requireNotNull(playable?.takeIf {it.classId==114}) { "缺少本机原 EX 时间轴" }
        return DecodedUnityCut(sourceOrigin,assetPath,addressBundle,asset.asset.sourceBundle,asset.id)
    }
    val tracks=roots.flatMap { it.flatten() }
    val effects=tracks.filter {it.kind=="特效"}.flatMap {it.clips}
    val actorClips=tracks.filter {it.kind=="角色"}.flatMap {it.clips}.filter {it.animation!=null}
    val cameraClips by lazy {
        tracks.filter {it.kind=="镜头"}.flatMap {it.clips}.ifEmpty {
            // Some clips have no camera suffix. Fuuka's actor and camera also share one clip.
            actorClips.filter {clip->clip.animation!!.hasCameraBinding()}
        }
    }
    val duration=tracks.flatMap {it.clips}.maxOfOrNull {it.start+it.length} ?: 0f
    private val emptyMotions=tracks.flatMap {track->track.clips.filter {it.emptyAnimation}.map {track to it}}
    private val previewClip by lazy {
        // An explicit null camera PPtr is not a reason to borrow another
        // version's camera, nor to treat a missing body as an empty camera.
        val (lane,missing)=emptyMotions.singleOrNull() ?: return@lazy null
        if(lane.clips.size!=1 || missing.control!=null || missing.animation!=null ||
            missing.asset.substringAfterLast('/')!="0" || performers.isNotEmpty())return@lazy null
        val actor=missingCameraName.matchEntire(missing.label)?.groupValues?.get(1) ?: return@lazy null
        if(!name.startsWith(actor+"_",true) || cameraClips.isNotEmpty())return@lazy null
        val expected=actor+"_Exs_Cutin"
        val clip=actorClips.singleOrNull {it.animation?.name.equals(expected,true)} ?: return@lazy null
        if(!clip.label.equals(expected,true) || clip.animation?.classId!=74 || clip.control!=null ||
            !clip.length.isFinite() || clip.length<=0f || clip.start!=0f || clip.start!=missing.start ||
            clip.length!=missing.length || clip.length!=duration || !clip.offset.isFinite() ||
            !clip.speed.isFinite() || clip.speed<=0f)return@lazy null
        clip
    }
    internal val authoredMotionIssue:String? get() {
        val (track,clip)=emptyMotions.firstOrNull() ?: return null
        val issue=if(canPreviewWithoutCamera)"本机原镜头为空" else "原动作片段为空"
        return "$name · $issue · ${track.name}/${clip.label} · ${clip.asset}"
    }
    internal val canPreviewWithoutCamera:Boolean get()=previewClip!=null
    internal var bodyPreview:DirectorClip?=null
        private set
    /** Keep the original tracks as evidence, including the null. This copy
     * still fails strict Unity preflight and is only for the editable stage. */
    internal fun withoutMissingCamera():DirectorAsset {
        val body=checkNotNull(previewClip){authoredMotionIssue ?: "$name · 不支持无镜头预览"}
        return copy(bindings="").also {it.bodyPreview=body}
    }
}

private fun Map<String,Any>.on(key:String):Boolean = when(val value=this[key]) {true->true;is Number->value.toInt()!=0;else->false}
internal fun UnityLibrary.containers():Sequence<Pair<String,UnityObject>> = containerEntries { path,obj,_->path to obj }

private fun <T> UnityLibrary.containerEntries(make:(String,UnityObject,UnityAsset)->T):Sequence<T> = sequence {
    for(asset in assets.values)for(bundle in asset.objects.values.filter {it.classId==142}) {
        for(entry in bundle.fields()["m_Container"].rows()) {
            val obj=resolve(asset,entry["second"].fields()["asset"].fields()) ?: continue
            yield(make(entry["first"] as String,obj,asset))
        }
    }
}

// Standalone cuts live under Character/Timeline alongside their prop and overlay tracks.
private val standaloneCut=Regex("""(?:(?:ex|fx|sm\d+)_)?(.+?)_(?:new_)?(?:exs?\d*_?)?(?:motion_)?cutin(?:_?\d+)?""",RegexOption.IGNORE_CASE)
private fun GameCatalog.standaloneOwner(name:String):String? {
    val raw=standaloneCut.matchEntire(name)?.groupValues?.get(1) ?: return null
    // The source is Moe_EX1_CutIn, but the local prefab is Moe_Original.
    val key=if(raw=="moe" && "character-moe" !in prefabKeys)"moe_original" else raw
    return key.takeIf {"character-$it" in prefabKeys}
}

internal fun GameCatalog.localDirectorKeys():List<String> = bundles.mapNotNull {bundle->
    val n=bundle.name.lowercase()
    when {
        n.startsWith("character-") && "-_mxload-timelines-" in n -> n.removePrefix("character-").substringBefore("-_mxload-timelines-")
        "-_mxload-timelines-" in n -> standaloneOwner(n.substringBefore("-_mxload-timelines-"))
        n.startsWith("prologdepengroup-assets-_mx-characters-") && "-_mxprolog-" in n ->
            n.removePrefix("prologdepengroup-assets-_mx-characters-").substringBefore("-_mxprolog-")
                .takeIf {"character-$it" in prefabKeys}
        else -> null
    }
}.distinct().sorted()

internal fun DirectorAsset.isMainCut() =
    !assetPath.contains("/Character/Timeline/",true) || standaloneCut.matches(name)

internal fun localDirectorBundles(catalog:GameCatalog,key:String):List<GameBundle> {
    val model=meshBundle(key)
    return catalog.bundles.filter {bundle->
        val n=bundle.name.lowercase()
        n.isActorPrefabBundle(key) || n.startsWith("character-$key-_mxload-timelines-") ||
        n.startsWith("character-$key-_mxload-animationclips-") ||
        n.startsWith("assets-_mx-characters-$key-_mxdependency-animationclips-") ||
        n.startsWith("assets-_mx-characters-$model-_mxdependency-animationclips-") ||
        n.startsWith("prologdepengroup-assets-_mx-characters-$model-_mxprolog-") ||
        n.startsWith("assets-_mx-characters-$key-_mxdependency-prefabs-") ||
        n.startsWith("assets-_mx-characters-${model}_cutin-_mxdependency-animationclips-") ||
        ("-_mxload-timelines-" in n && (n.startsWith(key+"_") || n.startsWith("fx_${key}_") ||
            catalog.standaloneOwner(n.substringBefore("-_mxload-timelines-"))==key)) ||
        (key=="wakamo_original" && n.startsWith("prologgroup-assets-_mx-addressableasset-character-wakamoenemy_original-_mxprolog-"))
    }
}

internal fun GameFiles.directorLibrary(catalog:GameCatalog,key:String):UnityLibrary {
    lateinit var lib:UnityLibrary
    lib=library(catalog,localDirectorBundles(catalog,key)){
        // A control can point to another character's prefab; a camera can live in
        // another CAB. Inspect the exact local addresses lazily on an external PPtr.
        // Reading raw container keys here avoids recursive resolve() calls.
        val addresses=linkedSetOf("/$key/$key.prefab")
        // The verified CH0230 room renderer's materials are in another CAB
        // owned by the exact control prefab, not by the visible piano mesh.
        if(key.equals("ch0230",true))addresses+=localPianoControlAddress
        for(asset in lib.assets.values)for(bundle in asset.objects.values)if(bundle.classId==142){
            for(row in bundle.fields()["m_Container"].rows()){
                val path=row["first"] as? String ?: continue
                if(path.endsWith(".playable",true))addresses+=path
            }
        }
        val dependencies=unityDependencyIndex(playerCatalog(catalog.region),catalog.region,addresses.toList())
        // The camera clips of CH0166 and CH0331 are stored with the meshes.
        val meshes=catalog.actors[meshBundle(key)].orEmpty().filter {"-meshes-" in it.name}.map {it.name}
        directorDependencyCandidates(meshes,dependencies.values)
    }
    return lib
}

internal fun directorDependencyCandidates(meshes:List<String>,groups:Collection<List<String>>):List<String> {
    val files=groups.flatten().distinct()
    // The GameFiles reader indexes CAB headers until the matching one is found;
    // avoid scanning texture/shader bundles ahead of animation and prefab owners.
    val (early,rest)=files.partition {name->
        listOf("-animationclips-","-prefabs-","-timelines-","-meshes-","-_mxprolog-").any {name.contains(it,true)}
    }
    return (meshes+early+rest).distinct()
}

internal inline fun visitPrefabComponents(lib:UnityLibrary,roots:List<UnityObject>,visit:(String,UnityObject)->Unit) {
    val visited=mutableSetOf<UnityObject>()
    val pending=ArrayDeque<Pair<UnityObject,String>>()
    for(root in roots)pending.add(root to "")
    while(pending.isNotEmpty()){
        val (go,parent)=pending.removeLast()
        if(go.classId!=1 || !visited.add(go))continue
        val fields=go.fields()
        val name=fields["m_Name"] as? String ?: continue
        val path=if(parent.isEmpty())name else "$parent/$name"
        for(row in fields["m_Component"].rows()){
            val item=lib.resolve(go.asset,row["component"].fields()) ?: continue
            if(item.classId==4 || item.classId==224){
                for(ref in item.fields()["m_Children"].rows()){
                    val child=lib.resolve(item.asset,ref) ?: continue
                    val childGo=lib.resolve(child.asset,child.fields()["m_GameObject"].fields()) ?: continue
                    pending.add(childGo to path)
                }
            }else visit(path,item)
        }
    }
}

// C# only receives a path, not a PPtr. An explicit all-null renderer is the
// sole safe exception. A nonzero, unresolved, mixed or ambiguous path must
// still surface as an error in CheckMaterials(), never as an invisible mesh.
internal fun authoredEmptyMaterialPaths(lib:UnityLibrary,roots:List<UnityObject>):List<String> {
    val allowed=linkedMapOf<String,Boolean>()
    visitPrefabComponents(lib,roots){path,item->
        if(item.classId==23 || item.classId==137){
            val slots=item.fields()["m_Materials"]?.rows().orEmpty()
            allowed[path]=allowed[path]!=false && slots.isNotEmpty() &&
                slots.all {it["m_PathID"]==0L && it["m_FileID"]==0}
        }
    }
    return allowed.filterValues {it}.keys.toList()
}

internal fun cutInBindings(lib:UnityLibrary,key:String,cut:DirectorAsset?=null):String {
    // Never import index, halo or glitch bindings from an arbitrary duplicate actor.
    val root=lib.containers().filter {(path,obj)->obj.classId==1 && path.endsWith("/$key/$key.prefab",true)}
        .map {it.second}.distinct().take(2).toList().singleOrNull() ?: return ""
    fun components(go:UnityObject)=go.fields()["m_Component"].rows().mapNotNull {lib.resolve(go.asset,it["component"].fields())}
    fun path(go:UnityObject):String? {
        val names=mutableListOf<String>()
        var node=go
        val seen=mutableSetOf<UnityObject>()
        while(node!==root){
            if(!seen.add(node))return null
            names+=node.fields()["m_Name"] as String
            val transform=components(node).firstOrNull {it.classId==4} ?: return null
            val father=transform.fields()["m_Father"].fields()
            val parent=lib.resolve(transform.asset,father) ?: return null
            node=lib.resolve(parent.asset,parent.fields()["m_GameObject"].fields()) ?: return null
        }
        return names.asReversed().joinToString("/")
    }
    val sets=org.json.JSONArray()
    for(component in components(root).filter {it.classId==114}){
        val entries=component.fields()["exSkillCutInBindingData"] ?: continue
        for(entry in entries.rows()){
            val indices=entry.getValue("keyList") as IntArray
            val records=entry["valueList"].rows()
            val slots=org.json.JSONArray()
            for((i,row) in records.withIndex()){
                val obj=lib.resolve(component.asset,row["binding"].fields()) ?: continue
                val go=when(obj.classId){
                    1->obj
                    95->lib.resolve(obj.asset,obj.fields()["m_GameObject"].fields()) ?: continue
                    else->continue
                }
                val relative=path(go) ?: continue
                slots.put(org.json.JSONObject().put("index",indices.getOrNull(i) ?: continue).put("path",relative).put("animator",obj.classId==95))
            }
            if(slots.length()>0)sets.put(org.json.JSONObject().put("slots",slots))
        }
    }
    val bindings=org.json.JSONObject().put("sets",sets)
    // Some control prefabs contain non-drawing construction meshes with explicitly empty material slots.
    val roots=listOf(root)+cut?.effects.orEmpty().mapNotNull {it.control}
    val unassigned=org.json.JSONArray(authoredEmptyMaterialPaths(lib,roots))
    if(unassigned.length()>0)bindings.put("unassignedMeshes",unassigned)
    // The player needs the prefab's bindings for game scripts missing from Unity.
    for(component in root.asset.objects.values){
        if(component.classId!=114)continue
        val rt=component.fields()
        fun target(field:String):String? {
            val obj=rt[field]?.let {lib.resolve(component.asset,it.fields())} ?: return null
            return lib.resolve(obj.asset,obj.fields()["m_GameObject"].fields())?.let {path(it)}
        }
        if("FollowTarget" in rt && rt.on("m_Enabled")){
            val go=lib.resolve(component.asset,rt["m_GameObject"].fields()) ?: continue
            if(path(go)!="HaloRoot")continue
            val head=target("FollowTarget") ?: continue
            bindings.put("halo",org.json.JSONObject().put("head",head)
                .put("position",org.json.JSONObject(rt["TargetRelativePosition"].fields()))
                .put("rotation",org.json.JSONObject(rt["TargetRelativeRotation"].fields())))
            continue
        }
        if(rt["TexName"]!="_MainTex" || !rt.on("RenderOnUpdate"))continue
        val screen=target("TargetRenderer") ?: continue
        if(!screen.endsWith("/Camera/glitch"))continue
        val source=target("Camera") ?: continue
        val display=target("ScaleCamera") ?: continue
        bindings.put("glitch",org.json.JSONObject().put("source",source).put("display",display)
            .put("screen",screen).put("scale",rt.f("TexSize")))
    }
    return bindings.toString()
}

private val actorMotion=Regex("""(.+)_Exs_Cutin(?:_\d+)?""",RegexOption.IGNORE_CASE)

internal class NestedPerformer(val timeline:SelectedControlTimeline,val actor:NativeActor)

// An infinite recording can animate a stage mount while the body lives on a child director.
internal fun DirectorAsset.mayUseNestedBody()=cameraClips.isNotEmpty() && effects.any {it.control!=null} &&
    tracks.none {lane->lane.kind=="角色" && lane.recordingCab==null && lane.clips.any {it.animation!=null}}

internal fun UnityLibrary.visitNestedPerformer(key:String,cut:DirectorAsset,includeChildren:Boolean,
                                               accept:(DirectorClip,DirectorTrack,UnityObject)->Unit) {
    val lib=this
    fun resolve(owner:UnityObject,ref:Any?)=requireNotNull(lib.resolve(owner.asset,ref.fields()))
    for(control in cut.effects){
        val prefab=control.control ?: continue
        val config=control.controlAsset?.fields() ?: continue
        if(!config.on("active") || !config.on("updateDirector"))continue
        for(row in prefab.fields().getValue("m_Component").rows()){
            val director=resolve(prefab,row["component"])
            if(director.classId!=320)continue
            val data=director.fieldsExactForVerifiedExposure()
            require(resolve(director,data["m_GameObject"])===prefab)
            val child=resolve(director,data["m_PlayableAsset"])
            val tracks=mutableSetOf<UnityObject>()
            fun visit(track:UnityObject){
                require(track.classId==114 && tracks.add(track))
                for(ref in track.fields()["m_Children"].rows())visit(resolve(track,ref))
            }
            for(ref in child.fields()["m_Tracks"].rows())visit(resolve(child,ref))
            for(binding in data["m_SceneBindings"].rows()){
                val animator=lib.resolve(director.asset,binding["value"].fields()) ?: continue
                if(animator.classId!=95)continue
                val track=lib.resolve(director.asset,binding["key"].fields()) ?: continue
                if(track !in tracks)continue
                val lane=lib.readDirectorTrack(track,includeChildren) ?: continue
                if(lane.clips.none {part->part.animation?.name?.let {actorMotion.matchEntire(it)}
                    ?.groupValues?.get(1).equals(key,true)})continue
                val go=resolve(animator,animator.fields()["m_GameObject"])
                val components=go.fields()["m_Component"].rows().map {resolve(go,it["component"])}
                require(go.classId==1 && animator in components)
                val root=components.single {it.classId==4}
                if(root.fields()["m_Children"].rows().any {ref->
                    val child=resolve(root,ref)
                    resolve(child,child.fields()["m_GameObject"]).fields()["m_Name"]=="bone_root"
                })accept(control,lane,go)
            }
        }
    }
}

internal fun GameFiles.nestedPerformer(catalog:GameCatalog,key:String,cut:DirectorAsset,input:UnityCutInput):NestedPerformer? {
    val playable=cut.playable ?: return null
    if(!cut.mayUseNestedBody())return null
    val owner=input.bundles.single {it.path==input.owners.timeline && it.name==cut.addressBundle}
    val pins=NestedDelivery()
    val lib=libraryWithOrigin(catalog,listOf(owner),null,pins::record){input.bundles.map {it.name}}
    var first:UnityObject?=null
    lib.visitNestedPerformer(key,cut,includeChildren=false){_,_,go->if(first==null)first=go}
    // Repeated shots instantiate the same performer's rig under separate child directors.
    val root=first ?: return null
    val timeline=SelectedControlTimeline.captureGraph(lib,lib.assets.values.toList(),cut.assetPath,playable,pins){
        !Thread.currentThread().isInterrupted
    }
    val actor=ActorReader(lib).load(key,rootObject=root,haloPrefab=root,personalHaloAuthority=true,unityRig=true).also {
        it.origin="${catalog.region.name}/${catalog.version}"
    }
    return NestedPerformer(timeline,actor)
}

private val missingCameraName=Regex("""(.+)_Exs_Cam""",RegexOption.IGNORE_CASE)
private val fieldOfViewAttribute=3138646591L.toInt()
private val cameraNodePath=java.util.zip.CRC32().apply { update("Camera001".toByteArray()) }.value.toInt()
private val cameraName=Regex("(?:_|^)(cam(?:era)?)(?:_|[0-9]|$)",RegexOption.IGNORE_CASE)

internal fun cameraCurvePaths(bindings:List<Map<String,Any>>):Set<Int> = buildSet {
    for (row in bindings) {
        val type=row.i("typeID")
        val path=row.i("path")
        if (type==20 && row.i("attribute")==fieldOfViewAttribute || type==4 && path==cameraNodePath) add(path)
    }
}

private fun UnityObject.hasCameraBinding():Boolean {
    val bindings=fields()["m_ClipBindingConstant"].fields()["genericBindings"].rows()
    val paths=cameraCurvePaths(bindings)
    return bindings.any {it.i("typeID")==4 && it.i("path") in paths}
}

internal fun DirectorAsset.requireAuthoredMotion() {
    authoredMotionIssue?.let {error(it)}
}

internal fun UnityLibrary.readDirectorTrack(root:UnityObject):DirectorTrack?=readDirectorTrack(root,true)
internal fun UnityLibrary.readDirectorTrack(root:UnityObject,includeChildren:Boolean):DirectorTrack? {
    val lib=this
    fun track(obj:UnityObject):DirectorTrack? {
        val t=obj.fields()
        val title=t["m_Name"] as? String ?: "Track"
        val clips=t["m_Clips"].rows().map { c ->
            val ptr=c["m_Asset"].fields()
            val slot=lib.resolve(obj.asset,ptr)
            val settings=slot?.fields().orEmpty()
            val ref=settings["m_Clip"]?.fields()
            val anim=if(ref!=null && slot!=null)lib.resolve(slot.asset,ref)?.takeIf {it.classId==74} else null
            val effect=settings["prefabGameObject"]?.fields()
            val control=if(effect!=null && slot!=null)lib.resolve(slot.asset,effect)?.takeIf {it.classId==1} else null
            val prefab=control?.fields()?.get("m_Name") as? String
            // AudioPlayableAsset also has m_Clip. Never classify an empty sound cue
            // or a still-lazy nonzero reference as a broken animation.
            val emptyMotion=ref?.get("m_PathID")==0L && ("m_InfiniteClip" in t || "m_TrackOffset" in t ||
                "m_ApplyFootIK" in settings || "m_RemoveStartOffset" in settings)
            val source=effect ?: ref ?: ptr
            val owner=if(effect!=null || ref!=null)slot?.asset ?: obj.asset else obj.asset
            val file=source.i("m_FileID")
            val cab=if(file==0)owner.name else owner.externals[file-1]
            DirectorClip(c["m_DisplayName"].toString(),c.f("m_Start"),c.f("m_Duration"),c.f("m_ClipIn"),c.f("m_TimeScale"),
                max(c.f("m_EaseInDuration"),(c["m_BlendInDuration"] as? Number)?.toFloat() ?: 0f),
                max(c.f("m_EaseOutDuration"),(c["m_BlendOutDuration"] as? Number)?.toFloat() ?: 0f),anim,"$cab/${source["m_PathID"]}",prefab,control,emptyMotion,
                controlAsset=slot.takeIf {effect!=null},depth=slot?.let {lib.depthClip(it,settings,c)},
                noOffset=anim==null || settings.simpleLampOffsets(),
                preHold=if(c["m_PreExtrapolationMode"]==1)(c["m_PreExtrapolationTime"] as? Number)?.toFloat() ?: 0f else 0f,
                postHold=if(c["m_PostExtrapolationMode"]==1)(c["m_PostExtrapolationTime"] as? Number)?.toFloat() ?: 0f else 0f)
        }
        val recorded=if(clips.isEmpty())t["m_InfiniteClip"]?.let {lib.resolve(obj.asset,it.fields())}?.takeIf {it.classId==74} else null
        fun camera(a:UnityObject)=cameraName.containsMatchIn(a.name) || a.hasCameraBinding()
        // The game enables the selected camera even when its prefab starts muted (Sakurako).
        if(t.on("m_Muted") && recorded?.let(::camera)!=true && clips.none {it.animation?.let(::camera)==true})return null
        val children=if(includeChildren)t["m_Children"].rows().mapNotNull {lib.resolve(obj.asset,it)?.let(::track)} else emptyList()
        // Recorded AnimationTracks have no normal clip entries. Inspect the
        // actual bindings, not just the localized display name.
        if(recorded!=null){
            val fields=recorded.fields()
            val bindings=fields["m_ClipBindingConstant"].fields()["genericBindings"].rows()
            val isCamera=camera(recorded)
            val isLight=isLightRecording(bindings)
            val volume=isVolumeRecording(bindings)
            if(isCamera || isLight || volume || bindings.any {it.i("typeID")==4 || it.i("typeID")==137}){
                val muscle=fields["m_MuscleClip"].fields()
                val clip=DirectorClip(recorded.name,0f,muscle.f("m_StopTime")-muscle.f("m_StartTime"),
                    (t["m_InfiniteClipTimeOffset"] as? Number)?.toFloat() ?: 0f,1f,0f,0f,recorded,"${recorded.asset.name}/${recorded.id}")
                return DirectorTrack(title,when {isCamera->"镜头";isLight->"灯光";volume->"后处理";else->"角色"},listOf(clip),children,obj.id,
                    if(isCamera)null else lib.directorAvatarMask(obj,t),obj.asset.name,t.simpleLampOffsets())
            }
        }
        val activation="m_PostPlaybackState" in t
        val kind=when {
            activation->"显隐"
            clips.any {it.animation?.name?.contains(cameraName)==true}->"镜头"
            clips.any {it.animation!=null}->"角色"
            clips.any {it.prefabName!=null} || title.contains("Control",true)->"特效"
            title.contains("Activ",true)->"显隐"
            title.contains("voc",true)->"语音"
            title.contains("sfx",true) || title.contains("audio",true)->"音效"
            else->title
        }
        return DirectorTrack(title,kind,clips,children,obj.id,if(kind=="角色")lib.directorAvatarMask(obj,t) else null,
            simpleRecording=t.simpleLampOffsets(),sourceCab=obj.asset.name,activation=activation)
    }
    return track(root)
}

// Keep full address, declaring bundle and resolved CAB/PPtr through filtering.
// Two keys can point to one object; equal filenames alone prove nothing.
internal fun localStoryDirectorCandidates(lib:UnityLibrary,name:String):List<DirectorAsset> =
    localDirectors(lib,true){it.equals(name,true)}.distinctBy {it.playable}

internal fun List<DirectorAsset>.uniqueTimeline(key:String,name:String):DirectorAsset? {
    val named=filter {it.name.equals(name,true)}
    val paths=named.filter {it.assetPath.endsWith("/$key/$name.playable",true)}.ifEmpty {named}
    return paths.distinctBy {it.addressBundle to it.playable}.singleOrNull()
}

internal fun List<DirectorAsset>.uniqueMainCuts(key:String):List<DirectorAsset> =
    filter {it.isMainCut()}.groupBy {it.name.lowercase()}.mapNotNull {(name,rows)->rows.uniqueTimeline(key,name)}

fun localDirectors(lib:UnityLibrary,includeChildren:Boolean=false,include:(String)->Boolean={true}):List<DirectorAsset> {
    fun track(obj:UnityObject)=lib.readDirectorTrack(obj)
    val entries=lib.containerEntries {path,obj,owner->Triple(path,obj,owner.sourceBundle)}.toList()
    // Identically named prefabs can live in different CABs. Follow the actual
    // object, including nested PlayableDirectors resolved lazily from another CAB.
    fun childOf(component:UnityObject):UnityObject? {
        if(component.classId!=320)return null
        val ptr=component.fields()["m_PlayableAsset"]?.fields() ?: return null
        return lib.resolve(component.asset,ptr)?.takeIf {it.classId==114}
    }
    val effectTimelines=mutableSetOf<UnityObject>()
    for((path,prefab) in entries) {
        if(prefab.classId!=1 || !(path.contains("/Effect/",true) || path.substringAfterLast('/').startsWith("FX_",true)))continue
        for(row in prefab.fields()["m_Component"].rows()) {
            val component=lib.resolve(prefab.asset,row["component"].fields()) ?: continue
            childOf(component)?.let(effectTimelines::add)
        }
    }
    val children=mutableMapOf<UnityObject,List<UnityObject>>()
    fun nested(prefab:UnityObject)=children.getOrPut(prefab){
        val assets=linkedSetOf<UnityObject>()
        visitPrefabComponents(lib,listOf(prefab)){_,component->childOf(component)?.let(assets::add)}
        assets.toList()
    }
    return entries.filter {it.first.endsWith(".playable",true) && it.second.classId==114 &&
        (includeChildren || it.second !in effectTimelines) && include(it.first.substringAfterLast('/').substringBeforeLast('.'))}.mapNotNull { (uri,obj,owner)->
        val tree=obj.fields()
        val refs=tree["m_Tracks"] ?: return@mapNotNull null
        val cut=DirectorAsset(uri.substringAfterLast('/').substringBeforeLast('.'),refs.rows().mapNotNull {lib.resolve(obj.asset,it)?.let(::track)},uri,playable=obj,
            outputSlots=if(includeChildren)lib.directorOutputSlots(obj) else emptyList(),addressBundle=owner)
        if(cut.actorClips.isNotEmpty() || cut.cameraClips.isEmpty())return@mapNotNull cut
        // Several original EXs put the performer inside a Control track's prefab alongside other actors.
        val roles=cut.effects.flatMap {control->
            val prefab=control.control ?: return@flatMap emptyList()
            val tracks=nested(prefab).flatMap {child->
                child.fields()["m_Tracks"]?.rows().orEmpty().flatMap {ref->
                    lib.resolve(child.asset,ref)?.let(::track)?.flatten().orEmpty()
                }
            }
            tracks.filter {lane->lane.kind=="角色" && lane.clips.any {part->
                val key=part.animation?.name?.let {actorMotion.matchEntire(it)}?.groupValues?.get(1)
                key!=null && cut.name.startsWith(key+"_",true)
            }}.mapNotNull {body->
                val clips=body.clips.mapNotNull {part->if(part.animation==null)null else part.within(control)}
                if(clips.isEmpty())null else body.copy(name=control.prefabName ?: body.name,clips=clips,children=emptyList())
            }
        }
        cut.copy(performers=roles)
    }.distinctBy {Triple(it.assetPath,it.addressBundle,it.playable)}
}

internal val SampledAnimation.localDirector:DirectorMotion?
    get()=(if(this is BattleSequence<*>)cut else this) as? DirectorMotion

internal val SampledAnimation.directorProp:DirectorProp?
    get()=localDirector?.prop

internal class DirectorProp(actor:NativeActor,private val controls:List<DirectorClip>,private val track:DirectorClip) {
    private val animation=UnityAnimation(actor,requireNotNull(track.animation))
    init {require(animation.animatedNodes.isNotEmpty()){"道具动画与 ${actor.key} 不匹配"}}
    private fun control(t:Float)=controls.filter {it.activeAt(t)}.maxByOrNull {it.start}
    private val playback=RigPlayback(actor,actor,object:SampledAnimation {
        override val duration=controls.maxOf {it.start+it.length}
        override fun sample(nodes:List<RigNode>,seconds:Float)=
            animation.sample(nodes,track.local(requireNotNull(control(seconds)).local(seconds)))
    })
    fun member(host:StageMember,seconds:Float)=control(seconds)?.let {StageMember(playback,host.place,host.anchor)}
}

class DirectorMotion private constructor(val timeline:DirectorAsset,driver:NativeActor,private val cameraRig:Map<DirectorClip,LocalCamera>,
                     animationPaths:Map<Int,Int>?,internal val verifiedPrimary:VerifiedPrimaryPerformer?) : SampledAnimation,ShotCamera {
    constructor(timeline:DirectorAsset,driver:NativeActor,cameraRig:Map<DirectorClip,LocalCamera>,
                animationPaths:Map<Int,Int>?=null):this(timeline,driver,cameraRig,animationPaths,null)
    internal constructor(timeline:DirectorAsset,cameraRig:Map<DirectorClip,LocalCamera>,primary:VerifiedPrimaryPerformer):
        this(timeline,primary.source,cameraRig,primary.paths,primary)
    internal var prop:DirectorProp?=null
    internal var shotMount:NativeStageControl?=null
    internal var localControls=BoundCutControls()
    internal val sourceActor=driver
    internal val hasLocalControls get()=prop!=null || localControls.members.isNotEmpty() || localControls.backdrops.isNotEmpty() ||
        localControls.emitters.isNotEmpty() || cameraRig.values.any {it.look!=null || it.depth!=null}
    internal val depthClips=timeline.tracks.flatMap {it.clips}.filter {it.depth!=null}
    private val maskWarnings=linkedSetOf<String>()
    internal val lampPlans=if(timeline.bodyPreview!=null)emptyMap() else cameraRig.values.distinct().mapNotNull {camera->
        camera.look?.bind(timeline,camera.depth?.volumeScripts.orEmpty()){maskWarnings+=it}?.let {camera to it}
    }.toMap()
    internal val controlWarnings:List<String> get()=(maskWarnings+localControls.warnings+performers.flatMap {it.controlWarnings}).distinct()
    override val duration=timeline.duration
    internal val colorLayers=mutableListOf<List<Pair<DirectorClip,UnityAnimation>>>()
    private val topActorTracks=timeline.tracks.filter {lane->
        lane.kind=="角色" && lampPlans.values.none {lane in it.tracks}
    }
    private val layers=(verifiedPrimary?.tracks ?: topActorTracks).mapNotNull {source->
        // Recorded prop motions often bind to path 0 too. Never let one move
        // the actor merely because the original camera was absent.
        val lane=timeline.bodyPreview?.let {body->
            if(source.clips.none {it===body})return@mapNotNull null
            source.copy(clips=listOf(body))
        } ?: source
        val decoded=lane.directorAnimations(driver,animationPaths){maskWarnings+=it}
        if(decoded.any {it.second.localColors!=null})colorLayers+=decoded
        decoded.filter {it.second.hasPoseChannels || it.second.mouthEvents.isNotEmpty()}.takeIf {it.isNotEmpty()}
    }
    private val clips=layers.flatten()
    internal val localBodyLayers get()=clips
    override val animatedNodes=clips.flatMapTo(mutableSetOf()) {it.second.animatedNodes}
    internal val performers=timeline.performers.map {role->
        DirectorMotion(timeline.copy(roots=listOf(role),performers=emptyList()),driver,emptyMap())
    }
    internal fun onStage(t:Float,holdEnd:Boolean=false)=clips.any {it.first.activeAt(t,holdEnd)}
    private val mouthEvents=clips.flatMap {(clip,animation)->
        clip.mouthCues(animation.mouthEvents)
    }.sortedBy {it.first}
    override fun mouthTile(seconds:Float):Int? {
        performers.firstOrNull {it.onStage(seconds,seconds==duration)}?.let {return it.mouthTile(seconds)}
        return mouthEvents.lastOrNull {it.first<=seconds+1e-6f}?.second
    }
    init {
        if(timeline.bodyPreview==null)timeline.requireAuthoredMotion()
        else require(cameraRig.isEmpty() && timeline.canPreviewWithoutCamera && animatedNodes.isNotEmpty()){
            "仅动作预览需要本机角色动作，且不能带入其他镜头"}
        if(verifiedPrimary!=null){
            // A generic "actor" label on a light is not a body. Conversely
            // unknown top-level actor bindings must never be replaced by us.
            val unresolvedActor=topActorTracks.filterNot {lane->verifiedPrimary.confirmedStageLanes.any {it===lane}}
            require(primaryOwnsActorLanes(timeline,unresolvedActor,cameraRig.isNotEmpty())){"本机原演员绑定不明确"}
            val body=driver.meshes.single {m->m.sourceSkin?.let {
                it.first.equals(verifiedPrimary.skin.cab,true) && it.second==verifiedPrimary.skin.id
            }==true && m.bones.size==verifiedPrimary.skinBones}
            val joints=body.bones.toSet()
            require(joints.size>=verifiedPrimary.skinBones/2 && verifiedPrimary.tracks.first().clips.all {clip->
                clips.singleOrNull {it.first===clip}?.second?.animatedNodes?.count {it in joints}
                    ?.let {it>=verifiedPrimary.skinBones/4}==true
            }){"本机原演员绑定不明确"}
        }
        if(clips.isEmpty() && performers.isEmpty()){
            val mask=maskWarnings.firstOrNull()
            if(mask!=null)throw IllegalArgumentException(mask)
            throw NoLocalDirectorPerformer("当前服缺少 EX 角色动作 · ${timeline.name}")
        }
    }
    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val t=seconds.coerceIn(0f,duration)
        performers.firstOrNull {it.onStage(t,t==duration)}?.let {return it.sample(nodes,t)}
        var pose:List<LocalPose>?=null
        fun rest()=nodes.map {LocalPose(it.position,it.rotation,it.scale,it.morphWeights)}
        for(layer in layers) {
            val active=layer.filter {it.first.activeAt(t,t==duration)}
            if(active.isEmpty())continue
            val under=pose
            // Normalize clips *within* a track. Sequential 50% fades otherwise
            // leave a visible 25% of bind pose between two authored poses.
            var total=(1f-active.sumOf {it.first.weight(t).toDouble()}.toFloat()).coerceAtLeast(0f)
            for((clip,anim) in active){
                val weight=clip.weight(t)
                if(weight<=0f)continue
                val b=anim.sampleOver(nodes,clip.local(t),under)
                total+=weight
                val w=weight/total
                pose=if(w>=1f)b else (pose ?: rest()).mapIndexed {i,a->
                    fun mix(a:FloatArray,b:FloatArray,scale:Float=1f)=FloatArray(a.size){a[it]+(scale*b[it]-a[it])*w}
                    val sign=if((0..3).sumOf {(a.rotation[it]*b[i].rotation[it]).toDouble()}<0) -1f else 1f
                    val morph=a.morphWeights?.let {rest->b[i].morphWeights?.let {mix(rest,it)} ?: rest}
                    LocalPose(mix(a.position,b[i].position),qnorm(mix(a.rotation,b[i].rotation,sign)),mix(a.scale,b[i].scale),morph,
                        if(w>=.5f)b[i].visible else a.visible)
                }
            }
        }
        return pose ?: rest()
    }
    internal fun cameraEntryAt(seconds:Float)=cameraRig.entries.filter {it.key.activeAt(seconds,seconds==duration)}.maxByOrNull {it.key.start}
    override fun camera(seconds:Float,aspect:Float):FloatArray? {
        val pair=cameraEntryAt(seconds) ?: return null
        return pair.value.matrix(pair.key.local(seconds),aspect)
    }
}

class LocalCamera(private val nodes:List<RigNode>,private val camera:Int,private val target:Int?,
                  private val animation:UnityAnimation,private val lens:Map<String,Any>,private val constraint:Map<String,Any>?) {
    internal var look:LocalDirectorLighting?=null
    internal var depth:LocalDirectorDepth?=null
    internal var objects:Map<Pair<String,Long>,Int> = emptyMap()
    private val cullingMask=(lens["m_CullingMask"] as? Map<*,*>)?.get("m_Bits") as? Int
    internal val storyInset get()=nodes[camera].path.contains("_RTCam/",true)
    internal val storyMount by lazy {
        val pos=nodes.indices.singleOrNull {nodes[it].parent==0 && nodes[it].name=="POS"}
        if(pos==null || !nodes[camera].path.startsWith(nodes[pos].path+"/") ||
            nodes.none {it.parent==pos && it.name.endsWith("_Mesh",true)})null
        else nodes[pos].let {localMatrix(LocalPose(it.position,it.rotation,it.scale))}
    }
    internal fun acceptsParticle(layer:Int):Boolean {
        val mask=cullingMask ?: return false
        return layer in 0..31 && mask and (1 shl layer)!=0
    }
    internal fun acceptsSceneLayer(layer:Int,actorLayers:Int)=
        localBackdropLayerVisible(cullingMask,lens["m_Enabled"].directorFlag()==true,actorLayers,layer)

    internal fun nativeSceneMount(key:Pair<String,Long>,t:Float,seconds:Float,plan:LocalLampPlan?):FloatArray? {
        var node=objects[key] ?: return null
        val pose=animation.sample(nodes,t)
        var matrix:FloatArray?=null
        while(node>=0){
            // Camera-parented room assets would need the evaluated aim
            // constraint, not only the serialized Transform rotation.
            if(node==camera || node in plan?.unsupported.orEmpty())return null
            val override=plan?.lanes?.get(node)?.sample(seconds,pose[node])
            val active=plan?.active(node,seconds) ?: (
                (override?.value(1,localActivePropertyId) ?: animation.scalar(node,1,localActivePropertyId,t))?.let {it>.5f}
                    ?: (plan?.defaultActive(node,nodes[node].activeSelf) ?: nodes[node].activeSelf))
            if(!active)return null
            val local=localMatrix(override?.pose ?: pose[node])
            matrix=matrix?.let {matrixProduct(local,it)} ?: local
            node=nodes[node].parent
        }
        return matrix?.takeIf {it.all(Float::isFinite)}
    }

    /** Exposed camera effects are attached in the selected camera's local
     * space, not at a guessed world depth or the editor's orbit camera. */
    internal fun cameraMount(key:Pair<String,Long>,t:Float,aspect:Float,seconds:Float=t,plan:LocalLampPlan?=null):LocalParticleSpace? {
        var n=objects[key] ?: return null
        val chain=mutableListOf<Int>()
        while(n!=camera){
            if(n<0 || chain.size>128)return null
            chain+=n
            n=nodes[n].parent
        }
        val world=FloatArray(16)
        Matrix.setIdentityM(world,0)
        var ancestor=camera
        while(ancestor>=0){
            if(plan?.active(ancestor,seconds)==false)return null
            ancestor=nodes[ancestor].parent
        }
        if(chain.isNotEmpty()){
            val pose=animation.sample(nodes,t)
            for(i in chain.asReversed()){
                val enabled=plan?.active(i,seconds) ?: animation.scalar(i,1,localActivePropertyId,t)?.let {it>.5f} ?: nodes[i].activeSelf
                if(!enabled)return null
                val moved=matrixProduct(world,localMatrix(pose[i]))
                moved.copyInto(world)
            }
        }
        val cameraToClip=perspective(t,aspect,target!=null)
        Matrix.scaleM(cameraToClip,0,1f,1f,-1f)
        return LocalParticleSpace(cameraToClip,world)
    }
    fun matrix(t:Float,aspect:Float):FloatArray {
        val poses=animation.sample(nodes,t)
        val world=Array(nodes.size){FloatArray(0)}
        for((i,n) in nodes.withIndex()) {
            val local=localMatrix(poses[i])
            world[i]=if(n.parent<0)local else matrixProduct(world[n.parent],local)
        }
        val m=world[camera]
        val at=target?.let {world[it]}
        val to=if(at!=null)floatArrayOf(at[12],at[13],at[14]) else floatArrayOf(m[12]+m[8],m[13]+m[9],m[14]+m[10])
        val up=if(at!=null)floatArrayOf(0f,1f,0f) else floatArrayOf(m[4],m[5],m[6])
        // Unity uses +Z forward. Reflect both scene and camera into the GL coordinate system.
        val view=FloatArray(16)
        Matrix.setLookAtM(view,0,-m[12],m[13],m[14],-to[0],to[1],to[2],-up[0],up[1],up[2])
        Matrix.scaleM(view,0,-1f,1f,1f)
        return matrixProduct(perspective(t,aspect,at!=null),view)
    }
    private fun perspective(t:Float,aspect:Float,constrained:Boolean):FloatArray {
        val fov=animation.scalar(camera,20,fieldOfViewAttribute,t) ?: lens.f("field of view")
        val projection=FloatArray(16)
        Matrix.perspectiveM(projection,0,fov.coerceIn(1f,178f),aspect,lens.f("near clip plane"),lens.f("far clip plane"))
        val roll=animation.scalar(camera,1183024399,-11,t) ?: (constraint?.get("m_Roll") as? Number)?.toFloat() ?: 0f
        if(constrained)Matrix.rotateM(projection,0,roll,0f,0f,1f)
        return projection
    }
}

internal fun localCamera(lib:UnityLibrary,key:String,clip:UnityObject):LocalCamera {
    val roots=lib.containers().filter {(uri,obj)->obj.classId==1 && uri.substringAfterLast('/').equals("$key.prefab",true)}.toList()
    check(roots.isNotEmpty()){"当前服缺少 EX 镜头预制体 · $key"}
    val exact=roots.filter {it.first.endsWith("/$key/$key.prefab",true)}
    return matchingCamera(lib,exact.ifEmpty {roots}.map {key to it.second},clip)
        ?: error("当前服缺少匹配的 EX 镜头骨架或镜头不唯一 · ${clip.name}")
}

// Do not construct a camera and silently discard its light / depth metadata
// on a tie. Only materialize the unique best root AND Animator binding.
private class CameraBinding(val score:Int,val create:(()->LocalCamera)?)

internal fun matchingCamera(lib:UnityLibrary,roots:List<Pair<String,UnityObject>>,clip:UnityObject,
                            preferred:String?=null,boundRoot:UnityObject?=null):LocalCamera? {
    val groups=if(preferred==null)listOf(roots) else roots.partition {it.first.equals(preferred,true)}.toList()
    for(group in groups){
        var best:CameraBinding?=null
        for((key,root) in group.distinctBy {it.second}){
            if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消加载")
            val candidate=cameraBinding(lib,key,clip,root,boundRoot) ?: continue
            if(best==null || candidate.score>best.score)best=candidate
            else if(candidate.score==best.score)best=CameraBinding(candidate.score,null)
        }
        if(best!=null)return best.create?.invoke()
    }
    return null
}

private fun cameraBinding(lib:UnityLibrary,key:String,clip:UnityObject,root:UnityObject,boundRoot:UnityObject?):CameraBinding? {
    val nodes=mutableListOf<RigNode>()
    val transforms=mutableMapOf<UnityObject,Int>()
    val cameras=mutableMapOf<Int,Pair<UnityObject,UnityObject?>>()
    val lamps=linkedMapOf<Int,Map<String,Any>>()
    val links=LocalLampLinks()
    val depth=LocalDepthBuilder(lib)
    val objects=mutableMapOf<Pair<String,Long>,Int>()
    fun visit(go:UnityObject,parent:Int) {
        val g=go.fields();val name=g["m_Name"] as String
        val components=g["m_Component"].rows().mapNotNull {lib.resolve(go.asset,it["component"].fields())}
        val tr=components.first {it.classId==4};val t=tr.fields()
        val i=nodes.size
        transforms[tr]=i
        objects[go.asset.name.lowercase() to go.id]=i
        nodes+=RigNode(name,parent,if(parent<0)name else nodes[parent].path+"/"+name,t.vector("m_LocalPosition","xyz"),
            t.vector("m_LocalRotation","xyzw"),t.vector("m_LocalScale","xyz"),true,
            activeSelf=g["m_IsActive"].directorFlag() ?: true)
        links.visit(i,go)
        for(component in components){
            links.visit(i,component)
            depth.visit(i,g["m_Layer"] as? Int,component)
        }
        components.singleOrNull {it.classId==108}?.let {light->
            optionalLampInfo {light.fields()}?.let {lamps[i]=it}
        }
        components.singleOrNull {it.classId==20}?.let {c->
            cameras[i]=c to components.singleOrNull {it.classId==1183024399}
        }
        for(child in t["m_Children"].rows()){
            val ct=lib.resolve(tr.asset,child) ?: continue
            val childGo=lib.resolve(ct.asset,ct.fields()["m_GameObject"].fields()) ?: continue
            visit(childGo,i)
        }
    }
    visit(root,-1)
    val rig=NativeActor(key,nodes,emptyList(),emptyMap())
    val rows=clip.fields()["m_ClipBindingConstant"].fields()["genericBindings"].rows()
    val paths=rows.filter {it.i("typeID") in setOf(4,20,1183024399)}.map {it.i("path")}.toSet()
    val lensPaths=rows.filter {it.i("typeID")==20}.map {it.i("path")}.toSet()
    data class Candidate(val cam:Int,val map:Map<Int,Int>,val score:Int,val ambiguous:Boolean)
    val options=mutableListOf<Candidate>()
    for(cam in cameras.keys){
        var ancestor=cam
        while(ancestor>=0){
            val prefix=nodes[ancestor].path
            val map=mutableMapOf<Int,Int>()
            var ambiguous=false
            for(i in nodes.indices){
                val path=nodes[i].path
                if(path!=prefix && !path.startsWith("$prefix/"))continue
                val hash=java.util.zip.CRC32().apply {update(path.removePrefix(prefix).removePrefix("/").toByteArray())}.value.toInt()
                val old=map.put(hash,i) ?: continue
                if(hash in paths && (cameras[i]==null || cameras[i]!=cameras[old]))ambiguous=true
            }
            if((lensPaths.isEmpty() && map.any {it.value==cam && it.key in paths}) || lensPaths.any {map[it]==cam})
                options+=Candidate(cam,map,paths.count {it in map},ambiguous)
            ancestor=nodes[ancestor].parent
        }
    }
    if(boundRoot!=null){
        val animator=objects[boundRoot.asset.name.lowercase() to boundRoot.id] ?: return null
        options.removeAll {it.map[0]!=animator}
    }
    val score=options.maxOfOrNull {it.score} ?: return null
    val choice=options.singleOrNull {it.score==score}?.takeUnless {it.ambiguous} ?: return CameraBinding(score,null)
    return CameraBinding(score){
        val (component,aim)=cameras.getValue(choice.cam)
        val lens=component.fields()
        val constraint=aim?.fields()
        val target=constraint?.takeIf {it.on("m_Enabled") && (it.on("m_Active") || it.on("m_IsContraintActive"))}
            ?.get("m_Sources")?.rows()?.firstOrNull()?.get("sourceTransform")?.fields()
            ?.let {lib.resolve(aim.asset,it)}?.let(transforms::get)
        val animation=UnityAnimation(rig,clip,choice.map)
        LocalCamera(nodes,choice.cam,target,animation,lens,constraint).also {selected->
            val prefix=choice.map[0]?.let {nodes[it].path}
            if(prefix!=null && nodes.count {it.path==prefix || it.path.startsWith("$prefix/")}==choice.map.size){
                selected.objects=objects
                selected.look=localDirectorLighting(nodes,animation,choice.cam,lens,lamps,choice.map,rows,links)
                selected.depth=depth.finish(nodes,animation,choice.cam,lens,clip,choice.map,rows)
            }
        }
    }
}
