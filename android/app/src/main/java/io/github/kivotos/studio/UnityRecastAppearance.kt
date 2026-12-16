package io.github.kivotos.studio

/**
 * Only called for a verified cross-actor request. The active slot owns the
 * choices, not its mesh, actor key, or an actor temporarily supplied by a link.
 * B now means this cut's driver. Never import stage transforms or bone remaps.
 */
internal fun unityRecastAppearance(selected:NativeActor?, current:RigPlayback?, source:NativeActor):RigEdits {
    val base=RigEdits(lockedRoot=true)
    if(selected==null || current==null || current.actor!==selected ||
        selected.origin.isBlank() || selected.origin!=source.origin || selected.key.equals(source.key,true))return base

    val saved=current.edits
    val own=selected.face
    val c=saved.faceDonor
    val eyes=when(saved.eyeSource){
        "动作 B"->source.motionFace ?: source.face
        "动作 C"->c
        else->null
    }
    // Match RigEditor's A fallback independently. In particular C can be
    // selected before the user picks a model, or have just one of the textures.
    val eye=if(own?.eyes!=null && eyes?.eyes!=null &&
        !(own.iris!=null && !own.split && eyes.split && own.eyeSides==null))saved.eyeSource else base.eyeSource
    val mouth=when(saved.mouthSource){
        "演员 A"->"演员 A"
        "动作 B"->if(own!=null && source.face?.mouth!=null)"动作 B" else "演员 A"
        "动作 C"->if(own!=null && c?.mouth?.texture!=null)"动作 C" else "演员 A"
        else->base.mouthSource
    }
    return base.copy(expressions=saved.expressions,
        mix=if(saved.mix[BoneGroup.FACE]==BoneSource.REST)mapOf(BoneGroup.FACE to BoneSource.REST) else emptyMap(),
        eyeSource=eye,mouthSource=mouth,faceDonor=c.takeIf {eye=="动作 C" || mouth=="动作 C"})
}
