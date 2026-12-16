package io.github.kivotos.studio
import org.junit.Assert.*
import org.junit.Test

/** A split interaction must not masquerade as an import in the motion shelf. */
class JointReloadTest {
    private fun take(name:String,length:Float=3f)=RigClip(name,{length}){object:SampledAnimation{
        override val duration=length
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.map {LocalPose(it.position,it.rotation,it.scale,it.morphWeights)}
    }}
    private fun rig(origin:String="CHINA/73")=NativeActor("test_original",emptyList(),emptyList(),
        mapOf("Test_Original_Victory_Start" to take("Test_Original_Victory_Start")),origin)

    @Test fun supplementationIsAnAuthoredActorNotAnImportedClip() {
        val owner=rig()
        val start="Test_Original_Victory_Start_Interaction"
        val end="Test_Original_Victory_End_Interaction"
        val extra=mapOf(start to take(start),end to take(end,4f))
        val merged=owner.withJointTakes(extra)
        assertSame(owner,owner.withJointTakes(emptyMap()))
        assertNotSame(owner,merged)
        assertEquals("CHINA/73",merged.origin)
        assertSame(owner.nodes,merged.nodes)
        assertSame(owner.meshes,merged.meshes)
        assertNull(owner.matchingClip("Victory_Start_Interaction"))
        assertEquals(start,merged.matchingClip("Victory_Start_Interaction"))
        assertEquals(listOf(end),followingClips(start,merged.clips.keys,merged.key))
        val chain=ClipChain(listOf(start,end).map {merged.clips.getValue(it).open(merged)},joint=true,enabled=true)
        assertEquals(7f,chain.duration,0f)
        val slot=ActorSlot().also {
            it.actor=merged;it.driver=merged;it.playback=RigPlayback(merged,merged,chain)
            it.jointClips=start to end
        }
        assertTrue(slot.externalClips.isEmpty())
        updateClipChains(listOf(slot),false)
        assertEquals(3f,slot.playback!!.animation.duration,0f)
        updateClipChains(listOf(slot),true)
        assertEquals(7f,slot.playback!!.animation.duration,0f)
    }

    @Test fun cannotReplaceAnExistingTakeOrBorrowAnotherActor() {
        val a="Test_Original_Victory_Start"
        val b="Other_Original_Victory_Start_Interaction"
        val c="Test_Original_Victory_End_Interaction"
        assertThrows(IllegalArgumentException::class.java){rig().withJointTakes(mapOf(a.lowercase() to take(a)))}
        assertThrows(IllegalArgumentException::class.java){rig().withJointTakes(mapOf(b to take(b)))}
        assertThrows(IllegalArgumentException::class.java){rig().withJointTakes(mapOf(c to take(a)))}
        assertThrows(IllegalArgumentException::class.java){rig("外部 GLB").withJointTakes(mapOf(c to take(c)))}
        assertThrows(IllegalArgumentException::class.java){rig("").withJointTakes(mapOf(c to take(c)))}
    }
}
