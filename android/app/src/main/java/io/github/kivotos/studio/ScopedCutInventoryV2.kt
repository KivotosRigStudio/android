package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.Locale

/**
 * V2 bounded observation profile, derived from the sealed NestedExposureReaderV1
 * inventory only. The V1 dual-bundle admission rules and 4 MiB cap do not change.
 * V2 retains only bounded, immutable declaration facts; no expanded payload or handles.
 */
internal fun inspectScopedCabsV2(row:ScopedCutRowV2,value:TransferredBufferV2,maxExpanded:Int,
                                  active:()->Boolean,quota:ScopedInventoryBudgetV2,
                                  requested:List<ScopedCutAddressV2> = emptyList(),
                                  metadataTimeline:String?=null):ScopedPhysicalFactsV2 {
    require(maxExpanded in 1..67_108_864 && value.bytes.size.toLong()==row.size)
    require(metadataTimeline==null || (requested.isEmpty() && row.roleMask and 2!=0))
    val budget=minOf(maxExpanded.toLong(),Runtime.getRuntime().maxMemory()/8).toInt()
    return OneCutInventoryV2(budget,active,quota,row,requested,metadataTimeline).inspect(row,value)
}

private class OneCutInventoryV2(private val EXPANDED_LIMIT:Int,private val active:()->Boolean,
                                private val quota:ScopedInventoryBudgetV2,private val owner:ScopedCutRowV2,
                                private val requested:List<ScopedCutAddressV2>,private val metadataTimeline:String?) {
    private var localTimeline:LocalTimelineObservation?=null
    private val selected=HashSet<LocalExSelectionRole>()
    private val SUPPORTED_UNITY="6000.3.27f2"
    private fun ByteBuffer.move(n:Int){check(n in 0..remaining());position(position()+n)}
    private fun ByteBuffer.aligned(n:Int)=move((-position()) and (n-1))
    private fun ByteBuffer.u8()=get().toInt() and 255
    private fun ByteBuffer.u16()=short.toInt() and 65535
    private fun ByteBuffer.count(cap:Int):Int=int.also {check(it in 0..cap)}
    private fun ByteBuffer.contents(n:Int):ByteArray=ByteArray(n.also {check(it in 0..remaining())}).also{get(it)}
    private fun ByteBuffer.z(max:Int):String {
        val s=StringBuilder()
        for(i in 0..max){
            val b=u8()
            if(b==0)return s.toString()
            check(b in 32..126)
            s.append(b.toChar())
        }
        error("Unbounded name")
    }
    private fun ByteBuffer.sub(at:Int,length:Int):ByteBuffer {
        check(at>=0 && length in 1..limit() && at<=limit()-length)
        return duplicate().apply {position(at);limit(at+length)}.slice().order(order())
    }
    private fun expandStrict(p:ByteArray,n:Int,compression:Int):ByteArray {
        check(n in 1..EXPANDED_LIMIT && p.size in 1..EXPANDED_LIMIT)
        if(compression==0){check(p.size==n);return p}
        check(compression==2 || compression==3)
        val dst=ByteArray(n);var at=0;var written=0
        fun byte():Int {check(at<p.size);return p[at++].toInt() and 255}
        fun length(initial:Int):Int{
            if(initial!=15)return initial
            var len=15
            do{val part=byte();len=Math.addExact(len,part);check(len<=n)}while(part==255)
            return len
        }
        while(at<p.size){
            val token=byte()
            val literals=length(token ushr 4)
            check(literals<=n-written && literals<=p.size-at)
            p.copyInto(dst,written,at,at+literals)
            at+=literals;written+=literals
            if(at==p.size)break
            val dist=byte() or (byte() shl 8)
            check(dist in 1..written)
            val repeat=Math.addExact(length(token and 15),4)
            check(repeat<=n-written)
            repeat(repeat){dst[written]=dst[written-dist];written++}
        }
        check(written==n)
        return dst
    }
    private data class Span(val off:Int,val size:Int)
    private data class Entry(val wire:String,val span:Span)
    private data class ObjectRow(val id:Long,val type:Int,val span:Span,val knownActorType:Boolean,val controlType:ScopedTimelineTypeV24?)
    private data class CabInventory(val objects:List<ScopedObservedRawObjectV2>,val externalWire:List<String>,
                                    val addresses:List<ScopedContainerEntryV2>,val actorWalks:List<ScopedActorWalkV23>,val control:ScopedControlSourceV24?)
    private data class Inventory(val directory:List<Entry>,val cabs:Map<String,CabInventory>,val format:Int,val unity:String)
    private fun noOverlap(spans:List<Span>,cap:Int){
        var previous=0
        for(s in spans.sortedBy {it.off}){
            check(s.off>=previous && s.size in 1..cap && s.off<=cap-s.size){"Inventory overlapping or out of bounds"}
            previous=s.off+s.size
        }
    }
    private fun normalized(wire:String)=wire.substringAfterLast('/').lowercase(Locale.ROOT)
    private fun strictNames(names:List<String>){
        check(names.all {it.isNotBlank() && '\\' !in it && !it.endsWith('/')})
        val folded=names.map(::normalized)
        check(folded.distinct().size==folded.size){"Duplicate raw or folded entry names"}
    }
    private fun strictObjectRows(v:List<ObjectRow>,total:Int){
        check(v.isNotEmpty() && v.size<=8192)
        val seen=HashSet<Long>(v.size)
        check(v.all {it.id!=0L && seen.add(it.id)}){"Zero or duplicate raw PathID"}
        noOverlap(v.map {it.span},total)
    }
    private fun checkCab(name:String,buf:ByteBuffer,unity:String):CabInventory{
        check(active());quota.cab()
        val source=buf.duplicate() // keep the full raw CAB only until this function returns
        val size=buf.limit()
        buf.move(8);check(buf.int==22)
        buf.move(4);val end=buf.u8();check(end==0) // pinned little-endian TypeTree profile
        buf.move(7);check(buf.long==size.toLong())
        val offset=Math.toIntExact(buf.long)
        buf.move(8)
        check(offset in buf.position()..size && offset<size)
        buf.limit(offset)
        buf.order(if(end==0)ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        check(buf.z(64)==unity);buf.int;check(buf.u8()==1)
        val types=List(buf.count(512)){
            val typeStart=buf.position()
            val cls=buf.int;check(cls>0)
            buf.move(3);buf.move(if(cls==114)32 else 16)
            val nodes=buf.count(8192);check(nodes>0)
            val text=buf.count(1_048_576)
            buf.move(Math.multiplyExact(nodes,32));buf.move(text)
            if(cls==142)requireScopedContainerSchemaV2(buf.sub(typeStart,buf.position()-typeStart))
            val profile=buf.sub(typeStart,buf.position()-typeStart)
            val known=actorTypeKnownV23(cls,profile)
            val control=if(owner.roleMask and 2!=0)scopedControlTypeV24(cls,profile) else null
            buf.move(Math.multiplyExact(buf.count(8192),4))
            Triple(cls,known,control)
        }
        val objectCount=buf.count(8192);quota.reserve(objectCount)
        val rows=List(objectCount){
            buf.aligned(4)
            val id=buf.long
            val off=Math.toIntExact(Math.addExact(offset.toLong(),buf.long))
            val len=buf.int
            val typ=buf.int;check(typ in types.indices && off in offset until size)
            ObjectRow(id,types[typ].first,Span(off,len),types[typ].second,types[typ].third)
        }
        strictObjectRows(rows,size)
        repeat(buf.count(8192)){buf.int;buf.aligned(4);buf.long}
        val externalCount=buf.count(256);quota.externals(externalCount)
        val external=List(externalCount){
            buf.z(256);buf.move(20);buf.z(512).also {quota.text(it.length)}
        }
        strictNames(external)
        val objects=rows.map {ScopedObservedRawObjectV2(name,it.id,it.type)}
        val addresses=ArrayList<ScopedContainerEntryV2>()
        for((i,r) in rows.withIndex()){
            if(r.type!=142)continue
            check(active())
            val data=source.sub(r.span.off,r.span.size).order(ByteOrder.LITTLE_ENDIAN)
            addresses.addAll(readScopedContainerV2(data,objects[i],externalCount,quota,active))
        }
        for(q in requested){
            if(q.declaringKey==owner.exactKey && addresses.any {it.exactAssetAddress.equals(q.exactAddress,true)})
                require(selected.add(q.role)) // no second declaration of the selected root in another CAB
        }
        if(metadataTimeline!=null){
            val entry=localTimelineEntry(metadataTimeline,addresses,objects)
            if(entry!=null){
                require(localTimeline==null)
                val clips=localControlOccurrences(UnityAsset(name,source),entry,current=active)
                quota.reserve(clips.size)
                localTimeline=LocalTimelineObservation(entry,clips)
            }
        }
        val views by lazy(LazyThreadSafetyMode.NONE) {rows.associateBy {it.id}}
        val actors=scopedActorWalksV23(owner,requested,addresses,objects,externalCount,active){o->
            val view=views.getValue(o.signedPathId)
            require(view.knownActorType && view.type==o.classId && o.cab==name)
            source.sub(view.span.off,view.span.size).order(ByteOrder.LITTLE_ENDIAN)
        }
        val control=scopedSourceControlV24(owner,requested,addresses,objects,externalCount,actors,active){o->
            val view=views.getValue(o.signedPathId)
            require(view.type==o.classId && o.cab==name)
            requireNotNull(view.controlType) to source.sub(view.span.off,view.span.size).order(ByteOrder.LITTLE_ENDIAN)
        }
        return CabInventory(objects,external,addresses,actors,control)
    }
    private fun inventory(bytes:ByteArray):Inventory{
        check(bytes.size in 1..EXPANDED_LIMIT)
        val bin=ByteBuffer.wrap(bytes)
        check(bin.z(16)=="UnityFS")
        val format=bin.int;check(format in 7..8)
        bin.z(128);val unity=bin.z(128)
        // CN73 shares the Class 142 schema. Its actor and control layouts remain unverified.
        check(unity==SUPPORTED_UNITY || (requested.isEmpty() && format==8 && unity=="2021.3.56f2"))
        check(bin.long==bytes.size.toLong())
        val packed=bin.count(EXPANDED_LIMIT);val plain=bin.count(EXPANDED_LIMIT);val flags=bin.int
        bin.aligned(16)
        val start=bin.position()
        val atTail=flags and 128!=0
        val headerAt=if(atTail)bytes.size-packed else start
        check(headerAt in start until bytes.size && packed>0)
        val table=ByteBuffer.wrap(expandStrict(bin.sub(headerAt,packed).contents(packed),plain,flags and 63))
        bin.position(if(atTail)start else headerAt+packed)
        if(atTail)bin.limit(headerAt)
        if(flags and 512!=0)bin.aligned(16)
        table.move(16)
        val blocks=List(table.count(256)){Triple(table.count(EXPANDED_LIMIT),table.count(EXPANDED_LIMIT),table.u16() and 63)}
        val sum=blocks.sumOf {it.first.toLong()}
        val packedSum=blocks.sumOf {it.second.toLong()}
        check(sum in 1..EXPANDED_LIMIT.toLong() && packedSum==bin.remaining().toLong())
        val entries=List(table.count(256)){
            val off=Math.toIntExact(table.long);val len=Math.toIntExact(table.long)
            val entryFlags=table.int
            val name=table.z(512)
            val serialized=Regex("cab-[0-9a-f]{32}").matches(name.lowercase(Locale.ROOT))
            // Never ignore an unknown serialized entry by treating it as a payload.
            check(serialized==(entryFlags and 4!=0))
            if(!serialized){
                require(name.endsWith(".resS",true) || name.endsWith(".resource",true))
                quota.reserve(1)
            }
            quota.text(name.length)
            Entry(name,Span(off,len))
        }
        check(entries.isNotEmpty() && table.remaining()==0)
        strictNames(entries.map {it.wire})
        noOverlap(entries.map {it.span},sum.toInt())
        val payload=ByteBuffer.allocate(sum.toInt())
        for((out,k,method) in blocks){check(active());payload.put(expandStrict(bin.contents(k),out,method))}
        val cabs=entries.mapNotNull{ e->
            val n=normalized(e.wire)
            if(!n.startsWith("cab-") || '.' in n)null
            else n to checkCab(n,payload.sub(e.span.off,e.span.size),unity)
        }.toMap()
        check(cabs.size in 1..64)
        return Inventory(entries,cabs,format,unity)
    }
    fun inspect(row:ScopedCutRowV2,value:TransferredBufferV2):ScopedPhysicalFactsV2 {
        check(active())
        val graph=inventory(value.bytes)
        val physical=Regex("cab-[0-9a-f]{32}")
        val declarations=graph.cabs.map {(name,inventory)->
            require(physical.matches(name))
            ScopedCabObservationV2(name,Collections.unmodifiableList(ArrayList(inventory.externalWire)))
        }
        // Do not silently ignore another serialized file with an unsupported name.
        require(graph.directory.all {entry->
            val n=normalized(entry.wire)
            n in graph.cabs || n.endsWith(".ress") || n.endsWith(".resource")
        })
        check(active())
        val declaration=ScopedBundleObservationV2(row,value.transferSha256,Collections.unmodifiableList(declarations))
        val objects=graph.cabs.values.flatMap {it.objects}
        val addresses=graph.cabs.values.flatMap {it.addresses}
        val resources=graph.directory.filterNot {normalized(it.wire) in graph.cabs}.map {
            ScopedBundlePayloadEntryV2(row.ordinal,it.wire,it.span.size.toLong())
        }
        val walks=graph.cabs.values.flatMap {it.actorWalks}
        val controls=graph.cabs.values.mapNotNull {it.control}
        require(controls.size<=1)
        require(metadataTimeline==null || localTimeline!=null)
        return ScopedPhysicalFactsV2(declaration,objects,addresses,resources,walks,controls,localTimeline).also {check(active())}
    }
}
