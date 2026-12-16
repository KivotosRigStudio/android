package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class CafeRolesTest {
    private fun seat(role:String,start:Float=0f,duration:Float=4f,track:String="RequiredTrack")=
        CafeWindow(track,role,start,duration)

    @Test fun hockeyKeepsTheOtherSeatWhenEitherActorIsSelected(){
        val a=seat("10016")
        val b=seat("13011")
        val rows=listOf(a,b,seat("13011",track="OnlyTrack"),seat("13011",4f))
        assertEquals(mapOf("13011" to listOf(b)),rows.party(a))
        assertEquals(mapOf("10016" to listOf(a)),rows.party(b))
    }

    @Test fun bedAndThroneAlternativesNeverStackOnTheSameSeat(){
        val bed=listOf("10094_0","10094_1","10095_0","10095_1").map {seat(it)}
        assertEquals(listOf("10095_0"),bed.party(bed[0]).keys.toList())
        assertEquals(listOf("10094_1"),bed.party(bed[3]).keys.toList())
        assertTrue(listOf(seat("20039_0"),seat("20039_1")).party(seat("20039_1")).isEmpty())
        assertFalse(seat("20039").sharesStage(seat("20039_0")))
        assertTrue(seat("10094_1").sharesStage(seat("10095")))
    }

    @Test fun idolStageKeepsBothOtherRolesWithoutMixingBgmAndRequiredTracks(){
        val rows=listOf("10105","10106","16016").flatMap {listOf(seat(it,track="BgmTrack"),seat(it))}
        assertEquals(listOf("10106","16016"),rows.party(rows.first()).keys.toList())
        assertEquals(listOf("10105","10106"),rows.party(rows.last()).keys.toList())
        assertEquals("正面",cafeCamera("CH0273_Cafe_my_event073_idolstage_01"))
        assertEquals("侧面",cafeCamera("CH0139_my_event072_throne_02_01"))
        assertEquals("咖啡桌",cafeCamera("Midori_Original_Cafe_Hockey1"))
    }

    @Test fun consecutiveSegmentsStaySortedAndZeroLengthTouchesAreNotPartners(){
        val selected=seat("10001",3f,6f)
        val first=seat("10002",1f,4f)
        val next=seat("10002",5f,6f)
        val rows=listOf(next,selected,seat("10002",9f),first,seat("10003",0f,3f))
        assertEquals(mapOf("10002" to listOf(first,next)),rows.party(selected))
    }

    private val node=RigNode("body",-1,"body",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)
    private fun motion(start:Float)=object:SampledAnimation{
        override val duration=10f
        override val animatedNodes=setOf(0)
        override fun mouthTile(seconds:Float)=(start+seconds).toInt()
        override fun sample(nodes:List<RigNode>,seconds:Float)=
            listOf(LocalPose(floatArrayOf(start+seconds,0f,0f),identityRotation,nodes[0].scale))
    }

    @Test fun partnerCrossfadeAndSeekUseAuthoredInputAndSpeed(){
        val track=CafeTrack(5f,listOf(CafeSegment(motion(0f),0f,1f,3f,2f),
            CafeSegment(motion(10f),1f,0f,4f,1f)))
        fun x(t:Float)=track.sample(listOf(node),t)[0].position[0]
        assertEquals(1f,x(0f),1e-6f)
        assertEquals(3f,x(1f),1e-6f)
        assertEquals(8f,x(2f),1e-6f)
        assertEquals(12f,x(3f),1e-6f)
        assertEquals(14f,x(5f),1e-6f)
        assertEquals(8f,x(2f),1e-6f)
        assertEquals(11,track.mouthTile(2f))
    }

    @Test fun partnerVisibilityHasNoGhostsInGapsAndRetainsTheLastFrame(){
        val pose=motion(0f)
        val track=CafeTrack(6f,listOf(CafeSegment(pose,1f,2f,2f,1f),CafeSegment(pose,4f,0f,2f,1f)))
        assertFalse(track.cafeActiveAt(.99f))
        assertTrue(track.cafeActiveAt(1f))
        assertFalse(track.cafeActiveAt(3f))
        assertTrue(track.cafeActiveAt(4f))
        assertTrue(track.cafeActiveAt(6f))
        assertFalse(track.cafeActiveAt(6.1f))
        assertTrue(pose.cafeActiveAt(100f))
    }

    @Test fun placementKeepsTheSameAuthoredSeatAfterRecastingAndNonUniformScale(){
        val base=Placement(x=3f,y=1f,z=4f,yaw=90f,pitch=31f,roll=-7f,scaleX=2f,scaleY=.5f,scaleZ=3f)
        val seat=cafePlacement(base,Placement(1f,.5f,-1f,45f))
        assertEquals(0f,seat.x,1e-5f)
        assertEquals(1.25f,seat.y,1e-5f)
        assertEquals(2f,seat.z,1e-5f)
        assertEquals(135f,seat.yaw,1e-5f)
        assertEquals(0f,seat.pitch,0f)
        assertEquals(0f,seat.roll,0f)
        assertEquals(base.scaleX,seat.scaleX)
    }

    @Test fun switchingAwayAndBackRecomputesEmbeddedInstrumentExclusionOnTheActualActor(){
        val body=RigMesh(0,FloatArray(3),FloatArray(2),FloatArray(4),IntArray(4),IntArray(0),emptyList(),emptyList())
        val instrument=body.copy(group="CH0251_Instrument_Mesh")
        val driver=NativeActor("keyboard",listOf(node),listOf(body,instrument),emptyMap(),"JAPAN/123")
        val replacement=NativeActor("other",listOf(node),listOf(body,body),emptyMap(),"JAPAN/123")
        val restored=NativeActor("keyboard",listOf(node),listOf(instrument,body),emptyMap(),"JAPAN/123")
        val mount=CafeMount(null,emptyList(),Placement(),Placement(),setOf(1),CafeSelection("键盘",0,emptyMap()))
        assertEquals(emptySet<Int>(),mount.forCafeActor(replacement,driver).exclude)
        assertEquals(setOf(0),mount.forCafeActor(restored,driver).exclude)
    }

    @Test fun noSilentRegionMixWhenAStillLoadedStudentComesFromAnotherServer(){
        val catalog=GameCatalog(GameRegion.CHINA,emptyList(),"73")
        fun checkOrigin(origin:String)=NativeActor("actor",listOf(node),emptyList(),emptyMap(),origin)
            .requireCafeSource(catalog,"2301")
        checkOrigin("CHINA/73")
        checkOrigin("外部 GLB")
        assertThrows(IllegalArgumentException::class.java){checkOrigin("JAPAN/73")}
        assertThrows(IllegalArgumentException::class.java){checkOrigin("CHINA/72")}
    }
}
