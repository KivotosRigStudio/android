package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalAtsukoEyeBranchesTest {
    private val name="Atsuko_Original_EX1_CutIn"
    private val head="/bone_root/Bip001/Bip001 Pelvis/Bip001 Spine/Bip001 Spine1/Bip001 Neck/Bip001 Head"
    private val ids=listOf("", "/Bip001 eye_L","/Bip001 bone_eye_D_L",
        "/Bip001 bone_eye_D_L/Bip001 bone_eye_D_L_02","/Bip001 eye_L/Bip001 eye_L_2","/Bip001 eye_R")
    private val static=floatArrayOf(0f,0f,0f,1f)
    private val bind=listOf(static,floatArrayOf(0f,-.00000194f,.7068248f,.7073887f),
        floatArrayOf(.7076583f,-.7065548f,-.00000267f,-.00000105f),static,static,static)
    private val witnessed=bind.toMutableList().also {
        it[1]=floatArrayOf(-.7071067f,.00000170f,-.00000119f,.7071069f)
        it[2]=floatArrayOf(0f,0f,-.00039883f,.99999994f)
        it[3]=floatArrayOf(.70794f,-.7062726f,-.00000221f,.00000062f)
    }
    private fun actor(key:String,root:String,origin:String="CHINA/73",wrong:Boolean=false):NativeActor =
        NativeActor(key,ids.mapIndexed {i,p->
            val parent=listOf(-1,0,0,if(wrong)1 else 2,1,0)[i]
            val path=root+head+p
            RigNode(path.substringAfterLast('/'),parent,path,FloatArray(3),bind[i],floatArrayOf(1f,1f,1f),true)
        },emptyList(),emptyMap(),origin)
    private val a=actor("midori_original","Midori_Original_Mesh")
    private val b=actor("atsuko_original","Atsuko_Original_Mesh")
    private val pairs=ids.indices.toList()
    private fun state(rotations:List<FloatArray>)=rotations.map {LocalPose(FloatArray(3),it,floatArrayOf(1f,1f,1f))}

    @Test fun onlyAllThreeObservedRotationsTriggerACorrection() {
        val fix=requireNotNull(LocalAtsukoEyeBranches.bind(name,5.066667f,a,b,pairs,RigEdits()))
        for(t in listOf(1.013f,2.985f,4.234f)) {
            assertEquals(setOf(1,2,3),fix.corrected(t,state(witnessed)))
            assertEquals(setOf(1,2,3),fix.corrected(t,state(witnessed.map {q->q.map { -it }.toFloatArray()})))
        }
        for(i in 1..3){
            val edited=witnessed.toMutableList().also {it[i]=bind[i]}
            assertTrue(fix.corrected(2f,state(edited)).isEmpty())
        }
        assertTrue(fix.corrected(5.066667f,state(witnessed)).isEmpty())
        assertTrue(fix.corrected(Float.NaN,state(witnessed)).isEmpty())
    }
    @Test fun refusedForWrongRelationshipServerOrExplicitFaceEdits() {
        val invalid=listOf(
            actor("ako_original","Atsuko_Original_Mesh"),
            actor("atsuko_original","Atsuko_Original_Mesh","JAPAN/479435"),
            actor("atsuko_original","Atsuko_Original_Mesh",wrong=true))
        for(dr in invalid)assertNull(LocalAtsukoEyeBranches.bind(name,5f,a,dr,pairs,RigEdits()))
        for(e in listOf(RigEdits(mirror=true),RigEdits(expressions=false),
            RigEdits(mix=mapOf(BoneGroup.FACE to BoneSource.A)),
            RigEdits(overrides=mapOf("Bip001 eye_L" to JointEdit(muted=true)))))
            assertNull(LocalAtsukoEyeBranches.bind(name,5f,a,b,pairs,e))
        assertNull(LocalAtsukoEyeBranches.bind("Another_EX",5f,a,b,pairs,RigEdits()))
        assertNull(LocalAtsukoEyeBranches.bind(name,5f,b,b,pairs,RigEdits()))
    }
}
