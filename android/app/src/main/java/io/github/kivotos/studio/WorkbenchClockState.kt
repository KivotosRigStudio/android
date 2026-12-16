package io.github.kivotos.studio

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf

// Keep this strict key for asynchronous backdrop ownership and ordinary playback.
internal data class WorkbenchMotionKey(val epoch:Long,val chain:Boolean,val motions:List<SampledAnimation?>)
internal fun strictWorkbenchMotionKey(epoch:Long,chain:Boolean,slots:List<ActorSlot>)=
    WorkbenchMotionKey(epoch,chain,slots.map {slot->
        val motion=slot.playback?.animation
        motion?.localDirector ?: motion
    })

internal sealed interface WorkbenchResetIdentity {
    data class Strict(val key:WorkbenchMotionKey):WorkbenchResetIdentity
    data class AuthoredStory(val epoch:Long,val chain:Boolean,val scene:String,val playable:StoryPlayableKey,
        val roles:List<String>):WorkbenchResetIdentity
}

internal fun workbenchResetIdentity(key:WorkbenchMotionKey,scene:String?,slots:List<ActorSlot>):WorkbenchResetIdentity {
    // Only a prepared local Story whose current cast still belongs to one
    // verified playable may ignore replacement wrappers. A changed/mixed cast
    // structure, a different playable, a chain edit or a new commit still
    // changes authority. Scenes without the native proof keep the old key.
    if(scene!=null && slots.isNotEmpty()){
        val seats=slots.mapNotNull {slot->
            slot.recast?.takeIf {it.scene==scene && it.storyPlayable!=null && slot.playback?.animation is RecastTrack}
        }
        val playable=seats.firstOrNull()?.storyPlayable
        if(playable!=null && seats.size==slots.size && seats.all {it.storyPlayable==playable}){
            val roles=seats.map {it.role}
            if(roles.distinct().size==roles.size)return WorkbenchResetIdentity.AuthoredStory(key.epoch,key.chain,scene,playable,roles)
        }
    }
    return WorkbenchResetIdentity.Strict(key)
}

private fun WorkbenchResetIdentity.onlyReboundMeshes(previous:WorkbenchResetIdentity):Boolean {
    if(this !is WorkbenchResetIdentity.Strict || previous !is WorkbenchResetIdentity.Strict)return false
    val old=previous.key
    if(key.epoch!=old.epoch || key.chain!=old.chain || key.motions.size!=old.motions.size)return false
    fun sameTake(a:SampledAnimation?,b:SampledAnimation?)=a===b ||
        (a is UnityAnimation && b is UnityAnimation && a.sameOrdinaryTimeline(b))
    return key.motions.indices.all {i->
        val a=key.motions[i]
        val b=old.motions[i]
        sameTake(a,b) || (a is ClipChain && b is ClipChain && !a.joint && !b.joint &&
            a.enabled==b.enabled && a.startWindow==b.startWindow && a.clips.size==b.clips.size &&
            a.clips.indices.all {j->sameTake(a.clips[j],b.clips[j])})
    }
}

internal data class WorkbenchPreview(val seconds:Float,val trim:ClosedFloatingPointRange<Float>)

private data class OrdinaryCast(val slot:ActorSlot,val origin:String,val actor:String,val driver:String) {
    fun changedTo(next:OrdinaryCast?)=next!=null && slot===next.slot && origin==next.origin &&
        (actor!=next.actor || driver!=next.driver)
}

private fun ActorSlot.ordinaryCast():OrdinaryCast? {
    val p=playback ?: return null
    if(cafe!=null || recast!=null || pickup!=null || jointClips!=null || p.actor!==actor || p.driver!==driver ||
        p.actor.origin.isBlank() || p.actor.origin!=p.driver.origin || p.animation.duration<=0f)return null
    val motion=p.animation
    if(motion !is UnityAnimation &&
        !(motion is ClipChain && !motion.joint && motion.clips.firstOrNull() is UnityAnimation))return null
    return OrdinaryCast(this,p.actor.origin,p.actor.key,p.driver.key)
}

/** One remembered carrier owns both the displayed values and the already applied
 * playback identity. The first successful composition does not reset the cell. */
internal class WorkbenchTransportClock(initial:WorkbenchResetIdentity) {
    val seconds=mutableFloatStateOf(0f)
    val trim=mutableStateOf<ClosedFloatingPointRange<Float>>(0f..1f)
    private var applied=initial
    private val generation=mutableLongStateOf(0L)
    val frameEpoch:Long get()=generation.longValue

    // Called only by writeFrame's accepted non-loop end callback, never by a user pause.
    private var naturalEnd:OrdinaryCast?=null
    fun endedAt(slot:ActorSlot?){naturalEnd=slot?.ordinaryCast()}
    fun forgetEnd(){naturalEnd=null}
    fun invalidateFrames(){forgetEnd();generation.longValue++}

    private fun resets(owner:WorkbenchResetIdentity)=owner!=applied && !owner.onlyReboundMeshes(applied)

    // Compose can publish a new title and GL frame before SideEffect applies its clock.
    // Predict only that commit's readout, never mutate the shared writer from composition.
    fun preview(owner:WorkbenchResetIdentity)=if(resets(owner))WorkbenchPreview(0f,0f..1f)
        else WorkbenchPreview(seconds.floatValue,trim.value)

    // Main-thread only: accept both the clock write and its optional end/pause as one step.
    fun writeFrame(epoch:Long,owner:WorkbenchResetIdentity,current:WorkbenchResetIdentity,
        running:Boolean,next:Float,ended:Boolean,onEnd:()->Unit):Boolean {
        if(!running || epoch!=frameEpoch || owner!=applied || owner!=current)return false
        seconds.floatValue=next
        if(ended)onEnd()
        return true
    }

    fun applyCommit(composed:WorkbenchResetIdentity,current:WorkbenchResetIdentity,
                    visibleSolo:ActorSlot?=null,resume:()->Unit={}) {
        if(composed!=current || composed==applied)return
        if(resets(composed)){
            val play=naturalEnd?.changedTo(visibleSolo?.ordinaryCast())==true
            restart(composed)
            if(play)resume()
            return
        }
        // A late B mesh read rebuilds bound curves, not the user's playback command.
        // Change the writer without consuming the genuine end of the same take.
        generation.longValue++
        applied=composed
    }

    fun restart(current:WorkbenchResetIdentity) {
        invalidateFrames()
        applied=current
        seconds.floatValue=0f
        trim.value=0f..1f
    }
}

// A prop follows the cast clock, but it never owns or resizes that clock.
internal fun workbenchDuration(members:List<StageMember>):Float = members.asSequence()
    .filter {it.sync && it.playback.animation !is StoryEnvironment}
    .maxOfOrNull {it.playback.animation.duration} ?: 0f

internal data class StoryBackdropSetting(val epoch:Long,val enabled:Boolean){
    fun forScene(current:Long):Boolean?=enabled.takeIf {epoch==current}
}

internal class StoryBackdropLoad(private val key:WorkbenchMotionKey,private val request:RecastRequest){
    fun accepts(clock:WorkbenchMotionKey,current:RecastRequest?,sameInstallation:Boolean):Boolean =
        sameInstallation && current===request && clock==key
}
