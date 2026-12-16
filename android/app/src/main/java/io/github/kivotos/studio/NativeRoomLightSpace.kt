package io.github.kivotos.studio

/** Only the original mounted room's local mesh vertices need converting to
 * the coordinate system of the authored lamps. User placement, other actors,
 * equipment and mirror views must not change how their lights are sampled. */
internal inline fun mountedRoomLightTransform(
    sourceLights:Boolean,cinematicStudio:Boolean,originalMount:Boolean,mirrored:Boolean,sync:Boolean,
    equipmentOnly:Boolean,load:()->FloatArray?
):FloatArray? {
    if(!sourceLights || !cinematicStudio || !originalMount || mirrored || !sync || equipmentOnly)return null
    return load()?.takeIf {m->
        m.size==16 && m.all(Float::isFinite) && m[3]==0f && m[7]==0f && m[11]==0f && m[15]==1f
    }
}

internal fun StageMember.nativeRoomLightTransform(t:Float,cinematicStudio:Boolean,sourceLights:Boolean):FloatArray? {
    if(!t.isFinite())return null
    val room=playback.animation as? LocalBackdropTrack ?: return null
    return mountedRoomLightTransform(sourceLights,cinematicStudio,room.nativeMount!=null,mirror,sync,only!=null){
        room.placement(t)
    }
}
