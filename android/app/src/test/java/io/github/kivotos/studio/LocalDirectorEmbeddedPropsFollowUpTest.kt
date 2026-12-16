package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalDirectorEmbeddedPropsFollowUpTest {
    private fun actor(key:String,vararg nodes:Pair<String,List<String>>):NativeActor {
        val graph=nodes.mapIndexed {i,(path,_)->
            RigNode(path.substringAfterLast('/'),if(i==0)-1 else 0,path,FloatArray(3),
                floatArrayOf(0f,0f,0f,1f),floatArrayOf(1f,1f,1f),true)
        }
        val meshes=nodes.mapIndexed {i,(_,materials)->
            RigMesh(i,floatArrayOf(0f,0f,0f, .1f,0f,0f, 0f,.1f,0f),FloatArray(6),
                FloatArray(0),IntArray(0),IntArray(0),emptyList(),
                materials.map {mat->RigPart(intArrayOf(0,1,2),null,floatArrayOf(1f,1f,1f,1f),0f,material=mat)})
        }
        return NativeActor(key,graph,meshes,emptyMap(),"CHINA/73")
    }

    @Test fun seiaPaperAndAzusaObjectCarryOnlyExactRenderersOnOriginalTimeline() {
        val seia=actor("ch0070","CH0070_Mesh/CH0070_Body" to listOf("ch0070_body"),
            "CH0070_Mesh/CH0070_Book_Outline" to listOf("ch0070_book"),
            "CH0070_Mesh/CH0070_Weapon" to listOf("ch0070_weapon"))
        assertEquals(setOf(1),seia.verifiedEmbeddedCutProps("CH0070_EX01_Cutin"))
        assertTrue(seia.verifiedEmbeddedCutProps("CH0070_EX1_Cutin").isEmpty())
        assertTrue(seia.verifiedEmbeddedCutProps("CH0070_Exs").isEmpty())
        assertTrue(seia.replacementOnlyExcludedCutProps("Other_EX").isEmpty())

        val a=actor("azusa_original","Azusa_Original_Mesh/Azusa_Original_Bullet" to listOf("azusa_original_bullet"),
            "Azusa_Original_Mesh/Azusa_Original_Wing" to listOf("azusa_original_bullet"),
            "Azusa_Original_Mesh/Azusa_Original_Weapon" to listOf("azusa_original_weapon"))
        assertEquals(setOf(0),a.verifiedEmbeddedCutProps("Azusa_Original_EX1_CutIn"))
        assertTrue(a.verifiedEmbeddedCutProps("Azusa_Swimsuit_EX1_Cutin").isEmpty())
    }

    @Test fun bagAndBottleKeepOneVerifiedRendererAndBothMaterials() {
        val path="Azusa_Swimsuit_Mesh/Azusa_Swimsuit_Travelpack_01"
        val materials=listOf("azusa_swimsuit_travelpack_01","azusa_swimsuit_travelpack_02")
        val cut="Azusa_Swimsuit_EX1_CutIn"
        val known=actor("azusa_swimsuit",path to materials)
        assertEquals(setOf(0),known.verifiedEmbeddedCutProps(cut))
        assertEquals(materials,known.meshes[0].parts.map {it.material})
        for(partial in listOf(materials.take(1),materials.takeLast(1),materials.map {it+"_unknown"}))
            assertTrue(actor("azusa_swimsuit",path to partial).verifiedEmbeddedCutProps(cut).isEmpty())
        assertTrue(actor("azusa_swimsuit",path to materials,path to materials).verifiedEmbeddedCutProps(cut).isEmpty())
    }

    @Test fun lackOfSeparateSunglassMeshDoesNotBorrowTheBody() {
        val iori=actor("ch0064","CH0064_Mesh/CH0064_Body" to listOf("ch0064_body","iori_original_face",
            "ch0064_eyemesh","iori_original_hair","ch0064_eyebrow"),
            "CH0064_Mesh/CH0064_Weapon_Can" to listOf("ch0064_weapon"))
        assertTrue(iori.verifiedEmbeddedCutProps("CH0064_EX1_Cutin").isEmpty())
        assertTrue(iori.replacementOnlyExcludedCutProps("CH0070_EX01_Cutin").isEmpty())
    }
}
