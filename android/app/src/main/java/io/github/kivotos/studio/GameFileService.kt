package io.github.kivotos.studio

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.DataOutputStream

@androidx.annotation.Keep
class GameFileService : IGameFiles.Stub() {
    override fun destroy() = kotlin.system.exitProcess(0)
    private fun file(pkg:String,relative:String,listing:Boolean):File =
        LocalGamePaths.file(File("/sdcard/Android/data/$pkg/files"),pkg,relative,listing)
    override fun open(pkg:String,relative:String):ParcelFileDescriptor? {
        val f=file(pkg,relative,false)
        if(!f.isFile)return null
        if(relative.startsWith("MediaPatch/")){
            val magic=java.io.DataInputStream(f.inputStream()).use {it.readInt()}
            require(magic==0x4f676753){"此资源不是可直接播放的 Ogg 音频"}
        }
        return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY)
    }
    /** stat on already-allowlisted resource paths, with no recursive traversal or file read. */
    override fun assetMarks(pkg:String,dirs:Array<out String>,files:Array<out String>):LongArray {
        require(GameRegion.entries.any {it.packageId==pkg})
        val count=dirs.size.toLong()+files.size
        require(count in 1L..128L && dirs.all {it.length in 1..1024} && files.all {it.length in 1..1024}){
            "资源目录元数据请求过大"
        }
        val out=LongArray(count.toInt()*localAssetMarkFields)
        for(i in 0 until count.toInt()){
            val listing=i<dirs.size
            val name=if(listing)dirs[i] else files[i-dirs.size]
            val resolved=file(pkg,name,listing)
            val stat=try {Os.stat(resolved.path)} catch(e:ErrnoException){
                if(e.errno==OsConstants.ENOENT || e.errno==OsConstants.ENOTDIR)continue
                throw java.io.IOException("本机资源目录不可读",e)
            }
            if(if(listing)!OsConstants.S_ISDIR(stat.st_mode) else !OsConstants.S_ISREG(stat.st_mode))continue
            val at=i*localAssetMarkFields
            out[at]=1L
            out[at+1]=stat.st_size
            out[at+2]=stat.st_dev
            out[at+3]=stat.st_ino
            out[at+4]=stat.st_mtim.tv_sec
            out[at+5]=stat.st_mtim.tv_nsec
            out[at+6]=stat.st_ctim.tv_sec
            out[at+7]=stat.st_ctim.tv_nsec
        }
        return out
    }
    override fun entries(pkg:String,relative:String):ParcelFileDescriptor {
        val dir=file(pkg,relative,true)
        val region=GameRegion.entries.single {it.packageId==pkg}
        val files=if(dir.isDirectory)requireNotNull(dir.listFiles()).filter {
            LocalGamePaths.visible(region,relative,it.name,it.isDirectory)
        } else emptyList()
        val pipe=ParcelFileDescriptor.createPipe()
        kotlin.concurrent.thread {
            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).buffered()).use { out ->
                out.writeInt(files.size)
                for(f in files){out.writeUTF(f.name);out.writeLong(f.length());out.writeBoolean(f.isDirectory);out.writeLong(f.lastModified()/1000)}
            }
        }
        return pipe[0]
    }
}
