package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Tiny synthetic Unity objects. No game files, device, network or Android mocks required. */
class LocalActorDiagnosticTest {
    private fun archive(name:String,vararg external:String):UnityArchive {
        val header=ByteBuffer.allocate(72).apply {
            put("UnityFS\u0000".toByteArray()).putInt(7).put(0).put(0)
            putLong(capacity().toLong()).putInt(24).putInt(24).putInt(0)
        }
        val data=ByteBuffer.allocate(256).apply {
            position(8);putInt(22)
            position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(external.size)
            for(path in external)put(ByteArray(21)).put(path.toByteArray()).put(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        return UnityArchive(name,header.array()).apply {assets+=UnityAsset(name,data)}
    }
    private fun UnityAsset.add(id:Long,type:Int,name:String="",vararg fields:Pair<String,Any>):UnityObject {
        val raw=name.toByteArray()
        val data=ByteBuffer.allocate(4+raw.size).order(ByteOrder.LITTLE_ENDIAN).apply {putInt(raw.size);put(raw);rewind()}
        val values=mapOf("m_Name" to name,*fields)
        return UnityObject(this,id,type,data){values}.also {objects[id]=it}
    }
    private fun ref(id:Long,file:Int=0)=mapOf("m_FileID" to file,"m_PathID" to id)
    private fun component(id:Long)=mapOf("component" to ref(id))
    private fun halo(key:String="arbitrary_student", hiddenClass:Int?=null, broken:Boolean=false,
                     child:Boolean=false,foreign:Boolean=false):Pair<UnityLibrary,UnityObject>{
        val a=archive("cab-unit")
        val c=a.assets.single()
        c.add(1L,1,key.uppercase()+"_Halo","m_Component" to listOf(component(2),component(3),component(4)))
        val tr=c.add(2L,4,"","m_GameObject" to ref(1),"m_Father" to ref(0),
            "m_Children" to if(child)listOf(ref(9))else emptyList<Map<String,Any>>())
        c.add(3L,33,"","m_GameObject" to ref(1),"m_Mesh" to ref(if(broken)0L else 5L))
        c.add(4L,23,"","m_GameObject" to ref(if(foreign)0L else 1L))
        c.add(5L,43,"HaloMesh")
        c.add(6L,142,"container")
        if(hiddenClass!=null)c.add(7L,hiddenClass)
        return UnityLibrary(listOf(a)) to tr
    }
    @Test fun exactSingleHaloHasTypedMessageNotMissingSkeleton() {
        for(key in listOf("ch0172","ch0173","ch0174","arbitrary_student")){
            val (library,root)=halo(key)
            assertTrue(library.soleHalo(key,listOf(root)))
            val issue=assertThrows(LocalActorDiagnostic::class.java){ActorReader(library).load(key)}
            assertEquals(key,issue.actorKey)
            assertEquals(LocalActorDiagnostic.HALO_ONLY,issue.hint)
        }
    }
    @Test fun ambiguousOrDamagedHierarchiesDoNotAssumeHaloOnly() {
        for(pair in listOf(halo("someone_else"),halo(hiddenClass=95),halo(hiddenClass=137),
            halo(hiddenClass=1),halo(child=true),halo(broken=true),halo(foreign=true))){
            val (lib,tr)=pair
            assertFalse(lib.soleHalo("arbitrary_student",listOf(tr)))
        }
        val (lib,tr)=halo()
        assertFalse(lib.soleHalo("arbitrary_student",emptyList()))
        assertFalse(lib.soleHalo("arbitrary_student",listOf(tr,tr)))
    }
    @Test fun exactFieldLookupDoesNotUseBasenameOrAnotherRegion() {
        val address="/Field/Character/field_player_foo.prefab"
        val missing=assertThrows(LocalActorDiagnostic::class.java){
            requirePrefabNames(GameRegion.CHINA,address,mapOf("/field_player_foo.prefab" to listOf("unrelated")))
        }
        assertEquals("field_player_foo",missing.actorKey)
        assertEquals(LocalModelStatus.PREFAB_NOT_INDEXED.hint,missing.hint)
        val exact=listOf("owner","material")
        assertSame(exact,requirePrefabNames(GameRegion.JAPAN,address,mapOf(address to exact)))
        assertThrows(IllegalArgumentException::class.java){requirePrefabNames(GameRegion.CHINA,address,mapOf(address to emptyList()))}
        assertThrows(IllegalArgumentException::class.java){requirePrefabNames(GameRegion.CHINA,"/Actor/test.prefab",emptyMap())}
    }
    @Test fun hintsAreScopedToThatCatalogIdentityAndKey() {
        val c=GameCatalog(GameRegion.CHINA,emptyList(),"73")
        val hint=LocalActorNotice(c,LocalActorDiagnostic("foo","missing"))
        assertEquals("missing",hint.hintFor(c,"foo"))
        assertNull(hint.hintFor(c,"bar"))
        assertNull(hint.hintFor(null,"foo"))
        assertNull(hint.hintFor(c.copy(),"foo"))
        assertNull(hint.hintFor(c.copy(region=GameRegion.JAPAN),"foo"))
    }
    private fun auxiliaries(name:String,roots:Int):UnityArchive {
        val bundle=archive(name)
        val asset=bundle.assets.single()
        repeat(roots){ index ->
            val id=index*2L+1
            asset.add(id,1,"Shared_"+index,"m_Component" to listOf(component(id+1)))
            asset.add(id+1,4,"","m_GameObject" to ref(id),"m_Father" to ref(0),
                "m_Children" to emptyList<Map<String,Any>>())
        }
        return bundle
    }
    private fun bundle(key:String,kind:String,region:GameRegion=GameRegion.CHINA)=
        GameBundle(region,"assets-_mx-characters-"+key+"-"+kind+"-one.bundle",87)
    @Test fun verifiedSharedRootsAreNotActorGeometryForTheNotice() {
        val key="any_student"
        val bare=halo(key)
        val a=archive("placeholder").apply {assets.clear();assets+=bare.second.asset}
        val archives=listOf(a,auxiliaries("prolog",28),auxiliaries("textures",0))
        val own=bundle(key,"_mxdependency-meshes")
        val shared=bundle("_mxcommon","_mxprolog")
        val faces=bundle("_mxcommon","_mxdependency-textures")
        val bundles=listOf(own,shared,faces)
        val catalog=GameCatalog(GameRegion.CHINA,bundles,"local")
        val model=UnityLibrary(archives)
        val roots=model.assets.values.flatMap {it.objects.values}.filter {it.classId==4}
        assertEquals(29,roots.size)
        assertFalse(model.soleHalo(key,roots))
        val original=assertThrows(IllegalStateException::class.java){ActorReader(model).load(key)}
        assertFalse(original is LocalActorDiagnostic)
        val proof=requireNotNull(ActorDiagnosticSources.from(catalog,key,bundles,archives))
        model.actorDiagnosticSources=proof
        assertTrue(model.soleHalo(key,roots))
        val issue=assertThrows(LocalActorDiagnostic::class.java){ActorReader(model).load(key)}
        assertEquals(LocalActorDiagnostic.HALO_ONLY,issue.hint)
        assertEquals(29,proof.actorRoots("other_key",roots).size)
        assertEquals(29,model.assets.values.sumOf {it.objects.values.count {it.classId==4}})
        val extra=auxiliaries("unclassified",1).assets.single().objects.getValue(2L)
        assertFalse(model.soleHalo(key,roots+extra))
    }
    @Test fun partialSharedOrWrongCatalogProofDoesNotNarrowRoots() {
        val key="actor"
        val own=bundle(key,"_mxdependency-meshes")
        val shared=bundle("_mxcommon","_mxprolog")
        val wrong=bundle("_mxcommon","_mxdependency-meshes")
        val unowned=bundle("somebody_else","_mxdependency-textures")
        val foreign=bundle("_mxcommon","_mxdependency-textures",GameRegion.JAPAN)
        val bundles=listOf(own,shared)
        val catalog=GameCatalog(GameRegion.CHINA,bundles+wrong+unowned+foreign)
        val files=listOf(archive("catalog"),archive("shared"))
        for(other in listOf(shared.copy(),shared.copy(available=false),wrong,unowned,foreign))
            assertNull(ActorDiagnosticSources.from(catalog,key,listOf(own,other),files))
        assertNull(ActorDiagnosticSources.from(catalog,key,bundles,files.take(1)))
        assertNull(ActorDiagnosticSources.from(catalog,key,bundles,listOf(files.first(),archive("CATALOG"))))
        assertNull(ActorDiagnosticSources.from(catalog,"_mxcommon",bundles,files))
    }
    @Test fun anotherRootFromTheSameActorStillBlocksHaloOnlyClassification() {
        val key="actor"
        val root=halo(key).second
        val own=archive("placeholder").apply {assets.clear();assets+=root.asset}
        val archives=listOf(own,auxiliaries("own-prolog",1),auxiliaries("shared",28))
        val bundles=listOf(bundle(key,"_mxdependency-meshes"),bundle(key,"_mxprolog"),bundle("_mxcommon","_mxprolog"))
        val lib=UnityLibrary(archives)
        val catalog=GameCatalog(GameRegion.CHINA,bundles)
        lib.actorDiagnosticSources=requireNotNull(ActorDiagnosticSources.from(catalog,key,bundles,archives))
        val roots=lib.assets.values.flatMap {it.objects.values}.filter {it.classId==4}
        assertFalse(lib.soleHalo(key,roots))
        val e=assertThrows(IllegalStateException::class.java){ActorReader(lib).load(key)}
        assertFalse(e is LocalActorDiagnostic)
    }
}
