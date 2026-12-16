package io.github.kivotos.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// Older game bundles contain both spellings. Keep the full variant prefix;
// a bare "idle" suffix can match an unrelated student's pose.
internal fun formationName(name:String) =
    name.lowercase().replaceFirst("fomation","formation").replace(' ','_')

internal fun formationPairName(heldName:String):String {
    val key=formationName(heldName)
    return if(key.endsWith("pickup"))key.removeSuffix("pickup")+"idle" else key
}

/**
 * A pair of already-opened local takes. The two drivers need not be the same.
 * Playbacks can be rebuilt by the editing panel; the animation identity, not
 * the mutable timeline time or a name alone, identifies this performance.
 */
internal class PickupSession(
    val slot:ActorSlot, held:RigPlayback, private val heldName:String,
    idle:RigPlayback?, private val idleName:String,
) {
    private var held=held
    private var idle=idle
    private var origin by mutableStateOf<Placement?>(null)

    init {
        require(idle==null || idle.actor===held.actor) { "提起和放下必须使用同一演员" }
    }

    private fun selected(take:RigPlayback?):Boolean {
        val p=slot.playback ?: return false
        return take!=null && slot.actor===take.actor && p.actor===take.actor &&
            slot.driver===take.driver && p.driver===take.driver && p.animation===take.animation
    }

    val holding get()=selected(held)
    val active get()=holding || selected(idle)
    val dragging get()=origin!=null && holding

    private fun install(take:RigPlayback,name:String) {
        slot.actor=take.actor
        slot.driver=take.driver
        slot.clipName=name
        slot.playback=take
        slot.jointClips=null
        slot.jointInstruments=emptySet()
        slot.externalClips=emptyMap()
        for(rig in listOf(take.actor,take.driver))for(key in rig.propGroups.keys)
            if(key!="weapon" && key!="halo" && key !in slot.hiddenProps)slot.hiddenProps[key]=true
    }

    private fun RigPlayback.withEdits(edits:RigEdits)=
        if(this.edits==edits)this else RigPlayback(actor,driver,animation,edits)

    fun resume():Boolean {
        if(holding)return true
        if(!selected(idle))return false
        held=held.withEdits(requireNotNull(slot.playback).edits)
        install(held,heldName)
        return true
    }

    fun move(x:Float,y:Float,z:Float=slot.place.z):Boolean {
        if(!holding || !x.isFinite() || !y.isFinite() || !z.isFinite())return false
        slot.place=slot.place.copy(x=x.coerceIn(-1f,1f),y=y.coerceIn(0f,.8f),z=z.coerceIn(-1f,1f))
        return true
    }

    fun grab():Boolean {
        if(origin!=null || !resume())return false
        origin=slot.place
        return true
    }

    fun drop():Boolean {
        origin=null
        if(!holding)return false
        val pair=idle?.withEdits(requireNotNull(slot.playback).edits)
        slot.place=slot.place.copy(y=0f)
        if(pair!=null){
            idle=pair
            install(pair,idleName)
        }else{
            // No corresponding local idle: never substitute a different take.
            install(RigPlayback(held.actor,held.actor,PickupRest),"静止")
        }
        return true
    }

    fun cancel():Boolean {
        val before=origin ?: return false
        origin=null
        // A stale pointer from a previous performance must never move its successor.
        if(!holding)return false
        slot.place=before
        return drop()
    }

    /** Mutates the same slot; caller stores the returned session. Null means unrelated performance. */
    fun recast(target:NativeActor):PickupSession? {
        if(!active)return null
        if(dragging)cancel()
        if(!active)return null
        val lifted=holding
        val current=requireNotNull(slot.playback)
        val edits=if(current.actor.nodes===target.nodes)current.edits else current.edits.copy(
            secondary="",overrides=emptyMap(),hidden=emptySet())
        // Validate both before committing either; a broken idle must not strand the next drag.
        fun bind(take:RigPlayback)=RigPlayback(target,take.driver,take.animation,edits).also {it.pose(0f)}
        val nextHeld=bind(held)
        val nextIdle=idle?.let(::bind)
        val next=PickupSession(slot,nextHeld,heldName,nextIdle,idleName)
        if(lifted)next.install(nextHeld,heldName) else next.install(requireNotNull(nextIdle),idleName)
        return next
    }
}

private object PickupRest:SampledAnimation {
    override val duration=0f
    override fun sample(nodes:List<RigNode>,seconds:Float)=
        nodes.map {LocalPose(it.position,it.rotation,it.scale)}
}
