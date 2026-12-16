package io.github.kivotos.studio

/** Draw list for local EX tracks, independent from who drives the viewport.
 * Input must be the raw stage slots and equipment, not a previous frame. */
internal class LocalDirectorStage {
    private val copies=mutableMapOf<RigPlayback,List<RigPlayback>>()
    private val inheritedProps=mutableMapOf<RigPlayback,LocalDirectorEmbeddedProps>()

    fun members(actors:List<StageMember>,seconds:Float,studioBackdropHost:StageMember?=null):List<StageMember> {
        if(copies.isNotEmpty())copies.keys.retainAll {p->actors.any {it.only==null && it.playback===p}}
        if(inheritedProps.isNotEmpty())inheritedProps.keys.retainAll {p->actors.any {it.only==null && it.playback===p}}
        if(actors.none {it.only==null && it.playback.animation.localDirector!=null})return actors
        val drawn=ArrayList<StageMember>(actors.size)
        val extras=mutableListOf<StageMember>()
        var backdrop:StageMember?=null
        for(host in actors){
            // An equipment-only member can reuse the actor playback, but must
            // not spawn a second copy of that actor's background.
            val p=host.playback
            val local=p.animation.localDirector
            val t=if(host.sync)seconds else 0f
            if(host.only!=null || local==null || t<0f || t>=local.duration){
                drawn+=host
                continue
            }
            if(host===studioBackdropHost)backdrop=local.localBackdropMember(host,t)
            val carried=inheritedProps.getOrPut(p){LocalDirectorEmbeddedProps(p,local)}
            val replacement=carried.replacement(host)
            if(local.performers.isEmpty())drawn+=replacement
            // Every instance uses the selected actor and follows the same edits and placement.
            if(local.performers.isNotEmpty() || local.localControls.copies.isNotEmpty()){
                val instances=copies.getOrPut(p){
                    (local.performers+local.localControls.copies).map {RigPlayback(p.actor,p.driver,it,p.edits)}
                }
                for(instance in instances){
                    val active=when(val motion=instance.animation){
                        is DirectorMotion->motion.onStage(t)
                        is LocalDirectorCopyTrack->motion.partAt(t)!=null
                        else->false
                    }
                    if(active)drawn+=replacement.copy(playback=instance)
                }
            }
            // StagePose.model uses the same anchor, local Placement and clock
            // in both camera modes. A source-bone inverse belongs to equipment,
            // not to a control prefab's unrelated rig.
            extras+=carried.members(host,actors,t)
            val mount=host.anchor
            if(mount?.source==null || mount.pivot!=null){
                for(extra in p.animation.directorProps(host,t,allowSceneControl=host===studioBackdropHost))extras+=if(host.sync)extra else extra.copy(sync=false)
            }
        }
        drawn.addAll(extras)
        backdrop?.let {drawn.add(0,it)}
        return drawn
    }
}

internal fun StageMember.localBorrowedCut(seconds:Float):Boolean {
    val track=playback.animation
    val cut=track.localDirector ?: (track as? LocalDirectorCopyTrack)?.owner ?: return false
    val t=if(sync)seconds else 0f
    if(track is LocalDirectorCopyTrack && track.partAt(t)==null)return false
    if(only!=null || t<0f || t>=cut.duration)return false
    val a=playback.actor
    val b=playback.driver
    return a!==b && !(a.origin.isNotBlank() && a.origin==b.origin && a.key==b.key)
}
