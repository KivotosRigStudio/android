package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class PickupSessionTest {
    private fun actor(key:String)=NativeActor(key,emptyList(),emptyList(),emptyMap())
    private fun motion(length:Float)=object:SampledAnimation {
        override val duration=length
        override fun sample(nodes:List<RigNode>,seconds:Float)=emptyList<LocalPose>()
    }
    private val a=actor("recipient")
    private val b=actor("held driver")
    private val c=actor("idle driver")
    private val held=RigPlayback(a,b,motion(2f))
    private val idle=RigPlayback(a,c,motion(4f))
    private val original=Placement(x=.1f,z=-.25f,scale=1.2f,yaw=23f,flipX=true)
    private val slot=ActorSlot(original).also {
        it.actor=a;it.driver=b;it.playback=held;it.clipName="Formation_Pickup"
    }
    private fun pair(released:RigPlayback?=idle)=
        PickupSession(slot,held,"Formation_Pickup",released,"Formation_Idle")

    @Test fun exactPairKeepsVariantAndNormalizesOriginalTypo(){
        assertEquals(formationName("Aru_Original_Formation_Idle"),formationPairName("Aru Original Fomation Pickup"))
        assertEquals("ch0163_02_formation_idle",formationPairName("CH0163_02_Formation_PICKUP"))
        assertNotEquals(formationName("CH0163_01_Formation_Idle"),formationPairName("CH0163_02_Formation_Pickup"))
        assertEquals("formation_pickup_start",formationPairName("Formation_Pickup_Start"))
    }

    @Test fun differentDriversCanAlternateWithoutReloadingOrRecentering(){
        val pair=pair()
        repeat(5){step->
            val before=slot.place
            assertTrue(pair.grab())
            assertTrue(pair.dragging)
            assertFalse(pair.grab())
            assertSame(held,slot.playback)
            assertSame(a,slot.actor)
            assertSame(b,slot.driver)
            assertEquals(before,slot.place)
            assertTrue(pair.move(.16f*step,.35f,-.12f*step))
            assertTrue(pair.drop())
            assertFalse(pair.dragging)
            assertFalse(pair.holding)
            assertTrue(pair.active)
            assertSame(idle,slot.playback)
            assertSame(c,slot.driver)
            assertEquals("Formation_Idle",slot.clipName)
            assertEquals(original.copy(x=.16f*step,z=-.12f*step),slot.place)
            assertFalse(pair.drop())
        }
    }

    @Test fun sameDriverAndRigEditsSurviveRepeatedLift(){
        val released=RigPlayback(a,b,motion(3f))
        val pair=pair(released)
        assertTrue(pair.drop())
        assertSame(released,slot.playback)
        val edits=RigEdits(mirror=true,lockedRoot=true)
        slot.playback=RigPlayback(a,b,released.animation,edits)
        assertTrue(pair.active)
        assertTrue(pair.resume())
        assertSame(held.animation,slot.playback?.animation)
        assertEquals(edits,slot.playback?.edits)
        assertTrue(pair.drop())
        assertSame(released.animation,slot.playback?.animation)
        assertEquals(edits,slot.playback?.edits)
    }

    @Test fun movementIsFiniteClampedAndOnlyForHeldTake(){
        val pair=pair()
        assertFalse(pair.move(Float.NaN,0f))
        assertFalse(pair.move(0f,Float.POSITIVE_INFINITY))
        assertFalse(pair.move(0f,0f,Float.NEGATIVE_INFINITY))
        assertEquals(original,slot.place)
        assertTrue(pair.move(-5f,8f,4f))
        assertEquals(original.copy(x=-1f,y=.8f,z=1f),slot.place)
        assertTrue(pair.move(5f,-1f,-4f))
        assertEquals(original.copy(x=1f,y=0f,z=-1f),slot.place)
        assertTrue(pair.drop())
        assertFalse(pair.move(0f,.1f))
        assertEquals(original.copy(x=1f,z=-1f),slot.place)
    }

    @Test fun acrossSliderAccountsForTheMirroredEditorWhileHeightPreservesDepth(){
        val pair=pair()
        assertTrue(pair.slide(across=.237f))
        assertEquals(original.copy(x=-.24f),slot.place)
        assertTrue(pair.slide(height=.517f))
        assertEquals(original.copy(x=-.24f,y=.52f),slot.place)
        assertFalse(pair.slide(height=Float.NaN))
        assertTrue(pair.grab())
        assertFalse(pair.slide(across=.5f))
        assertTrue(pair.cancel())
        assertFalse(pair.slide(height=.25f))
        assertEquals(original.copy(x=-.24f),slot.place)
    }

    @Test fun cancelRestoresLastSuccessfulDropAndReleasesOnlyOnce(){
        val pair=pair()
        assertFalse(pair.cancel())
        assertTrue(pair.grab())
        assertTrue(pair.move(-.4f,.8f,.75f))
        assertTrue(pair.drop())
        val saved=slot.place
        assertTrue(pair.grab())
        assertTrue(pair.move(.77f,.4f,.25f))
        assertTrue(pair.cancel())
        assertEquals(saved,slot.place)
        assertSame(idle,slot.playback)
        assertFalse(pair.cancel())
        assertFalse(pair.dragging)
        assertTrue(pair.grab())
        assertEquals(saved,slot.place)
        assertTrue(pair.cancel())
    }

    @Test fun stalePointerNeverOverwritesAnotherPerformance(){
        val pair=pair()
        assertTrue(pair.grab())
        val next=RigPlayback(a,b,motion(10f))
        slot.playback=next
        slot.place=Placement(z=.9f)
        assertFalse(pair.active)
        assertFalse(pair.move(0f,0f))
        assertFalse(pair.cancel())
        assertFalse(pair.drop())
        assertFalse(pair.resume())
        assertNull(pair.recast(c))
        assertSame(next,slot.playback)
        assertEquals(Placement(z=.9f),slot.place)
    }

    @Test fun noIdleReturnsToTheRecipientsRestPoseNotSomeOtherClip(){
        val pair=pair(null)
        assertTrue(pair.grab())
        assertTrue(pair.move(.4f,.5f))
        assertTrue(pair.drop())
        assertEquals(original.copy(x=.4f),slot.place)
        assertSame(a,slot.actor)
        assertSame(a,slot.driver)
        assertEquals(0f,requireNotNull(slot.playback).animation.duration,0f)
        assertFalse(pair.active)
        assertFalse(pair.resume())
    }

    @Test fun invalidReplacementPoseDoesNotOverwriteTheCurrentStudent(){
        val broken=object:SampledAnimation {
            override val duration=3f
            override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> = error("bad rig")
        }
        val pair=pair(RigPlayback(a,c,broken))
        assertThrows(IllegalStateException::class.java){pair.recast(actor("replacement"))}
        assertTrue(pair.holding)
        assertSame(a,slot.actor)
        assertSame(held,slot.playback)
        assertEquals(original,slot.place)
    }

    @Test fun changingStudentRebindsBothTakesAndPreservesPlacement(){
        val pair=pair()
        assertTrue(pair.drop())
        val replacement=actor("new recipient")
        val rebound=requireNotNull(pair.recast(replacement))
        assertFalse(pair.active)
        assertSame(replacement,slot.actor)
        assertSame(c,slot.driver)
        assertSame(idle.animation,slot.playback?.animation)
        assertTrue(rebound.grab())
        assertSame(replacement,slot.playback?.actor)
        assertSame(held.animation,slot.playback?.animation)
        assertSame(b,slot.driver)
        assertEquals(original,slot.place)
        assertTrue(rebound.cancel())
        assertSame(replacement,slot.playback?.actor)
        assertSame(idle.animation,slot.playback?.animation)
    }
}
