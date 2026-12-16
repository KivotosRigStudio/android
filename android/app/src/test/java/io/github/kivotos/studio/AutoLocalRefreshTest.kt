package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoLocalRefreshTest {
    @get:Rule val temp=TemporaryFolder()
    private val cn=GameRegion.CHINA
    private val jp=GameRegion.JAPAN
    private val root="AssetBundles"
    private val mesh0=mesh("ch4000")
    private val mesh1=mesh("ch4001")
    private fun mesh(key:String)="assets-_mx-characters-$key-_mxdependency-meshes-synth.bundle"
    private fun mark(size:Long=1,nano:Long=1,inode:Long=4)=LocalAssetMark(size,1,inode,100,nano,101,nano)

    private inner class Source:LocalAssetLease {
        val installs=mutableMapOf(cn to LocalInstallation("73",1,1),jp to LocalInstallation("479435",1,1))
        private val stats=mutableMapOf<Pair<GameRegion,String>,LocalAssetMark>()
        private val names=mutableMapOf<Pair<GameRegion,String>,MutableList<AdbFile>>()
        private val lists=mutableMapOf<GameRegion,PackingList>()
        val listed=mutableListOf<Pair<GameRegion,String>>()
        val marked=mutableListOf<Triple<GameRegion,List<String>,List<String>>>()
        val unpacked=mutableListOf<GameRegion>()
        val opened=mutableListOf<String>()
        var valid=true
        var onList:(()->Unit)?=null
        var corrupt=false
        var unavailableHeader=false
        var dependencyReadable=true
        val dependencyProbes=mutableListOf<GameRegion>()
        fun base(region:GameRegion=cn,path:String=mesh0,physical:Long=100) {
            directory(region,root,listOf(AdbFile(path,physical,false,100)))
            file(region,path,physical,1)
            manifest(region,mapOf(path to 100L),1)
            stat(region,region.playerCatalogPath,mark(600))
        }
        fun stat(region:GameRegion,path:String,value:LocalAssetMark?){
            if(value!=null)stats[region to path]=value else stats.remove(region to path)
        }
        fun directory(region:GameRegion,path:String,entries:List<AdbFile>,nanos:Long=1){
            stat(region,path,mark(nano=nanos))
            names[region to path]=entries.toMutableList()
        }
        fun manifest(region:GameRegion,paths:Map<String,Long>,nanos:Long){
            stat(region,region.packingManifestPath,mark(size=400,nano=nanos))
            lists[region]=PackingList(if(region==jp)"r98-17" else "",paths)
        }
        fun file(region:GameRegion,relative:String,size:Long,nanos:Long=1) {
            stat(region,"$root/$relative",mark(size,nanos))
        }
        fun clearCalls(){listed.clear();marked.clear();unpacked.clear();opened.clear();dependencyProbes.clear()}
        override fun isCurrent()=valid
        override fun installation(region:GameRegion)=installs[region]
        override fun marks(region:GameRegion,dirs:List<String>,files:List<String>):Map<String,LocalAssetMark?> {
            check(valid)
            require(dirs.size+files.size<=128)
            marked+=Triple(region,dirs.toList(),files.toList())
            return (dirs+files).associateWith {stats[region to it]}
        }
        override fun entries(region:GameRegion,dir:String):List<AdbFile>{
            listed+=region to dir
            return names.getValue(region to dir).toList().also {onList?.invoke()}
        }
        override fun packing(region:GameRegion,mark:LocalAssetMark):PackingList {
            unpacked+=region
            if(corrupt)throw UnreadablePackingList(IllegalArgumentException("synthetic half manifest"))
            return lists.getValue(region)
        }
        override fun readableDependencyIndex(region:GameRegion,mark:LocalAssetMark):Boolean {
            dependencyProbes+=region
            return dependencyReadable
        }
        override fun readableBundle(region:GameRegion,path:String):Boolean {
            opened+=path
            return !unavailableHeader && stats[region to path]!=null
        }
    }
    private fun LocalRefreshResult.updated()=this as LocalRefreshResult.Updated
    private fun LocalRefreshResult.unchanged()=this as LocalRefreshResult.Unchanged
    private fun LocalRefreshResult.reason()=(this as LocalRefreshResult.Deferred).reason

    @Test fun unchangedLargeInventoryNeverListsOrReadsBodiesAgain() {
        val src=Source()
        src.base()
        val names=(1..22_000).map {"fake-$it.bundle"}
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,100))+names.map {AdbFile(it,100,false,100)})
        src.manifest(cn,(names+mesh0).associateWith {100L},1)
        val initial=refreshLocalCatalog(src,cn).updated().baseline
        assertEquals(22_001,initial.catalog.bundles.size)
        src.clearCalls()
        val next=refreshLocalCatalog(src,cn,initial).unchanged()
        assertSame(initial.catalog,next.baseline.catalog)
        assertEquals(1,src.marked.size)
        assertEquals(listOf(root),src.marked.single().second)
        assertEquals(2,src.marked.single().third.size)
        assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty() && src.opened.isEmpty() && src.dependencyProbes.isEmpty())
    }

    @Test fun stableButPartialAddressablesDoesNotPublish() {
        val src=Source()
        src.base()
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        src.stat(cn,cn.playerCatalogPath,mark(650,9))
        src.dependencyReadable=false
        src.clearCalls()
        assertEquals(LocalRefreshReason.DOWNLOADING,refreshLocalCatalog(src,cn,prior).reason())
        assertEquals(listOf(cn),src.dependencyProbes)
        assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty() && src.opened.isEmpty())
    }

    @Test fun boundedDependencyProbeMatchesJpBinaryAndCnZipStructure() {
        fun verify(region:GameRegion,data:ByteArray)=localDependencyIndexPresent(region,data.size.toLong()){at,n->
            data.copyOfRange(at.toInt(),at.toInt()+n)
        }
        val japan=java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0x0de38942).putInt(2).putInt(16).putInt(8).array()
        assertTrue(verify(jp,japan))
        assertFalse(verify(jp,japan.copyOf(20)))
        val result=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(result).use {zip->
            zip.putNextEntry(java.util.zip.ZipEntry("catalog_Remote.json"))
            zip.write("{\"fixture\":true}".toByteArray())
            zip.closeEntry()
        }
        val china=result.toByteArray()
        assertTrue(verify(cn,china))
        assertFalse(verify(cn,china.copyOf(china.size-6)))
        assertFalse(verify(jp,china))
        assertFalse(verify(cn,japan))
    }

    @Test fun sameVersionNewManifestUsesOnlyChangedSubtree() {
        val src=Source()
        src.base()
        val dir="$root/models"
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,100),AdbFile("models",0,true)))
        src.directory(cn,dir,emptyList())
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        src.clearCalls()
        val path="models/$mesh1"
        src.directory(cn,dir,listOf(AdbFile(mesh1,100,false,100)),2)
        src.file(cn,path,100)
        src.manifest(cn,mapOf(mesh0 to 100L,path to 100L),2)
        val next=refreshLocalCatalog(src,cn,prior).updated()
        assertEquals("73",next.baseline.catalog.version)
        assertEquals(setOf("ch4001"),next.newModels)
        assertTrue(next.manifestChanged)
        assertFalse(next.replacedOrRemoved)
        assertEquals(listOf(cn to dir),src.listed)
        assertEquals(listOf(cn),src.unpacked)
    }

    @Test fun changedManifestRechecksReplacedFilesWithoutParentDirectoryMtimeChange() {
        for(region in listOf(cn,jp)){
            val src=Source()
            src.base(region)
            val cache=LocalRefreshCache(temp.newFolder())
            assertTrue(cache.write(refreshLocalCatalog(src,region).updated().baseline))
            val prior=requireNotNull(cache.read(region))
            src.clearCalls()
            src.manifest(region,mapOf(mesh0 to 150L),2)
            src.file(region,mesh0,120,2)
            assertEquals(LocalRefreshReason.DOWNLOADING,refreshLocalCatalog(src,region,prior).reason())
            assertEquals(100L,prior.catalog.bundles.single().size)
            src.file(region,mesh0,150,3)
            val next=refreshLocalCatalog(src,region,prior).updated()
            assertTrue(next.replacedOrRemoved)
            assertEquals(150L,next.baseline.catalog.bundles.single().size)
            assertTrue(next.baseline.catalog.bundles.single().available)
            assertTrue(src.listed.isEmpty())
            assertEquals(3,src.marked.count { "$root/$mesh0" in it.third })
            assertTrue(cache.write(next.baseline))
            src.clearCalls()
            refreshLocalCatalog(src,region,cache.read(region)).unchanged()
            assertEquals(1,src.marked.size)
            assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty())
        }
    }

    @Test fun largeInPlacePatchRelistsOnlyChangedFolderWithoutUnboundedFileProbes() {
        val src=Source()
        src.base()
        val names=(1..200).map {"item-$it.bundle"}
        val child="$root/data"
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,100),AdbFile("data",0,true)))
        src.directory(cn,child,names.map {AdbFile(it,10,false,100)})
        src.manifest(cn,names.associate {"data/$it" to 10L}+(mesh0 to 100L),1)
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        src.clearCalls()
        src.directory(cn,child,names.map {AdbFile(it,15,false,200)})
        src.manifest(cn,names.associate {"data/$it" to 15L}+(mesh0 to 100L),2)
        val next=refreshLocalCatalog(src,cn,prior).updated()
        assertTrue(next.baseline.catalog.bundles.all {it.available})
        assertEquals(listOf(cn to child),src.listed)
        assertTrue(src.marked.all {it.third.none {p->p.endsWith(".bundle")}})
    }

    @Test fun appendingAnExistingIncompleteModelIsFoundWithoutDirectoryRead() {
        val src=Source()
        src.base()
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,100),AdbFile(mesh1,12,false,100)))
        src.file(cn,mesh1,12)
        src.manifest(cn,mapOf(mesh0 to 100L,mesh1 to 100L),1)
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        assertFalse("ch4001" in prior.catalog.locallyReadyModels)
        src.clearCalls()
        src.file(cn,mesh1,100,4)
        val next=refreshLocalCatalog(src,cn,prior).updated()
        assertEquals(setOf("ch4001"),next.newModels)
        assertFalse(next.manifestChanged)
        assertFalse(next.replacedOrRemoved)
        assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty() && src.opened.isEmpty())
    }

    @Test fun partialProbesAreBoundedAndRotate() {
        val src=Source()
        src.base()
        val paths=(4500..4620).map {mesh("ch$it")}
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,100))+paths.map {AdbFile(it,4,false,100)})
        for(path in paths)src.file(cn,path,4)
        src.manifest(cn,(paths+mesh0).associateWith {100L},1)
        val first=refreshLocalCatalog(src,cn).updated().baseline
        src.file(cn,paths.last(),100,9)
        src.clearCalls()
        val notYet=refreshLocalCatalog(src,cn,first).unchanged().baseline
        assertSame(first.catalog,notYet.catalog)
        val next=refreshLocalCatalog(src,cn,notYet).updated()
        assertEquals(setOf("ch4620"),next.newModels)
        assertTrue(src.marked.all {(it.second.size+it.third.size)<=128})
        assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty())
    }

    @Test fun promisedExistingModelRemovedOrStillBeingReplacedNeverPublishesOldStageMix() {
        val src=Source()
        src.base()
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        src.directory(cn,root,listOf(AdbFile(mesh0,30,false,100),AdbFile(mesh1,100,false,100)),3)
        src.file(cn,mesh0,30,3)
        src.file(cn,mesh1,100,3)
        src.manifest(cn,mapOf(mesh0 to 100L,mesh1 to 100L),3)
        assertEquals(LocalRefreshReason.DOWNLOADING,refreshLocalCatalog(src,cn,prior).reason())
        assertTrue("ch4000" in prior.catalog.locallyReadyModels)
        assertFalse("ch4001" in prior.catalog.locallyReadyModels)
    }

    @Test fun replacedModelAndSameVersionReinstallAreReportedSeparatelyFromAnAppend() {
        val src=Source()
        src.base()
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,200)),2)
        src.file(cn,mesh0,100,4)
        val files=refreshLocalCatalog(src,cn,prior).updated()
        assertTrue(files.replacedOrRemoved)
        assertFalse(files.manifestChanged)
        assertTrue(files.newModels.isEmpty())
        src.installs[cn]=LocalInstallation("73",2,2)
        val app=refreshLocalCatalog(src,cn,files.baseline).updated()
        assertEquals("73",app.baseline.catalog.version)
        assertTrue(app.replacedOrRemoved)
    }

    @Test fun changeMidReadCorruptIndexAndLostLeaseDeferAtomically() {
        val src=Source()
        src.base()
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        src.directory(cn,root,listOf(AdbFile(mesh0,100,false,100)),8)
        src.onList={src.manifest(cn,mapOf(mesh0 to 100L),7)}
        assertEquals(LocalRefreshReason.DOWNLOADING,refreshLocalCatalog(src,cn,prior).reason())
        src.onList=null
        src.corrupt=true
        assertEquals(LocalRefreshReason.INDEX_UNREADABLE,refreshLocalCatalog(src,cn,prior).reason())
        src.corrupt=false
        src.valid=false
        src.clearCalls()
        assertEquals(LocalRefreshReason.SOURCE_CHANGED,refreshLocalCatalog(src,cn,prior).reason())
        assertTrue(src.marked.isEmpty() && src.listed.isEmpty())
    }

    @Test fun regionAndMissingFilesNeverFallBackToAnotherGame() {
        val src=Source()
        src.base(cn)
        src.base(jp,mesh1)
        val cnBase=refreshLocalCatalog(src,cn).updated().baseline
        val jpBase=refreshLocalCatalog(src,jp).updated().baseline
        assertEquals(setOf("ch4000"),cnBase.catalog.locallyReadyModels)
        assertEquals(setOf("ch4001"),jpBase.catalog.locallyReadyModels)
        src.clearCalls()
        assertEquals(LocalRefreshReason.SOURCE_CHANGED,refreshLocalCatalog(src,jp,cnBase).reason())
        src.installs.remove(cn)
        assertEquals(LocalRefreshReason.GAME_MISSING,refreshLocalCatalog(src,cn,cnBase).reason())
        src.stat(jp,jp.playerCatalogPath,null)
        assertEquals(LocalRefreshReason.INDEX_MISSING,refreshLocalCatalog(src,jp,jpBase,true).reason())
        assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty())
        assertTrue(src.marked.all {it.first==jp})
    }

    @Test fun absentOrCorruptManifestsCannotReplaceACompleteCache() {
        val src=Source()
        src.base()
        val prior=refreshLocalCatalog(src,cn).updated().baseline
        val cache=LocalRefreshCache(temp.newFolder())
        assertTrue(cache.write(prior))
        src.manifest(cn,mapOf("../profile.bundle" to 50L),9)
        assertEquals(LocalRefreshReason.INDEX_UNREADABLE,refreshLocalCatalog(src,cn,prior).reason())
        assertEquals(prior.catalog,cache.read(cn)?.catalog)
        src.stat(cn,cn.packingManifestPath,null)
        assertEquals(LocalRefreshReason.INDEX_MISSING,refreshLocalCatalog(src,cn,prior).reason())
        val partial=refreshLocalCatalog(src,cn,null,allowMissingIndex=true).updated().baseline
        assertFalse(cache.write(partial))
        assertEquals(prior.catalog,cache.read(cn)?.catalog)
    }

    @Test fun coldCacheChecksLocalStampsBeforeReuseAndKeepsRegionsSeparate() {
        val src=Source()
        src.base(cn)
        src.base(jp,mesh1)
        val cache=LocalRefreshCache(temp.newFolder())
        val cnBefore=refreshLocalCatalog(src,cn).updated().baseline
        val jpBefore=refreshLocalCatalog(src,jp).updated().baseline
        assertTrue(cache.write(cnBefore))
        assertTrue(cache.write(jpBefore))
        val cnAfter=requireNotNull(cache.read(cn))
        val jpAfter=requireNotNull(cache.read(jp))
        assertEquals(cnBefore.catalog,cnAfter.catalog)
        assertEquals(jpBefore.catalog,jpAfter.catalog)
        src.clearCalls()
        assertSame(cnAfter.catalog,refreshLocalCatalog(src,cn,cnAfter).unchanged().baseline.catalog)
        assertTrue(src.listed.isEmpty() && src.unpacked.isEmpty() && src.opened.isEmpty())
        src.stat(jp,jp.playerCatalogPath,mark(0,6))
        assertEquals(LocalRefreshReason.DOWNLOADING,refreshLocalCatalog(src,jp,jpAfter).reason())
        assertTrue(cache.clear(cn))
        assertNull(cache.read(cn))
        assertNotNull(cache.read(jp))
    }

    @Test fun manualRefreshRetiresAndFeedsTheNextAutomaticPassWithoutCrossingRegions() {
        val src=Source()
        src.base(cn)
        src.base(jp,mesh1)
        val installed=setOf(cn,jp)
        val initial=scanLocalRegions(src,installed){null}.mapValues {requireNotNull(it.value.freshBaseline())}
        src.directory(cn,root,listOf(AdbFile(mesh0,150,false,101)),1)
        src.file(cn,mesh0,150,2)
        src.manifest(cn,mapOf(mesh0 to 150L),2)
        src.clearCalls()
        val manual=scanLocalRegions(src,installed,manual=true,requested=cn){initial[it]}
        assertEquals(setOf(cn),manual.keys)
        assertEquals(setOf(cn),manual.replacedRegions())
        assertEquals(listOf(cn to root),src.listed)
        assertTrue(src.marked.all {it.first==cn})
        val replacement=requireNotNull(manual.getValue(cn).freshBaseline())
        assertEquals(initial.getValue(cn).catalog.version,replacement.catalog.version)
        assertEquals(150L,replacement.catalog.bundles.single().size)
        val current=initial+(cn to replacement)
        src.clearCalls()
        val reopened=scanLocalRegions(src,installed){current[it]}
        assertSame(replacement.catalog,reopened.getValue(cn).unchanged().baseline.catalog)
        assertSame(initial.getValue(jp).catalog,reopened.getValue(jp).unchanged().baseline.catalog)
        assertTrue(reopened.replacedRegions().isEmpty())
        assertTrue(src.unpacked.isEmpty() && src.listed.isEmpty())
        src.directory(jp,root,listOf(AdbFile(mesh1,100,false,200)),2)
        assertEquals(setOf(jp),scanLocalRegions(src,installed){current[it]}.replacedRegions())
    }

    @Test fun manualAndAutomaticChecksBothKeepIncompleteReplacementOut() {
        val src=Source()
        src.base(cn)
        src.base(jp,mesh1)
        val initial=refreshLocalCatalog(src,cn).updated().baseline
        src.directory(cn,root,listOf(AdbFile(mesh0,110,false,101)))
        src.file(cn,mesh0,110,2)
        src.manifest(cn,mapOf(mesh0 to 150L),2)
        for(force in listOf(true,false)){
            val result=scanLocalRegions(src,setOf(cn,jp),manual=force,requested=cn){initial}
            assertEquals(setOf(cn),result.keys)
            assertEquals(LocalRefreshReason.DOWNLOADING,result.getValue(cn).reason())
            assertTrue(result.replacedRegions().isEmpty())
            assertNull(result.getValue(cn).freshBaseline())
            assertEquals(100L,initial.catalog.bundles.single().size)
        }
    }

    @Test fun malformedPrivateCacheIsNotUsedEvenIfVersionHintLooksRight() {
        val src=Source()
        src.base()
        src.base(jp,mesh1)
        val folder=temp.newFolder()
        val cache=LocalRefreshCache(folder)
        assertTrue(cache.write(refreshLocalCatalog(src,jp).updated().baseline))
        val stored=java.io.File(folder,"local-resource-index-v1/japan.idx.gz")
        val wrong=java.io.File(folder,"local-resource-index-v1/china.idx.gz")
        stored.copyTo(wrong)
        assertNull(cache.read(cn))
        stored.writeBytes(stored.readBytes().copyOf(12))
        assertNull(cache.read(jp))
    }
}

