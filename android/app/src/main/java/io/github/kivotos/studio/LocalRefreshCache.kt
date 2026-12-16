package io.github.kivotos.studio

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Regional disposable app cache of directory metadata, not recordings, game contents or
 * authorization. Reading it does not authorize use: refreshLocalCatalog must restat it. */
internal class LocalRefreshCache(appCacheDir:File) {
    private val folder=File(appCacheDir,"local-resource-index-v1")
    private fun file(region:GameRegion)=File(folder,region.name.lowercase(java.util.Locale.ROOT)+".idx.gz")
    fun clear(region:GameRegion):Boolean=runCatching {
        val path=file(region)
        !path.exists() || path.delete()
    }.getOrDefault(false)

    fun read(region:GameRegion):LocalRefreshBaseline?=runCatching {
        val path=file(region)
        if(!path.isFile || path.length() !in 1..maxDisk)return null
        DataInputStream(BudgetInput(GZIPInputStream(path.inputStream().buffered()),maxPlain)).use {input->
            require(input.readInt()==magic && input.readUTF()==region.name)
            val version=input.readUTF()
            require(version.length in 1..32 && version.all {it in '0'..'9'})
            val installed=LocalInstallation(version,input.readLong(),input.readLong())
            val packStamp=input.mark()
            val unityStamp=input.mark()
            require(packStamp.size in 1..maxManifestBytes && unityStamp.size>=12)
            val revision=input.readUTF()
            require(revision.length<=128 && revision.none(Char::isISOControl))
            val entries=linkedMapOf<String,Long>()
            repeat(input.count(maxEntries)){
                val pathInGame=input.readUTF()
                val size=input.readLong()
                require(safeBundlePath(pathInGame) && pathInGame !in entries && size>0)
                entries[pathInGame]=size
            }
            require(entries.isNotEmpty())
            val dirs=linkedMapOf<String,LocalRefreshDirectory>()
            var remainingFiles=maxEntries
            repeat(input.count(maxDirs)){
                val dir=input.readUTF()
                require(validDir(region,dir) && dir !in dirs)
                val dirStamp=input.mark()
                val count=input.count(remainingFiles)
                remainingFiles-=count
                val seen=mutableSetOf<String>()
                val listed=List(count){
                    val name=input.readUTF()
                    val size=input.readLong()
                    val directory=input.readBoolean()
                    val modified=input.readLong()
                    require(safeEntry(name) && seen.add(name) && size>=0)
                    require(if(directory)!name.endsWith(".bundle",true) else name.endsWith(".bundle",true))
                    AdbFile(name,size,directory,modified)
                }
                dirs[dir]=LocalRefreshDirectory(dirStamp,listed)
            }
            val cursor=input.readInt()
            require(cursor in 0..maxEntries && input.read()==-1)
            val root=region.bundleDirectory
            require(root in dirs)
            require(dirs.all {(dir,data)->
                (dir==root || dirs[dir.substringBeforeLast('/')]?.entries?.any {
                    it.isDirectory && it.name==dir.substringAfterLast('/')
                }==true) && data.entries.all {entry->
                    !entry.isDirectory || entry.name=="Catalog" || "$dir/${entry.name}" in dirs
                }
            })
            restoreLocalRefreshBaseline(region,installed,packStamp,unityStamp,PackingList(revision,entries),dirs,cursor)
        }
    }.getOrNull()

    fun write(baseline:LocalRefreshBaseline):Boolean=runCatching {
        val region=baseline.catalog.region
        val pack=requireNotNull(baseline.packingMark)
        val unity=requireNotNull(baseline.unityMark)
        require(pack.size in 1..maxManifestBytes && unity.size>=12)
        require(baseline.packing.entries.size in 1..maxEntries && baseline.directories.size in 1..maxDirs)
        require(baseline.directories.values.sumOf {it.entries.size.toLong()}<=maxEntries)
        check(folder.exists() || folder.mkdirs())
        require(folder.isDirectory)
        val temporary=Files.createTempFile(folder.toPath(),"game-index-",".part")
        try {
            val target=file(region).toPath()
            Files.newOutputStream(temporary).use {stream->
                DataOutputStream(BudgetOutput(GZIPOutputStream(BudgetOutput(stream,maxDisk)),maxPlain)).use {out->
                    out.writeInt(magic);out.writeUTF(region.name)
                    out.writeUTF(baseline.install.version)
                    out.writeLong(baseline.install.updatedAt);out.writeLong(baseline.install.firstInstalledAt)
                    out.mark(pack);out.mark(unity)
                    out.writeUTF(baseline.packing.revision)
                    out.writeInt(baseline.packing.entries.size)
                    for((path,size) in baseline.packing.entries){checkCacheThread();out.writeUTF(path);out.writeLong(size)}
                    out.writeInt(baseline.directories.size)
                    for((dir,data) in baseline.directories){
                        out.writeUTF(dir);out.mark(data.mark);out.writeInt(data.entries.size)
                        for(entry in data.entries){
                            checkCacheThread();out.writeUTF(entry.name);out.writeLong(entry.size)
                            out.writeBoolean(entry.isDirectory);out.writeLong(entry.modified)
                        }
                    }
                    out.writeInt(baseline.cursor)
                }
            }
            Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            true
        }finally { Files.deleteIfExists(temporary) }
    }.getOrDefault(false)

    private fun validDir(region:GameRegion,dir:String):Boolean {
        val root=region.bundleDirectory
        return dir==root || dir.length<=1024 && dir.startsWith("$root/") &&
            dir.removePrefix("$root/").split('/').all {safeEntry(it) && it!="Catalog" && !it.endsWith(".bundle",true)}
    }

    private fun DataInputStream.count(cap:Int)=readInt().also {require(it in 0..cap)}
    private fun DataInputStream.mark()=LocalAssetMark(readLong(),readLong(),readLong(),readLong(),
        readLong(),readLong(),readLong()).also {mark->
        require(mark.size>=0L && mark.modifiedNanos in 0L..999_999_999 && mark.changedNanos in 0L..999_999_999)
    }
    private fun DataOutputStream.mark(m:LocalAssetMark){
        writeLong(m.size);writeLong(m.device);writeLong(m.inode);writeLong(m.modified)
        writeLong(m.modifiedNanos);writeLong(m.changed);writeLong(m.changedNanos)
    }

    private class BudgetInput(input:InputStream,private var remaining:Long):FilterInputStream(input) {
        override fun read():Int {
            checkCacheThread()
            return super.read().also {if(it>=0)consume(1)}
        }
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            checkCacheThread()
            return super.read(b,off,minOf(len.toLong(),remaining+1).toInt()).also {if(it>0)consume(it)}
        }
        private fun consume(n:Int){require(n<=remaining);remaining-=n}
    }
    private class BudgetOutput(output:OutputStream,private var remaining:Long):FilterOutputStream(output) {
        override fun write(b:Int){charge(1);out.write(b)}
        override fun write(b:ByteArray,off:Int,len:Int){charge(len);out.write(b,off,len)}
        private fun charge(n:Int){require(n<=remaining);remaining-=n}
    }
    private companion object {
        const val magic=0x4B525331 // KRS1
        const val maxDisk=8L*1024*1024
        const val maxPlain=48L*1024*1024
        const val maxEntries=100_000
        fun checkCacheThread(){if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()}
    }
}

