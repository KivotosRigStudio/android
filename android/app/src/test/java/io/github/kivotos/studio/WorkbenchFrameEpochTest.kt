package io.github.kivotos.studio

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkbenchFrameEpochTest {
    private class Motion(override val duration:Float):SampledAnimation {
        override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> = emptyList()
    }

    private fun ordinary(duration:Float)=
        WorkbenchResetIdentity.Strict(WorkbenchMotionKey(7,false,listOf(Motion(duration))))

    private fun CoroutineScope.awaitOldFrame(frames:BroadcastFrameClock,clock:WorkbenchTransportClock,
        owner:WorkbenchResetIdentity,current:()->WorkbenchResetIdentity,playing:()->Boolean,
        end:Boolean=false,pause:()->Unit={})=async(frames,start=CoroutineStart.UNDISPATCHED){
        val epoch=clock.frameEpoch
        val now=withFrameNanos {it}
        clock.writeFrame(epoch,owner,current(),playing(),now/1_000_000_000f,end,pause)
    }

    @Test fun dispatchedOldTickCannotOverwriteAShortNewClip()=runBlocking {
        val old=ordinary(6f)
        val short=ordinary(1.33f)
        val clock=WorkbenchTransportClock(old)
        var current:WorkbenchResetIdentity=old
        clock.seconds.floatValue=5.95f
        clock.trim.value=.15f.. .99f
        val frames=BroadcastFrameClock()
        val pending=awaitOldFrame(frames,clock,old,{current},{true})
        frames.sendFrame(5_990_000_000L)
        assertFalse(pending.isCompleted) // dispatched but not yet resumed on the UI-like event loop
        current=short
        clock.restart(short)
        assertFalse(pending.await())
        assertEquals(0f,clock.seconds.floatValue,0f)
        assertEquals(0f..1f,clock.trim.value)
        assertTrue(clock.writeFrame(clock.frameEpoch,short,short,true,.05f,false) {})
        assertEquals(.05f,clock.seconds.floatValue,0f)
    }

    @Test fun dispatchedOldNonLoopEndCannotPauseTheNewClip()=runBlocking {
        val old=ordinary(6f)
        val short=ordinary(1.33f)
        val clock=WorkbenchTransportClock(old)
        var current:WorkbenchResetIdentity=old
        var playing=true
        val frames=BroadcastFrameClock()
        val pending=awaitOldFrame(frames,clock,old,{current},{playing},end=true){playing=false}
        frames.sendFrame(6_000_000_000L)
        assertFalse(pending.isCompleted)
        current=short
        clock.restart(short)
        playing=true
        assertFalse(pending.await())
        assertEquals(0f,clock.seconds.floatValue,0f)
        assertTrue(playing)
        assertTrue(clock.writeFrame(clock.frameEpoch,short,short,playing,1.33f,true){playing=false})
        assertEquals(1.33f,clock.seconds.floatValue,0f)
        assertFalse(playing)
    }

    @Test fun explicitSameClipReplayChangesTheObservedWriterGeneration()=runBlocking {
        val owner=ordinary(6f)
        val clock=WorkbenchTransportClock(owner)
        val epoch=clock.frameEpoch
        val frames=BroadcastFrameClock()
        val pending=awaitOldFrame(frames,clock,owner,{owner},{true})
        frames.sendFrame(5_990_000_000L)
        clock.restart(owner)
        val next=clock.frameEpoch
        assertNotEquals(epoch,next)
        clock.applyCommit(owner,owner)
        assertEquals(next,clock.frameEpoch)
        assertFalse(pending.await())
        assertEquals(0f,clock.seconds.floatValue,0f)
        assertTrue(clock.writeFrame(next,owner,owner,true,.04f,false) {})
    }

    @Test fun seekBackAndQuickResumeCannotReviveAnOlderTick()=runBlocking {
        val owner=ordinary(6f)
        val clock=WorkbenchTransportClock(owner)
        val epoch=clock.frameEpoch
        val frames=BroadcastFrameClock()
        var playing=true
        val pending=awaitOldFrame(frames,clock,owner,{owner},{playing},end=true){playing=false}
        frames.sendFrame(6_000_000_000L)
        // Workbench.seek pauses and invalidates before writing the shared cell.
        clock.invalidateFrames()
        playing=false
        clock.seconds.floatValue=.75f
        assertFalse(clock.writeFrame(clock.frameEpoch,owner,owner,playing,4f,true){fail("paused writer")})
        playing=true
        assertNotEquals(epoch,clock.frameEpoch)
        assertFalse(pending.await())
        assertEquals(.75f,clock.seconds.floatValue,0f)
        assertTrue(playing)
    }

    @Test fun liveNewOwnerBlocksOldWriteBeforeSideEffectAppliesCommit() {
        val old=ordinary(6f)
        val current=ordinary(1.33f)
        val clock=WorkbenchTransportClock(old)
        val epoch=clock.frameEpoch
        clock.seconds.floatValue=3f
        assertFalse(clock.writeFrame(epoch,old,current,true,5.99f,true){fail("stale end")})
        clock.applyCommit(old,current)
        assertEquals(3f,clock.seconds.floatValue,0f)
        assertEquals(epoch,clock.frameEpoch)
        clock.applyCommit(current,current)
        assertEquals(0f,clock.seconds.floatValue,0f)
        assertNotEquals(epoch,clock.frameEpoch)
    }

    @Test fun sameAuthoredStoryKeepsTimeTrimAndFrameOwnership() {
        val scene="scene/fixture"
        val playable=StoryPlayableKey("fixture-owner","cab-fixture",11L)
        val rig=NativeActor("fixture",emptyList(),emptyList(),emptyMap())
        fun wrapped()=RecastTrack(listOf(RecastPart(Motion(17f))),17f)
        val slots=listOf("a","b").map {role->
            ActorSlot().apply {
                playback=RigPlayback(rig,rig,wrapped())
                recast=RecastRole(scene,role,rig.key,storyPlayable=playable)
            }
        }
        fun key()=workbenchResetIdentity(strictWorkbenchMotionKey(27,false,slots),scene,slots)
        val initial=key()
        val oldStrict=strictWorkbenchMotionKey(27,false,slots)
        assertTrue(initial is WorkbenchResetIdentity.AuthoredStory)
        val clock=WorkbenchTransportClock(initial)
        val epoch=clock.frameEpoch
        val before=Float.fromBits(0x40e195d8)
        clock.seconds.floatValue=before
        clock.trim.value=.14f.. .82f
        slots[0].playback=RigPlayback(rig,rig,wrapped())
        assertNotEquals(oldStrict,strictWorkbenchMotionKey(27,false,slots))
        val refreshed=key()
        assertEquals(initial,refreshed)
        clock.applyCommit(refreshed,refreshed)
        assertEquals(epoch,clock.frameEpoch)
        assertEquals(0x40e195d8,clock.seconds.floatValue.toRawBits())
        assertEquals(.14f.. .82f,clock.trim.value)
        assertTrue(clock.writeFrame(epoch,initial,refreshed,true,before+.04f,false){fail("unexpected end")})
    }
}
