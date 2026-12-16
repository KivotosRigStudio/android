package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalModelStatusTest {
    private val cn=GameRegion.CHINA
    private fun model(key:String,kind:String="meshes",ready:Boolean=true) =
        GameBundle(cn,"assets-_mx-characters-$key-_mxdependency-$kind-1.bundle",128,available=ready)
    private fun prefab(key:String,ready:Boolean=true) =
        GameBundle(cn,"$key-_mxload-prefabs-1.bundle",128,available=ready)
    private fun list(vararg files:GameBundle)=GameCatalog(cn,files.toList(),"73")
    @Test fun jointHintsCheckEverySeatWithoutClaimingMissingTakesPlay() {
        val rows=mapOf("Kirara.glb" to "kirara_original","Erika.glb" to "ch0076")
        val first=list(model("kirara_original"))
        fun status(catalog:GameCatalog,name:String)=requireNotNull(catalog.jointSeatIndex(name,false){rows[it].orEmpty()})
        assertEquals(JointSeatIndex("kirara_original",LocalModelStatus.READY),status(first,"Kirara.glb"))
        assertEquals(JointSeatIndex("ch0076",LocalModelStatus.MESH_NOT_INDEXED),status(first,"Erika.glb"))
        assertEquals(LocalModelStatus.NO_MAPPING,status(first,"unknown.glb").status)
        assertEquals(LocalModelStatus.MESH_UNAVAILABLE,status(list(model("ch0076",ready=false)),"Erika.glb").status)
        assertEquals(LocalModelStatus.READY,status(list(model("ch0076")),"Erika.glb").status)
    }
    @Test fun localOnlyJointNeverAccessesGameLookup(){
        val current=list(model("ch0076"))
        val disconnected:GameCatalog?=null
        assertNull(current.jointSeatIndex("Erika.glb",true){error("no lookup for user documents")})
        assertNull(disconnected.jointSeatIndex("Erika.glb",false){error("no lookup without catalog")})
    }
    @Test fun missingKeyDoesNotImplyDownload() {
        assertEquals(LocalModelStatus.NO_MAPPING,list().modelStatus(""))
        assertEquals(LocalModelStatus.MESH_NOT_INDEXED,list().modelStatus("actor"))
        assertEquals(LocalModelStatus.MESH_NOT_INDEXED,list(model("actor","animationclips")).modelStatus("actor"))
        assertEquals(LocalModelStatus.MESH_UNAVAILABLE,list(model("actor",ready=false)).modelStatus("actor"))
        assertEquals(LocalModelStatus.READY,list(model("actor",ready=false),model("actor")).modelStatus("actor"))
        assertEquals(LocalModelStatus.READY,list(GameBundle(cn,"prologdepengroup-assets-_mx-characters-actor-_mxprolog-1.bundle",128)).modelStatus("actor"))
    }
    @Test fun sharedMeshesNeedTheirOwnPrefabsButSportsAndFieldStayDistinct() {
        val shell=model("ch0258")
        val named="character-ch0258_01"
        assertEquals(LocalModelStatus.PREFAB_NOT_INDEXED,list(shell).modelStatus("ch0258_01"))
        assertEquals(LocalModelStatus.PREFAB_UNAVAILABLE,list(shell,prefab(named,false)).modelStatus("ch0258_01"))
        assertEquals(LocalModelStatus.MESH_NOT_INDEXED,list(prefab(named)).modelStatus("ch0258_01"))
        assertEquals(LocalModelStatus.READY,list(shell,prefab(named)).modelStatus("ch0258_01"))
        assertEquals(LocalModelStatus.READY,list(model("ch0187"),prefab("character-ch0187")).modelStatus("ch0187_cafeonly"))
        assertEquals(LocalModelStatus.READY,list(model("bgnpc_sportsfesta")).modelStatus("bgnpc_sportsfesta_student"))
        assertEquals(LocalModelStatus.PREFAB_NOT_INDEXED,list().modelStatus("field_1"))
        assertEquals(LocalModelStatus.PREFAB_UNAVAILABLE,list(prefab("field-character",false)).modelStatus("field_1"))
        assertEquals(LocalModelStatus.READY,list(prefab("field-character")).modelStatus("field_1"))
    }
    @Test fun packageListedButWrongSizeRemainsIncomplete() {
        val entry=model("actor").name
        fun scan(size:Long?)=requireNotNull(scanGameSources(mapOf(cn to "73"),
            {_,_->listOfNotNull(AdbFile("readable.bundle",5,false),size?.let {AdbFile(entry,it,false)})},
            {_,_->true},{PackingList("r",mapOf(entry to 128L))},cn).catalog)
        assertEquals(LocalModelStatus.MESH_UNAVAILABLE,scan(null).modelStatus("actor"))
        assertEquals(LocalModelStatus.MESH_UNAVAILABLE,scan(1L).modelStatus("actor"))
        assertEquals(LocalModelStatus.READY,scan(128L).modelStatus("actor"))
    }
    @Test fun triagePreservesOriginalAvailabilityOnAllPackageCombinations() {
        val keys=listOf("a","field_1","ch0258_01","ch0258_02","ch0187_cafeonly","bgnpc_sportsfesta_student")
        val entries=listOf(model("a"),prefab("field-character"),model("ch0258"),prefab("character-ch0258_01"),
            model("ch0187"),prefab("character-ch0187"),model("bgnpc_sportsfesta"))
        repeat(2187){mask->
            var state=mask
            val catalog=GameCatalog(cn,entries.mapNotNull {entry->
                val bit=state%3;state/=3
                when(bit){0->null;1->entry.copy(available=false);else->entry}
            })
            for(key in keys){
                val mesh=meshBundle(key)
                val old=if(key.startsWith("field_"))"field-character" in catalog.prefabKeys else {
                    val alias=mesh!=key && !key.startsWith("bgnpc_sportsfesta_")
                    (!alias || "character-${key.removeSuffix("_cafeonly")}" in catalog.prefabKeys) &&
                        catalog.actors[mesh].orEmpty().any {it.available && ("-meshes-" in it.name || "-_mxprolog-" in it.name)}
                }
                assertEquals("$mask:$key",old,catalog.hasModel(key))
            }
        }
    }
}
