package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

/** Exercise the actual mount and mutable workbench slots. No installed game is involved. */
class CafeSeatStateTest {
    private val source=GameCatalog(GameRegion.CHINA,emptyList(),"73")
    private val roster=CafeRoster(linkedMapOf("Alias" to "a","A" to "a","B" to "b","C" to "c"),mapOf("201" to "a","202" to "b"))
    private fun actor(key:String,origin:String="CHINA/73")=NativeActor(key,emptyList(),emptyList(),emptyMap(),origin)
    private fun take():CafeTrack {
        val still=object:SampledAnimation {
            override val duration=1f
            override fun sample(nodes:List<RigNode>,seconds:Float)=emptyList<LocalPose>()
        }
        return CafeTrack(1f,listOf(CafeSegment(still,0f,0f,1f,1f)))
    }
    private fun seat(driver:NativeActor,current:NativeActor)=ActorSlot().apply {
        this.driver=driver
        actor=current
        playback=RigPlayback(current,driver,take())
    }
    private fun ActorSlot.changeActor(next:NativeActor){
        val before=requireNotNull(playback)
        actor=next;playback=RigPlayback(next,before.driver,before.animation)
    }
    private val left=seat(actor("a"),actor("b"))
    private val right=seat(actor("b"),actor("a"))
    private val slots=listOf(left,right)
    private val seats=listOf("201_0","202_0")
    private fun mount()=CafeMount(null,slots.map {it to requireNotNull(it.driver)},Placement(),Placement(),emptySet(),
        CafeSelection("stage",0,mapOf("201_0" to "B","202_0" to "A"),seats))

    @Test fun reopeningReflectsActorASwapsAndPreservesTheOtherSeatsAlias(){
        val old=mount()
        val swapped=actor("c")
        left.changeActor(swapped)
        val before=left.playback
        val current=old.liveCafeSeats("stage",0,slots.reversed(),source,roster)
        assertEquals(mapOf("201_0" to "C","202_0" to "A"),current.ids)
        assertTrue(current.actors.isEmpty())
        assertSame(swapped,left.actor)
        assertSame(before,left.playback)
        assertEquals("B",old.selection?.partnerIds?.get("201_0"))
        left.changeActor(actor("a"))
        assertEquals(mapOf("202_0" to "A"),old.liveCafeSeats("stage",0,slots,source,roster).ids)
    }

    @Test fun userChangesIncludingExplicitResetOverrideAnyLaterRosterResult(){
        val old=mount()
        val swapped=actor("c")
        left.changeActor(swapped)
        val edits=mapOf("201_0" to "","202_0" to "C","not-a-seat" to "B")
        for(index in listOf(null,roster)){
            val state=old.liveCafeSeats("stage",0,slots,source,index).applyEdits(seats.toSet(),edits)
            assertEquals(mapOf("202_0" to "C"),state.ids)
            assertTrue(state.actors.isEmpty())
        }
        assertSame(swapped,left.actor)
    }

    @Test fun removedRepurposedAndReboundSlotsAreNotClaimedByAnOldMount(){
        val old=mount()
        val disconnected=old.liveCafeSeats("stage",0,listOf(right),source,roster)
        assertEquals(mapOf("202_0" to "A"),disconnected.ids)
        val swapped=actor("c")
        left.actor=swapped
        left.playback=RigPlayback(swapped,requireNotNull(left.driver),take()) // new track, same driver
        assertFalse(old.ownsCafePartner(0))
        assertFalse(old.ownsCafePartner(8))
        assertTrue(old.ownsCafePartner(1))
        assertEquals(disconnected,old.liveCafeSeats("stage",0,slots,source,roster))
        assertSame(swapped,left.actor)
        right.driver=actor("b") // same key, new instance
        assertFalse(old.ownsCafePartner(1))
        assertEquals(CafeSeatState(),old.liveCafeSeats("stage",0,slots,source,roster))
    }

    @Test fun externalActorNamedLikeALocalModelIsKeptByIdentityOnlyForThisServer(){
        val old=mount()
        val external=actor("a","外部 GLB")
        right.changeActor(external)
        val current=old.liveCafeSeats("stage",0,slots,source,roster)
        assertEquals(mapOf("201_0" to "B"),current.ids)
        assertSame(external,current.actors["202_0"])
        current.requireFor(seats.toSet(),source,"stage")
        val reset=current.applyEdits(seats.toSet(),mapOf("202_0" to "C"))
        assertTrue(reset.actors.isEmpty())
        assertEquals("C",reset.ids["202_0"])
        for(scan in listOf(null,source.copy(region=GameRegion.JAPAN),source.copy(version="74")))
            assertEquals(CafeSeatState(),old.liveCafeSeats("stage",0,slots,scan,roster))
        assertEquals(CafeSeatState(),old.liveCafeSeats("other-stage",0,slots,source,roster))
        assertEquals(CafeSeatState(),old.liveCafeSeats("stage",1,slots,source,roster))
    }

    @Test fun detachDropsOnlyTheRemovedSlotAndKeepsTheSurvivingRoleAndTrackAligned(){
        val lead=ActorSlot()
        val original=mount()
        lead.cafe=original
        right.socket=left to "anchor"
        val survivors=listOf(lead,right)
        detachCafePartner(left,survivors+left,emptyList()) // cannot remove a still-mounted seat
        assertSame(original,lead.cafe)
        assertSame(left,right.socket?.first)
        detachCafePartner(left,survivors,emptyList())
        val after=requireNotNull(lead.cafe)
        assertNull(right.socket)
        assertEquals(listOf(right),after.partners.map {it.first})
        assertEquals(listOf("202_0"),after.selection?.roles)
        assertEquals(mapOf("202_0" to "A"),after.selection?.partnerIds)
        assertTrue(after.ownsCafePartner(0))
        assertEquals(mapOf("202_0" to "A"),after.liveCafeSeats("stage",0,survivors,source,roster).ids)
        detachCafePartner(left,survivors,emptyList())
        assertSame(after,lead.cafe)
        detachCafePartner(right,listOf(lead),emptyList())
        val solo=requireNotNull(lead.cafe)
        assertTrue(solo.partners.isEmpty())
        assertTrue(requireNotNull(solo.selection).roles.isEmpty())
        assertTrue(requireNotNull(solo.selection).partnerIds.isEmpty())
        assertEquals("stage",solo.selection?.choice)
        assertFalse(solo.ownsCafePartner(0))
    }

    @Test fun pruningSecondSeatCannotReclaimARepurposedFirstTrack(){
        val lead=ActorSlot().apply {cafe=mount()}
        left.playback=RigPlayback(requireNotNull(left.actor),requireNotNull(left.driver),take())
        val survivors=listOf(lead,left)
        detachCafePartner(right,survivors,emptyList())
        val after=requireNotNull(lead.cafe)
        assertEquals(listOf(left),after.partners.map {it.first})
        assertEquals(listOf("201_0"),after.selection?.roles)
        assertFalse(after.ownsCafePartner(0))
        assertEquals(CafeSeatState(),after.liveCafeSeats("stage",0,survivors,source,roster))
        assertNotNull(cafeCapacityIssue(lead,survivors+ActorSlot()+ActorSlot(),1))
    }

    @Test fun directActorsCannotBypassSourceSeatOrAmbiguityGuards(){
        val old=mount()
        val local=actor("not-in-roster")
        right.changeActor(local)
        val restored=old.liveCafeSeats("stage",0,slots,source,roster)
        assertSame(local,restored.actors["202_0"])
        restored.requireFor(seats.toSet(),source,"stage")
        val foreign=actor("a","JAPAN/73")
        val bad=CafeSeatState(actors=mapOf("202_0" to foreign))
        assertThrows(IllegalArgumentException::class.java){bad.requireFor(seats.toSet(),source,"stage")}
        assertThrows(IllegalArgumentException::class.java){restored.requireFor(setOf("201_0"),source,"stage")}
        assertThrows(IllegalArgumentException::class.java){
            restored.copy(ids=mapOf("202_0" to "A")).requireFor(seats.toSet(),source,"stage")
        }
    }
}

