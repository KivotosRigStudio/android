package io.github.kivotos.studio

// A model archive can start with accessory-only tracks, or its sole *_Normal_Idle
// can belong to a vehicle. Only rank exact actor captions, and only when a curve
// binds to a body joint shared by A and B. Manual choices never enter this route.
private val preferredBodyTakes=listOf("normal_idle","cafe_idle","cafe_walk","cafe_reaction","move_ing")
private val bodyJoint=Regex("""bip001_(?:pelvis|spine\d*|neck|head|[lr]_(?:upperarm|forearm|thigh|calf|foot|hand))""")

private fun NativeActor.sharedBodyNodes(recipient:NativeActor?):Set<Int> {
    if(recipient==null || origin!=recipient.origin || key==recipient.key ||
        !(origin.startsWith("CHINA/") || origin.startsWith("JAPAN/")))return emptySet()
    val receiving=recipient.nodes.mapNotNullTo(hashSetOf()){canonical(it.name).takeIf(bodyJoint::matches)}
    return nodes.indices.filterTo(hashSetOf()){canonical(nodes[it].name) in receiving}
}

/** Implicit defaults may land on a camera or an empty class-74 record. Only automatic
 * choices may try another listed take; an explicit click is never silently redirected. */
internal fun NativeActor.defaultOrdinaryTake(
    preferred:String, candidates:Collection<String>, recipient:NativeActor?=null, open:(String)->SampledAnimation
):Pair<String,SampledAnimation> {
    fun usable(name:String):SampledAnimation? {
        checkStudioDecode()
        if(isKnownLocalArisCameraPick(key,origin,name,false))return null
        val take=open(name) // Propagate real resource/decoder errors, only skip unusable tracks.
        try {take.requireUsableOrdinaryTake()} catch(_:IllegalArgumentException){return null}
        return take
    }
    val shared=sharedBodyNodes(recipient)
    val tried=mutableMapOf<String,SampledAnimation?>()
    if(shared.isNotEmpty()){
        val exact=candidates.groupBy {cleanClip(clipCaption(it,key))}
        for(caption in preferredBodyTakes)for(name in exact[caption].orEmpty()){
            val take=usable(name)
            tried[name]=take
            if(take!=null && take.animatedNodes.any {it in shared})return name to take
        }
    }
    // No proven transfer: keep the old valid fallback, including a static or face-only pose.
    val choices=sequenceOf(preferred)+candidates.asSequence().filter {it!=preferred && !it.contains("cutin",true)}
    for(name in choices){
        val take=if(name in tried)tried[name] else usable(name)
        if(take!=null)return name to take
    }
    throw IllegalArgumentException("$key · 没有可用的普通动作轨道")
}
