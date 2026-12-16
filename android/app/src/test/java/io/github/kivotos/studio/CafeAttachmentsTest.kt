package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class CafeAttachmentsTest {
    private val main=CafeWindow("RequiredTrack","10016",3f,4f)
    private val nodes=listOf(
        RigNode("root",-1,"root",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true),
        RigNode("door",0,"root/door",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true),
        RigNode("cat",1,"root/door/cat",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true,floatArrayOf(.2f,.3f)))
    private fun clip(vararg keys:Int,apply:(List<LocalPose>,Float)->Unit={_,_->})=object:SampledAnimation{
        override val duration=4f
        override val animatedNodes=keys.toSet()
        override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> =
            nodes.map {LocalPose(it.position,it.rotation,it.scale,it.morphWeights)}.also {apply(it,seconds)}
    }

    @Test fun holdsFreezeOneFrameCurtainPosesAndDoNotBleedIntoTheNextTake(){
        val cue=CafeTiming(3.5f,.04f,input=2f,speed=2f,preHold=.5f,postHold=10f,next=5f)
        assertTrue(cue.includes(3f))
        assertEquals(2f,cue.local(3f),1e-5f)
        assertEquals(2.08f,cue.local(4.5f),1e-5f)
        assertFalse(cue.includes(5f))
        assertTrue(cue.intersects(main))
        assertTrue(CafeTiming(5f,2f).includes(7f))
        assertFalse(CafeTiming(7f,1f).intersects(main))
    }

    @Test fun timedAttachmentBranchCannotBorrowTheWrongBathVariant(){
        val earlier=listOf(CafeTiming(0f,2f,postHold=10f))
        val actual=listOf(CafeTiming(3f,4f))
        assertFalse(cafeBranchMatches(main,main.track,"FurnitureControl_0",earlier))
        assertTrue(cafeBranchMatches(main,main.track,"FurnitureControl_1",actual))
        assertFalse(cafeBranchMatches(main,"OnlyTrack","FurnitureControl_1",actual))
        assertFalse(cafeBranchMatches(main.copy(role="10016_0"),main.track,"FurnitureControl_1",actual))
        assertTrue(cafeBranchMatches(main.copy(role="10016_1"),main.track,"furniturecontrol_1",actual))
        assertTrue(cafeBranchMatches(main,"Object_Idle","Idle",earlier))
    }

    @Test fun idleThenInteractionPreservesUntouchedChannelsAndRewindsWithoutDrift(){
        val idle=CafeLayer(CafeTiming(0f,1f),true,clip(1){pose,_->pose[1].scale=FloatArray(3)})
        val keyed=CafeLayer(CafeTiming(3f,.1f,input=1f,speed=2f,postHold=3.8f),false,
            clip(1){pose,t->pose[1].position=floatArrayOf(t,0f,0f)})
        val track=CafeAttachmentTrack(main,listOf(keyed,idle),emptyList())
        assertEquals(1f,track.sample(nodes,0f)[1].position[0],1e-5f)
        assertEquals(1.2f,track.sample(nodes,2f)[1].position[0],1e-5f)
        assertArrayEquals(FloatArray(3),track.sample(nodes,2f)[1].scale,0f)
        assertEquals(0f,track.sample(nodes,4f)[1].position[0],1e-5f)
        assertEquals(1f,track.sample(nodes,0f)[1].position[0],1e-5f)
        assertArrayEquals(floatArrayOf(1f,1f,1f),nodes[1].scale,0f)
    }

    @Test fun visibilityAndMorphOnlyCurvesDriveChildrenWithoutOverwritingSiblingChannels(){
        val idle=CafeLayer(CafeTiming(0f,1f),true,clip(),listOf(CafeProperty(2,CafeChannel.MORPH,0){80f}))
        val timed=CafeLayer(CafeTiming(3f,4f),false,clip(),listOf(
            CafeProperty(1,CafeChannel.ACTIVE){if(it>=1f)1f else 0f},
            CafeProperty(1,CafeChannel.RENDERER){0f},
            CafeProperty(2,CafeChannel.MORPH,1){it*10f}))
        val track=CafeAttachmentTrack(main,listOf(timed,idle),emptyList())
        assertEquals(setOf(1,2),track.animatedNodes)
        assertEquals(false,track.sample(nodes,.1f)[2].visible)
        val active=track.sample(nodes,2f)
        assertEquals(false,active[1].visible)
        assertEquals(true,active[2].visible)
        assertArrayEquals(floatArrayOf(.8f,.2f),active[2].morphWeights,1e-6f)
        assertArrayEquals(floatArrayOf(.2f,.3f),nodes[2].morphWeights,0f)
        assertEquals(false,track.sample(nodes,.1f)[2].visible)
    }

    @Test fun activationTracksShareTheFurnitureClockAndFilterUnrelatedWarnings(){
        val gate=CafeGate(1,listOf(CafeTiming(3.5f,1f),CafeTiming(6f,1f)))
        val track=CafeAttachmentTrack(main,emptyList(),listOf(gate))
        assertEquals(false,track.sample(nodes,0f)[2].visible)
        assertEquals(true,track.sample(nodes,.5f)[2].visible)
        assertEquals(false,track.sample(nodes,2f)[2].visible)
        assertEquals(true,track.sample(nodes,4f)[2].visible)
        val warning=CafeControl(main.track,"FX",null,gate.periods,"external")
        val timelines=CafeTimeline(emptyList(),listOf(warning,warning.copy(group="OnlyTrack",unsupported="unrelated"),
            warning.copy(periods=listOf(CafeTiming(9f,1f)),unsupported="later")))
        assertEquals(listOf("external"),timelines.warnings(main))
    }

    private val basic=RigPart(intArrayOf(0,0,0),null,FloatArray(4),0f)
    private fun mesh(ids:IntArray,weights:FloatArray,parts:List<RigPart> = listOf(basic))=
        RigMesh(0,FloatArray(3),FloatArray(2),weights,ids,intArrayOf(0,1),listOf(FloatArray(16),FloatArray(16)),parts)
    @Test fun oneAndTwoInfluenceMeshesArePaddedInPlaceOfStaticFallbacks(){
        val one=requireNotNull(mesh(intArrayOf(1),FloatArray(0)).cafeDrawable("pillow"))
        assertArrayEquals(floatArrayOf(1f,0f,0f,0f),one.weights,0f)
        assertArrayEquals(intArrayOf(1,0,0,0),one.indices)
        val raw=floatArrayOf(.2f,.6f)
        val two=requireNotNull(mesh(intArrayOf(1,0),raw).cafeDrawable("door"))
        assertArrayEquals(floatArrayOf(.25f,.75f,0f,0f),two.weights,1e-6f)
        assertArrayEquals(raw,floatArrayOf(.2f,.6f),0f)
        assertThrows(IllegalArgumentException::class.java){mesh(intArrayOf(9),floatArrayOf(1f)).cafeDrawable("door")}
        assertThrows(IllegalArgumentException::class.java){mesh(intArrayOf(0),floatArrayOf(Float.NaN)).cafeDrawable("door")}
    }

    @Test fun icePoolControlQuadsDisappearButTexturedScreensArePreserved(){
        val mask=basic.copy(shaderId=-8245771139842610876L)
        val glow=basic.copy(shaderId=3898777625326355543L)
        val screen=glow.copy(texture=RigTexture(1,1,0,ByteArray(4)))
        fun prepare(vararg parts:RigPart)=mesh(intArrayOf(0),floatArrayOf(1f),parts.toList()).cafeDrawable("210327")
        assertNull(prepare(mask,glow))
        assertEquals(listOf(screen,basic),prepare(mask,screen,glow,basic)?.parts)
    }
}
