package io.github.kivotos.studio

import android.content.*
import android.os.*
import java.io.*
import rikka.shizuku.Shizuku
import kotlinx.coroutines.CompletableDeferred

data class AdbFile(val name:String,val size:Long,val isDirectory:Boolean,val modified:Long=0)
class GameFiles(private val app:Context):Closeable {
    // The previous service defaulted to version 1. A surviving service must gain the new
    // metadata transaction without changing the old open/entries/destroy wire IDs.
    private val args=Shizuku.UserServiceArgs(ComponentName(app,GameFileService::class.java))
        .daemon(false).processNameSuffix("gamefiles").version(2)
    private val serviceLock=Any()
    @Volatile private var service:IGameFiles?=null
    private var binding:Binding?=null

    // A cancelled connection cannot be resurrected by a late binder callback.
    // Do not share a Deferred across separate user-initiated connect attempts.
    private inner class Binding:ServiceConnection {
        val ready=CompletableDeferred<Unit>()
        override fun onServiceConnected(name:ComponentName,binder:IBinder){
            synchronized(serviceLock){
                if(binding!==this || ready.isCompleted)return
                service=IGameFiles.Stub.asInterface(binder)
                ready.complete(Unit)
            }
        }
        override fun onServiceDisconnected(name:ComponentName){
            synchronized(serviceLock){
                if(binding!==this)return
                service=null
                ready.completeExceptionally(IllegalStateException("本机游戏资源连接已断开"))
            }
        }
    }
    val connected get()=service?.asBinder()?.isBinderAlive==true
    suspend fun connect(){
        check(Shizuku.pingBinder()){"请先安装并启动 Shizuku"}
        check(Shizuku.checkSelfPermission()==0){"请授权 Shizuku"}
        if(connected)return
        disconnect()
        val next=Binding()
        synchronized(serviceLock){binding=next}
        var established=false
        try {
            Shizuku.bindUserService(args,next)
            check(kotlinx.coroutines.withTimeoutOrNull(15000){next.ready.await()}!=null){"Shizuku 连接超时，请重试"}
            check(synchronized(serviceLock){binding===next && connected}){"本机游戏资源连接已断开"}
            established=true
        } finally {
            if(!established)detach(next)
        }
    }
    private fun detach(expected:Binding?=null){
        val old=synchronized(serviceLock){
            if(expected!=null && binding!==expected)return
            val prior=binding
            binding=null
            service=null
            prior
        } ?: return
        old.ready.completeExceptionally(IllegalStateException("本机游戏资源连接已断开"))
        // The remote process can already be gone when the user closes the source.
        try { if(Shizuku.pingBinder())Shizuku.unbindUserService(args,old,true) }
        catch(_:Exception){ /* Local ownership was already revoked. */ }
    }
    private fun alreadyAuthorized():Boolean=try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED
    }catch(_:IllegalStateException){false}catch(_:SecurityException){false}

    /** Cold launch may silently reuse a prior grant. Never launch Shizuku, request a
     * permission, or make a connection when its OS binder is unavailable. */
    internal suspend fun connectIfAuthorized():Boolean {
        if(!alreadyAuthorized())return false
        return try {
            if(!connected)connect()
            authorizedAssetLease()!=null
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
         catch(_:Exception){false}
    }

    /** Capture the current service and identity. Check the same authorized binding at
     * every operation, so a region update cannot silently resume on a new lease. */
    internal fun authorizedAssetLease():LocalAssetLease? {
        if(!alreadyAuthorized())return null
        val pinned=synchronized(serviceLock){
            val original=service?.takeIf {it.asBinder().isBinderAlive} ?: return null
            PinnedCutEndpointV2(serviceLock,binding,original,{binding},{service})
        }
        val remote=pinned.remote
        return object:ScopedCutReaderV2 {
            override fun boundV2()=pinned.isBound() && remote.asBinder().isBinderAlive
            override fun requireWorkerV2(){check(Looper.myLooper()!==Looper.getMainLooper())}
            override fun readScopedV2(ticket:ScopedCutLoadsV2.Read):TransferredBufferV2 {
                requireWorkerV2()
                check(boundV2() && isCurrent())
                return ticket.through(this,pinned){exact,bundle->
                    val descriptor=requireNotNull(exact.open(bundle.region.packageId,bundle.gamePath))
                    try {
                        val fd=descriptor.fileDescriptor
                        ScopedInputV2(ParcelFileDescriptor.AutoCloseInputStream(descriptor)){
                            val st=android.system.Os.fstat(fd)
                            check(android.system.OsConstants.S_ISREG(st.st_mode))
                            LocalAssetMark(st.st_size,st.st_dev,st.st_ino,st.st_mtim.tv_sec,
                                st.st_mtim.tv_nsec,st.st_ctim.tv_sec,st.st_ctim.tv_nsec)
                        }
                    }catch(error:Throwable){
                        descriptor.close()
                        throw error
                    }
                }
            }
            override fun isCurrent()=alreadyAuthorized() && synchronized(serviceLock){
                service===remote && remote.asBinder().isBinderAlive
            }
            private fun verify(){if(!isCurrent())throw SecurityException("本机资源连接已断开")}
            override fun installation(region:GameRegion):LocalInstallation? {
                verify()
                return gameInstallation(region)
            }
            override fun marks(region:GameRegion,dirs:List<String>,files:List<String>):Map<String,LocalAssetMark?> {
                verify()
                val paths=dirs+files
                require(paths.size in 1..128 && paths.toSet().size==paths.size)
                val marks=remote.assetMarks(region.packageId,dirs.toTypedArray(),files.toTypedArray())
                require(marks.size==paths.size*localAssetMarkFields){"本机资源目录读取不完整"}
                return paths.mapIndexed {i,path->
                    val at=localAssetMarkFields*i
                    val size=marks[at+1]
                    val mark=when(marks[at]){
                        0L->null
                        1L->LocalAssetMark(size,marks[at+2],marks[at+3],marks[at+4],marks[at+5],
                            marks[at+6],marks[at+7]).also {require(size>=0L)}
                        else->error("本机资源目录读取不完整")
                    }
                    path to mark
                }.toMap()
            }
            override fun entries(region:GameRegion,dir:String):List<AdbFile> {
                verify()
                return list(remote,region.packageId,dir)
            }
            override fun packing(region:GameRegion,mark:LocalAssetMark):PackingList {
                verify()
                val bytes=readBytes(remote,region.packageId,region.packingManifestPath,mark.size)
                return try {
                    when(region){
                        GameRegion.JAPAN->japanesePackingList(bytes)
                        GameRegion.CHINA->chinesePackingList(bytes.inputStream())
                    }
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                 catch(e:InterruptedIOException){throw e}
                 catch(e:Exception){throw UnreadablePackingList(e)}
            }
            override fun readableDependencyIndex(region:GameRegion,mark:LocalAssetMark):Boolean {
                verify()
                val descriptor=remote.open(region.packageId,region.playerCatalogPath) ?: return false
                return descriptor.use {opened->
                    val fd=opened.fileDescriptor
                    val stat=android.system.Os.fstat(fd)
                    if(stat.st_size!=mark.size || stat.st_dev!=mark.device || stat.st_ino!=mark.inode)return@use false
                    localDependencyIndexPresent(region,mark.size){at,count->
                        val bytes=ByteArray(count)
                        var offset=0
                        while(offset<count){
                            if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
                            val n=android.system.Os.pread(fd,bytes,offset,count-offset,at+offset)
                            if(n<=0)break
                            offset+=n
                        }
                        if(offset==count)bytes else bytes.copyOf(offset)
                    }
                }
            }
            override fun readableBundle(region:GameRegion,path:String):Boolean {
                verify()
                return canReadBundle(remote,region.packageId,path)
            }
        }
    }
    fun disconnect()=detach()
    override fun close()=disconnect()
    private fun gameInstallation(region:GameRegion):LocalInstallation?=try {
        val info=app.packageManager.getPackageInfo(region.packageId,0)
        LocalInstallation(info.longVersionCode.toString(),info.lastUpdateTime,info.firstInstallTime)
    }catch(_:android.content.pm.PackageManager.NameNotFoundException){null}
    fun installedGames()=GameRegion.entries.mapNotNull {region->gameInstallation(region)?.let {region to it.version}}.toMap()
    private fun list(remote:IGameFiles,pkg:String,path:String)=
        DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(remote.entries(pkg,path)).buffered()).use {input->
            List(input.readInt()){AdbFile(input.readUTF(),input.readLong(),input.readBoolean(),input.readLong())}
        }
    fun list(pkg:String,path:String)=list(requireNotNull(service),pkg,path)
    internal fun openAsset(region:GameRegion,path:String):ParcelFileDescriptor {
        check(connected && alreadyAuthorized()){"请先启动并授权 Shizuku"}
        return requireNotNull(service?.open(region.packageId,path)){"本机资源不存在 · $path"}
    }
    private fun stream(remote:IGameFiles,pkg:String,path:String)=remote.open(pkg,path)?.let {ParcelFileDescriptor.AutoCloseInputStream(it)}
    private fun stream(pkg:String,path:String)=stream(requireNotNull(service),pkg,path)
    private fun canReadBundle(remote:IGameFiles,pkg:String,path:String)=stream(remote,pkg,path)?.use {input->
        val magic=ByteArray(8)
        input.read(magic)==8 && String(magic,Charsets.US_ASCII)=="UnityFS\u0000"
    } ?: false
    fun canReadBundle(pkg:String,path:String)=canReadBundle(requireNotNull(service),pkg,path)
    fun readBytes(pkg:String,path:String,size:Long):ByteArray=readBytes(requireNotNull(service),pkg,path,size)
    private fun readBytes(remote:IGameFiles,pkg:String,path:String,size:Long):ByteArray =
        requireNotNull(stream(remote,pkg,path)){path}.use {input->
            // Game bundles can be tens of MB. Read directly into the final buffer,
            // not a growing ByteArrayOutputStream and another equally large copy.
            require(size in 1L..minOf(Int.MAX_VALUE.toLong()-8,Runtime.getRuntime().maxMemory())){"资源包大小无效 · $path"}
            val data=ByteArray(size.toInt())
            var offset=0
            while(offset<data.size){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
                val n=input.read(data,offset,minOf(data.size-offset,256*1024))
                check(n>0){"资源包已变化，请刷新资源 · $path"}
                offset+=n
            }
            check(input.read()==-1){"资源包已变化，请刷新资源 · $path"}
            data
        }
    internal fun playerCatalog(region:GameRegion)=requireNotNull(stream(region.packageId,region.playerCatalogPath)){
        "${region.label}缺少 Unity 依赖目录 · ${region.playerCatalogPath}"
    }.use {it.readBytes()}
    internal inner class BundleReader(private val pkg:String):Closeable {
        fun read(bundle:GameBundle):ByteArray {
            require(bundle.available && bundle.region.packageId==pkg){"资源包来源不匹配 · ${bundle.name}"}
            return readBytes(pkg,bundle.gamePath,bundle.size)
        }
        override fun close()=Unit
    }
    fun library(catalog:GameCatalog,bundles:List<GameBundle>,dependencies:(()->List<String>)?=null):UnityLibrary =
        libraryWithOrigin(catalog,bundles,null,dependencies=dependencies)

    internal fun libraryWithOrigin(catalog:GameCatalog,bundles:List<GameBundle>,actorKey:String?,
                                   onInput:((GameBundle,ByteArray)->Unit)?=null,
                                   dependencies:(()->List<String>)?):UnityLibrary {
        check(connected){"请先授权 Shizuku"}
        val seenCabs=if(onInput!=null)hashSetOf<String>() else null
        fun decode(bundle:GameBundle,bytes:ByteArray):UnityArchive {
            onInput?.invoke(bundle,bytes)
            return UnityArchive(bundle.name,bytes).also {archive->
                if(seenCabs!=null)require(archive.assets.all {seenCabs.add(it.name.lowercase())}){"演出资源包含重复 CAB"}
            }
        }
        val archives=BundleReader(catalog.region.packageId).use { reader ->
            bundles.map { bundle ->
                require(bundle.region==catalog.region && bundle.available){"${catalog.region.label}缺少此资源 · ${bundle.name}"}
                decode(bundle,reader.read(bundle))
            }
        }
        if(dependencies==null)return UnityLibrary(archives)
        val pending by lazy {
            val loaded=bundles.mapTo(mutableSetOf()){it.name}
            dependencies().distinct().asSequence().filterNot {it in loaded}
                .mapNotNull {catalog.byName[it]?.takeIf {bundle->bundle.available}}.iterator()
        }
        val byCab=mutableMapOf<String,GameBundle>()
        return UnityLibrary(archives){cab->
            while(cab !in byCab && pending.hasNext()){
                val bundle=pending.next()
                val input=requireNotNull(stream(catalog.region.packageId,bundle.gamePath)){"${catalog.region.label}缺少依赖包 · ${bundle.name}"}
                for(name in input.use {bundleAssets(bundle.name,it)})byCab[name]=bundle
            }
            byCab[cab]?.let {bundle->decode(bundle,readBytes(bundle.region.packageId,bundle.gamePath,bundle.size))}
        }.also { library ->
            if(actorKey!=null)library.actorDiagnosticSources=ActorDiagnosticSources.from(catalog,actorKey,bundles,archives)
        }
    }

}
