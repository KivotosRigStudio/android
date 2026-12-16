package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalDirectorEmbeddedPropsTest {
    private data class Proof(val key:String,val shot:String,val node:String,val material:String)
    private val witnessed=listOf(
        Proof("ch0230","CH0230_EX1_Cutin","CH0230_Mesh/CH0230_SkillProp","ch0230_skillprop"),
        Proof("ch0220","CH0220_EX_Cutin","CH0220_Mesh/CH0220_Guitar_Outline","ch0220_instrument"),
        Proof("reizyo_original","Reizyo_Original_New_EX1_Cutin","Reizyo_Original_Mesh/Reizyo_Original_Grenade_Outline","reizyo_original_grenade"),
        Proof("airi_original","Airi_Original_EX1_CutIn","Airi_Original_Mesh/Airi_Original_Icecream_01","airi_original_icecream"),
        Proof("ako_original","Ako_Original_EX1_CutIn","Ako_Original_Mesh/Ako_Original_Paperboard_outline","ako_original_paperboard"),
        Proof("aru_newyear","Aru_Newyear_Ex1_CutIn","Aru_Newyear_Mesh/Aru_Newyear_Hagoita","aru_newyear_hagoita"),
    )
    private fun mesh(i:Int,material:String)=RigMesh(i,floatArrayOf(0f,0f,0f,.1f,0f,0f,0f,.1f,0f),
        FloatArray(6),FloatArray(0),IntArray(0),IntArray(0),emptyList(),
        listOf(RigPart(intArrayOf(0,1,2),null,floatArrayOf(1f,1f,1f,1f),0f,material=material),
            RigPart(intArrayOf(2,1,0),null,floatArrayOf(1f,1f,1f,1f),0f,material="second_slot")))
    private fun rig(id:String,vararg signatures:Pair<String,String>,origin:String="CHINA/73"):NativeActor {
        val nodes=signatures.mapIndexed {i,(path,_)->
            RigNode(path.substringAfterLast('/'),if(i==0)-1 else 0,path,FloatArray(3),
                floatArrayOf(0f,0f,0f,1f),floatArrayOf(1f,1f,1f),true)
        }
        return NativeActor(id,nodes,signatures.mapIndexed {i,s->mesh(i,s.second)},emptyMap(),origin)
    }

    @Test fun sixVerifiedNodesRetainOnlyTheExactRendererAndAllOfItsSlots() {
        for(case in witnessed){
            val (id,shot,node,mat)=case
            val rig=rig(id,"body" to "face","weapon" to "metal",node to mat,"$node/extra" to mat,"halo" to mat)
            assertEquals(setOf(2),rig.verifiedEmbeddedCutProps(shot))
            assertEquals(listOf(mat,"second_slot"),rig.meshes[2].parts.map {it.material})
            assertTrue(rig.verifiedEmbeddedCutProps("${shot}_other").isEmpty())
            assertTrue(rig(id,node to "other").verifiedEmbeddedCutProps(shot).isEmpty())
            assertTrue(rig(id,node to mat,node to mat).verifiedEmbeddedCutProps(shot).isEmpty())
        }
    }

    @Test fun wrongAiriIceCreamDoesNotLeakButItsOwnShotPreservesTheNativeRenderer() {
        val ice=witnessed.single {it.key=="airi_original"}
        val airi=rig(ice.key,"body" to "face",ice.node to ice.material,"equipment" to "weapon")
        for(shot in listOf("Aru_Newyear_Ex1_CutIn","Aru_Original_EX1_CutIn","Asuna_Original_EX1_CutIn"))
            assertEquals(setOf(1),airi.replacementOnlyExcludedCutProps(shot))
        assertTrue(airi.replacementOnlyExcludedCutProps(ice.shot).isEmpty())
        assertEquals(setOf(1),airi.verifiedEmbeddedCutProps(ice.shot))
    }

    @Test fun equipmentAndOtherAlreadySupportedActorsDoNotGetAddedOrHidden() {
        val a=rig("akane_original","Akane_Original_Mesh/Akane_Original_Weapon" to "weapon",
            "Akane_Original_Mesh/Akane_Original_Hanky" to "hanky")
        val b=rig("aris_original","Aris_Original_Mesh/Aris_Original_Weapon" to "weapon")
        for((rig,shot) in listOf(a to "Akane_Original_EX1_CutIn",b to "Aris_Original_EX1_CutIn")){
            assertTrue(rig.verifiedEmbeddedCutProps(shot).isEmpty())
            assertTrue(rig.replacementOnlyExcludedCutProps(shot).isEmpty())
        }
    }

    @Test fun regionAndActorIdentityCannotCrossOrRepeat() {
        val d=rig("ch0230","p" to "x")
        assertFalse(isLocalEmbeddedPropsBorrow(d,d))
        assertFalse(isLocalEmbeddedPropsBorrow(rig("CH0230","other" to "x"),d))
        assertFalse(isLocalEmbeddedPropsBorrow(rig("momoi","body" to "x",origin="JAPAN/479435"),d))
        assertFalse(isLocalEmbeddedPropsBorrow(rig("momoi","body" to "x",origin="CHINA/74"),d))
        assertFalse(isLocalEmbeddedPropsBorrow(rig("momoi","body" to "x"),rig("ch0230","p" to "x",origin="CHINA/")))
        assertTrue(isLocalEmbeddedPropsBorrow(rig("momoi","body" to "x"),d))
        assertTrue(isLocalEmbeddedPropsBorrow(rig("custom","body" to "x",origin="外部 GLB"),d))
    }
}
