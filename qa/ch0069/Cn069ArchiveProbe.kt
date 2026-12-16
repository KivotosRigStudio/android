package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

// A diagnostic, never an acceptance rule. Does not decode or publish any game object,
// material, address, asset path, CAB name, or bytes. The shipping version gate is untouched.
internal enum class Cn069Status {
    NOT_STARTED, BAD_LAUNCH, ALREADY_USED, UNAVAILABLE, UNAUTHORIZED, WRONG_APP,
    NOT_CN73, RETIRED, INSTALL_CHANGED, HEAP_LIMIT, METADATA_MISSING, METADATA_LIMIT,
    SELECTED_TIMELINE_PIN_MISSING, TARGET_MISSING, TARGET_LIMIT, TARGET_SIZE_MISMATCH,
    METADATA_CHANGED, SOURCE_CHANGED, INVALID_FD, IO_FAILED, INDEX_INCOMPLETE,
    BAD_ARCHIVE, ARCHIVE_FORMAT, ARCHIVE_CODEC, ARCHIVE_BOUNDS, ARCHIVE_EXPANDED_LIMIT,
    UNKNOWN_ENTRY, MISSING_CAB, MULTIPLE_CABS, SERIALIZED_FORMAT, ENDIAN,
    VERSION_UNRECOGNIZED, TYPE_TREE_MISSING, CLASS142_MISSING, CLASS142_MULTIPLE,
    CLASS142_DIFFERENT, VERSION_DIFFERENT, PROFILE_ONLY
}

internal class Cn069Stop(val code:Cn069Status):Exception(null,null,false,false)
internal fun cn069Require(ok:Boolean,code:Cn069Status){if(!ok)throw Cn069Stop(code)}

internal class Cn069Report {
    var code=Cn069Status.NOT_STARTED
    var index:CnSingleIndexCodeV1?=null
    var candidates=0
    var zipBytes=0L;var packingBytes=0L;var bundleBytes=0L
    var unityFs=0;var serialized=0;var expanded=0
    var engine:String?=null;var writer:String?=null
    var cabCount=0;var typeCount=0;var objectCount=0;var containerCount=0
    var tree=false

    // This is the only intended output. Never display an exception message or resolver DTO.
    fun screen():String=buildString {
        append("CN73 / CH0069    ");append(code.name)
        index?.let {append("\nIndex ");append(it.name);append(" × ");append(candidates.coerceIn(0,1_000_000))}
        if(zipBytes>0 || packingBytes>0)append("\nZIP / JSON (B)  $zipBytes / $packingBytes")
        if(bundleBytes>0)append("\nDeclaring bundle (B)  $bundleBytes   Expanded  $expanded")
        if(unityFs>0)append("\nUnityFS $unityFs   ${engine ?: "?"}")
        if(serialized>0)append("\nSerialized $serialized   ${writer ?: "?"}")
        if(cabCount>0)append("\nCAB $cabCount   TypeTree $tree   Types $typeCount")
        if(tree)append("\nObjects $objectCount   Class142 $containerCount")

    }
}

internal object Cn069Limits {
    const val index=16*1024*1024
    const val bundle=4*1024*1024
    const val expanded=16*1024*1024
    const val schema="77fb9b60cbe3d4bca42102f9dd62a57de3e242accf6abab5e8fce5e69bc4c162"
    const val engine="2021.3.56f2"
}

// Bounded structural profile from the one in-memory array. No UnityAsset/UnityLibrary,
// dynamic type decoder, JNI call, directory lookup, or second bundle open.
internal class Cn069ArchiveProbe(private val r:Cn069Report,private val current:()->Boolean){
    private fun live()=cn069Require(current(),Cn069Status.RETIRED)
    private fun bounds(ok:Boolean)=cn069Require(ok,Cn069Status.ARCHIVE_BOUNDS)
    private fun ByteBuffer.move(n:Int){bounds(n in 0..remaining());position(position()+n)}
    private fun ByteBuffer.align(n:Int)=move((-position()) and (n-1))
    private fun ByteBuffer.u8()=get().toInt() and 255
    private fun ByteBuffer.count(cap:Int):Int=int.also {bounds(it in 0..cap)}
    private fun ByteBuffer.z(max:Int):String {
        val s=StringBuilder()
        for(i in 0..max) {
            val b=u8()
            if(b==0)return s.toString()
            bounds(b in 32..126);s.append(b.toChar())
        }
        throw Cn069Stop(Cn069Status.ARCHIVE_BOUNDS)
    }
    private fun ByteBuffer.version()=z(64).also {
        cn069Require(it.matches(Regex("[0-9]{3,4}\\.[0-9]{1,2}\\.[0-9]{1,3}[afbp][0-9]{1,3}")),Cn069Status.VERSION_UNRECOGNIZED)
    }
    private fun ByteBuffer.sub(at:Int,length:Int):ByteBuffer {
        bounds(at>=0 && length in 1..limit() && at<=limit()-length)
        return duplicate().apply {position(at);limit(at+length)}.slice().order(order())
    }
    // Decode directly into the single bounded destination; back-references may not cross a block.
    private fun inflate(src:ByteBuffer,n:Int,method:Int,output:ByteArray,start:Int){
        bounds(n>0 && start>=0 && start<=output.size-n)
        val end=start+n
        if(method==0){bounds(src.remaining()==n);src.get(output,start,n);return}
        cn069Require(method==2 || method==3,Cn069Status.ARCHIVE_CODEC)
        var at=start
        fun length(base:Int):Int {
            if(base<15)return base
            var len=15
            do {val b=src.u8();len=Math.addExact(len,b);bounds(len<=n)}while(b==255)
            return len
        }
        while(src.hasRemaining()){
            live()
            val token=src.u8()
            val literals=length(token ushr 4)
            bounds(literals<=end-at && literals<=src.remaining())
            src.get(output,at,literals);at+=literals
            if(!src.hasRemaining())break
            val dist=src.u8() or (src.u8() shl 8)
            bounds(dist in 1..at-start)
            val copies=Math.addExact(length(token and 15),4)
            bounds(copies<=end-at)
            repeat(copies){if(it and 65535==0)live();output[at]=output[at-dist];at++}
        }
        bounds(at==end)
    }

    fun inspect(bytes:ByteArray):Cn069Status {
        var temporary:ByteArray?=null
        try {
            live();bounds(bytes.size in 1..Cn069Limits.bundle)
            val wire=ByteBuffer.wrap(bytes)
            cn069Require(wire.z(16)=="UnityFS",Cn069Status.BAD_ARCHIVE)
            val format=wire.int
            r.unityFs=format.takeIf {it in 1..100} ?: 0
            cn069Require(format in 7..8,Cn069Status.ARCHIVE_FORMAT)
            wire.z(128)
            r.engine=wire.version()
            bounds(wire.long==bytes.size.toLong())
            val packed=wire.count(Cn069Limits.bundle)
            val plain=wire.count(1_048_576)
            val flags=wire.int
            bounds(plain>0 && packed>0)
            wire.align(16)
            val atTail=flags and 128!=0
            val headerAt=if(atTail)bytes.size-packed else wire.position()
            bounds(headerAt>=wire.position())
            val tableBytes=ByteArray(plain).also {temporary=it}
            inflate(wire.sub(headerAt,packed),plain,flags and 63,tableBytes,0)
            val table=ByteBuffer.wrap(tableBytes)
            if(atTail)wire.limit(headerAt) else wire.move(packed)
            if(flags and 512!=0)wire.align(16)
            table.move(16)
            val blocks=List(table.count(256)){
                Triple(table.count(Cn069Limits.expanded),table.count(Cn069Limits.bundle),table.short.toInt() and 63)
            }
            val total=blocks.sumOf {it.first.toLong()}
            cn069Require(total in 1..Cn069Limits.expanded.toLong(),Cn069Status.ARCHIVE_EXPANDED_LIMIT)
            r.expanded=total.toInt()
            bounds(blocks.sumOf {it.second.toLong()}==wire.remaining().toLong())
            val entries=List(table.count(256)) {
                val offset=Math.toIntExact(table.long);val size=Math.toIntExact(table.long)
                val tag=table.int
                val name=table.z(512).lowercase(Locale.ROOT)
                val cab=Regex("cab-[0-9a-f]{32}").matches(name)
                cn069Require(cab==(tag and 4!=0) && (cab || name.endsWith(".ress") || name.endsWith(".resource")),
                    Cn069Status.UNKNOWN_ENTRY)
                Triple(offset,size,cab)
            }
            bounds(!table.hasRemaining())
            var previous=0
            for((off,len) in entries.sortedBy {it.first}){
                bounds(off>=previous && len>0 && off<=r.expanded-len);previous=off+len
            }
            r.cabCount=entries.count {it.third}
            cn069Require(r.cabCount>0,Cn069Status.MISSING_CAB)
            cn069Require(r.cabCount==1,Cn069Status.MULTIPLE_CABS)
            val cab=entries.single {it.third}
            val data=ByteArray(r.expanded)
            try {
                var at=0
                for((n,k,method) in blocks){
                    live();inflate(wire.sub(wire.position(),k),n,method,data,at);wire.move(k);at+=n
                }
                bounds(!wire.hasRemaining() && at==data.size)
                return probeCab(ByteBuffer.wrap(data).sub(cab.first,cab.second)).also {live()}
            } finally {data.fill(0)}
        }catch(e:Cn069Stop){return e.code}
         catch(_:Exception){return Cn069Status.ARCHIVE_BOUNDS}
         finally{temporary?.fill(0)}
    }

    private fun probeCab(b:ByteBuffer):Cn069Status {
        val size=b.limit()
        b.move(8)
        val version=b.int
        r.serialized=version.takeIf {it in 1..100} ?: 0
        cn069Require(version==22,Cn069Status.SERIALIZED_FORMAT)
        b.move(4);cn069Require(b.u8()==0,Cn069Status.ENDIAN)
        b.move(7);bounds(b.long==size.toLong())
        val dataOffset=Math.toIntExact(b.long);b.move(8)
        bounds(dataOffset in b.position() until size)
        b.limit(dataOffset);b.order(ByteOrder.LITTLE_ENDIAN)
        r.writer=b.version()
        b.int
        cn069Require(b.u8()==1,Cn069Status.TYPE_TREE_MISSING)
        r.tree=true
        r.typeCount=b.count(512)
        var fingerprint:String?=null
        val types=List(r.typeCount){
            live()
            val start=b.position();val cls=b.int
            bounds(cls>0)
            b.move(3);b.move(if(cls==114)32 else 16)
            val nodes=b.count(8192);bounds(nodes>0)
            val text=b.count(1_048_576)
            b.move(Math.multiplyExact(nodes,32));b.move(text)
            if(cls==142) {
                cn069Require(fingerprint==null,Cn069Status.CLASS142_MULTIPLE)
                val digest=MessageDigest.getInstance("SHA-256")
                digest.update(b.sub(start,b.position()-start))
                fingerprint=digest.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}

            }
            b.move(Math.multiplyExact(b.count(8192),4))
            cls
        }
        val ids=HashSet<Long>()
        r.objectCount=b.count(8192)
        val spans=List(r.objectCount) {
            b.align(4)
            val id=b.long;bounds(id!=0L && ids.add(id))
            val off=Math.toIntExact(Math.addExact(dataOffset.toLong(),b.long))
            val length=b.int;val type=b.int;bounds(type in types.indices && off>=dataOffset)
            if(types[type]==142)r.containerCount++
            off to length
        }
        var end=dataOffset
        for((off,len) in spans.sortedBy {it.first}){
            bounds(off>=end && len>0 && off<=size-len);end=off+len
        }
        return when {
            r.containerCount==0->Cn069Status.CLASS142_MISSING
            r.containerCount!=1->Cn069Status.CLASS142_MULTIPLE
            r.writer!=Cn069Limits.engine || r.engine!=Cn069Limits.engine->Cn069Status.VERSION_DIFFERENT
            fingerprint!=Cn069Limits.schema->Cn069Status.CLASS142_DIFFERENT
            else->Cn069Status.PROFILE_ONLY
        }
    }
}
