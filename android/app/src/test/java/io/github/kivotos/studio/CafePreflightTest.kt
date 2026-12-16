package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CafePreflightTest {
    private fun bundle(name:String,available:Boolean=true)=GameBundle(GameRegion.CHINA,"base/$name",42,available=available)
    private val local=GameCatalog(GameRegion.CHINA,listOf(bundle("body"),bundle("present"),bundle("short",false)),"73")
    private val roster=CafeRoster(mapOf("A" to "a","B" to "b","C" to null),mapOf("101" to "a","102" to "b","103" to null))

    @Test fun exactAddressAndPrimaryBundleAreMandatoryButOptionalMissingDependenciesAreNot(){
        val path=cafePrefabAddress("my_event094_sandbath")
        assertEquals("/AddressableAsset/Cafe/my_event094_sandbath.prefab",path)
        val addresses=mapOf("sand" to path,"chair" to "/chair","short" to "/short","lost" to "/lost",
            "optional" to "/optional","empty" to "/empty")
        val refs=mapOf(path to listOf("body","present"),"/chair" to listOf("missing","present"),
            "/short" to listOf("short","body"),"/optional" to listOf("body","short","absent","short"),
            "/empty" to emptyList())
        val notes=cafePrefabIndex(local,addresses,refs).issues
        assertFalse("Even if absent in an older catalog, an exact current match must play",notes.containsKey("sand"))
        assertEquals(CafeNotice("目录已收录，本机未找到家具主包","chair"),notes["chair"])
        assertEquals(CafeNotice("家具主包未下载或不完整","short"),notes["short"])
        assertEquals(CafeNotice("当前服目录未匹配此家具","lost"),notes["lost"])
        assertEquals(CafeNotice("家具条目缺少主包引用","empty"),notes["empty"])
        assertEquals(CafeNotice("部分家具依赖未就绪","2",false),notes["optional"])
    }

    @Test fun scanDistinguishesNoAddressFromMissingOrShortBundlesAndRecoversAfterDownload(){
        for(region in GameRegion.entries){
            val addresses=listOf("none","empty","blank","not-listed","missing","short","optional","ready")
                .associateWith {cafePrefabAddress(it)}
            val deps=mapOf(
                addresses.getValue("empty") to emptyList(),
                addresses.getValue("blank") to listOf("","ok.bundle"),
                addresses.getValue("not-listed") to listOf("lost.bundle"),
                addresses.getValue("missing") to listOf("absent.bundle"),
                addresses.getValue("short") to listOf("short.bundle"),
                addresses.getValue("optional") to listOf("ok.bundle","absent.bundle","short.bundle"),
                addresses.getValue("ready") to listOf("ok.bundle"))
            fun scan(complete:Boolean):GameCatalog {
                val files=buildList {
                    add(AdbFile("ok.bundle",100,false))
                    add(AdbFile("short.bundle",if(complete)100 else 1,false))
                    if(complete)add(AdbFile("absent.bundle",100,false))
                }
                return requireNotNull(scanGameSources(mapOf(region to "1"),
                    {pkg,_->assertEquals(region.packageId,pkg);files},{_,_->true},
                    {PackingList("fixture",mapOf("absent.bundle" to 100L,"short.bundle" to 100L))},region).catalog)
            }
            val incomplete=scan(false)
            assertNull(incomplete.byName["lost.bundle"])
            assertFalse(incomplete.byName.getValue("absent.bundle").available)
            assertFalse(incomplete.byName.getValue("short.bundle").available)
            val bad=cafePrefabIndex(incomplete,addresses,deps).issues
            assertEquals("当前服目录未匹配此家具",bad.getValue("none").label)
            for(id in listOf("empty","blank"))assertEquals("家具条目缺少主包引用",bad.getValue(id).label)
            assertEquals("目录已收录，本机未找到家具主包",bad.getValue("not-listed").label)
            for(id in listOf("short","missing"))assertEquals(CafeNotice("家具主包未下载或不完整",id),bad[id])
            assertEquals(CafeNotice("部分家具依赖未就绪","2",false),bad["optional"])
            assertNull(bad["ready"])
            val after=cafePrefabIndex(scan(true),addresses,deps).issues
            assertEquals(setOf("none","empty","blank","not-listed"),after.keys)
            assertTrue(after.values.all {it.blocked})
        }
    }

    @Test fun modelAndMotionReasonsUseTheSameEligibilityAsTheCurrentRegionReader(){
        fun mesh(key:String,present:Boolean)=bundle("assets-_mx-characters-"+key+"-_mxdependency-meshes-1.bundle",present)
        val source=GameCatalog(GameRegion.CHINA,listOf(mesh("full",true),mesh("gone",false),mesh("ch0258",true),
            bundle("character-ch0258_01-_mxload-prefabs-1.bundle",false)))
        val selected=mapOf("A" to "gone","B" to "ch0258_02","C" to "full","D" to "","101" to "full")
        val donors=mapOf("101" to "unlisted","102" to "ch0258_01","103" to "full")
        val index=source.cafeActorRoster(selected,donors)
        for((id,key) in selected)assertEquals(source.hasModel(key),index.models[id]!=null)
        for((id,key) in donors)assertEquals(source.hasModel(key),index.sources[id]!=null)
        assertEquals("full",index.models["101"])
        assertNull(index.sources["101"])
        assertEquals(LocalModelStatus.NO_MAPPING.hint,index.modelHints["D"])
        val check=CafeSelectionCheck("A",motionSource="101",presetSource="B",partnerPicks=mapOf("102_2" to "D"))
        val issues=check.check(source,index)
        assertTrue(issues.all {it.blocked})
        assertEquals(listOf(LocalModelStatus.MESH_UNAVAILABLE,LocalModelStatus.PREFAB_NOT_INDEXED,
            LocalModelStatus.MESH_NOT_INDEXED,LocalModelStatus.PREFAB_UNAVAILABLE,LocalModelStatus.NO_MAPPING)
            .map {it.hint},issues.map {it.hint})
        assertTrue(CafeSelectionCheck("C",motionSource="103").check(source,index).isEmpty())
        val translations=File("src/main/assets/native-labels.tsv").readLines().map {it.split('|')}
        for(item in issues)assertTrue(item.hint,translations.any {
            it.size==4 && it.first()==item.hint && it.all(String::isNotBlank)
        })
    }

    @Test fun borrowedActorStillNeedsOriginalMotionAndPartnerDrivers(){
        val plan=CafeSelectionCheck("A",motionSource="103",partnerPicks=mapOf("103_2" to "B","102_2" to "C"))
        assertEquals(listOf(CafeNotice("当前服缺少动作来源","103"),CafeNotice("当前服缺少搭档动作来源","103"),
            CafeNotice("当前服缺少搭档","C")),plan.check(local,roster))
        val replacement=roster.copy(models=roster.models+("C" to "chosen-c"),sources=roster.sources+("103" to "donor-c"))
        assertTrue(plan.check(local,replacement).isEmpty())
        assertEquals(listOf(CafeNotice("当前服缺少所选学生","C")),CafeSelectionCheck("C").check(local,roster))
        assertEquals(listOf(CafeNotice("当前服缺少动作来源","C")),CafeSelectionCheck("B",presetSource="C").check(local,roster))
    }

    @Test fun customActorAndPackWorkWithoutDeviceButMixedLocalRegionsDoNot(){
        val glb=CafeSelectionCheck(existingOrigin="外部 GLB",custom=true)
        assertTrue(glb.check(null,null).isEmpty())
        assertEquals(listOf(CafeNotice("请先授权 Shizuku 并读取本机游戏资源")),glb.copy(actorId="A").check(null,null))
        assertTrue(glb.copy(custom=false,motionSource="101").check(local,roster).isEmpty())
        assertTrue(CafeSelectionCheck(existingOrigin="CHINA/73").check(local,roster).isEmpty())
        for(origin in listOf("JAPAN/73","CHINA/74")){
            val selected=CafeSelectionCheck(existingOrigin=origin)
            assertEquals(listOf(CafeNotice("请选择当前服演员")),selected.check(local,roster))
            assertTrue(selected.copy(actorId="A").check(local,roster).isEmpty())
        }
    }

    @Test fun pendingIsNotAvailableButFailedPreflightAllowsNormalReaderToRetry(){
        val plan=CafeSelectionCheck("A")
        assertTrue(plan.check(local,null).single().blocked)
        assertFalse(plan.check(local,null,failed=true).single().blocked)
        assertTrue(plan.check(null,null,failed=true).single().blocked)
    }

    @Test fun cachedIndexIsReusedAcrossSelectionsButNeverAcrossCatalogInstances(){
        val cache=CafeScanCache<Int>()
        var count=0
        fun read(catalog:GameCatalog,refresh:Boolean=false)=cache.read(catalog,refresh){++count}
        assertEquals(1,read(local))
        repeat(525){assertEquals(1,read(local))}
        val second=local.copy()
        assertEquals(2,read(second))
        assertEquals(3,read(second,true))
        assertEquals(4,read(second.copy(region=GameRegion.JAPAN)))
        assertEquals(5,read(local))
        assertThrows(IllegalArgumentException::class.java){cache.read(local,true){throw IllegalArgumentException()}}
        assertEquals("failed recheck must not expose the earlier result",6,read(local))
    }

    @Test fun fourLanguageLabelsCoverPreflightStates(){
        val lines=File("src/main/assets/cafe-labels.tsv").readLines().filter {it.isNotBlank()}.map {it.split('\t')}
        assertTrue(lines.all {it.size==4 && it.none(String::isBlank)})
        val keys=lines.map {it.first()}.toSet()
        assertEquals(lines.size,keys.size)
        val text=File("src/main/java/io/github/kivotos/studio/CafePreflight.kt").readText()
        val labels=Regex("CafeNotice\\(\"([^\"]+)\"").findAll(text).map {it.groupValues[1]}.toSet()
        val native=File("src/main/assets/native-labels.tsv").readLines().map {it.substringBefore('|')}
        assertEquals(emptySet<String>(),labels-keys-native.toSet())
        val recast=File("src/main/assets/recast-labels.tsv").readLines().map {it.substringBefore('\t')}
        assertTrue(keys.intersect((native+recast).toSet()).isEmpty())
        assertTrue((keys+recast).containsAll(listOf("只看多人互动","多人互动","搭档","重置搭档","重新检查目录")))
    }
}

