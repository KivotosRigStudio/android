package io.github.kivotos.studio

import kotlin.math.abs
import java.util.concurrent.CancellationException

/** Bind only verified local source objects; labels are never enough to choose
 * a body. A changed install or an ambiguous controller keeps the original
 * workbench failure. None of these receipts carries meshes or animations. */
internal data class PrimaryRef(val cab:String,val id:Long,val type:Int) {
    fun matches(obj:UnityObject?)=obj!=null && id==obj.id && type==obj.classId &&
        obj.asset.name.equals(cab,true)
}
internal data class PrimaryPart(val clip:PrimaryRef,val at:Float,val length:Float)
internal data class PrimaryLane(val track:PrimaryRef,val parts:List<PrimaryPart>)
internal data class PrimaryReceipt(val actor:String,val cut:String,val duration:Float,val slot:PrimaryRef,
    val prefab:PrimaryRef,val director:PrimaryRef,val playable:PrimaryRef,val animator:PrimaryRef,
    val body:PrimaryRef,val mesh:PrimaryRef,val bodyBones:Int,val bodyLane:PrimaryLane,
    val overrides:List<PrimaryLane>,val exposed:String)

private fun pp(cab:String,id:Long,type:Int)=PrimaryRef("cab-"+cab,id,type)
private val knownPrimaryReceipts=listOf(
    run {
        val show="92c3a49acf435bad9a759685558ca000"
        val prop="7e7120380f6a6d3eb789374f7bb8771d"
        val take="cf429a50b979913e3e7616fbffb98370"
        PrimaryReceipt("ch0069","CH0069_Exs_Cutin",5.633333206f,
            pp(show,6261982622319636417L,114),pp(prop,2549801368729779201L,1),
            pp(prop,2585956421846465537L,320),pp(take,-1414488334159560727L,114),
            pp(prop,6643405823809387521L,95),pp(prop,54397615070280705L,1),
            pp("a65438341acf691d251db6e8df8a2e49",-4688227791021092995L,43),134,
            PrimaryLane(pp(take,-6313110332909797399L,114),listOf(
                PrimaryPart(pp("be9f4c3875d93d11315a89390e28a11b",-2946341129397929986L,74),0f,5.633333206f))),
            listOf(PrimaryLane(pp(take,-1098004309922398231L,114),listOf(
                PrimaryPart(pp(take,4015357312505823209L,74),0f,3.900000095f)))),"378284588")
    },
    run {
        val show="1450383df4b8ba22b248bab45ed7ed20"
        val prop="327c0642eaad36e9fa938f21a5a5b105"
        val anim="5c7266542e58fbc889d66a7144098f44"
        PrimaryReceipt("ch0082","CH0082_EX1_Cutin",9.866666794f,
            pp(show,6000288184372135471L,114),pp(prop,-4263892450983437111L,1),
            pp(prop,-59132265555649335L,320),pp(show,2826943887852137728L,114),
            pp(prop,-5226136304334365495L,95),pp(prop,-2634836457724601143L,1),
            pp("00ad211c0d099d77ad21c214d1898cdc",-3853316394352142025L,43),149,
            PrimaryLane(pp(show,4129198496442838272L,114),listOf(
                PrimaryPart(pp(anim,-1525861769015859431L,74),0f,1.666666627f),
                PrimaryPart(pp(anim,-5343754625783269805L,74),1.666666627f,1.999999881f),
                PrimaryPart(pp(anim,6884783336276010172L,74),3.666666746f,.966666460f),
                PrimaryPart(pp(anim,6797077382631940435L,74),4.633333206f,1.266666412f),
                PrimaryPart(pp(anim,8759891423808048713L,74),5.900000095f,3.966666698f))),
            listOf(PrimaryLane(pp(show,-8211581013678854912L,114),listOf(
                PrimaryPart(pp(show,-8167073193957167872L,74),0f,4.666666508f)))),"1909126083")
    }
)

/** The animation of the prefab mount and the ordinary side actors are separate.
 * The exact inner body uses the outer cut clock, not an adjacent battle clip. */
internal class VerifiedPrimaryPerformer(val source:NativeActor,val control:DirectorClip,
    val director:UnityObject,val target:UnityObject,val tracks:List<DirectorTrack>,
    val paths:Map<Int,Int>,val skin:PrimaryRef,val skinBones:Int,
    val confirmedStageLanes:Set<DirectorTrack>) {
    private var mounting:NativeStageControl?=null
    fun establishMount(lib:UnityLibrary,motion:DirectorMotion) {
        check(mounting==null)
        val slot=requireNotNull(control.controlAsset)
        val raw=requireNotNull(slot.fields()["sourceGameObject"])
        // Native Unity also selects the exact assigned director, then a
        // unique Ex_Root only if the prefab has no matching playable.
        // An unreadable table, repeated entry or bad nonzero PPtr throws.
        val mount=try {
            lib.verifyPrimaryExposureTable(motion,raw.fields())
            lib.nativeBackdropMount(motion,slot,raw)
        }catch(e:Exception){
            if(e is CancellationException || e is InterruptedException)throw e
            throw IllegalStateException("未验证本机原演员挂点",e)
        }
        val verified=NativeStageControl(motion,mount,cinematicOnly=false)
        if(mount!=null){
            // Confirm the actual mount is reachable in the authored camera
            // hierarchy before presenting the slot. Never fall back to origin.
            val checks=motion.timeline.cameraClips.flatMap {clip->
                listOf(clip.start,clip.start+clip.length*.5f,Math.nextDown(clip.start+clip.length))
            }.distinct().filter {t->t in 0f..<motion.duration && motion.cameraEntryAt(t)!=null}
            require(checks.isNotEmpty() && checks.size<=64 && checks.all {t->
                verified.modelAt(t)?.let {it.size==16 && it.all(Float::isFinite)}==true
            }){"未验证本机原演员挂点"}
        }
        mounting=verified
    }
    fun stageControl()=requireNotNull(mounting){"未验证本机原演员挂点"}
    fun modelAt(t:Float):FloatArray?=stageControl().modelAt(t)
}

/** A missing key in a readable, complete table really selects the
 * original canonical default. A missing table, duplicate or malformed key
 * does not establish that the presenter is unparented. */
internal fun primaryVerifiedExposure(table:Map<String,Any>?,property:Any):Map<String,Any>? {
    val rows=requireNotNull(table?.get("m_References")){"未验证本机原演员挂点"}.rows()
    require(rows.all {"first" in it && "second" in it}){"未验证本机原演员挂点"}
    val entries=rows.filter {it["first"]==property}
    require(entries.size<=1){"未验证本机原演员挂点"}
    return entries.singleOrNull()?.getValue("second")?.fields()?.also {value->
        require(value["m_FileID"] is Int && value["m_PathID"] is Long){"未验证本机原演员挂点"}
    }
}

private fun UnityLibrary.verifyPrimaryExposureTable(motion:DirectorMotion,raw:Map<String,Any>) {
    val property=requireNotNull(raw["exposedName"])
    val key=motion.sourceActor.key
    val performer=containers().filter {(path,obj)->obj.classId==1 && path.endsWith("/$key/$key.prefab",true)}
        .map {it.second}.distinct().single()
    val playable=requireNotNull(motion.timeline.playable)
    val directors=mutableListOf<Pair<String,UnityObject>>()
    visitPrefabComponents(this,listOf(performer)){path,obj->if(obj.classId==320)directors+=path to obj}
    val exact=directors.filter {(_,obj)->obj.fields()["m_PlayableAsset"]?.fields()?.let {resolve(obj.asset,it)}===playable}
    val director=if(exact.isNotEmpty())exact.single().second else directors.single {
        it.first.substringAfterLast('/').trim().equals("Ex_Root",true)
    }.second
    val binding=primaryVerifiedExposure(director.fields()["m_ExposedReferences"]?.fields(),property) ?: return
    if(!binding.zeroPointer())require(resolve(director.asset,binding)?.classId==1){"未验证本机原演员挂点"}
}

internal class NoLocalDirectorPerformer(message:String):IllegalArgumentException(message)
private fun uncertain():Nothing=error("本机原演员绑定不明确")
private fun UnityObject.children()=fields()["m_Children"]?.rows().orEmpty()
private fun Map<String,Any>.zeroPointer()=this["m_FileID"]==0 && this["m_PathID"]==0L
private fun preciseClock(a:Float,b:Float)=a.isFinite() && b.isFinite() &&
    abs(a-b)<=maxOf(Math.ulp(a),Math.ulp(b))*2f

internal fun PrimaryLane.accepts(clips:List<DirectorClip>):Boolean =
    clips.size==parts.size && clips.zip(parts).all { (take,expected)->
        expected.clip.matches(take.animation) && preciseClock(take.start,expected.at) &&
            preciseClock(take.length,expected.length) && take.length>0f && take.offset==0f &&
            take.speed==1f && take.noOffset && !take.emptyAnimation
    }

internal fun verifiedPrimaryReceipt(timeline:DirectorAsset,source:NativeActor):PrimaryReceipt? {
    if(source.origin!="CHINA/73" || timeline.bodyPreview!=null || timeline.cameraClips.isEmpty() ||
        timeline.performers.isNotEmpty() || timeline.authoredMotionIssue!=null)return null
    return knownPrimaryReceipts.singleOrNull {it.actor==source.key && it.cut.equals(timeline.name,true) &&
        preciseClock(it.duration,timeline.duration)}
}

internal data class ProvenPrimaryBinding(val receipt:PrimaryReceipt,val control:DirectorClip,
    val director:UnityObject,val target:UnityObject,val parents:List<UnityObject>,val tracks:List<DirectorTrack>)

internal fun primaryOwnsActorLanes(cut:DirectorAsset,topActorTracks:List<DirectorTrack>,hasCamera:Boolean)=
    hasCamera && cut.bodyPreview==null && cut.performers.isEmpty() && topActorTracks.isEmpty()

/** Resolves the complete authored PPtr chain. An exact clip in a different
 * Animator (even one that shares a display name) cannot be the student. */
internal fun UnityLibrary.resolvePrimaryBinding(timeline:DirectorAsset,source:NativeActor):ProvenPrimaryBinding? {
    val spec=verifiedPrimaryReceipt(timeline,source) ?: return null
    val controls=timeline.effects.filter {spec.slot.matches(it.controlAsset)}
    val control=controls.singleOrNull()?.takeIf {spec.prefab.matches(it.control)} ?: uncertain()
    val prefab=requireNotNull(control.control)
    val slot=requireNotNull(control.controlAsset)
    val opts=slot.fields()
    val exposed=opts["sourceGameObject"]?.fields() ?: uncertain()
    require(opts["updateDirector"].directorFlag()==true && opts["active"].directorFlag()==true &&
        exposed["exposedName"]?.toString()==spec.exposed && exposed["defaultValue"]?.fields()?.zeroPointer()==true &&
        resolve(slot.asset,opts["prefabGameObject"].fields())===prefab &&
        control.start==0f && control.offset==0f && control.speed==1f && preciseClock(control.length,timeline.duration)){
        "本机原演员绑定不明确"
    }
    fun components(go:UnityObject)=go.fields()["m_Component"].rows().mapNotNull {
        resolve(go.asset,it["component"].fields())
    }
    val director=components(prefab).singleOrNull(spec.director::matches) ?: uncertain()
    val activeDirectors=linkedSetOf<UnityObject>()
    visitPrefabComponents(this,listOf(prefab)){_,component->
        if(component.classId==320 && component.fields()["m_Enabled"].directorFlag()==true)
            activeDirectors+=component
    }
    if(activeDirectors.singleOrNull()!==director)uncertain()
    val settings=director.fields()
    if(settings["m_Enabled"].directorFlag()!=true ||
        resolve(director.asset,settings["m_GameObject"].fields())!==prefab)uncertain()
    val playable=resolve(director.asset,settings["m_PlayableAsset"].fields())?.takeIf(spec.playable::matches)
        ?: uncertain()
    val bindings=linkedMapOf<UnityObject,MutableList<UnityObject?>>()
    for(row in settings["m_SceneBindings"]?.rows().orEmpty()){
        val track=resolve(director.asset,row["key"].fields()) ?: continue
        bindings.getOrPut(track){mutableListOf()}+=resolve(director.asset,row["value"].fields())
    }
    val seen=mutableSetOf<UnityObject>()
    val matched=linkedMapOf<PrimaryRef,DirectorTrack>()
    val expected=listOf(spec.bodyLane)+spec.overrides
    var animator:UnityObject?=null
    var body:UnityObject?=null
    fun animatorOwner(a:UnityObject):UnityObject?=a.fields()["m_GameObject"]?.fields()?.let {resolve(a.asset,it)}
    fun walk(track:UnityObject,inherited:UnityObject?,muted:Boolean,depth:Int){
        if(depth>32 || seen.size>=256 || !seen.add(track))uncertain()
        val f=track.fields()
        val off=muted || f["m_Muted"].directorFlag()==true
        val refs=bindings[track].orEmpty()
        val typed="m_InfiniteClip" in f || "m_TrackOffset" in f
        val own=if(refs.isEmpty() && typed)inherited else refs.singleOrNull()?.takeIf {it.classId==95}
        val pinned=expected.singleOrNull {it.track.matches(track)}
        if(pinned!=null){
            if(off || !typed || !spec.animator.matches(own))uncertain()
            if(pinned==spec.bodyLane){
                if(refs.size!=1 || inherited!=null || animator!=null)uncertain()
                animator=own
                body=animatorOwner(requireNotNull(own))?.takeIf(spec.body::matches) ?: uncertain()
                if(components(requireNotNull(body)).count {it===own}!=1)uncertain()
            }else if(refs.isNotEmpty() || inherited!==animator)uncertain()
            val decoded=readDirectorTrack(track,includeChildren=false) ?: uncertain()
            val adjusted=decoded.clips.map {it.within(control) ?: uncertain()}
            if(!pinned.accepts(adjusted) || matched.put(pinned.track,decoded.copy(kind="角色",clips=adjusted))!=null)
                uncertain()
        }else if(!off && spec.animator.matches(own) && typed){
            // An unreviewed channel on the same animator is not safely discardable.
            uncertain()
        }
        for(ref in track.children())resolve(track.asset,ref)?.let {walk(it,own?.takeIf {typed},off,depth+1)} ?: uncertain()
    }
    for(ref in playable.fields()["m_Tracks"].rows())resolve(playable.asset,ref)?.let {walk(it,null,false,0)} ?: uncertain()
    if(matched.keys.toList()!=expected.map {it.track})uncertain()
    val target=body ?: uncertain()
    val parents=controlParents(target,prefab)
    // Activation on the verified source hierarchy is not proven for these
    // cases; a gate for a *different* companion is left untouched.
    for((track,values) in bindings)if("m_PostPlaybackState" in track.fields() &&
        values.any {it===target || it in parents})uncertain()
    return ProvenPrimaryBinding(spec,control,director,target,parents,matched.values.toList())
}

internal fun UnityLibrary.verifiedPrimary(timeline:DirectorAsset,source:NativeActor):VerifiedPrimaryPerformer? {
    val actual=resolvePrimaryBinding(timeline,source) ?: return null
    val rig=boundRig(actual.target,actual.parents,source.origin,emptySet(),source.key)
    val spec=actual.receipt
    val meshes=rig.actor.meshes.filter {m->m.sourceSkin?.let {
        it.first.equals(spec.mesh.cab,true) && it.second==spec.mesh.id
    }==true && m.bones.size==spec.bodyBones && m.parts.any {it.texture!=null && it.indices.isNotEmpty()}}
    if(meshes.size!=1)uncertain()
    return VerifiedPrimaryPerformer(rig.actor,actual.control,actual.director,actual.target,actual.tracks,rig.paths,spec.mesh,spec.bodyBones,
        provenPrimaryStageLanes(timeline,source))
}


private fun primaryIdentity()=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)

/** Attach a translated root to the exact original origin, without applying
 * the donor's animated orientation twice or rescaling a different student. */
internal fun primaryBorrowedOrigin(authored:FloatArray,root:LocalPose):FloatArray {
    require(authored.size==16 && authored.all(Float::isFinite) && root.position.size==3 &&
        root.position.all(Float::isFinite)){"未验证本机原演员挂点"}
    return primaryIdentity().also {for(i in 0..2)it[12+i]=authored[12+i]-root.position[i]}
}

/** Keep the resolved external parent as a complete affine transform (it may
 * rotate/scale). RigPlayback already retargets world rotation deltas inside
 * the prefab, so only align its receiver root origin within this mount. */
internal fun DirectorMotion.primaryStagePlacement(member:StageMember,t:Float,root:()->LocalPose):FloatArray? {
    shotMount?.let {return it.modelAt(t)}
    val primary=verifiedPrimary ?: return null
    if(t<0f || t>=duration || member.anchor?.host?.playback?.animation?.localDirector===this)return null
    val external=requireNotNull(primary.modelAt(t)){"未验证本机原演员挂点"}
    if(member.playback.actor===sourceActor)return external
    val anchor=primary.paths.getValue(0)
    // A mount alone may move a static substitute. It is not evidence that
    // this student's rig actually accepted the original animated bones.
    require(member.playback.pairs.any {it!=null && it!=anchor && it in animatedNodes}){"本机原演员绑定不明确"}
    val local=sample(sourceActor.nodes,t)
    var node=anchor
    var world=localMatrix(local[node])
    while(sourceActor.nodes[node].parent>=0){
        node=sourceActor.nodes[node].parent
        world=matrixProduct(localMatrix(local[node]),world)
    }
    return matrixProduct(external,primaryBorrowedOrigin(world,root())).also {m->
        require(m.all(Float::isFinite)){"未验证本机原演员挂点"}
    }
}
