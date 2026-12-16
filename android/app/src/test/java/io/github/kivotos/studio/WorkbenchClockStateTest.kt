package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class WorkbenchClockStateTest {
    private class Motion(override val duration:Float=17f):SampledAnimation {
        override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> = emptyList()
    }
    private val scene="scene/sccutscene-13000-01a"
    private val playable=StoryPlayableKey("fixture-owner","cab-fixture",11)
    private val rig=NativeActor("fixture",emptyList(),emptyList(),emptyMap())
    private val needle=Float.fromBits(0x40e195d8) // exact first-write predecessor CW9, displayed as 7.05
    private fun track(camera:Boolean=false):RecastTrack{
        val parts=listOf(RecastPart(Motion()))
        return if(camera) RecastCameraTrack(parts,17f,emptyMap()) else RecastTrack(parts,17f)
    }
    private fun slot(role:String,motion:SampledAnimation=track())=ActorSlot().apply {
        playback=RigPlayback(rig,rig,motion)
        recast=RecastRole(scene,role,rig.key,storyPlayable=playable)
    }
    private fun key(slots:List<ActorSlot>,epoch:Long=27,chain:Boolean=false,now:String?=scene)=
        workbenchResetIdentity(strictWorkbenchMotionKey(epoch,chain,slots),now,slots)

    @Test fun firstCommittedCompositionCannotEraseExistingClockCell() {
        val slots=listOf(slot("a"),slot("b"))
        val committed=key(slots)
        val clock=WorkbenchTransportClock(committed)
        clock.seconds.floatValue=needle
        clock.trim.value=.14f.. .82f
        // CW9 post-OFF: the same existing cell receives a reset callback,
        // not a seek/remount. On the old gate's first bind it wrote exact zero.
        assertEquals(committed,key(slots))
        clock.applyCommit(key(slots),key(slots))
        assertEquals(0x40e195d8,clock.seconds.floatValue.toRawBits())
        assertEquals(.14f.. .82f,clock.trim.value)
    }

    @Test fun committedNativeStoryDoesNotTreatReplacementWrappersAsAnActionChange() {
        val slots=listOf(slot("a",track(true)),slot("b"))
        val committed=key(slots)
        val priorStrict=strictWorkbenchMotionKey(27,false,slots)
        val clock=WorkbenchTransportClock(committed)
        clock.applyCommit(committed,committed)
        clock.seconds.floatValue=needle
        val background=SceneProp(rig,"fixture-story","")
        background.visible=false
        slots[0].playback=RigPlayback(rig,rig,track(false))
        slots[1].playback=RigPlayback(rig,rig,track(true))
        // Strict async backdrop ownership still recognizes the difference.
        assertNotEquals(priorStrict,strictWorkbenchMotionKey(27,false,slots))
        val afterOff=key(slots)
        assertEquals(committed,afterOff)
        clock.applyCommit(afterOff,afterOff)
        background.visible=true
        clock.applyCommit(key(slots),key(slots))
        assertEquals(0x40e195d8,clock.seconds.floatValue.toRawBits())
    }

    @Test fun realStoryCommitAndExplicitSameShowReplayResetOnlyOnce() {
        val slots=listOf(slot("a"),slot("b"))
        val old=key(slots)
        val clock=WorkbenchTransportClock(old)
        clock.seconds.floatValue=needle
        val next=key(slots,epoch=28)
        assertNotEquals(old,next)
        // Asynchronous callback created under the old epoch must not win.
        clock.applyCommit(old,next)
        assertEquals(needle,clock.seconds.floatValue,0f)
        clock.applyCommit(next,next)
        assertEquals(0f,clock.seconds.floatValue,0f)
        clock.seconds.floatValue=11.62f
        clock.trim.value=.18f.. .93f
        clock.applyCommit(old,next)
        clock.applyCommit(next,next)
        assertEquals(11.62f,clock.seconds.floatValue,0f)
        assertEquals(.18f.. .93f,clock.trim.value)
        clock.restart(next)
        assertEquals(0f,clock.seconds.floatValue,0f)
        assertEquals(0f..1f,clock.trim.value)
    }

    @Test fun explicitOpenedRecordsNewAuthorityBeforeALaterSeek() {
        val slots=listOf(slot("a"),slot("b"))
        val old=key(slots)
        val current=key(slots,epoch=28)
        val clock=WorkbenchTransportClock(old)
        clock.restart(current) // playOpened already ran before next composition applies
        clock.seconds.floatValue=needle
        clock.applyCommit(old,current)
        clock.applyCommit(current,current)
        assertEquals(0x40e195d8,clock.seconds.floatValue.toRawBits())
    }

    @Test fun storyClockRequiresEveryExactRoleAndDoesNotMaskMixedOrdinaryTracks() {
        val slots=listOf(slot("a"),slot("b"))
        val original=key(slots)
        assertTrue(original is WorkbenchResetIdentity.AuthoredStory)
        assertNotEquals(original,key(slots.asReversed()))
        assertNotEquals(original,key(slots.take(1)))
        assertNotEquals(original,key(slots,chain=true))
        assertTrue(key(slots+ActorSlot()) is WorkbenchResetIdentity.Strict)
        assertTrue(key(slots,now="scene/another") is WorkbenchResetIdentity.Strict)
        slots[1].recast=slots[1].recast?.copy(storyPlayable=playable.copy(path=12L))
        assertTrue(key(slots) is WorkbenchResetIdentity.Strict)
        slots[1].recast=null // selectClip clears the role even while other story roles remain
        slots[1].playback=RigPlayback(rig,rig,Motion(8f))
        val mixed=key(slots)
        assertTrue(mixed is WorkbenchResetIdentity.Strict)
        assertNotEquals(original,mixed)
        val clock=WorkbenchTransportClock(mixed)
        clock.seconds.floatValue=needle
        slots[1].playback=RigPlayback(rig,rig,Motion(8f))
        val next=key(slots)
        assertNotEquals(mixed,next)
        clock.applyCommit(next,next)
        assertEquals(0f,clock.seconds.floatValue,0f)
    }

    @Test fun ordinaryAppearanceEditKeepsTimeButNewSoloClipAndJointChainReset() {
        val slot=ActorSlot()
        val other=NativeActor("other",emptyList(),emptyList(),emptyMap())
        val motion=Motion()
        slot.playback=RigPlayback(rig,rig,motion)
        val before=key(listOf(slot),now=null)
        val clock=WorkbenchTransportClock(before)
        clock.seconds.floatValue=needle
        slot.playback=RigPlayback(other,rig,motion,RigEdits(exCamera=false))
        val recast=key(listOf(slot),now=null)
        clock.applyCommit(recast,recast)
        assertEquals(needle,clock.seconds.floatValue,0f)
        slot.playback=RigPlayback(other,other,Motion())
        val newTake=key(listOf(slot),now=null)
        clock.applyCommit(newTake,newTake)
        assertEquals(0f,clock.seconds.floatValue,0f)
        val joint=ClipChain(listOf(Motion(8f),Motion(9f)),joint=true,enabled=false)
        slot.playback=RigPlayback(other,other,joint)
        val joined=key(listOf(slot),now=null)
        clock.applyCommit(joined,joined)
        clock.seconds.floatValue=needle
        slot.playback=RigPlayback(other,other,joint.copy(enabled=true))
        val chain=key(listOf(slot),chain=true,now=null)
        clock.applyCommit(chain,chain)
        assertEquals(0f,clock.seconds.floatValue,0f)
    }

    @Test fun stageSettingDoesNotEscapeItsSceneAndDeferredLoadKeyRemainsStrict() {
        val slots=listOf(slot("a"),slot("b"))
        val strict=strictWorkbenchMotionKey(27,false,slots)
        val request=RecastRequest(scene,useCamera=true)
        val load=StoryBackdropLoad(strict,request)
        assertTrue(load.accepts(strictWorkbenchMotionKey(27,false,slots),request,true))
        assertFalse(load.accepts(strict,request,false))
        assertFalse(load.accepts(strict,request.copy(useCamera=false),true))
        assertFalse(load.accepts(strict.copy(epoch=28),request,true))
        slots[0].playback=RigPlayback(rig,rig,track(true))
        assertFalse(load.accepts(strictWorkbenchMotionKey(27,false,slots),request,true))
        assertEquals(false,StoryBackdropSetting(27,false).forScene(27))
        assertNull(StoryBackdropSetting(27,false).forScene(28))
    }

    @Test fun ordinarySyncedPropsStillBehaveAsBeforeAndUnlinkedPropsDoNotResizeTime() {
        val actor=StageMember(RigPlayback(rig,rig,Motion()))
        val prop=StageMember(RigPlayback(rig,rig,Motion(25f)))
        assertEquals(17f,workbenchDuration(listOf(actor,prop.copy(sync=false))),0f)
        assertEquals(25f,workbenchDuration(listOf(actor,prop)),0f)
    }
}
