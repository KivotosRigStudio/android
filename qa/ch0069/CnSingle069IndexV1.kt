package io.github.kivotos.studio

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.io.Reader
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal enum class CnSingleIndexCodeV1 {
    EXACT, CANCELLED, TIME_LIMIT, INPUT_LIMIT, ZIP_REFUSED, CATALOG_FORMAT, CATALOG_ORDER_REFUSED,
    CATALOG_REPLAY_REFUSED, CATALOG_REPLAY_MISMATCH, PRIMARY_KEY_MISSING, AMBIGUOUS_PRIMARY_KEY,
    TARGET_TYPE_REFUSED, OWNER_UNPROVEN, PACKING_FORMAT, PACKING_KEY_MISSING, AMBIGUOUS_PACKING_KEY,
    BUNDLE_SIZE_LIMIT
}
internal class CnSingleIndexV1(
    val status:CnSingleIndexCodeV1,val count:Int,val key:String?=null,val size:Long=0L,val exactAddress:String?=null,
    val bundleSizes:List<Long> = emptyList(),val bundleNames:List<String> = emptyList()
) {
    init {
        require(count in 0..2)
        require(if(status==CnSingleIndexCodeV1.EXACT)count==1 && key!=null && exactAddress!=null && size in 1L..4_194_304L
            else key==null && exactAddress==null && size==0L)
    }
}
/** Implemented only by the owner of this very same catalog file, never by a reopen factory.
 * Exact identity/current lease + completed physical EOF and a one-shot FD lseek belong to owner.
 */
internal interface Cn069CatalogRewindV1 {
    fun rewindVerifiedCatalogOnce(bytesRead:Int):Boolean
}

private object Cn069IndexStream {
    private const val LIMIT=16*1024*1024
    private const val EXPANDED=96*1024*1024
    private const val TABLE=20*1024*1024
    private const val CHUNK=16*1024
    private const val MAX_ROWS=350_000
    private const val MAX_ENTRY_ROWS=260_000
    private const val DEADLINE_NS=60_000_000_000L
    private const val PRIMARY="character/ch0069/ch0069_exs_cutin"
    private const val PICK="CH0069_Exs_Cutin"
    private const val ZIP_NAME="catalog_Remote.json"
    private const val BUNDLED="UnityEngine.ResourceManagement.ResourceProviders.BundledAssetProvider"
    private const val BUNDLE="UnityEngine.ResourceManagement.ResourceProviders.AssetBundleProvider"
    private const val TIMELINE="UnityEngine.Timeline.TimelineAsset"
    private const val RESOURCE="UnityEngine.ResourceManagement.ResourceProviders.IAssetBundleResource"
    private val comp=Regex("[A-Za-z0-9_.-]{1,180}")
    private val ZIP=CnSingleIndexCodeV1.ZIP_REFUSED
    private val CAT=CnSingleIndexCodeV1.CATALOG_FORMAT
    private val ORDER=CnSingleIndexCodeV1.CATALOG_ORDER_REFUSED
    private val CAP=CnSingleIndexCodeV1.INPUT_LIMIT
    private val PACK=CnSingleIndexCodeV1.PACKING_FORMAT
    private val OWNER=CnSingleIndexCodeV1.OWNER_UNPROVEN
    private class Stop(val status:CnSingleIndexCodeV1,val amount:Int=0):IllegalArgumentException()
    private fun want(v:Boolean,why:CnSingleIndexCodeV1,amount:Int=0){if(!v)throw Stop(why,amount)}
    private class Budget(private val current:()->Boolean) {
        private val start=System.nanoTime()
        fun check(){
            if(Thread.currentThread().isInterrupted || !current())throw Stop(CnSingleIndexCodeV1.CANCELLED)
            if(System.nanoTime()-start>=DEADLINE_NS)throw Stop(CnSingleIndexCodeV1.TIME_LIMIT)
        }
    }
    private fun logical(s:String):Boolean=s.length in 1..1024 && s.split('/').all{
        comp.matches(it) && it!="." && it!=".." && !it.endsWith(".")
    }

    /** Limits and hashes reads from the producer, never owns or copies the file. */
    private class Meter(private val input:InputStream,private val guard:Budget,hash:Boolean):InputStream(){
        private val digest=if(hash)MessageDigest.getInstance("SHA-256")else null
        var count=0; private set
        fun digestOnce()=checkNotNull(digest).digest()
        override fun read():Int {
            guard.check()
            val b=input.read()
            if(b>=0){want(count<LIMIT,CAP);count++;digest?.update(b.toByte())}
            return b
        }
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            guard.check()
            val max=minOf(len,CHUNK,LIMIT-count+1)
            val n=input.read(b,off,max)
            if(n==-1)return -1
            want(n in 1..max && count<=LIMIT-n,CAP)
            count+=n;digest?.update(b,off,n)
            return n
        }
    }
    private fun InputStream.u8():Int=read().also{want(it>=0,ZIP)}
    private fun InputStream.u16():Int=u8() or (u8() shl 8)
    private fun InputStream.i32():Int=u16() or (u16() shl 16)
    private fun InputStream.skipZip(n:Int){want(n in 0..4096,ZIP);repeat(n){u8()}}
    private fun InputStream.zipName(n:Int){want(n==ZIP_NAME.length,ZIP);for(c in ZIP_NAME)want(u8()==c.code,ZIP)}
    private data class Head(val flags:Int,val method:Int,val version:Int,val crc:Int,val bytes:Int,val plain:Int,val length:Int){
        val descriptor get()=(flags and 8)!=0
    }
    private fun header(z:InputStream):Head{
        want(z.i32()==0x04034b50,ZIP)
        val version=z.u16();val flags=z.u16();val method=z.u16()
        want(version in 10..63 && (flags and 0x808.inv())==0 && (method==0 || method==8),ZIP)
        z.i32()
        val crc=z.i32();val comp=z.i32();val plain=z.i32()
        val name=z.u16();val extra=z.u16()
        want(comp in 0..LIMIT && plain in 0..EXPANDED,CAP)
        want((flags and 8)!=0 || (comp>0 && plain>0),ZIP)
        want(method!=0 || ((flags and 8)==0 && comp==plain),ZIP)
        z.zipName(name);z.skipZip(extra)
        return Head(flags,method,version,crc,comp,plain,30+name+extra)
    }

    /** Streaming stored/deflate payload; decoder pushes back at most one fixed input chunk. */
    private class Payload(private val input:PushbackInputStream,private val h:Head,private val guard:Budget):InputStream(){
        private val inf=if(h.method==8)Inflater(true)else null
        private val buf=ByteArray(CHUNK)
        private val scalar=ByteArray(1)
        private val crc=CRC32()
        private var last=0
        private var fed=0
        var plain=0; private set
        var bytes=0; private set
        var ended=false; private set
        val sum get()=crc.value.toInt()
        override fun close(){inf?.end()}
        override fun read():Int=if(read(scalar,0,1)<0)-1 else scalar[0].toInt() and 255
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            if(ended)return -1
            guard.check()
            if(inf==null){
                val n=input.read(b,off,minOf(len,h.bytes-bytes))
                want(n>0,ZIP)
                add(b,off,n);bytes+=n
                if(bytes==h.bytes)ended=true
                return n
            }
            try{
                while(true){
                    if(inf.finished()){
                        finishDeflate()
                        return -1
                    }
                    if(inf.needsInput()){
                        val next=if(h.descriptor)buf.size else minOf(buf.size,h.bytes-fed)
                        want(next>0,ZIP)
                        last=input.read(buf,0,next)
                        want(last in 1..next,ZIP);fed+=last
                        inf.setInput(buf,0,last)
                    }
                    val n=inf.inflate(b,off,minOf(len,CHUNK,EXPANDED-plain+1))
                    if(n>0){
                        add(b,off,n)
                        if(inf.finished())finishDeflate()
                        return n
                    }
                    want(!inf.needsDictionary() && (inf.finished() || inf.needsInput()),ZIP)
                }
            }catch(_:DataFormatException){throw Stop(ZIP)}
        }
        private fun add(b:ByteArray,off:Int,n:Int){
            want(n<=EXPANDED-plain,CAP);plain+=n;crc.update(b,off,n)
        }
        private fun finishDeflate(){
            val i=checkNotNull(inf)
            val unused=i.remaining
            want(unused in 0..last,ZIP)
            if(unused!=0)input.unread(buf,last-unused,unused)
            want(i.bytesRead in 1L..LIMIT.toLong(),ZIP)
            bytes=i.bytesRead.toInt();ended=true
        }
    }
    private fun tail(z:InputStream,h:Head,p:Payload) {
        want(p.ended && p.plain in 1..EXPANDED && p.bytes in 1..LIMIT,ZIP)
        var descriptorSize=0
        if(h.descriptor){
            val first=z.i32()
            val got=if(first==0x08074b50){descriptorSize=16;z.i32()}else{descriptorSize=12;first}
            want(got==p.sum && z.i32()==p.bytes && z.i32()==p.plain &&
                (h.crc==0 || h.crc==p.sum) && (h.bytes==0 || h.bytes==p.bytes) &&
                (h.plain==0 || h.plain==p.plain),ZIP)
        }else want(h.bytes==p.bytes && h.plain==p.plain && h.crc==p.sum,ZIP)
        val offset=h.length+p.bytes+descriptorSize
        want(z.i32()==0x02014b50,ZIP)
        z.u16()
        want(z.u16()==h.version && z.u16()==h.flags && z.u16()==h.method,ZIP)
        z.i32()
        want(z.i32()==p.sum && z.i32()==p.bytes && z.i32()==p.plain,ZIP)
        val name=z.u16();val extra=z.u16();val comment=z.u16()
        want(z.u16()==0,ZIP)
        z.u16();z.i32();want(z.i32()==0,ZIP)
        z.zipName(name);z.skipZip(extra);z.skipZip(comment)
        want(z.i32()==0x06054b50 && z.u16()==0 && z.u16()==0 && z.u16()==1 && z.u16()==1 &&
            z.i32()==46+name+extra+comment && z.i32()==offset && z.u16()==0 && z.read()==-1,ZIP)
    }

    /** Fixed window Reader, no parsed JSON document. All string content is checked or discarded. */
    private class Json(input:InputStream,private val g:Budget,private val error:CnSingleIndexCodeV1){
        private val r:Reader=InputStreamReader(input,Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))
        private val window=CharArray(16384)
        private var cursor=0
        private var end=0
        private var at=readChar()
        private var chars=0
        private fun readChar():Int=try{
            if(cursor==end){end=r.read(window);cursor=0}
            if(end<0)-1 else window[cursor++].code
        }catch(_:CharacterCodingException){throw Stop(error)}
        fun take():Int{
            if((chars++ and 4095)==0)g.check()
            val old=at
            if(at>=0)at=readChar()
            return old
        }
        private fun ws(){while(when(at){9,10,13,32->true;else->false})take()}
        private fun eat(c:Char):Boolean{ws();return (at==c.code).also{if(it)take()}}
        private fun expect(c:Char){want(eat(c),error)}
        private fun hex():Int{
            val ch=take()
            return when(ch){in 48..57->ch-48;in 65..70->ch-55;in 97..102->ch-87;else->throw Stop(error)}
        }
        private fun str(max:Int,capture:Boolean):String{
            expect('"')
            val out=if(capture)StringBuilder()else null
            var n=0
            while(at!=34){
                want(at>=32,error);want(n++<max,CAP)
                var c=take()
                if(c==92){
                    c=when(val e=take()){
                        34,47,92->e;98->8;102->12;110->10;114->13;116->9
                        117->{var cp=0;repeat(4){cp=(cp shl 4) or hex()};cp}
                        else->throw Stop(error)
                    }
                }
                out?.append(c.toChar())
            }
            take();return out?.toString().orEmpty()
        }
        fun string(max:Int=1024)=str(max,true)
        fun discardString(max:Int=1024){str(max,false)}
        fun obj(max:Int=128,block:(String)->Unit){
            expect('{');if(eat('}'))return
            var n=0
            do{want(n++<max,CAP);val name=string(256);expect(':');block(name)}while(eat(','))
            expect('}')
        }
        fun arr(max:Int=MAX_ROWS,block:(Int)->Unit):Int{
            expect('[');if(eat(']'))return 0
            var n=0
            do{want(n<max,CAP);block(n++)}while(eat(','))
            expect(']');return n
        }
        private fun number(capture:Boolean):String{
            ws()
            val out=if(capture)StringBuilder()else null
            var size=0
            fun a(){want(size++<40,error);val c=take();out?.append(c.toChar())}
            fun digits(){want(at in 48..57,error);while(at in 48..57)a()}
            if(at==45)a()
            if(at==48)a()else{want(at in 49..57,error);digits()}
            if(at==46){a();digits()}
            if(at==101 || at==69){a();if(at==43 || at==45)a();digits()}
            return out?.toString().orEmpty()
        }
        fun size():Long{
            val n=number(true);want(n.all{it in '0'..'9'},error)
            return n.toLongOrNull()?:throw Stop(error)
        }
        fun skip(depth:Int=0){
            want(depth<=16,CAP)
            ws()
            when(at){
                123->obj{skip(depth+1)}
                91->arr{skip(depth+1)}
                34->discardString(32*1024*1024)
                116,102,110->{
                    val token=when(at){116->"true";102->"false";else->"null"}
                    for(c in token)want(take()==c.code,error)
                }
                else->number(false)
            }
        }
        fun table():B64{expect('"');return B64(this)}
        fun eof(){ws();want(at<0,error)}
    }

    /** 3 decoded bytes at a time; neither encoded JSON string nor binary table is retained. */
    private class B64(private val j:Json){
        private var pending=0
        private var remaining=0
        private var done=false
        var taken=0;private set
        private fun six(c:Int)=when(c){
            in 65..90->c-65;in 97..122->c-71;in 48..57->c+4;43->62;47->63;else->throw Stop(CAT)
        }
        private fun chunk(){
            val a=j.take()
            if(a==34){done=true;return}
            val x=six(a);val y=six(j.take())
            val c=j.take();val d=j.take()
            if(c==61){
                want(d==61 && (y and 15)==0 && j.take()==34,CAT)
                pending=(x shl 18) or (y shl 12);remaining=1;done=true
            }else{
                val z=six(c)
                pending=(x shl 18) or (y shl 12) or (z shl 6)
                if(d==61){
                    want((z and 3)==0 && j.take()==34,CAT);remaining=2;done=true
                }else{pending=pending or six(d);remaining=3}
            }
        }
        private fun one():Int{
            if(remaining==0){
                if(done)return -1
                chunk()
                if(remaining==0)return -1
            }
            want(taken++<TABLE,CAP)
            val b=(pending ushr 16) and 255
            pending=(pending shl 8);remaining--
            return b
        }
        fun byte():Int=one().also{want(it>=0,CAT)}
        fun i32():Int=byte() or (byte() shl 8) or (byte() shl 16) or (byte() shl 24)
        fun end(){want(one()==-1,CAT)}
    }
private data class Key(val offset:Int,val ordinal:Int,val count:Int,val length:Int)
    private fun keyData(t:B64):Key{
        val count=t.i32();want(count in 1..MAX_ROWS,CAP)
        var ordinal=-1;var offset=-1;var need=0
        repeat(count){i->
            val at=t.taken
            val tag=t.byte()
            if(tag==4){t.i32();return@repeat} // Int32 dependency key
            want(tag==0 || tag==1,CAT)
            val length=t.i32()
            want(length in 0..2048 && (tag==0 || length%2==0),CAP)
            val step=if(tag==0)1 else 2
            var same=length==PRIMARY.length*step
            var exact=same
            repeat(length/step){j->
                val ch=t.byte() or (if(step==2)t.byte() shl 8 else 0)
                if(j<PRIMARY.length){
                    if(ch!=PRIMARY[j].code)exact=false
                    if(ch !in 0..127 || ch.toChar().lowercaseChar()!=PRIMARY[j].lowercaseChar())same=false
                }else{same=false;exact=false}
            }
            if(same){need++;if(exact){ordinal=i;offset=at}}
        }
        t.end()
        want(need>0,CnSingleIndexCodeV1.PRIMARY_KEY_MISSING)
        want(need==1,CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY,2)
        want(offset>=4,CnSingleIndexCodeV1.PRIMARY_KEY_MISSING)
        return Key(offset,ordinal,count,t.taken)
    }
    private data class Loc(val id:Int,val provider:Int,val dep:Int,val primary:Int,val type:Int)
    private class Paths(val asset:Int,val dependencies:List<Int>)

    // A CN primary key can include the timeline and its subassets. The dependency
    // bucket is owner-first. Keep numeric relations until types are available.
    private class Links(val targets:Set<Int>,val offsets:IntArray,val locations:IntArray,val maxLocation:Int)
    private fun buckets(t:B64,key:Key,g:Budget):Links{
        val count=t.i32();want(count==key.count,CAT)
        val offsets=IntArray(count+1)
        val locations=IntArray(1_500_000)
        var used=0;var previous=3;var maxLocation=-1
        repeat(count){i->
            if(i and 1023==0)g.check()
            val offset=t.i32();val n=t.i32()
            want(offset>previous && offset<key.length && n in 0..MAX_ROWS,CAT)
            previous=offset
            want(n<=locations.size-used,CAP)
            if(i==key.ordinal){
                want(offset==key.offset,CAT)
                want(n in 1..256,CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY,2)
            }
            repeat(n){
                val index=t.i32()
                want(index in 0 until MAX_ENTRY_ROWS,CAT)
                locations[used++]=index
                maxLocation=maxOf(maxLocation,index)
            }
            offsets[i+1]=used
        }
        t.end()
        val ids=locations.copyOfRange(offsets[key.ordinal],offsets[key.ordinal+1])
        val targets=ids.toSet()
        want(targets.size==ids.size,CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY,2)
        return Links(targets,offsets,locations,maxLocation)
    }

    private class Selected(val assets:List<Loc>,val owner:Loc,val dependencyIds:List<Int>)
    private fun entries(t:B64,key:Key,links:Links,g:Budget):Selected {
        val count=t.i32()
        want(count in 1..MAX_ENTRY_ROWS,CAP)
        want(links.maxLocation<count,CAT)
        val ids=IntArray(count)
        val types=IntArray(count)
        val selected=mutableListOf<Loc>()
        repeat(count){i->
            val id=t.i32();val provider=t.i32();val dep=t.i32()
            t.i32();t.i32()
            val primary=t.i32();val type=t.i32()
            want(id in 0 until MAX_ROWS && provider in 0..511 && type in 0..1023,CAT)
            ids[i]=id;types[i]=(provider shl 10) or type
            if(i in links.targets){
                want(primary==key.ordinal,CnSingleIndexCodeV1.TARGET_TYPE_REFUSED,1)
                selected+=Loc(id,provider,dep,primary,type)
            }
        }
        t.end()
        val a=selected.first()
        want(selected.all{it.id==a.id && it.dep==a.dep && it.provider==a.provider},
            CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY,2)
        for(i in ids.indices){
            if(i and 1023==0)g.check()
            want(ids[i]!=a.id || i in links.targets,CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY,2)
        }
        want(a.dep in 0 until key.count && a.dep!=key.ordinal,OWNER)
        val first=links.offsets[a.dep];val end=links.offsets[a.dep+1]
        want(end-first in 1..8192,OWNER)
        val owner=links.locations[first]
        val seen=linkedSetOf<Int>()
        for(i in first until end){
            val dep=links.locations[i]
            want(ids[dep]!=a.id && seen.add(ids[dep]) && types[dep]==types[owner],OWNER)
        }
        return Selected(selected,Loc(ids[owner],types[owner] ushr 10,-1,-1,types[owner] and 1023),seen.toList())
    }

    // Stream only the selected asset and its owner-first dependency IDs.
    private class SelectedPaths(private val wanted:Paths?=null) {
        var idCount=-1;private set
        private val ids=mutableMapOf<Int,String>()
        private val prefixes=mutableListOf<String>()
        private var selected:Paths?=null
        fun ids(j:Json,known:Paths?=wanted){
            want(idCount==-1,CAT)
            selected=known
            val keep=known?.dependencies?.toHashSet()
            idCount=j.arr {i->
                if(i==known?.asset || keep?.contains(i)==true)ids[i]=j.string()
                else j.discardString()
            }
        }
        fun prefixes(j:Json){
            j.arr(4096){prefixes.add(j.string())}
        }
        fun checkIds(p:Paths){
            want(p.asset in 0 until idCount && p.dependencies.all {it in 0 until idCount},CAT)
        }
        private fun full(i:Int):String {
            val s=ids.getValue(i)
            val h=s.lastIndexOf('#')
            if(h<0)return s
            val index=s.substring(0,h).toIntOrNull()?:throw Stop(CAT)
            want(index in prefixes.indices,CAT)
            return prefixes[index]+s.substring(h+1)
        }
        fun pin():Pin? {
            val p=selected?:return null
            val a=full(p.asset)
            want(logical(a) && (a.startsWith("assets/")||a.startsWith("Assets/")) &&
                a.substringAfterLast('/').equals("$PICK.playable",ignoreCase=true),CnSingleIndexCodeV1.TARGET_TYPE_REFUSED)
            val names=p.dependencies.map {id->
                val value=full(id)
                val path=when{
                    value.startsWith("{PlatformUtils.AddressableLoadPath}/")->value.substringAfter('/')
                    value.startsWith("AssetBundles/")->value.substringAfter('/')
                    else->value
                }
                want(logical(path) && path.endsWith(".bundle",true),OWNER)
                path
            }
            want(names.map {it.lowercase()}.toSet().size==names.size,OWNER)
            return Pin(names,a)
        }
    }
    private data class Pin(val names:List<String>,val asset:String)
    private data class First(val paths:Paths,val chosen:SelectedPaths)
    private fun analyse(j:Json,g:Budget):First {
        var key:Key?=null
        var links:Links?=null
        var pathIds:Paths?=null
        var locs:Selected?=null
        val paths=SelectedPaths(null)
        val seen=HashSet<String>()
        val providers=HashSet<Int>();val bundleProviders=HashSet<Int>()
        val timelines=HashSet<Int>();val resources=HashSet<Int>()
        j.obj {f->
            want(seen.add(f),CAT)
            when(f){
                "m_KeyDataString"->key=keyData(j.table())
                "m_BucketDataString"->links=buckets(j.table(),key?:throw Stop(ORDER),g)
                "m_EntryDataString"->{
                    val k=key?:throw Stop(ORDER)
                    val join=links?:throw Stop(ORDER)
                    val pair=entries(j.table(),k,join,g)
                    links=null
                    val asset=pair.assets.first();val owner=pair.owner
                    want(asset.id!=owner.id,OWNER)
                    locs=pair;pathIds=Paths(asset.id,pair.dependencyIds)
                }
                "m_ProviderIds"->j.arr(512){i->
                    when(j.string()){BUNDLED->providers.add(i);BUNDLE->bundleProviders.add(i);else->Unit}
                }
                "m_resourceTypes"->j.arr(1024){i->
                    var name:String?=null;var asm:String?=null
                    val fields=HashSet<String>()
                    j.obj(16){k->
                        want(fields.add(k),CAT)
                        when(k){"m_ClassName"->name=j.string();"m_AssemblyName"->asm=j.string().substringBefore(',');else->j.skip()}
                    }
                    if(name==TIMELINE && asm=="Unity.Timeline")timelines.add(i)
                    if(name==RESOURCE && asm=="Unity.ResourceManager")resources.add(i)
                }
                "m_InternalIds"->paths.ids(j,pathIds)
                "m_InternalIdPrefixes"->paths.prefixes(j)
                else->j.skip()
            }
        }
        val chosen=pathIds?:throw Stop(CAT)
        val rows=locs?:throw Stop(CAT)
        val owner=rows.owner
        val asset=rows.assets.singleOrNull {it.type in timelines}
            ?:throw Stop(CnSingleIndexCodeV1.TARGET_TYPE_REFUSED,1)
        want(asset.provider in providers && asset.type in timelines,CnSingleIndexCodeV1.TARGET_TYPE_REFUSED,1)
        want(owner.provider in bundleProviders && owner.type in resources,OWNER)
        paths.checkIds(chosen)
        return First(chosen,paths)
    }
    private fun replay(j:Json,first:First):SelectedPaths{
        val p=SelectedPaths(first.paths)
        val seen=HashSet<String>()
        j.obj{f->
            want(seen.add(f),CAT)
            when(f){
                "m_InternalIds"->p.ids(j)
                "m_InternalIdPrefixes"->p.prefixes(j)
                else->j.skip()
            }
        }
        p.checkIds(first.paths)
        want(p.idCount==first.chosen.idCount,CnSingleIndexCodeV1.CATALOG_REPLAY_MISMATCH)
        return p
    }
    private class Archive<T>(val shape:T,val len:Int,val sha:ByteArray)
    private fun <T> pass(source:InputStream,g:Budget,body:(Json)->T):Archive<T>{
        val meter=Meter(source,g,true)
        val zip=PushbackInputStream(BufferedInputStream(meter,CHUNK),CHUNK)
        val header=header(zip)
        Payload(zip,header,g).use{active->
            val j=Json(active,g,CAT)
            val shape=body(j)
            j.eof()
            tail(zip,header,active)
            g.check()
            return Archive(shape,meter.count,meter.digestOnce())
        }
    }
    private fun catalogue(source:InputStream,g:Budget):Pin{
        source.use {
            val one=pass(source,g){analyse(it,g)}
            try {
                one.shape.chosen.pin()?.let{return it}
                val seek=source as? Cn069CatalogRewindV1?:throw Stop(CnSingleIndexCodeV1.CATALOG_REPLAY_REFUSED)
                g.check()
                want(seek.rewindVerifiedCatalogOnce(one.len),CnSingleIndexCodeV1.CATALOG_REPLAY_REFUSED)
                val two=pass(source,g){replay(it,one.shape)}
                try{
                    want(one.len==two.len && MessageDigest.isEqual(one.sha,two.sha),
                        CnSingleIndexCodeV1.CATALOG_REPLAY_MISMATCH)
                    return two.shape.pin()?:throw Stop(ORDER)
                }finally{two.sha.fill(0)}
            }finally{one.sha.fill(0)}
        }
    }
    private fun packing(source:InputStream,keys:List<String>,g:Budget):List<Long> {
        source.use {
            val j=Json(BufferedInputStream(Meter(source,g,false),CHUNK),g,PACK)
            var records=false
            val wanted=keys.associateBy {it.lowercase()}
            val sizes=mutableMapOf<String,Long>()
            val seen=HashSet<String>()
            j.obj{f->
                if(f=="BundleFiles"){
                    want(!records,PACK);records=true
                    j.arr {
                        var name:String?=null;var size:Long?=null
                        j.obj(32){k->
                            when(k){
                                "Name"->{want(name==null,PACK);name=j.string()}
                                "Size"->{want(size==null,PACK);size=j.size()}
                                else->j.skip()
                            }
                        }
                        val key=wanted[name?.lowercase()]
                        if(key!=null){
                            want(seen.add(key),CnSingleIndexCodeV1.AMBIGUOUS_PACKING_KEY,2)
                            if(name==key)sizes[key]=size?:throw Stop(PACK)
                        }
                    }
                }else j.skip()
            }
            // No successful stop at first match; duplicates or trailing garbage must not pass.
            j.eof();want(records,PACK)
            val ordered=keys.map {sizes[it]?:throw Stop(CnSingleIndexCodeV1.PACKING_KEY_MISSING)}
            want(ordered.first() in 1L..4_194_304L && ordered.all {it in 1L..Int.MAX_VALUE.toLong()},
                CnSingleIndexCodeV1.BUNDLE_SIZE_LIMIT,1)
            return java.util.Collections.unmodifiableList(ordered)
        }
    }

    fun run(catalog:InputStream,packing:()->InputStream,current:()->Boolean):CnSingleIndexV1 {
        val g=Budget(current)
        return try{
            val pin=catalogue(catalog,g)
            g.check()
            val sizes=packing(packing(),pin.names,g)
            g.check()
            CnSingleIndexV1(CnSingleIndexCodeV1.EXACT,1,pin.names.first(),sizes.first(),pin.asset,sizes,java.util.Collections.unmodifiableList(pin.names))
        }catch(e:Stop){CnSingleIndexV1(e.status,e.amount)}
         catch(_:CancellationException){CnSingleIndexV1(CnSingleIndexCodeV1.CANCELLED,0)}
        // All owner/FD/IO exceptions propagate without being restated or swallowed.
    }
}

/** Fixed CN CH0069 only; no other path, no outputs, no loader or authority. */
internal fun seekSelectedCnCutIndexPinV2(
    catalog:InputStream,packing:()->InputStream,stillCurrent:()->Boolean
):CnSingleIndexV1=Cn069IndexStream.run(catalog,packing,stillCurrent)
