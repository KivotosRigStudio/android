package io.github.kivotos.studio

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CafeStagePolicyTest {
    private fun actor(key:String,origin:String="CHINA/73")=NativeActor(key,emptyList(),emptyList(),emptyMap(),origin)
    private val body=actor("a")
    private val still=object:SampledAnimation {
        override val duration=1f
        override fun sample(nodes:List<RigNode>,seconds:Float)=emptyList<LocalPose>()
    }
    private fun track()=CafeTrack(1f,listOf(CafeSegment(still,0f,0f,1f,1f)))
    private fun seat()=ActorSlot().apply {
        actor=body;driver=body
        playback=RigPlayback(body,body,track())
    }
    private fun mount(lead:ActorSlot,partners:List<ActorSlot>,prop:SceneProp?=null)=
        CafeMount(prop,partners.map {it to body},Placement(),Placement(),emptySet()).also {lead.cafe=it}

    @Test fun capacityIncludesUnrelatedEmptySlotsAndAllPartnersWithoutMutatingPlayback(){
        val lead=seat()
        val before=lead.playback
        for(size in 1..4)for(count in 0..2){
            val slots=listOf(lead)+List(size-1){ActorSlot()}
            if(size+count<=4)requireCafeCapacity(lead,slots,count)
            else {
                val error=assertThrows(IllegalArgumentException::class.java){requireCafeCapacity(lead,slots,count)}
                assertTrue(error.message.orEmpty().contains((size+count).toString()+" / 4"))
            }
            assertEquals(size,slots.size)
            assertSame(before,lead.playback)
        }
        assertThrows(IllegalArgumentException::class.java){requireCafeCapacity(lead,listOf(ActorSlot()),0)}
        assertThrows(IllegalArgumentException::class.java){requireCafeCapacity(lead,listOf(lead),-1)}
    }

    @Test fun fullStageReusesOnlyItsOwnLiveSeatsAndCanAlwaysSwitchToSolo(){
        val lead=seat();val a=seat();val b=seat();val other=seat()
        val slots=listOf(b,other,lead,a)
        val mounted=mount(lead,listOf(a,b))
        for(count in 0..2)requireCafeCapacity(lead,slots,count)
        a.playback=RigPlayback(body,body,track()) // repurposed with same actor and driver
        assertFalse(mounted.ownsCafePartner(0))
        assertTrue(mounted.ownsCafePartner(1))
        requireCafeCapacity(lead,slots,1)
        assertNotNull(cafeCapacityIssue(lead,slots,2))
        val disconnected=listOf(a,other,lead,ActorSlot())
        assertNotNull(cafeCapacityIssue(lead,disconnected,1))
        b.socket=other to "head"
        assertFalse(mounted.ownsCafePartner(1))
        assertNotNull(cafeCapacityIssue(lead,slots,1))
        requireCafeCapacity(lead,slots,0)
        assertSame(mounted,lead.cafe)
        assertSame(other,b.socket?.first)
    }

    @Test fun releaseDetachesOnlyStaleLinksAndPreservesTransferredFurniture(){
        val lead=seat();val partner=seat();val other=seat()
        lead.socket=partner to "a"
        other.socket=lead to "b"
        val free=SceneProp(body,"free","").apply {visible=false;place=Placement(x=2f)}
        val owned=SceneProp(body,"owned","")
        val attached=SceneProp(body,"attached","").apply {host=partner;bone="x";mountPivot=FloatArray(16)}
        val props=mutableListOf(free,owned,attached)
        mount(lead,listOf(partner),free).releaseCafeProp(props)
        assertFalse(free in props)
        // Transferring the furniture through the prop panel means the next switch cannot delete it.
        val next=mount(lead,listOf(partner),owned)
        val pivot=FloatArray(16)
        owned.host=other;owned.bone="arm";owned.mountPivot=pivot
        next.releaseCafeProp(props)
        detachCafePartner(partner,listOf(lead,other),props)
        assertEquals(listOf(owned,attached),props)
        assertNull(lead.socket);assertSame(lead,other.socket?.first)
        assertNull(attached.host);assertEquals("",attached.bone);assertNull(attached.mountPivot)
        assertSame(other,owned.host);assertEquals("arm",owned.bone);assertSame(pivot,owned.mountPivot)
    }

    @Test fun explicitChoiceWinsButAutoDefaultCannotMaskAnImportedActor(){
        val roster=setOf("Hina (Dress)","Other")
        val glb=actor("Other","外部 GLB")
        assertEquals("Hina (Dress)",cafeLeadId("",null,roster))
        assertNull(cafeLeadId("",null,emptySet()))
        assertNull(cafeLeadId("",glb,roster))
        val offline=CafeSelectionCheck(cafeLeadId("",glb,roster),glb.origin,custom=true)
        assertTrue(offline.check(null,null).isEmpty())
        assertTrue(offline.copy(custom=false).check(null,null).single().blocked)
        assertEquals("Other",cafeLeadId("Other",glb,roster))
        assertTrue(offline.copy(actorId=cafeLeadId("Other",glb,roster)).check(null,null).single().blocked)
        assertEquals("missing",cafeLeadId("missing",glb,roster)) // do not substitute current
    }

    @Test fun localXIsReflectedBeforeYawAndAllScaleAxesAreInheritedExactlyOnce(){
        val base=Placement(x=3f,y=1f,z=4f,yaw=90f,pitch=12f,roll=9f,scale=5f,flipX=true,
            scaleX=2f,scaleY=.5f,scaleZ=3f)
        val offset=Placement(x=1f,y=.5f,z=-1f,yaw=45f)
        val seat=cafePlacement(base,offset)
        assertEquals(base.copy(x=0f,y=1.25f,z=6f,yaw=45f,pitch=0f,roll=0f),seat)
        val second=cafePlacement(base,offset.copy(x=-1f,yaw=-65f))
        assertEquals(base.copy(x=0f,y=1.25f,z=2f,yaw=155f,pitch=0f,roll=0f),second)
        val double=base.copy(scaleX=-2f)
        assertEquals(double.copy(x=0f,y=1.25f,z=2f,yaw=135f,pitch=0f,roll=0f),cafePlacement(double,offset))
        assertEquals(base.copy(pitch=0f,roll=0f),cafePlacement(base,Placement()))
    }

    /** Independent point test of T*Ry*S: exact for the complete local basis if |sx|==|sz|.
     * With unequal planar magnitudes the seat origin is exact; TRS intentionally has no shear. */
    @Test fun planarActorBasisMatchesComposedFurnitureMatrixWithEitherOrBothAxesFlipped(){
        fun map(p:Placement,q:DoubleArray):DoubleArray {
            val x=q[0]*(p.scaleX ?: p.scale)*(if(p.flipX)-1.0 else 1.0)
            val z=q[2]*(p.scaleZ ?: p.scale)
            val angle=Math.toRadians(p.yaw.toDouble())
            return doubleArrayOf(p.x+cos(angle)*x+sin(angle)*z,p.y+q[1]*(p.scaleY ?: p.scale),
                p.z+cos(angle)*z-sin(angle)*x)
        }
        val offset=Placement(x=.8f,y=-.27f,z=-.33f,yaw=-62f)
        for(flip in listOf(false,true))for(sx in listOf(2f,-2f))for(sz in listOf(2f,-2f,3f,-3f)){
            val base=Placement(x=.2f,y=1.5f,z=-.9f,yaw=32f,flipX=flip,scaleX=sx,scaleY=-.4f,scaleZ=sz)
            val applied=cafePlacement(base,offset)
            for(axis in -1..2){
                if(axis>=0 && kotlin.math.abs(sz)!=2f)continue
                val q=DoubleArray(3){if(it==axis)1.0 else 0.0}
                assertArrayEquals(map(base,map(offset,q)),map(applied,q),1e-5)
            }
        }
    }
}

