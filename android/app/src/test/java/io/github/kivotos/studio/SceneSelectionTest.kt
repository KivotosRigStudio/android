package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class SceneSelectionTest {
    private val name="CH0219_my_event062_icepool_01"
    private val source=object:SampledAnimation {
        override val duration=2f
        override val animatedNodes=setOf(1,2)
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.mapIndexed {i,n->
            LocalPose(floatArrayOf(i*seconds,0f,0f),n.rotation,n.scale)
        }
    }
    private val track=CafeTrack(2f,listOf(CafeSegment(source,0f,0f,2f,1f)))
    private fun model(full:Boolean=true,key:String="ch0219"):NativeActor {
        val nodes=listOf("root","Bip001 L Hand","Bip003_R_Foot","Bip0010").mapIndexed {i,n->
            RigNode(n,if(i==0)-1 else 0,"root/$n",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)
        }
        val body=RigMesh(0,FloatArray(3),FloatArray(2),FloatArray(4),IntArray(4),IntArray(0),emptyList(),emptyList(),group="body")
        val ordinary=RigClip("Cafe_Walk"){source}
        return NativeActor(key,nodes,if(full)listOf(body) else emptyList(),mapOf(ordinary.name to ordinary),"CHINA/73")
    }

    @Test fun icePoolRetainsAdaptedBranchesAndSyntheticClipAfterLoadingMeshes(){
        val raw=model(false).apply {loadModel={model()}}
        val before=raw.withCafeMotion("210327",name,track)
        val after=requireNotNull(before.loadModel).invoke()
        val names=listOf("root","Bip003 L Hand","Bip001_R_Foot","Bip0010")
        assertEquals(names,before.nodes.map {it.name})
        assertEquals(names,after.nodes.map {it.name})
        assertEquals(raw.nodes.map {it.path},after.nodes.map {it.path})
        assertTrue(before.meshes.isEmpty())
        assertTrue(after.meshes.isNotEmpty())
        assertSame(track,after.clips.getValue(name).open(after))
        assertTrue("Cafe_Walk" in after.clips)
        assertTrue((before.loadModel as CafeDriverLoader).produced(after))
        assertEquals("Bip001 L Hand",raw.withCafeMotion("other",name,track).nodes[1].name)
        for(time in listOf(0f,.23f,1.5f,2f)){
            val a=track.sample(before.nodes,time)
            val b=after.clips.getValue(name).open(after).sample(after.nodes,time)
            for(i in track.animatedNodes)assertArrayEquals(a[i].position,b[i].position,0f)
        }
    }

    @Test fun loadingAnUnrelatedFullModelCannotMutateTheSeat(){
        val raw=model(false).apply {loadModel={model(key="other")}}
        val driver=raw.withCafeMotion("210327",name,track)
        assertThrows(IllegalArgumentException::class.java){requireNotNull(driver.loadModel).invoke()}
        assertTrue(driver.meshes.isEmpty())
        assertSame(track,driver.clips.getValue(name).open(driver))
    }

    @Test fun replayKeepsTheMountAndPartnersButNotAnExternalClipWithTheSameName(){
        val a=model()
        val b=model().withCafeMotion("210327",name,track)
        val partner=ActorSlot()
        val slot=ActorSlot().apply {
            actor=a;driver=b;clipName=name;playback=RigPlayback(a,b,track)
            cafe=CafeMount(null,listOf(partner to b),Placement(),Placement(),emptySet())
        }
        assertTrue(slot.replaysCafe(name))
        assertFalse(slot.replaysCafe("Cafe_Walk"))
        assertSame(partner,slot.cafe!!.partners.first().first)
        slot.externalClips=mapOf(name to RigClip(name){ source })
        assertFalse(slot.replaysCafe(name))
        slot.externalClips=emptyMap()
        slot.cafe=null
        assertTrue(slot.replaysCafe(name)) // partner seat has a CafeTrack but no mount
        slot.playback=RigPlayback(a,b,source)
        assertFalse(slot.replaysCafe(name))
    }

    @Test fun sceneLocksDoNotEscapeAndRealUserLocksAreRestored(){
        for(user in listOf(false,true)){
            val a=model()
            val slot=ActorSlot().apply {
                actor=a;driver=a;playback=RigPlayback(a,a,source,RigEdits(lockedRoot=user,mirror=true))
            }
            slot.rootBeforeScene=slot.ordinaryRoot
            slot.playback=RigPlayback(a,a,track,RigEdits(lockedRoot=!user,mirror=true))
            slot.rootBeforeScene=slot.ordinaryRoot
            val ordinary=slot.ordinaryEditsFor(a)
            assertEquals(user,ordinary.lockedRoot)
            assertTrue(ordinary.mirror)
            assertFalse(slot.ordinaryEditsFor(model(key="another")).lockedRoot)
        }
    }
}
