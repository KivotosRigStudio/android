package io.github.kivotos.studio

import org.brotli.dec.BrotliInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val DOCUMENT_LIMIT=256*1024*1024
private const val JOINT_LIMIT=64*1024*1024
private const val BAD_HEADER="请选择 glTF 2.0 二进制 GLB 文件"
private const val SIZE_ERROR="GLB 文件大小无效或超过限制"

private class ByteBudget(raw:InputStream,private var left:Int):FilterInputStream(raw) {
    override fun read():Int {
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
        val v=super.read()
        if(v>=0){require(left>0){SIZE_ERROR};left--}
        return v
    }
    override fun read(buf:ByteArray,off:Int,len:Int):Int {
        if(len==0)return 0
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
        val n=super.read(buf,off,minOf(len,left+1))
        require(n!=0 && n<=left){SIZE_ERROR}
        if(n>0)left-=n
        return n
    }
}

/** Bound both input and actual decompressed length. Never allocate a byte
 * array from a provider's advertised size or own a remote/durable URI grant. */
internal fun copyGlbDocument(input:InputStream,out:OutputStream,joint:Boolean=false,
                             maxBytes:Int=if(joint)JOINT_LIMIT else DOCUMENT_LIMIT) {
    require(maxBytes in 20..DOCUMENT_LIMIT)
    val prefix=PushbackInputStream(ByteBudget(input,maxBytes),4)
    val probe=ByteArray(4)
    fun exact(stream:InputStream,b:ByteArray){
        var at=0
        while(at<b.size){
            val n=stream.read(b,at,b.size-at)
            require(n>0){BAD_HEADER}
            at+=n
        }
    }
    exact(prefix,probe)
    prefix.unread(probe)
    val raw=probe.contentEquals("glTF".toByteArray(Charsets.US_ASCII))
    require(raw || joint){BAD_HEADER}
    val decoded:InputStream=if(raw)prefix else BrotliInputStream(prefix)
    decoded.use {
        val header=ByteArray(20)
        exact(it,header)
        val bytes=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.int==0x46546c67 && bytes.int==2){BAD_HEADER}
        val size=bytes.int
        val json=bytes.int
        require(size in 21..maxBytes && json in 1..minOf(size-20,32*1024*1024)){SIZE_ERROR}
        require(bytes.int==0x4e4f534a){BAD_HEADER}
        out.write(header)
        val chunk=ByteArray(32*1024)
        var remaining=size-20
        while(remaining>0){
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
            val n=it.read(chunk,0,minOf(remaining,chunk.size))
            require(n in 1..remaining){SIZE_ERROR}
            out.write(chunk,0,n)
            remaining-=n
        }
        require(it.read()==-1){SIZE_ERROR}
    }
}

internal fun openGlbDocument(cache:File,joint:Boolean=false,open:()->InputStream):GlbReader {
    val file=File.createTempFile("import-",".glb",cache)
    return try {
        open().use {input->file.outputStream().use {output->copyGlbDocument(input,output,joint)}}
        GlbReader(file)
    }finally{file.delete()}
}

private fun requireJointDocumentName(file:String){
    require(file.length in 1..256 &&
        file.none {it=='/' || it=='\\' || it==':' || it.isISOControl()} &&
        (file.endsWith(".glb",true) || file.endsWith(".joint.br",true)) &&
        file.substringBeforeLast('.').trim('.',' ').isNotEmpty()){"请按成员名选择 GLB 或 .joint.br"}
}

/** An explicit row chooses the seat. Unlike batch inference this also supports
 * filenames written entirely in CJK; a mixed picker response is not a choice. */
internal fun <T> jointMemberDocument(items:List<T>,slot:String,roles:Collection<String>,name:(T)->String):Map<String,T>{
    require(slot.isNotBlank() && slot in roles){"请选择联合成员"}
    val item=requireNotNull(items.singleOrNull()){"请为一名成员选择一个文件"}
    requireJointDocumentName(name(item).trim())
    return mapOf(slot to item)
}

/** Validate the entire picker result before changing any remembered entry. */
internal fun <T> jointDocuments(items:List<T>,name:(T)->String):Map<String,T>{
    require(items.size<=64){"一次最多选择 64 个联合文件"}
    val selection=linkedMapOf<String,T>()
    for(item in items){
        val file=name(item).trim()
        val slug=jointSlug(file)
        requireJointDocumentName(file)
        require(slug.isNotBlank()){"请按成员名选择 GLB 或 .joint.br"}
        require(slug !in selection){"联合文件中的成员重名"}
        selection[slug]=item
    }
    return selection
}
