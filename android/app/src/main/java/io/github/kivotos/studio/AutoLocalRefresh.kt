package io.github.kivotos.studio

import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CancellationException

/** Metadata from already-authorized, fixed read-only handles. No watcher, timer or service
 * lifecycle in the refresh engine. The caller owns foreground and publication generations. */
internal data class LocalInstallation(val version:String,val updatedAt:Long,val firstInstalledAt:Long)
internal data class LocalAssetMark(
    val size:Long,val device:Long,val inode:Long,val modified:Long,val modifiedNanos:Long,
    val changed:Long,val changedNanos:Long,
)
internal interface LocalAssetLease {
    fun isCurrent():Boolean
    fun installation(region:GameRegion):LocalInstallation?
    fun marks(region:GameRegion,dirs:List<String>,files:List<String>):Map<String,LocalAssetMark?>
    fun entries(region:GameRegion,dir:String):List<AdbFile>
    fun packing(region:GameRegion,mark:LocalAssetMark):PackingList
    fun readableDependencyIndex(region:GameRegion,mark:LocalAssetMark):Boolean
    fun readableBundle(region:GameRegion,path:String):Boolean
}

internal const val localAssetMarkFields=8

internal enum class LocalRefreshReason(val label:String) {
    SOURCE_CHANGED("本机资源连接已变化，保留原目录"),
    GAME_MISSING("游戏当前未安装，保留原资源目录"),
    INDEX_MISSING("本机资源目录未就绪，保留原目录"),
    INDEX_UNREADABLE("本机资源清单不可读，保留原目录"),
    DOWNLOADING("游戏资源可能还在下载，保留原目录"),
    NO_GAME_BUNDLES("没有可读的本机资源包，保留原目录"),
}

internal data class LocalRefreshDirectory(val mark:LocalAssetMark,val entries:List<AdbFile>)
internal data class LocalRefreshBaseline(
    val catalog:GameCatalog,
    internal val install:LocalInstallation,
    internal val packingMark:LocalAssetMark?,
    internal val unityMark:LocalAssetMark?,
    internal val packing: PackingList,
    internal val directories:Map<String,LocalRefreshDirectory>,
    /** Listed files which exist, but have not reached the manifest's expected size. An
     * append to an existing file does not change its directory entry timestamp. */
    internal val partials:List<AdbFilePath>,
    internal val cursor:Int=0,
)
internal data class AdbFilePath(val path:String,val size:Long)
internal sealed interface LocalRefreshResult {
    data class Unchanged(val baseline:LocalRefreshBaseline,val downloading:Boolean=false):LocalRefreshResult
    data class Updated(val baseline:LocalRefreshBaseline,val newModels:Set<String>,
                       val replacedOrRemoved:Boolean=false,val manifestChanged:Boolean=false):LocalRefreshResult
    data class Deferred(val reason:LocalRefreshReason):LocalRefreshResult
}

private const val statBatch=128
private const val partialBatch=96
internal const val maxDirs=4096
internal const val maxManifestBytes=64L*1024*1024
private val emptyPacking=PackingList("",emptyMap())
private fun deferred(reason:LocalRefreshReason)=LocalRefreshResult.Deferred(reason)
private fun checkpoint(){
    if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
}
internal fun safeEntry(name:String)=name.length in 1..255 && name!="." && name!=".." && name.none {
    it=='/' || it=='\\' || it==':' || it.isISOControl()
}
internal fun safeBundlePath(path:String):Boolean {
    val parts=path.split('/')
    return path.length<=1024 && parts.all(::safeEntry) && parts.first()!="Catalog" && path.endsWith(".bundle",true)
}

private fun LocalAssetLease.readMarks(region:GameRegion,dirs:Collection<String>,files:Collection<String>):Map<String,LocalAssetMark?> =
    buildMap {
        for(group in (dirs.map {true to it}+files.map {false to it}).chunked(statBatch)){
            checkpoint()
            check(isCurrent()){"本机资源连接已断开"}
            val response=marks(region,group.filter {it.first}.map {it.second},group.filterNot {it.first}.map {it.second})
            check(response.keys==group.mapTo(mutableSetOf()){it.second}){"本机资源目录读取不完整"}
            putAll(response)
        }
    }

private fun List<AdbFilePath>.batchAt(cursor:Int):List<AdbFilePath> {
    if(isEmpty())return emptyList()
    return List(minOf(size,partialBatch)){i->get((cursor+i)%size)}
}

private fun buildBundles(region:GameRegion,dirs:Map<String,LocalRefreshDirectory>,packing:PackingList):Pair<List<GameBundle>,List<AdbFilePath>> {
    val root=region.bundleDirectory
    val bundles=linkedMapOf<String,GameBundle>()
    val partial=mutableListOf<AdbFilePath>()
    for((directory,data) in dirs){
        val prefix=if(directory==root)"" else directory.removePrefix("$root/")+"/"
        for(file in data.entries){
            if(file.isDirectory || file.size<0 || !safeEntry(file.name))continue
            val path=prefix+file.name
            if(!safeBundlePath(path))continue
            val expected=packing.entries[path]
            if(expected!=null && file.size!=expected)partial+=AdbFilePath(path,file.size)
            if(file.size>0)bundles[path]=GameBundle(region,path,file.size,file.modified)
        }
    }
    for((path,expected) in packing.entries){
        if(bundles[path]?.size!=expected)bundles[path]=GameBundle(region,path,expected,available=false)
    }
    // Cursor traverses distinct, physically present incomplete files only (not every absent
    // optional package). Give model meshes and character-prefabs the earliest checks.
    val ordered=partial.sortedWith(compareBy({!it.path.isActorFile()},{it.path}))
    return bundles.values.sortedBy {it.path} to ordered
}

private fun String.isActorFile():Boolean {
    val name=substringAfterLast('/').lowercase(Locale.ROOT)
    return ("-characters-" in name || "-npcs-" in name) && ("-meshes-" in name || "-_mxprolog-" in name) ||
        name.startsWith("character-") && "-_mxload-prefabs-" in name
}

/** A stable snapshot is built off-thread and returned, never installed by the engine. A
 * first check really reads the selected server: attaching a fresh stamp to an older full
 * scan would miss a download that completed between those two operations. */
internal fun refreshLocalCatalog(
    lease:LocalAssetLease,region:GameRegion,previous:LocalRefreshBaseline?=null,
    allowMissingIndex:Boolean=false,force:Boolean=false,
):LocalRefreshResult {
    if(previous!=null && previous.catalog.region!=region || !lease.isCurrent())
        return deferred(LocalRefreshReason.SOURCE_CHANGED)
    return try {
        refreshLocalCatalogImpl(lease,region,previous,allowMissingIndex,force)
    } catch(e:CancellationException){throw e}
      catch(e:InterruptedIOException){throw e}
      catch(_:UnreadablePackingList){deferred(LocalRefreshReason.INDEX_UNREADABLE)}
      catch(_:SecurityException){deferred(LocalRefreshReason.SOURCE_CHANGED)}
      catch(_:Exception){
        if(lease.isCurrent())deferred(LocalRefreshReason.INDEX_UNREADABLE)
        else deferred(LocalRefreshReason.SOURCE_CHANGED)
    }
}

private fun refreshLocalCatalogImpl(
    lease:LocalAssetLease,region:GameRegion,old:LocalRefreshBaseline?,allowMissingIndex:Boolean,force:Boolean,
):LocalRefreshResult {
    val installed=lease.installation(region) ?: return deferred(LocalRefreshReason.GAME_MISSING)
    val root=region.bundleDirectory
    val packingPath=region.packingManifestPath
    val playerPath=region.playerCatalogPath
    val docs=listOf(packingPath,playerPath)
    val initialDirs=linkedSetOf(root).apply {addAll(old?.directories?.keys.orEmpty())}
    val watched=lease.readMarks(region,initialDirs,docs).toMutableMap()
    if(watched[root]==null)return deferred(LocalRefreshReason.INDEX_MISSING)
    val packStamp=watched[packingPath]
    val unityStamp=watched[playerPath]
    if((packStamp==null || unityStamp==null) && (!allowMissingIndex ||
            old?.packingMark!=null && packStamp==null || old?.unityMark!=null && unityStamp==null))
        return deferred(LocalRefreshReason.INDEX_MISSING)
    if(packStamp!=null && packStamp.size !in 1..maxManifestBytes ||
        unityStamp!=null && unityStamp.size<12)
        return deferred(LocalRefreshReason.DOWNLOADING)

    val sameDocs=old!=null && old.install==installed && old.packingMark==packStamp && old.unityMark==unityStamp
    val sameTree=old!=null && old.directories.all {(path,data)->watched[path]==data.mark}
    // A new packing list can replace an existing file in place without changing
    // the directory mtime. Recheck only changed expectations for *present* files.
    // A large patch relists the affected folders instead of probing every bundle.
    val packing=if(!force && old!=null && old.packingMark==packStamp && old.install==installed)old.packing
        else if(packStamp==null)emptyPacking else lease.packing(region,packStamp)
    if(packing!==old?.packing && packStamp!=null &&
        (packing.entries.isEmpty() || packing.entries.any {(path,size)->!safeBundlePath(path) || size<=0L}))
        return deferred(LocalRefreshReason.INDEX_UNREADABLE)
    val relist=mutableSetOf<String>()
    val probes=when {
        force || old==null -> emptyList()
        sameDocs && sameTree -> old.partials.batchAt(old.cursor)
        packing!==old.packing -> buildList {
            for((dir,stored) in old.directories){
                checkpoint()
                if(watched[dir]!=stored.mark)continue
                val prefix=if(dir==root)"" else dir.removePrefix("$root/")+"/"
                val delta=mutableListOf<AdbFilePath>()
                for(file in stored.entries){
                    if(file.isDirectory)continue
                    val path=prefix+file.name
                    val expected=packing.entries[path] ?: continue
                    if(old.packing.entries[path]==expected)continue
                    if(size+delta.size>=partialBatch){relist+=dir;break}
                    delta+=AdbFilePath(path,file.size)
                }
                if(dir !in relist)addAll(delta)
            }
        }
        else -> emptyList()
    }
    val probed=lease.readMarks(region,emptyList(),probes.map {"$root/"+it.path})
    val grown=probes.filter {file->probed["$root/"+file.path]?.size!=file.size}
    if(!force && sameDocs && sameTree && grown.isEmpty()){
        val saved=requireNotNull(old)
        if(!lease.isCurrent())return deferred(LocalRefreshReason.SOURCE_CHANGED)
        val cursor=if(saved.partials.isEmpty())0 else (saved.cursor+probes.size)%saved.partials.size
        return LocalRefreshResult.Unchanged(if(cursor==saved.cursor)saved else saved.copy(cursor=cursor))
    }

    if(unityStamp!=null && (force || old?.unityMark!=unityStamp || old.install!=installed) &&
        !lease.readableDependencyIndex(region,unityStamp))return deferred(LocalRefreshReason.DOWNLOADING)
    val grewByDir=grown.groupBy {file->
        val parent=file.path.substringBeforeLast('/',"")
        if(parent.isEmpty())root else "$root/$parent"
    }
    val found=linkedMapOf<String,LocalRefreshDirectory>()
    val queue=ArrayDeque<String>().apply {add(root)}
    while(queue.isNotEmpty()){
        checkpoint()
        if(found.size>=maxDirs)return deferred(LocalRefreshReason.INDEX_UNREADABLE)
        val path=queue.removeFirst()
        if(path in found)continue
        if(path !in watched)watched.putAll(lease.readMarks(region,listOf(path),emptyList()))
        val mark=watched[path] ?: return deferred(LocalRefreshReason.DOWNLOADING)
        val cached=old?.directories?.get(path)
        val listed=if(!force && path !in relist && cached!=null && cached.mark==mark){
            val patch=grewByDir[path].orEmpty().associateBy {it.path.substringAfterLast('/')}
            if(patch.isEmpty())cached.entries else cached.entries.mapNotNull {file->
                val changed=patch[file.name]
                if(changed==null || file.isDirectory)file else probed["$root/"+changed.path]?.let {stamp->
                    file.copy(size=stamp.size,modified=stamp.modified)
                }
            }
        }else lease.entries(region,path).toList()
        found[path]=LocalRefreshDirectory(mark,listed)
        for(item in listed)if(item.isDirectory && item.name!="Catalog" &&
            !item.name.endsWith(".bundle",true) && safeEntry(item.name))queue.add("$path/${item.name}")
    }
    val (bundles,partials)=buildBundles(region,found,packing)
    val byPath=bundles.associateBy {it.path}
    val newRevision=listOf(installed.version,packing.revision).filter {it.isNotBlank()}.joinToString("-")
    val candidate=GameCatalog(region,bundles,newRevision)
    val keep=old?.catalog
    // When today's list still promises a model bundle that was complete before, a missing
    // or short replacement is evidence of an unfinished update rather than of removal.
    if(keep!=null && keep.bundles.any {b->b.available && b.path.isActorFile() &&
            b.path in packing.entries && byPath[b.path]?.available!=true})
        return deferred(LocalRefreshReason.DOWNLOADING)
    if(keep?.locallyReadyModels?.isNotEmpty()==true && candidate.locallyReadyModels.isEmpty())
        return deferred(LocalRefreshReason.DOWNLOADING)
    val alreadyVerified=keep!=null && sameDocs && bundles.any {b->
        b.available && b.size>0 && keep.byName[b.name]?.let {it.available && it.path==b.path && it.size==b.size && it.modified==b.modified}==true
    }
    if(!alreadyVerified){
        val available=bundles.asSequence().filter {it.available && it.size>0}
        val witnesses=(available.filter {it.path.isActorFile()}.take(8)+available.take(16)).distinctBy {it.path}
        if(witnesses.none {b->checkpoint();lease.readableBundle(region,b.gamePath)})
            return deferred(LocalRefreshReason.NO_GAME_BUNDLES)
    }
    val finalMarks=lease.readMarks(region,found.keys,docs+probed.keys)
    if(found.any {(path,data)->finalMarks[path]!=data.mark} || docs.any {finalMarks[it]!=watched[it]} ||
        probed.any {(path,stamp)->finalMarks[path]!=stamp} || lease.installation(region)!=installed)
        return deferred(LocalRefreshReason.DOWNLOADING)
    if(!lease.isCurrent())return deferred(LocalRefreshReason.SOURCE_CHANGED)

    val cursor=if(old==null || partials.isEmpty())0 else (old.cursor+probes.size)%partials.size
    // Same catalogue and source; an incomplete file may have grown without changing an
    // available bundle. Persist only the new per-directory evidence and bounded cursor.
    val changed=!sameDocs || keep?.bundles!=bundles
    val baseline=LocalRefreshBaseline(if(!changed)requireNotNull(keep) else candidate,
        installed,packStamp,unityStamp,packing,found,partials,cursor)
    if(!changed)return LocalRefreshResult.Unchanged(baseline,grown.isNotEmpty())
    val newModels=if(keep==null)emptySet() else candidate.locallyReadyModels-keep.locallyReadyModels
    val replaced=old!=null && (old.install!=installed || old.packing.revision!=packing.revision ||
        keep?.bundles?.any {b->
            b.available && byPath[b.path]?.let {now->now.available && now.size==b.size && now.modified==b.modified}!=true
        }==true)
    val changedManifest=old!=null && (old.packingMark!=packStamp || old.unityMark!=unityStamp)
    return LocalRefreshResult.Updated(baseline,newModels,replaced,changedManifest)
}

/** Cheap structural check for a changed local Addressables file, not a full decoder.
 * A pause in downloading can yield two identical stat snapshots of a partial file. */
internal fun localDependencyIndexPresent(region:GameRegion,size:Long,read:(Long,Int)->ByteArray):Boolean {
    if(size<12L)return false
    fun part(at:Long,count:Int):ByteBuffer? {
        if(at<0 || count<=0 || count>size || at>size-count)return null
        val bytes=read(at,count)
        return bytes.takeIf {it.size==count}?.let {ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)}
    }
    if(region==GameRegion.JAPAN){
        val head=part(0,12) ?: return false
        // Same Addressables v2 and BinaryStorageBuffer key table as binaryDependencies().
        if(head.getInt(0)!=0x0de38942 || head.getInt(4)!=2)return false
        val table=head.getInt(8).toLong()
        val bytes=part(table-4,4)?.getInt(0) ?: return false
        return table>=12 && bytes>=0 && bytes%8==0 && bytes.toLong()<=size-table
    }
    if(part(0,4)?.getInt(0)!=0x04034b50 || size<22L)return false
    val count=minOf(size,65_557L).toInt()
    val tail=part(size-count,count) ?: return false
    fun u16(at:Int)=tail.getShort(at).toInt() and 0xffff
    fun u32(at:Int)=tail.getInt(at).toLong() and 0xffff_ffffL
    for(i in count-22 downTo 0){
        if(tail.getInt(i)!=0x06054b50 || i+22+u16(i+20)!=count)continue
        // Games ship a single ordinary non-spanning ZIP; refuse a partial or empty archive.
        val entries=u16(i+10)
        if(u16(i+4)!=0 || u16(i+6)!=0 || entries !in 1..65534 || u16(i+8)!=entries)continue
        val bytes=u32(i+12)
        val central=u32(i+16)
        if(bytes<46 || central<4 || central+bytes>size-count+i)continue
        if(part(central,4)?.getInt(0)==0x02014b50)return true
    }
    return false
}

/** Rehydrate only private metadata. The returned candidate is not yet safe to publish. */
internal fun restoreLocalRefreshBaseline(region:GameRegion,installed:LocalInstallation,pack:LocalAssetMark,
                                         unity:LocalAssetMark,packing:PackingList,dirs:Map<String,LocalRefreshDirectory>,
                                         cursor:Int):LocalRefreshBaseline {
    val (bundles,partials)=buildBundles(region,dirs,packing)
    require(bundles.any {it.available})
    val revision=listOf(installed.version,packing.revision).filter {it.isNotBlank()}.joinToString("-")
    return LocalRefreshBaseline(GameCatalog(region,bundles,revision),installed,pack,unity,packing,dirs,partials,
        if(partials.isNotEmpty())cursor%partials.size else 0)
}

