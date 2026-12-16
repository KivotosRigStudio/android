package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalDirectorNewTriadPropsTest {
    private fun actor(key:String,parts:List<Pair<String,String>>):NativeActor{
        val root=RigNode("${key}_Mesh",-1,"${key}_Mesh",FloatArray(3),floatArrayOf(0f,0f,0f,1f),
            floatArrayOf(1f,1f,1f),true)
        return NativeActor(key,listOf(root)+parts.map {(path,_)->
            root.copy(name=path.substringAfterLast('/'),parent=0,path=path)
        },parts.mapIndexed {i,(_,mat)->
            RigMesh(i+1,FloatArray(9),FloatArray(6),FloatArray(12),IntArray(12),IntArray(0),emptyList(),
                listOf(RigPart(intArrayOf(0,1,2),null,floatArrayOf(1f,1f,1f,1f),0f,material=mat)))
        },emptyMap(),"CHINA/73")
    }
    @Test fun flowerpotFollowsOnlyOriginalHarukaCutAndNotCommonEquipment() {
        val pot="CH0087_Mesh/CH0087_Prop_Outline" to "ch0087_flowerpot"
        val props=listOf("CH0087_Mesh/Common_HandGrenade" to "common_handgrenades",pot,
            "CH0087_Mesh/Haruka_Original_Weapon" to "haruka_original_weapon",
            "CH0087_Mesh/CH0087_Body" to "ch0087_body")
        assertEquals(setOf(1),actor("ch0087",props).verifiedEmbeddedCutProps("CH0087_EX1_Cutin"))
        assertTrue(actor("ch0087",props).verifiedEmbeddedCutProps("CH0087_Battle").isEmpty())
        assertTrue(actor("ch0087",props+pot).verifiedEmbeddedCutProps("CH0087_EX1_Cutin").isEmpty())
        assertTrue(actor("ch0087",listOf(pot.first to "ch0087_unrelated")).verifiedEmbeddedCutProps("CH0087_EX1_Cutin").isEmpty())
    }
    @Test fun drillActsOnTheExactPackedRendererAndClipNotBodyFaceOrWeapon() {
        val drill="CH0089_Mesh/CH0089_Drill_Mesh" to "ch0089_drill"
        val choice=actor("ch0089",listOf("CH0089_Mesh/CH0089_Body" to "ch0089_drill",drill,
            "CH0089_Mesh/CH0089_Weapon" to "ch0089_weapon"))
        assertEquals(setOf(1),choice.verifiedEmbeddedCutProps("CH0089_Cutin"))
        assertTrue(choice.verifiedEmbeddedCutProps("CH0089_EX1_Cutin").isEmpty())
        assertTrue(actor("ch0089",listOf("CH0089_Mesh/prop/CH0089_Drill_Mesh" to drill.second))
            .verifiedEmbeddedCutProps("CH0089_Cutin").isEmpty())
        assertTrue(actor("ch0088",listOf(drill)).verifiedEmbeddedCutProps("CH0089_Cutin").isEmpty())
    }
}
