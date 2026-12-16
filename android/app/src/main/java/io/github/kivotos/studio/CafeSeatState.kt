package io.github.kivotos.studio

/** A user choice always wins over a mounted actor. An empty edit explicitly means "original
 * role"; it is different from no edit. Native actor objects never enter rememberSaveable. */
internal data class CafeSeatState(
    val ids:Map<String,String> = emptyMap(),
    val actors:Map<String,NativeActor> = emptyMap()
) {
    fun applyEdits(roles:Set<String>,edits:Map<String,String>):CafeSeatState {
        val picked=ids.filterKeys {it in roles}.toMutableMap()
        val current=actors.filterKeys {it in roles}.toMutableMap()
        for((seat,id) in edits)if(seat in roles){
            current.remove(seat)
            if(id.isBlank())picked.remove(seat) else picked[seat]=id
        }
        return CafeSeatState(picked,current)
    }

    fun requireFor(roles:Set<String>,source:GameCatalog,info:String){
        require(ids.keys.all {it in roles} && actors.keys.all {it in roles && it !in ids}){
            "$info · 搭档不属于当前互动动作"
        }
        for((seat,actor) in actors)actor.requireCafeSource(source,"$info · 搭档 $seat")
    }
}

/** Reopening the lead drawer must reflect actor A changes made in an individual partner slot.
 * Never mutate a slot or infer a seat by its current screen index: users may reorder, remove,
 * or reuse it for a different performance. A replacement retains the original motion object. */
internal fun CafeMount?.liveCafeSeats(
    choice:String,variant:Int,slots:List<ActorSlot>,source:GameCatalog?,roster:CafeRoster?
):CafeSeatState {
    val saved=this?.selection ?: return CafeSeatState()
    if(source==null || saved.choice!=choice || saved.variant!=variant)return CafeSeatState()
    val origin="${source.region.name}/${source.version}"
    val ids=mutableMapOf<String,String>()
    val actors=mutableMapOf<String,NativeActor>()
    for((index,seat) in saved.roles.withIndex()){
        val (slot,driver)=partners.getOrNull(index) ?: continue
        if(driver.origin!=origin || slot !in slots || !ownsCafePartner(index))continue
        val now=slot.actor ?: continue
        if(now.origin=="外部 GLB"){
            // An imported file can share a name with a native model. Do not substitute that model.
            actors[seat]=now
            continue
        }
        if(now.origin!=origin || now.key==driver.key)continue
        val previous=saved.partnerIds[seat]
        val choiceId=previous?.takeIf {roster?.models?.get(it)==now.key}
            ?: roster?.models?.entries?.firstOrNull {it.value==now.key}?.key
        // Unlisted but already loaded local actors can still be replayed without an alias.
        if(choiceId!=null)ids[seat]=choiceId else actors[seat]=now
    }
    return CafeSeatState(ids,actors)
}


/** The user can reattach the scene's furniture to another performer from the prop panel.
 * Only retire the free-standing prop that still belongs to this interaction. Visibility and
 * ordinary placement tweaks alone do not turn the prop into a new attachment. */
internal fun CafeMount.releaseCafeProp(props:MutableList<SceneProp>){
    val mounted=prop ?: return
    if(mounted.host==null && mounted.bone.isEmpty() && mounted.mountPivot==null)props.remove(mounted)
    // Retain manually reparented furniture, not the expired performance's effect clock.
    else mounted.releaseCafeParticles()
}

/** Called after removing a slot. Clear all anchors without deleting separately owned props.
 * The old grip correction must not follow a prop when it is later attached to a different bone. */
internal fun detachCafePartner(partner:ActorSlot,slots:List<ActorSlot>,props:List<SceneProp>){
    if(partner in slots)return
    for(slot in slots){
        if(slot.socket?.first===partner)slot.socket=null
        slot.cafe=slot.cafe?.withoutCafePartner(partner)
    }
    for(prop in props)if(prop.host===partner){
        prop.host=null
        prop.bone=""
        prop.mountPivot=null
    }
}

/** Provenance for lazy model B expansion. Do not accept a different full rig with the same
 * key, or hold onto a second copy of its meshes once the scene no longer references it. */
internal class CafeDriverLoader(private val load:()->NativeActor):()->NativeActor {
    @Volatile private var result=java.lang.ref.WeakReference<NativeActor>(null)
    override fun invoke()=load().also {result=java.lang.ref.WeakReference(it)}
    fun produced(actor:NativeActor)=result.get()===actor
}

/** Called on the UI thread after loading B and before replacing slot.driver/playback.
 * An explicit actor-A swap preserves the seat. Merely rebinding the same character by name,
 * changing a track, or detaching a slot must never let the old mount reclaim that slot. */
internal fun transferLoadedCafeDriver(slots:List<ActorSlot>,slot:ActorSlot,previous:RigPlayback,full:NativeActor) {
    val source=previous.driver
    require(slot in slots && slot.playback===previous && slot.actor===previous.actor && slot.driver===source &&
        previous.animation is CafeTrack){"请重新选择演员槽位"}
    require(source.origin==full.origin){"请选择当前服演员"}
    require(source.meshes.isEmpty() && full.meshes.isNotEmpty() && source.key==full.key){"动作文件缺少演员模型"}
    val owners=slots.mapNotNull {owner->
        val mount=owner.cafe ?: return@mapNotNull null
        val index=mount.partners.indexOfFirst {it.first===slot}
        if(!mount.ownsCafePartner(index))return@mapNotNull null
        Triple(owner,mount,index)
    }
    require(owners.size<=1){"搭档不属于当前互动动作"}
    // The lead or a detached slot can still borrow B. Neither transfers any ownership.
    val (owner,mount,index)=owners.singleOrNull() ?: return
    require((source.loadModel as? CafeDriverLoader)?.produced(full)==true){"动作文件缺少演员模型"}
    owner.cafe=mount.copy(partners=mount.partners.mapIndexed {i,pair->if(i==index)slot to full else pair})
}
