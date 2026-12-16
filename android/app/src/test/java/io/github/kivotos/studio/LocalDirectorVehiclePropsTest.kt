package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalDirectorVehiclePropsTest {
    private val cut="EX_CH0058_EX1_CutIn"
    private val deck=listOf("ch0058_beachtank_01","ch0058_beachtank_02")
    private val hull=listOf("ch0058_tank_01","tank_crusader_01_2")
    private val originals=listOf("CH0058_Mesh/CH0058_BeachTank_01" to deck,
        "CH0058_Mesh/CH0058_BeachTank_02" to deck,
        "CH0058_Mesh/CH0058_BeachTube" to listOf("ch0058_beachtube"),
        "CH0058_Mesh/Tank_Crusader_01" to hull)
    private val other=listOf("CH0058_Mesh/CH0058_Body" to listOf("ch0058_body","ch0058_face",deck.first()),
        "CH0058_Mesh/CH0058_Weapon" to listOf("hihumi_original_weapon",hull.first()),
        "CH0058_Mesh/bone_root/HaloRoot/Hihumi_Original_Halo" to listOf("hihumi_original_halo"))
    private fun source(items:List<Pair<String,List<String>>>,key:String="ch0058"):NativeActor {
        val nodes=items.mapIndexed {i,(path,_)->
            RigNode(path.substringAfterLast('/'),if(i==0)-1 else 0,path,FloatArray(3),
                floatArrayOf(0f,0f,0f,1f),floatArrayOf(1f,1f,1f),true)
        }
        val meshes=items.mapIndexed {i,(_,materials)->
            RigMesh(i,floatArrayOf(0f,0f,0f, .1f,0f,0f, 0f,.1f,0f),FloatArray(6),
                FloatArray(0),IntArray(0),IntArray(0),emptyList(),
                materials.map {mat->RigPart(intArrayOf(0,1,2),null,floatArrayOf(1f,1f,1f,1f),0f,material=mat)})
        }
        return NativeActor(key,nodes,meshes,emptyMap(),"CHINA/73")
    }

    @Test fun onlyFourProvenRenderersAreSelectedWithoutBodyHaloOrWeapon() {
        val b=source(other+originals)
        assertEquals(setOf(3,4,5,6),b.verifiedEmbeddedCutProps(cut))
        assertEquals(deck,b.meshes[3].parts.map {it.material})
        assertEquals(deck,b.meshes[4].parts.map {it.material})
        assertEquals(hull,b.meshes[6].parts.map {it.material})
        assertTrue(b.replacementOnlyExcludedCutProps("SomeOtherShot").isEmpty())
    }

    @Test fun oneAmbiguousDuplicateDoesNotDuplicateOthersOrSuppressTheWholeVehicle() {
        val b=source(originals+originals.first())
        assertEquals(setOf(1,2,3),b.verifiedEmbeddedCutProps(cut))
    }

    @Test fun wrongSourceWrongCutAndPathMismatchesNeverBecomeProps() {
        assertTrue(source(originals,"ch0081").verifiedEmbeddedCutProps(cut).isEmpty())
        assertTrue(source(originals).verifiedEmbeddedCutProps("CH0058_EX1_CutIn").isEmpty())
        assertTrue(source(originals).verifiedEmbeddedCutProps("EX_CH0058_EX1_CutIn_Battle").isEmpty())
        val wrong=originals.first().let {(name,mats)->"prefab/$name" to mats}
        val onlyPartial=originals.last().let {(name,mats)->name to mats.take(1)}
        val b=source(other+listOf(wrong,onlyPartial))
        assertTrue(b.verifiedEmbeddedCutProps(cut).isEmpty())
    }
}
