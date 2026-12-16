package io.github.kivotos.studio

/** Furniture, pickup and story can impose a root policy while mounted. This is not the
 * user's ordinary-action preference, even when two performances are loaded in a row. */
internal val ActorSlot.ordinaryRoot:Boolean
    get()=rootBeforeScene ?: playback?.edits?.lockedRoot ?: false

internal fun ActorSlot.ordinaryEditsFor(target:NativeActor):RigEdits {
    val old=playback ?: return RigEdits()
    if(target!==old.actor && target.nodes!==old.actor.nodes)return RigEdits()
    val saved=rootBeforeScene ?: return old.edits
    return old.edits.copy(lockedRoot=saved)
}

internal fun ActorSlot.replaysCafe(name:String):Boolean {
    val active=playback ?: return false
    return name==clipName && name !in externalClips && driver===active.driver && actor===active.actor &&
        (cafe!=null || active.animation is CafeTrack)
}

/** Apply the same naming and synthetic clip to both the small driver and a later full model.
 * Clip sampling uses authored paths; only the pairing names are swapped. Keep the exact track
 * object so the partner's original mount and performance clock survive lazy mesh expansion. */
internal fun NativeActor.withCafeMotion(id:String,clip:String,track:CafeTrack):NativeActor {
    val pool=id=="210327" && clip=="CH0219_my_event062_icepool_01"
    val take=RigClip(clip,{track.duration}){track}
    fun bind(raw:NativeActor):NativeActor {
        val names=if(pool){
            val body=Regex("^Bip00[13](?=$|[_. ])",RegexOption.IGNORE_CASE)
            raw.nodes.map {n->n.copy(name=body.replace(n.name){if(it.value.equals("Bip003",true))"Bip001" else "Bip003"})}
        }else raw.nodes
        return NativeActor(raw.key,names,raw.meshes,raw.clips+(clip to take),raw.origin).also {
            it.localLayers=raw.localLayers;it.linkedHaloSocket=raw.linkedHaloSocket
            it.exDrawOrder=raw.exDrawOrder;it.exMaterials=raw.exMaterials;it.exFaces.putAll(raw.exFaces)
            it.face=raw.face;it.motionFace=raw.motionFace
        }
    }
    return bind(this).also {driver->
        driver.loadModel=loadModel?.let {load->CafeDriverLoader {
            val full=load()
            require(full.key==key && full.origin==origin && full.meshes.isNotEmpty()){"动作文件缺少演员模型"}
            require(track.animatedNodes.all {nodes.getOrNull(it)?.path==full.nodes.getOrNull(it)?.path && it in nodes.indices}){
                "动作骨架与补载模型不匹配 · $clip"
            }
            bind(full)
        }}
    }
}
