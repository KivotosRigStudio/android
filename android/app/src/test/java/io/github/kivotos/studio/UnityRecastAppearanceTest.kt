package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class UnityRecastAppearanceTest {
    private val nodes=listOf("root","bone_eye_L").mapIndexed {i,name->
        RigNode(name,i-1,if(i==0)name else "root/$name",floatArrayOf(.125f*i,0f,0f),
            floatArrayOf(0f,0f,0f,1f),floatArrayOf(1f,1f,1f),true)
    }
    private fun image()=RigTexture(2,2,4,ByteArray(16))
    private fun face(key:String)=ExFace(key,image(),MouthAtlas(floatArrayOf(1f,1f,0f,0f),1,1,
        key+"_eyemouth",texture=image()),null,material=key+"_eyemouth")
    private fun actor(key:String)=NativeActor(key,nodes,emptyList(),emptyMap(),"CHINA/73").also {it.face=face(key)}
    private val a=actor("a")
    private val old=actor("prior")
    private val b=actor("b")
    private val c=face("c")
    private fun prior(edits:RigEdits)=RigPlayback(a,old,UnityLivePose(old,1f),edits)
    private fun cast(edits:RigEdits):RigPlayback {
        val chosen=unityRecastAppearance(a,prior(edits),b)
        return RigPlayback(a,b,UnityLivePose(b,1f),chosen)
    }
    private fun session(p:RigPlayback)=UnityBundleBridge.Session("b","cut",emptyMap(),{byteArrayOf()},{},
        replacement=p,edits=p.edits,weapon=Equipment("B"))

    @Test fun eyesResolveAgainstTheNewBAndMouthUsesOnlyTheSelectedC(){
        val p=cast(RigEdits(eyeSource="动作 B",mouthSource="动作 C",faceDonor=c))
        val s=session(p)
        assertSame(a.face,s.faceActor)
        assertSame(b.face,s.eyeSource)
        assertNotSame(old.face,s.eyeSource)
        assertSame(c.mouth,s.mouthSource)
        assertTrue(p.edits.lockedRoot)
    }

    @Test fun cEyesAndNativeBMouthRemainIndependentAndAIsNotAuto(){
        val s=session(cast(RigEdits(eyeSource="动作 C",mouthSource="动作 B",faceDonor=c)))
        assertSame(c,s.eyeSource)
        assertEquals("动作 B",s.edits.mouthSource)
        assertNull(s.mouthSource) // Unity reads B's own material, not C's atlas.
        val own=session(cast(RigEdits(mouthSource="演员 A",faceDonor=c)))
        assertNull(own.eyeSource)
        assertNull(own.edits.faceDonor)
        assertEquals("演员 A",own.edits.mouthSource)
        assertEquals("自动",cast(RigEdits()).edits.mouthSource)
    }

    @Test fun pendingOrIncompleteDonorsFallBackToAByChannel(){
        val both=RigEdits(eyeSource="动作 C",mouthSource="动作 C")
        val pending=cast(both).edits
        assertEquals("演员 A",pending.eyeSource)
        assertEquals("演员 A",pending.mouthSource)
        assertNull(pending.faceDonor)
        val eyesOnly=ExFace("c",image(),null,null)
        val partial=session(cast(both.copy(faceDonor=eyesOnly)))
        assertSame(eyesOnly,partial.eyeSource)
        assertEquals("演员 A",partial.edits.mouthSource)
        val mouthOnly=ExFace("c",null,c.mouth,null)
        val other=session(cast(both.copy(faceDonor=mouthOnly)))
        assertNull(other.eyeSource)
        assertSame(c.mouth,other.mouthSource)
        b.face=null
        val missingB=cast(RigEdits(eyeSource="动作 B",mouthSource="动作 B",faceDonor=c)).edits
        assertEquals(RigEdits(lockedRoot=true,mouthSource="演员 A"),missingB)
    }

    @Test fun linkedPickerAndSameKeySharedNodesCannotInheritCurrentSlot(){
        val owner=prior(RigEdits(expressions=false,eyeSource="动作 C",faceDonor=c))
        val twin=actor(a.key).also {it.face=a.face}
        assertSame(a.nodes,twin.nodes)
        assertSame(a.face,twin.face)
        val clean=RigEdits(lockedRoot=true)
        assertEquals(clean,unityRecastAppearance(null,owner,b))
        assertEquals(clean,unityRecastAppearance(twin,owner,b))
        assertEquals(clean,unityRecastAppearance(a,null,b))
        assertEquals(clean,unityRecastAppearance(a,owner,actor("other").also {it.origin="CHINA/74"}))
        assertEquals(clean,unityRecastAppearance(a,owner,actor("A")))
        assertSame(c,owner.edits.faceDonor)
    }

    @Test fun onlyFaceRestAndAppearanceCrossTheBoundaryNotStageOrDriverEdits(){
        val saved=RigEdits(expressions=false,mirror=true,hidden=setOf("body"),gripIK=false,antiClip=false,
            mix=mapOf(BoneGroup.FACE to BoneSource.REST,BoneGroup.TORSO to BoneSource.A),
            secondary="prior",offset=listOf(1f,2f,3f),overrides=mapOf("bone_eye_L" to JointEdit(source="bad")),
            exCamera=false,exEffects=false,armSpread=9f,skeleton=true)
        assertEquals(RigEdits(lockedRoot=true,expressions=false,mix=mapOf(BoneGroup.FACE to BoneSource.REST)),
            cast(saved).edits)
        assertEquals(RigEdits(lockedRoot=true),cast(RigEdits(mix=mapOf(BoneGroup.FACE to BoneSource.A))).edits)
    }

    @Test fun expressionSwitchAndFaceRestActuallyStopTheLiveEyeTransform(){
        val sample=floatArrayOf(0f,0f,0f,0f,0f,0f,1f,1f,1f,1f,.375f,0f,0f,0f,0f,0f,1f,1f,1f,1f)
        fun eye(e:RigEdits):Float {
            val p=cast(e)
            return (p.animation as UnityLivePose).withSample(.25f,sample,intArrayOf(0,1)){
                p.pose(.25f,driverGrip=true)[1].position[0]
            }
        }
        assertEquals(.375f,eye(RigEdits()),1e-6f)
        assertEquals(.125f,eye(RigEdits(expressions=false)),1e-6f)
        assertEquals(.125f,eye(RigEdits(mix=mapOf(BoneGroup.FACE to BoneSource.REST))),1e-6f)
        assertEquals(.375f,eye(RigEdits()),1e-6f)
    }
}
