package io.github.kivotos.studio

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal fun NativeActor.canReuseForRecast(identity:String,retired:Set<NativeActor>)=
    origin==identity && this !in retired

internal data class RecastResult(
    val slots:List<ActorSlot>,val props:List<SceneProp> = emptyList(),
    val message:String,val chain:Boolean=false
)

/** One load transaction. All caches in this object die with the request.
 * No request writes a game asset to disk or falls back to a different region. */
internal class RecastLocal(
    private val app:Context,private val studio:StudioWeb,private val index:RecastIndex,
    private val request:RecastRequest,prior:List<ActorSlot>,private val selected:Int,
    private val jointFiles:Map<String,Uri>,
    private val retired:Set<NativeActor> = emptySet(),
) {
    private val catalog=studio.catalog
    private val region=catalog.region
    private val identity="${region.name}/${catalog.version}"
    private val device=studio.files
    private val actors=mutableMapOf<String,NativeActor>()
    private val drivers=mutableMapOf<String,NativeActor>()
    private val previous=prior.map {PriorRole(it.recast?.role,it.actor,-it.place.x)}
    private val previousStory=prior.mapNotNull {it.recast?.takeIf {role->role.scene==request.id}?.storyPlayable}.distinct()
    private val current=previous.getOrNull(selected)?.actor
    private val playerCatalog by lazy {device.playerCatalog(region)}
    private val externalMotions=mutableMapOf<String,Map<String,RigClip>>()
    private val notes=linkedSetOf<String>()

    init {
        for(slot in prior)for(rig in listOfNotNull(slot.actor,slot.driver))if(rig.canReuseForRecast(identity,retired)){
            if(rig.meshes.isNotEmpty())actors[rig.key]=rig
            drivers[rig.key]=rig
        }
    }

    private fun checkpoint() {
        if(Thread.currentThread().isInterrupted)throw CancellationException("已取消加载")
    }
    private fun actor(key:String):NativeActor {
        checkpoint()
        require(key.isNotBlank()){"请先选择角色 A"}
        return actors.getOrPut(key){studio.loadLocalActor(key)}
    }
    private fun driver(key:String):NativeActor {
        checkpoint()
        return actors[key] ?: drivers.getOrPut(key){studio.loadLocalActor(key,motionOnly=true)}
    }
    private fun driver(take:RecastTake,visible:NativeActor):NativeActor =
        take.skeletonFor(catalog)?.let {driver(it)} ?: visible
    private fun cast(roles:List<RecastSeat>):List<NativeActor> {
        val carried=if(request.keepCast)carryRecast(previous,selected,roles.map {it.role}) else emptyList()
        return roles.mapIndexed {i,role->
            val explicit=request.overrides[role.role]
            val kept=carried.getOrNull(i) ?: current?.takeIf {role.original.isEmpty()}
            when {
                explicit!=null->actor(explicit)
                kept==null->actor(role.original)
                kept.canReuseForRecast(identity,retired) || kept.origin=="外部 GLB"->kept
                else->actor(kept.key)
            }
        }
    }

    private fun dependencies(target:String):List<String> = try {
        unityDependencies(playerCatalog,region,listOf(target)).single()
    } catch(e:IllegalArgumentException) {
        if(e.message?.contains("目录缺少资源")!=true)throw e
        emptyList()
    }

    private fun stageDependencies(show:RecastShow):Map<String,List<String>> {
        val chapter=storyChapter(show.name) ?: return emptyMap()
        val keys=index.shows.asSequence().filter {it.story && storyChapter(it.name)==chapter}
            .map {"/"+it.name+".prefab"}.plus("/"+chapter+".prefab").distinct().toList()
        // Only the installed Addressables index can grant these extra lazy dependencies.
        return unityDependencyIndex(playerCatalog,region,keys)
    }

    private fun take(clip:RecastTake,rig:NativeActor):SampledAnimation {
        checkpoint()
        fun from(clips:Map<String,RigClip>):SampledAnimation? {
            val chosen=exactRecastClip(clips.keys,clip.name,clip.rig,rig.key) ?: return null
            val motion=clips.getValue(chosen).open(rig)
            require(motion.duration.isFinite() && motion.duration>0f){"本机动画时间无效 · ${clip.name}"}
            require(usableRecastNodes(motion.animatedNodes,rig.nodes.map {it.parent},clip.skeletonFor(catalog)==null)){"本机动画缺少可用轨道 · ${rig.key} · ${clip.name}"}
            return motion
        }
        from(rig.clips)?.let {return it}
        // Supplemental field, formation and joint clips can live outside the model's own package.
        val targets=dependencies("/${clip.name}.anim")
        val owner=targets.firstOrNull()?.let {name->
            requireNotNull(catalog.byName[name]?.takeIf {it.available}){
                "${region.label} · ${rig.key} · ${clip.name} · 缺少依赖包 $name"
            }
        }
        val candidates=(listOfNotNull(owner)+localClipCandidates(catalog,clip)).distinctBy {it.path}
        for(bundle in candidates) {
            checkpoint()
            val loaded=externalMotions[bundle.name] ?: device.library(catalog,listOf(bundle)).animationClips()
            val value=from(loaded) ?: continue
            // Retain only successfully selected bundles. A failed broad lookup stays bounded in memory.
            externalMotions[bundle.name]=loaded
            return value
        }
        error("${region.label} · ${rig.key} · 当前服缺少所选片段 · ${clip.name}")
    }

    private fun slot(
        role:RecastSeat,visible:NativeActor,rig:NativeActor,motion:SampledAnimation,
        name:String,place:Placement=Placement(),story:Boolean=false,hideProps:Boolean=false,
    ):ActorSlot {
        val initial=RigPlayback(visible,rig,motion,RigEdits(lockedRoot=true,exCamera=request.useCamera))
        val first=when(motion){
            is RecastTrack->motion.parts.firstOrNull()?.at ?: 0f
            is CafeTrack->motion.firstEntry
            else->0f
        }
        initial.pose(first)
        return ActorSlot(place).apply {
            actor=visible;driver=rig;clipName=name;playback=initial
            recast=RecastRole(request.id,role.role,role.original,first)
            weapon=Equipment(if(story && rig.meshes.isNotEmpty())"B" else "隐藏")
            if(hideProps)for(model in listOf(visible,rig))for(key in model.propGroups.keys){
                if(key!="weapon" && key!="halo")hiddenProps[key]=true
            }
        }
    }
    private var mountedStory:SceneProp?=null
    private inner class StorySet(
        val scene:LocalStory,val roles:List<RecastTake>,val clock:StoryClock
    ) {
        fun actorAt(i:Int,key:String,original:String):RecastSeat {
            val source=roles[i].skeleton
            val originalKey=when {
                original.isNotEmpty()->original
                scene.hasRig(source)->source
                else->""
            }
            if(originalKey==source && source !in actors && scene.hasRig(source) &&
                key !in request.overrides && !request.keepCast){
                actors[source]=scene.rig(source,identity,skeletonOnly=false)
            }
            return RecastSeat(key,originalKey)
        }
        fun bind(i:Int,target:NativeActor):Pair<NativeActor,SampledAnimation>{
            val source=roles[i]
            val key=source.skeleton
            val skeleton=actors[key] ?: drivers[key] ?: if(scene.hasRig(key))scene.rig(key,identity)
                else driver(source,target)
            val obj=scene.lanes.getValue(source.rig).first {it.second.id==source.id}.first.animation
            val motion=UnityAnimation(skeleton,requireNotNull(obj))
            require(motion.duration.isFinite() && motion.duration>0f &&
                usableRecastNodes(motion.animatedNodes,skeleton.nodes.map {it.parent},source.skeletonFor(catalog)==null)){
                "${region.label} · ${source.name} · 本机动画缺少可用轨道"
            }
            return skeleton to motion
        }
        fun withCamera(motion:RecastTrack):RecastTrack =
            if(scene.cameras.isEmpty())motion else RecastCameraTrack(motion.parts,motion.duration,scene.cameras,clock)
    }

    /** A solo and a matched lineup use a local inverse Director clock. Sharing
     * a source name alone is insufficient: every requested role must have the
     * same authored edits. Mixed shots retain their independent loop-free takes. */
    private fun storySet(takes:List<RecastTake>):StorySet? {
        val (show,roles)=index.sharedSet(takes) ?: return null
        if(show.supplemental){
            require(!request.requireCamera){"${show.name} · 原服没有匹配的剧情镜头"}
            return null
        }
        val detail="${region.label} · ${show.name}"
        val scene=try {
            readLocalStory(device,catalog,show,index,dependencies("/${show.name}.playable"),
                request.requireCamera,request.includeBackground,roles.mapTo(mutableSetOf()){it.rig}){stageDependencies(show)}
        }catch(e:Exception){
            if(e is CancellationException || e is SecurityException || e is InterruptedException ||
                request.requireCamera)throw e
            // A named AnimationClip can still exist independently. Keep the
            // specific reason for the absent set visible, never invent a shot.
            notes+=e.message ?: "$detail · 未找到本机剧情场景"
            return null
        }
        val clock=scene.clockFor(roles)
        if(clock==null){
            require(!request.requireCamera){"$detail · 片段不在同一镜头"}
            notes+="片段不在同一镜头"
            return null
        }
        notes.addAll(scene.notes)
        mountedStory=scene.background?.also {prop->
            val stage=prop.motion.animation as? StoryEnvironment
            if(stage!=null)prop.motion=RigPlayback(prop.rig,prop.rig,stage.forTake(clock))
        }
        return StorySet(scene,roles,clock)
    }

    private fun single(clip:RecastTake):List<ActorSlot> {
        val phases=if(request.chain)index.chain(clip) else listOf(clip)
        val set=if(phases.size==1)storySet(phases) else null
        val role=set?.actorAt(0,"main",clip.actor) ?: RecastSeat("main",clip.actor)
        val visible=cast(listOf(role)).single()
        val bound=set?.bind(0,visible)
        val original=clip.skeletonFor(catalog)
        val skeleton=bound?.first ?: if(clip.category=="model" && original!=null && catalog.hasModel(original))
            actor(original) else driver(clip,visible)
        val story=clip.category in setOf("takes","aliases","model")
        val timed=sequentialRecast(bound?.let {listOf(it.second)} ?: phases.map {take(it,skeleton)})
        val selectedMotion=set?.withCamera(timed) ?: timed
        val pickup=clip.category=="formation"
        val main=slot(role,visible,skeleton,selectedMotion,clip.name,story=story,
            hideProps=pickup || clip.category=="idle" || clip.category=="gesture")
        if(pickup){
            val idle=index.pairedIdle(clip)
            val rest=idle?.let {
                val idleRig=driver(it,visible)
                val motion=take(it,idleRig)
                RigPlayback(visible,idleRig,motion,RigEdits(lockedRoot=true)).also {play->play.pose(0f)}
            }
            main.pickup=PickupSession(main,requireNotNull(main.playback),clip.name,rest,idle?.name.orEmpty())
        }
        return listOf(main)
    }

    private fun lineup(pair:RecastShow?=null):List<ActorSlot> {
        val takes=if(pair!=null)index.pairedTakes(pair) else request.lineup.map {id->requireNotNull(index.byId[id]){"当前服缺少所选片段 · $id"}}
        val group=index.matchedGroup(takes)
        val set=storySet(takes)
        val roles=pair?.seats ?: takes.mapIndexed {i,c->set?.actorAt(i,"seat${i+1}",c.actor) ?: RecastSeat("seat${i+1}",c.actor)}
        val targets=cast(roles)
        val pairs=takes.mapIndexed {i,clip->set?.bind(i,targets[i]) ?: driver(clip,targets[i]).let {it to take(clip,it)}}
        val rigs=pairs.map {it.first}
        val motions=lineupTracks(pairs.map {it.second}).map {set?.withCamera(it) ?: it}
        return roles.mapIndexed {i,seat->
            val motion=takes[i]
            val placement=if(set!=null || pair!=null)Placement() else recastPlacement(group?.id,motion.rig,i,roles.size)
            slot(seat,targets[i],rigs[i],motions[i],motion.name,placement,
                story=motion.category=="takes",hideProps=motion.category in setOf("formation","idle","gesture"))
        }
    }

    private fun group(show:RecastShow):List<ActorSlot> {
        val seats=show.screenSeats()
        val targets=cast(seats)
        val slots=seats.mapIndexed {i,seat->
            val phases=index.groupPhases(seat.role)
            val rig=driver(phases.first(),targets[i])
            val chain=ClipChain(phases.map {take(it,rig)},joint=true,enabled=true)
            slot(seat,targets[i],rig,chain,phases.first().name,
                recastPlacement(show.id,seat.role,i,show.seats.size)).also {
                it.jointClips=phases.first().name to phases.last().name
            }
        }
        updateClipChains(slots,true)
        return slots
    }

    /** Unlike a Café mount on one actor, the Recast tab replaces the entire performance.
     * All seats and the owned furniture are resolved and posed before publishing any slot. */
    private fun furniture():Pair<List<ActorSlot>,List<SceneProp>> {
        val path=request.id.split('/')
        require(path.size==3 && path.first()=="furniture"){"选角与演出角色不符"}
        val item=studio.cafeCatalog.singleOrNull {it.getString("id")==path[1]}
            ?: error("本机未安装此资源 · "+path[1])
        val variant=path.last().toIntOrNull()
        require(variant!=null && variant.toString()==path.last() && variant in 0 until item.getJSONArray("motions").length()){"选角与演出角色不符"}
        val seats=item.cafeRecastRoles(variant)
        require(seats.size in 1..4){"选角与演出角色不符"}
        val carried=if(request.keepCast)carryRecast(previous,selected,seats.map {it.key}) else emptyList()
        val overrides=seats.mapIndexedNotNull {i,seat->
            val kept=carried.getOrNull(i)
            val replacement=request.overrides[seat.key]?.let(::actor) ?: when {
                kept==null->null
                kept.canReuseForRecast(identity,retired) || kept.origin==cafeImported->kept
                else->actor(kept.key)
            }
            replacement?.let {seat.key to it}
        }.toMap()
        checkpoint()
        val scene=studio.cafeRecast(item,variant,request.language,overrides)
        val parts=listOf(scene.lead)+scene.partners
        require(parts.size==seats.size){"选角与演出角色不符"}
        val origin=Placement()
        val slots=parts.mapIndexed {i,part->
            checkpoint()
            val role=RecastSeat(seats[i].key,part.driver.key)
            slot(role,part.actor,part.driver,part.animation,part.clip,cafePlacement(origin,part.offset))
        }
        val lead=slots.first()
        scene.prop?.place=origin
        lead.cafe=CafeMount(scene.prop,slots.drop(1).map {it to requireNotNull(it.driver)},
            origin,lead.place,scene.exclude,cafeSelection(item,null,null,emptyList(),variant,emptyMap()))
        notes+=scene.status
        return slots to listOfNotNull(scene.prop)
    }

    private fun skill():List<ActorSlot>{
        val path=request.id.split('/')
        require(path.size==3 && path[0] in setOf("ex","battle")){"选角与演出角色不符"}
        val donor=studio.students.singleOrNull {it.getString("id")==path[1]}
            ?: error("${region.label} · 当前服缺少所选片段 · ${request.id}")
        val ex=path[0]=="ex"
        val entries=exEntries(donor,if(ex)"cutins" else "battles")
        val number=path.last().toIntOrNull()
        require(number!=null && number.toString()==path.last() && number in entries.indices){"选角与演出角色不符"}
        val name=entries[number].getString("source")
        val key=studio.localKey(donor)
        checkpoint()
        val battle=if(ex)request.battleTail else name
        val label=listOfNotNull(name,request.battleTail).joinToString(" → ")
        val (source,motion)=studio.readStageMotion(catalog,key,name.takeIf {ex},battle)
        require(source.origin==identity && source.key.equals(key,true)){"请选择当前服演员"}
        actors[source.key]=source
        val role=RecastSeat("main",source.key)
        val target=cast(listOf(role)).single()
        notes+=label
        notes.addAll(motion.localDirector?.controlWarnings.orEmpty())
        return listOf(slot(role,target,source,motion,label,story=true))
    }

    private fun joint(id:String):List<ActorSlot> {
        val ride=id.takeIf {it in rideClips}
        val original=studio.combinations.single {it.getString("id")==if(ride==null)id else "toramaru"}
        val combo=if(ride==null)original else JSONObject(original.toString()).apply {
            val members=getJSONArray("members")
            for(i in 0 until members.length())members.getJSONObject(i)
                .put("start",if(i==0)"SM015601_$ride" else ride).put("end","")
        }
        val slots=readJointSlots(app,studio,combo,jointFiles)
        val roles=slots.mapIndexed {i,s->RecastSeat("seat${i+1}",requireNotNull(s.actor).key)}
        val targets=if(request.keepCast || request.overrides.isNotEmpty())cast(roles) else emptyList()
        slots.forEachIndexed {i,slot->
            slot.recast=RecastRole(request.id,roles[i].role,roles[i].original)
            targets.getOrNull(i)?.let {target->
                val old=requireNotNull(slot.playback)
                val play=RigPlayback(target,old.driver,old.animation,old.edits)
                play.pose(0f)
                slot.actor=target;slot.playback=play
            }
        }
        return slots
    }

    private fun localStory(show:RecastShow):Pair<List<ActorSlot>,List<SceneProp>> {
        val scene=readLocalStory(device,catalog,show,index,dependencies("/${show.name}.playable"),
            request.requireCamera,request.includeBackground,exactStorySource=true){stageDependencies(show)}
        // Some non-student roles (for example EN0012) exist only in the
        // director prefab. Never fill them silently with an unrelated cast.
        val originalSeats=show.seats.map {role->
            if(role.original.isNotEmpty())role else {
                val key=scene.lanes.getValue(role.role).first().second.skeleton
                if(scene.hasRig(key) && role.role !in request.overrides && !request.keepCast){
                    actors[key]=scene.rig(key,identity,skeletonOnly=false)
                    drivers[key]=actors.getValue(key)
                }
                role.copy(original=key)
            }
        }
        val targets=cast(originalSeats)
        notes.addAll(scene.notes)
        val slots=show.seats.mapIndexed {i,role->
            val lane=scene.lanes.getValue(role.role)
            val key=lane.first().second.skeleton
            val rig=drivers[key]?.takeIf {it.meshes.isNotEmpty()} ?: actors[key] ?: when {
                scene.hasRig(key) -> scene.rig(key,identity)
                else -> driver(key)
            }
            val parts=lane.map {(clip,asset)->
                val animation=UnityAnimation(rig,requireNotNull(clip.animation))
                require(animation.animatedNodes.isNotEmpty()){"${region.label} · ${show.name} · ${asset.name} · 本机动画缺少可用轨道"}
                RecastPart(animation,clip.start,clip.length,clip.offset,clip.speed)
            }
            val motion=if(scene.cameras.isEmpty())RecastTrack(parts,scene.duration)
                       else RecastCameraTrack(parts,scene.duration,scene.cameras)
            slot(originalSeats[i],targets[i],rig,motion,show.name,story=true).also {member->
                member.recast=member.recast?.copy(storyPlayable=scene.storyPlayable)
            }
        }
        return slots to listOfNotNull(scene.background)
    }

    /** Re-open just the authored set when its background is requested later.
     * A missing prop never restages the cast, loses edits, or changes the playhead. */
    fun backgroundOnly():SceneProp {
        require(request.includeBackground)
        val show=index.byShow[request.id]?.takeIf {it.story}
        val prop=if(show!=null) {
            readLocalStory(device,catalog,show,index,dependencies("/${show.name}.playable"),
                requireCamera=false,includeBackground=true,exactStorySource=true,
                expectedPlayable=if(isNativeStory01a(show.name))requireNotNull(previousStory.singleOrNull()) else null){stageDependencies(show)}.background
        }else{
            val takes=if(request.id==RECAST_LINEUP)request.lineup.mapNotNull(index.byId::get)
                else listOfNotNull(index.byId[request.id])
            require(request.id!=RECAST_LINEUP || takes.size==request.lineup.size){"选角与演出角色不符"}
            storySet(takes)
            mountedStory
        }
        checkpoint()
        return requireNotNull(prop){"未找到本机剧情场景"}.also {it.storyOwner=request.id}
    }

    fun load():RecastResult {
        val show=index.byShow[request.id]
        val recording=index.byId[request.id]
        val name=show?.name ?: recording?.name ?: request.id.substringAfter('/')
        var objects:List<SceneProp> = emptyList()
        val result=when {
            request.id==RECAST_LINEUP->lineup()
            request.id.startsWith("ex/") || request.id.startsWith("battle/")->skill()
            request.id.startsWith("furniture/")->furniture().let {objects=it.second;it.first}
            request.id.startsWith("combo/")->joint(request.id.substringAfter('/'))
            show?.supplemental==true->lineup(show)
            show?.story==true->localStory(show).let {objects=it.second;it.first}
            show!=null->group(show)
            recording!=null->single(recording)
            else->error("当前服缺少所选片段 · ${request.id}")
        }
        checkpoint()
        require(result.size in 1..4)
        require(request.overrides.keys.all {key->result.any {it.recast?.role==key}}){"选角与演出角色不符"}
        val props=objects+listOfNotNull(mountedStory)
        if(show?.story==true || mountedStory!=null)props.forEach {it.storyOwner=request.id}
        return RecastResult(result,props,
            (listOf(region.label,name)+notes).joinToString(" · "),result.any {(it.playback?.animation as? ClipChain)?.enabled==true})
    }
}
