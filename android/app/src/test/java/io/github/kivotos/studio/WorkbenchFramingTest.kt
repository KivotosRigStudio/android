package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class WorkbenchFramingTest {
    private class Motion(override val duration:Float):SampledAnimation {
        override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> = emptyList()
    }
    private fun rig(id:String)=NativeActor(id,emptyList(),emptyList(),emptyMap())
    private val a=rig("A")
    private val b=rig("B")
    private val take=Motion(4f)
    private fun key(actor:NativeActor=a,driver:NativeActor=b,motion:SampledAnimation=take,clip:String="Idle")=
        OrdinaryFraming.key(listOf(ActorSlot().apply {
            playback=RigPlayback(actor,driver,motion)
            clipName=clip
        }))

    @Test fun sameDriverDifferentTakeAndSameTakeDifferentCastRequireNewCamera(){
        val old=key()
        assertEquals(old,key()) // fresh playback wrapper only
        assertNotEquals(old,key(actor=rig("A")))
        assertNotEquals(old,key(driver=rig("B")))
        assertNotEquals(old,key(motion=Motion(4f)))
        assertNotEquals(old,key(clip="Other"))
    }

    @Test fun staleFitCannotOpenAnIdenticalLaterRequest(){
        val first=OrdinaryFraming(key())
        val car=OrdinaryFraming(key(motion=Motion(5f),clip="SM019601_Normal_Idle"))
        val again=OrdinaryFraming(key())
        first.complete()
        assertFalse(car.ready)
        car.complete()
        assertFalse(again.ready)
        again.complete()
        assertTrue(again.ready)
    }

    @Test fun emptyAndNonOrdinaryStagesDoNotWait(){
        assertTrue(OrdinaryFraming(OrdinaryFraming.key(listOf(ActorSlot()))).ready)
        val story=RecastTrack(listOf(RecastPart(take)),4f)
        val cafe=CafeTrack(4f,listOf(CafeSegment(take,0f,0f,4f,1f)))
        val joint=ClipChain(listOf(take),joint=true)
        val director=object:SampledAnimation by take,ShotCamera {
            override fun camera(seconds:Float,aspect:Float)=floatArrayOf(seconds)
        }
        for(motion in listOf(story,cafe,joint,director))assertTrue(OrdinaryFraming(key(motion=motion)).ready)
        assertFalse(OrdinaryFraming(key(motion=ClipChain(listOf(take)))).ready)
    }
}
