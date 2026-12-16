package io.github.kivotos.studio

/** Resolve both controls from the same rig that will actually be submitted to the stage.
 * Missing B geometry must not leave the inspector showing B while A is drawn. */
internal val ActorSlot.needsDriverEquipment get()=weapon.source=="B" || halo.source=="B"

internal fun Equipment.forDriver(driver:NativeActor,kind:String):Equipment =
    if(source!="B" || equipmentMeshes(driver,kind).isNotEmpty())this
    else Equipment(donor=donor,manualSource=true)

internal fun ActorSlot.reconcileEquipment(driver:NativeActor) {
    weapon=weapon.forDriver(driver,"weapon")
    halo=halo.forDriver(driver,"halo")
}
