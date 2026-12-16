package io.github.kivotos.studio

// null is any operation other than a normal A/B actor pick. In particular,
// replaceable preview, clip, EX, C, import and fresh-stage loads do not qualify.
internal fun canSwitchActorTab(busy:Boolean,loadingActor:Boolean?,priorStage:Boolean)=
    !busy || (loadingActor!=null && !priorStage)

internal fun actorPickerTarget(rendered:String,current:String,mayChange:Boolean):String? {
    if(rendered==current)return rendered
    return current.takeIf {mayChange && (rendered=="A" && it=="B" || rendered=="B" && it=="A")}
}

// A new failure can have identical text. Acknowledge only the instance shown.
internal class StudioLoadFailure(val text:String)

internal fun canChangeTabAfterFailure(current:StudioLoadFailure?,shown:StudioLoadFailure?,dismissed:Boolean)=
    current==null || (current===shown && dismissed)

/** Frozen at the card click. Invoked after that exact load commits, not when
 * another side happens to change or when a busy pulse ends. */
internal class ActorPickerRequest(private val slot:String,private val recentKey:String,private val id:String?) {
    fun deliver(currentSlot:String,read:(String)->List<String>,write:(String,List<String>)->Unit,selected:()->Unit){
        if(id!=null)write(recentKey,(listOf(id)+read(recentKey).filterNot {it==id}).take(5))
        if(currentSlot==slot)selected()
    }
}
