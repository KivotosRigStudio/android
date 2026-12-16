package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

/** Host regressions: these are in-memory resource boundaries, not claims
 * about a specific game install, a URI provider, or captured device frames. */
class OfflineStagePolicyTest {
    private val jp=GameRegion.JAPAN
    private val cn=GameRegion.CHINA
    private val previous=GameCatalog(jp,emptyList(),"123-r2-4")
    private val both=mapOf(jp to "123",cn to "21")
    private val failed=GameScan(both.keys,null,listOf("国服 · 本机资源清单不可读"))

    @Test fun recoverOnlyASameInstalledPriorServerAfterExplicitFailedSwitch(){
        val retained=failed.afterServerChoice(previous,cn,both)
        assertSame(previous,retained.catalog)
        assertEquals(failed.unavailable,retained.unavailable)
        assertNull(failed.afterServerChoice(previous,jp,both).catalog)
        assertNull(failed.afterServerChoice(previous,null,both).catalog)
        assertNull(failed.afterServerChoice(previous,cn,both-jp).catalog)
        assertNull(failed.afterServerChoice(previous,cn,both+(jp to "124")).catalog)
        assertNull(failed.copy(installed=setOf(cn)).afterServerChoice(previous,cn,both).catalog)
        val fresh=GameCatalog(cn,emptyList(),"21")
        assertSame(fresh,failed.copy(catalog=fresh).afterServerChoice(previous,cn,both).catalog)
    }

    @Test fun retiredActorOrDriverCannotBeReusedEvenWhenNameAndVersionMatch(){
        fun rig(origin:String)=NativeActor("student",emptyList(),emptyList(),emptyMap(),origin)
        val old=rig("CHINA/73")
        val driver=rig("CHINA/73")
        val retired=setOf(old,driver)
        val retained=carryRecast(listOf(PriorRole("main",old,0f)),0,listOf("main")).single()!!
        assertFalse(retained.canReuseForRecast("CHINA/73",retired))
        assertFalse(driver.canReuseForRecast("CHINA/73",retired))
        assertTrue(rig("CHINA/73").canReuseForRecast("CHINA/73",retired))
        assertFalse(rig("JAPAN/73").canReuseForRecast("CHINA/73",retired))
    }

    @Test fun neutralExternalAssetsRemainUsableButOtherClientOrRevisionIsStale(){
        assertTrue(previous.isOtherVersion("CHINA/123-r2-4"))
        assertTrue(previous.isOtherVersion("JAPAN/123-r2-3"))
        assertFalse(previous.isOtherVersion("JAPAN/123-r2-4"))
        assertFalse(previous.isOtherVersion("外部 GLB"))
        assertFalse(previous.isOtherVersion(""))
    }

    @Test fun doNotRelabelAMalformedCatalogAsAnotherServer(){
        val calls=mutableListOf<GameRegion>()
        fun scan(selected:GameRegion?)=scanGameSources(both,
            {_,_->listOf(AdbFile("model.bundle",128,false))},{_,_->true},{
                calls+=it
                if(it==jp)throw UnreadablePackingList(IllegalArgumentException("malformed"))
                PackingList("r1",mapOf("model.bundle" to 128L))
            },selected)
        assertNull(scan(jp).catalog)
        assertEquals(listOf(jp),calls)
        calls.clear()
        val available=scan(null)
        assertEquals(listOf(jp,cn),calls)
        assertEquals(cn,available.catalog?.region)
        assertEquals("21-r1",available.catalog?.version)
        assertEquals(cn,available.catalog?.bundles?.single()?.region)
        assertTrue(available.unavailable.single().contains(jp.label))
    }

    @Test fun perMemberMayUseCjkFileButNeverInferAnArbitrarySeatFromItsName(){
        val seats=listOf("first","second")
        val item="本机演出·后座.GLB"
        assertEquals(mapOf("second" to item),jointMemberDocument(listOf(item),"second",seats){it})
        assertThrows(IllegalArgumentException::class.java){jointMemberDocument(listOf(item),"missing",seats){it}}
        assertThrows(IllegalArgumentException::class.java){jointMemberDocument(listOf(item,item),"first",seats){it}}
        assertThrows(IllegalArgumentException::class.java){jointDocuments(listOf(item)){it}}
    }

    @Test fun explicitDocumentAssignmentRejectsReferencesAndAmbiguousResults(){
        val bad=listOf("../bad.glb","https://files/a.glb","sample.mp4",".glb","a\u0000.glb","a".repeat(253)+".glb")
        for(name in bad)assertThrows(IllegalArgumentException::class.java){
            jointMemberDocument(listOf(name),"second",listOf("second")){it}
        }
        assertEquals(mapOf("a-b" to "a_B.joint.br"),jointDocuments(listOf("a_B.joint.br")){it})
        assertThrows(IllegalArgumentException::class.java){jointDocuments(listOf("a_B.glb","a-B.joint.br")){it}}
    }

    @Test fun seatOrderSurvivesAnExWithItsOwnIndependentCopyActors(){
        val actors=listOf(PriorRole("copy2","rightmost",3f),PriorRole("main","lead",2f),
            PriorRole("old","unassigned",-7f),PriorRole("copy1","leftmost",-3f))
        assertEquals(listOf("lead","leftmost","rightmost","unassigned"),
            carryRecast(actors,0,listOf("main","copy1","copy2","copy3")))
        assertEquals(listOf("rightmost"),carryRecast(actors,0,listOf("main")))
    }
}
