package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class ExFaceParityTest {
    private fun image()=RigTexture(8,8,4,ByteArray(8*8*4))
    private fun node(name:String)=RigNode(name,-1,name,FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)
    private fun mesh(name:String,grid:Int=4,placeholder:Boolean=false):RigMesh {
        val indices=intArrayOf(0,1,2,1,3,2,4,5,6,5,7,6)
        val xyz=floatArrayOf(-2f,0f,0f,-1f,0f,0f,-2f,1f,0f,-1f,1f,0f,1f,0f,0f,2f,0f,0f,1f,1f,0f,2f,1f,0f)
        fun rect(a:Float,b:Float)=floatArrayOf(a,.35f,b,.35f,a,.8f,b,.8f)
        val uv=if(placeholder)FloatArray(16) else rect(.05f,.45f)+rect(.55f,.95f)
        val part=RigPart(indices,if(placeholder)null else image(),FloatArray(4),0f,material=name,
            mouth=if(placeholder)null else image(),mouthGrid=intArrayOf(grid,grid),mouthST=floatArrayOf(4f/grid,4f/grid,0f,.75f))
        return RigMesh(0,xyz,uv,FloatArray(0),IntArray(0),IntArray(0),emptyList(),listOf(part))
    }
    private val rest=object:SampledAnimation {
        override val duration=2f
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.map {LocalPose(it.position,it.rotation,it.scale)}
    }

    @Test fun duplicatePassCannotBlankNativeIrisAndExplicitMouthNeverFallsBackToB(){
        val first=mesh("CH0079_EyeMouth")
        val actor=NativeActor("A",listOf(node("Head")),listOf(first,mesh("CH0079_EyeMouth",placeholder=true)),emptyMap())
        val a=requireNotNull(actor.face)
        assertSame(first.parts.single().texture,a.eyes)
        assertSame(first.parts.single().mouth,a.mouth?.texture)
        assertTrue(a.split)
        assertArrayEquals(byteArrayOf(1,1,1,1,2,2,2,2),a.eyeSides)
        assertFalse(requireNotNull(a.mouth).contains(102))
        val b=requireNotNull(NativeActor("B",listOf(node("Head")),listOf(mesh("b_eyemouth"),mesh("b_alt_eyemouth",8)),emptyMap()).face)
        val auto=a.sample(RigEdits(),b,-704,true)
        assertEquals("b_alt_eyemouth",auto.mouth?.material)
        assertArrayEquals(floatArrayOf(-.5f,.5f,.625f,.875f),auto.transform,1e-6f)
        assertSame(a.mouth,a.sample(RigEdits(mouthSource="演员 A"),b,-704,true).mouth)
        assertSame(b.mouth,a.sample(RigEdits(mouthSource="动作 B"),b,-704,true).mouth)
        assertSame(a.mouth,a.sample(RigEdits(),b,203,true).mouth)
        assertSame(a.mouth,a.sample(RigEdits(),b,null,true).mouth)
    }

    @Test fun malformedTexturesAndAtlasIndicesCannotCreateAPlainTransparentFace(){
        assertEquals(256,image().validatedFaceByteCount())
        assertThrows(IllegalArgumentException::class.java){RigTexture(8,8,4,ByteArray(255)).validatedFaceByteCount()}
        assertThrows(IllegalArgumentException::class.java){RigTexture(5,8,48,ByteArray(63)).validatedFaceByteCount()}
        assertEquals(160,RigTexture(5,8,48,ByteArray(64)).validatedFaceByteCount())
        val atlas=MouthAtlas(floatArrayOf(.5f,.5f,0f,.75f),8,8,"face")
        assertFalse(atlas.contains(Int.MIN_VALUE))
        assertFalse(atlas.contains(-808))
        assertSame(atlas.bind,atlas.transform(-808))
        assertFalse(MouthAtlas(atlas.bind,0,8,"invalid").contains(101))
    }

    @Test fun authoredTextureChoiceDoesNotForceBodyReplacementButPoseEditsDo(){
        assertFalse(RigEdits().needsUnityPose)
        assertFalse(RigEdits(eyeSource="动作 C",mouthSource="动作 B").needsUnityPose)
        assertFalse(RigEdits(mix=mapOf(BoneGroup.FACE to BoneSource.B),overrides=mapOf("Eye" to JointEdit())).needsUnityPose)
        assertTrue(RigEdits(mirror=true).needsUnityPose)
        assertTrue(RigEdits(expressions=false).needsUnityPose)
        assertTrue(RigEdits(mix=mapOf(BoneGroup.FACE to BoneSource.REST)).needsUnityPose)
        assertTrue(RigEdits(overrides=mapOf("Eye" to JointEdit(source="Eye2"))).needsUnityPose)
        assertTrue(RigEdits(hidden=setOf("Outline")).needsUnityPose)
        val actor=NativeActor("A",listOf(node("Head")),listOf(mesh("NP0269_EyeMouth")),emptyMap())
        val b=NativeActor("B",listOf(node("Head")),listOf(mesh("Motion_EyeMouth")),emptyMap())
        val edits=RigEdits(eyeSource="动作 B")
        val session=UnityBundleBridge.Session("B","Sample",emptyMap(),{ByteArray(0)},{},
            replacement=RigPlayback(actor,b,rest,edits),edits=edits)
        assertSame(actor.face,session.faceActor)
        assertSame(b.face,session.eyeSource)
        assertSame(actor.face?.mouth,session.mouthSource)
    }

    @Test fun swappedOverlaysAreClassifiedWithoutDiscardingTheActorsIrisOrBody(){
        val actor=mesh("regular_eyemouth")
        val shade=mesh("extra_cutin_eyeshadow")
        val head=node("Head")
        assertTrue(shade.isBorrowedFaceOverlay(head))
        assertFalse(actor.isBorrowedFaceOverlay(head))
        assertFalse(shade.copy(parts=shade.parts+actor.parts).isBorrowedFaceOverlay(head))
        assertTrue(actor.isBorrowedFaceOverlay(head.copy(path="Root/CH0145_Face01_Outline")))
    }

    @Test fun webFaceAliasesMirrorAndExplicitBindingKeepTheRequestedSide(){
        assertEquals("bone_eyebrow_l_01",canonical("Bone:EyeblowL01"))
        assertEquals("bip001_r_forearm_twist",canonical("Bone Right Forearm Tw"))
        val a=NativeActor("A",listOf(node("Bone_EyeblowL01"),node("Bip001 Hip Tail L"),node("Bone_CalfPoint_F")),emptyList(),emptyMap())
        val b=NativeActor("B",listOf(node("Bone_Eyebrow_L_01"),node("Bone_Eyebrow_R_01"),node("Bip001 Hip Tail R"),
            node("Bone_CalfPoint_F")),emptyList(),emptyMap())
        val mirror=RigPlayback(a,b,rest,RigEdits(mirror=true))
        assertEquals("Bone_Eyebrow_R_01",mirror.mappedBone(0))
        assertNull(mirror.mappedBone(1))
        assertNull(mirror.mappedBone(2))
        val joint="Bone_EyeblowL01"
        val mapped=RigPlayback(a,b,rest,mirror.edits.copy(overrides=mapOf(joint to JointEdit(source="Bone_Eyebrow_L_01"))))
        assertEquals("Bone_Eyebrow_L_01",mapped.mappedBone(0))
        val muted=RigPlayback(a,b,rest,RigEdits(overrides=mapOf(joint to JointEdit(muted=true,angles=listOf(45f,0f,0f)))))
        assertArrayEquals(identityRotation,muted.pose(1.7f)[0].rotation,0f)
    }
}
