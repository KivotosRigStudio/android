package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

/** Synthetic accessories: selecting a replacement in the Café drawer or after mounting via
 * actor A must produce the same stage, regardless of whether the donor still has its meshes. */
class CafeSeatPropsTest {
    private val node=RigNode("root",-1,"root",FloatArray(3),floatArrayOf(0f,0f,0f,1f),FloatArray(3){1f},true)
    private val body=RigMesh(0,FloatArray(3),FloatArray(2),FloatArray(4),IntArray(4),IntArray(0),emptyList(),emptyList(),group="body")
    private fun model(name:String,hasMeshes:Boolean=true)=NativeActor(name,listOf(node),
        if(hasMeshes)listOf(body,body.copy(group=name+"_prop")) else emptyList(),emptyMap(),"CHINA/73")
    private val still=object:SampledAnimation {
        override val duration=1f
        override fun sample(nodes:List<RigNode>,seconds:Float)=emptyList<LocalPose>()
    }
    private val motion=CafeTrack(1f,listOf(CafeSegment(still,0f,0f,1f,1f)))
    private fun rendered(full:Boolean,animation:SampledAnimation,lead:Boolean=false):List<String> {
        val performer=model("replacement")
        val source=model("source",full)
        val seat=ActorSlot().apply {
            actor=performer;driver=source
            playback=RigPlayback(performer,source,animation)
            if(lead)cafe=CafeMount(null,emptyList(),Placement(),Placement(),emptySet())
        }
        val members=stageMembers(listOf(seat),emptyList())
        return members.flatMap {member->
            val meshes=member.playback.actor.meshes
            meshes.indices.filter {i->i !in member.exclude && member.only?.contains(i)!=false}.map {i->meshes[i].group}
        }
    }

    @Test fun selectingAnActorBeforeAndAfterMountingGivesTheSameAccessories(){
        val fromLibrary=rendered(false,motion)
        assertEquals(listOf("body","replacement_prop"),fromLibrary)
        assertEquals(fromLibrary,rendered(true,motion,lead=true))
        assertEquals(fromLibrary,rendered(true,motion))
    }

    @Test fun ordinaryNonCafeSwapStillUsesSourceAccessories(){
        assertEquals(listOf("body","source_prop"),rendered(true,still))
    }

    @Test fun onlyOneExplicitlyLoadedDonorCanTransferOwnershipAndStaleSiblingsStayDetached(){
        val actor=model("replacement")
        val full=model("source")
        val source=model("source",false).apply {loadModel=CafeDriverLoader {full}}
        fun seat()=ActorSlot().apply {
            this.actor=actor;driver=source;playback=RigPlayback(actor,source,motion)
        }
        val lead=ActorSlot();val first=seat();val second=seat()
        val mount=CafeMount(null,listOf(first to source,second to source),Placement(),Placement(),emptySet(),
            CafeSelection("stage",1,emptyMap(),listOf("101_0","102_0")))
        lead.cafe=mount
        val slots=listOf(lead,first,second,ActorSlot())
        val previous=requireNotNull(first.playback)
        second.playback=RigPlayback(actor,source,CafeTrack(1f,listOf(CafeSegment(still,0f,0f,1f,1f))))
        val next=requireNotNull(source.loadModel).invoke()
        val replacement=RigPlayback(actor,next,motion)
        transferLoadedCafeDriver(slots,first,previous,next)
        first.driver=next;first.playback=replacement
        val changed=requireNotNull(lead.cafe)
        assertSame(next,changed.partners.first().second)
        assertTrue(changed.ownsCafePartner(0))
        assertFalse(changed.ownsCafePartner(1))
        assertSame(source,changed.partners.last().second)
        assertSame(source,mount.partners.first().second)
        requireCafeCapacity(lead,slots,1)
        assertNotNull(cafeCapacityIssue(lead,slots,2))
        val restored=changed.liveCafeSeats("stage",1,slots,GameCatalog(GameRegion.CHINA,emptyList(),"73"),null)
        assertEquals(mapOf("101_0" to actor),restored.actors)
        assertFalse(first.usesDriverProps(replacement))
    }

    @Test fun unrelatedDriverSameNameOldResultOrStaleSlotCannotAcquireTheSeat(){
        val actor=model("replacement")
        val source=model("source",false).apply {loadModel=CafeDriverLoader {model("source")}}
        val before=RigPlayback(actor,source,motion)
        val seat=ActorSlot().apply {this.actor=actor;driver=source;playback=before}
        val lead=ActorSlot()
        val mount=CafeMount(null,listOf(seat to source),Placement(),Placement(),emptySet())
        lead.cafe=mount
        val slots=listOf(lead,seat)
        fun reject(full:NativeActor,live:List<ActorSlot> = slots){
            assertThrows(IllegalArgumentException::class.java){transferLoadedCafeDriver(live,seat,before,full)}
            assertSame(mount,lead.cafe)
            assertSame(source,seat.driver)
        }
        reject(model("source"))
        val old=requireNotNull(source.loadModel).invoke()
        val actual=requireNotNull(source.loadModel).invoke()
        reject(model("source"));reject(old);reject(actual,listOf(lead))
        val other=ActorSlot().apply {cafe=mount}
        reject(actual,slots+other)
        seat.playback=RigPlayback(actor,source,motion)
        reject(actual)
        seat.playback=before
        for(bad in listOf(model("wrong"),model("source",false),model("source").apply {origin="JAPAN/73"})){
            source.loadModel=CafeDriverLoader {bad}
            reject(requireNotNull(source.loadModel).invoke())
        }
        source.loadModel={actual}
        reject(actual)
    }

    @Test fun explicitBorrowedEquipmentAndHideStillWorkWithTheCafeAccessoryGuard(){
        val stuff=listOf(body,body.copy(group="weapon"),body.copy(group="halo"),body.copy(group="bag"))
        val actor=NativeActor("a",listOf(node),stuff,emptyMap(),"CHINA/73")
        val donor=NativeActor("b",listOf(node),stuff,emptyMap(),"CHINA/73")
        val seat=ActorSlot().apply {
            this.actor=actor;driver=donor;playback=RigPlayback(actor,donor,motion)
            weapon=Equipment("隐藏");halo=Equipment("B")
        }
        val shown=stageMembers(listOf(seat),emptyList())
        assertEquals(2,shown.size)
        assertEquals(setOf(1,2),shown.first().exclude)
        assertEquals(setOf(2),shown.last().only)
        assertSame(donor,shown.last().playback.actor)
        assertSame(actor,shown.last().anchor?.host?.playback?.actor)
        seat.weapon=Equipment("B");seat.halo=Equipment("隐藏")
        val changed=stageMembers(listOf(seat),emptyList())
        assertEquals(2,changed.size)
        assertEquals(setOf(1,2),changed.first().exclude)
        assertEquals(setOf(1),changed.last().only)
        assertSame(donor,changed.last().playback.actor)
    }

    @Test fun aPresetInstrumentOnlyInBStaysVisibleOnceWhenUsingAReplacementAndOnRestore(){
        val instrument=body.copy(group="CH0251_Instrument_Mesh")
        val donor=NativeActor("keyboard",listOf(node),listOf(body,instrument),emptyMap(),"CHINA/73")
        val replacement=model("replacement")
        val furniture=SceneProp(NativeActor("keyboard-prop",listOf(node),listOf(instrument),emptyMap()),"keyboard","")
        val lead=ActorSlot().apply {
            driver=donor
            cafe=CafeMount(furniture,emptyList(),Placement(),Placement(),emptySet(),CafeSelection("键盘",0,emptyMap()))
        }
        for(current in listOf(replacement,donor,replacement)){
            lead.actor=current
            lead.playback=RigPlayback(current,donor,still)
            lead.cafe=requireNotNull(lead.cafe).forCafeActor(current,donor)
            assertFalse(lead.usesDriverProps(requireNotNull(lead.playback)))
            val stage=stageMembers(listOf(lead),listOf(furniture))
            assertEquals(2,stage.size)
            assertSame(furniture.motion,stage.last().playback)
            val meshes=stage.flatMap {m->m.playback.actor.meshes.filterIndexed {i,_->i !in m.exclude && m.only?.contains(i)!=false}}
            assertEquals(1,meshes.count {it.group==instrument.group})
            assertEquals(1,meshes.count {it.group=="body"})
        }
        furniture.visible=false
        assertEquals(1,stageMembers(listOf(lead),listOf(furniture)).size)
    }

    @Test fun detachedPartnerMayExplicitlyBorrowWithoutRejoiningItsOldGroup(){
        val actor=model("replacement")
        val source=model("source",false).apply {loadModel=CafeDriverLoader {model("source")}}
        val old=RigPlayback(actor,source,motion)
        val seat=ActorSlot().apply {this.actor=actor;driver=source;playback=old}
        val lead=ActorSlot()
        val mount=CafeMount(null,listOf(seat to source),Placement(),Placement(),emptySet())
        lead.cafe=mount
        val newTrack=CafeTrack(1f,listOf(CafeSegment(still,0f,0f,1f,1f)))
        val chosen=RigPlayback(actor,source,newTrack)
        seat.playback=chosen
        assertFalse(mount.ownsCafePartner(0))
        val full=requireNotNull(source.loadModel).invoke()
        transferLoadedCafeDriver(listOf(lead,seat),seat,chosen,full)
        seat.driver=full;seat.playback=RigPlayback(actor,full,newTrack)
        assertSame(mount,lead.cafe)
        assertFalse(mount.ownsCafePartner(0))
        assertSame(full,seat.driver)
        // A standalone slot with a non-Cafe loader has no mount to transfer.
        source.loadModel={model("source")}
        seat.driver=source;seat.playback=chosen
        val independent=requireNotNull(source.loadModel).invoke()
        transferLoadedCafeDriver(listOf(seat),seat,chosen,independent)
        assertSame(mount,lead.cafe)
        assertFalse(mount.ownsCafePartner(0))
    }
}

