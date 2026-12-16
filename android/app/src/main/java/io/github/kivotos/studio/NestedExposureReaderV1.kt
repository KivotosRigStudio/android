package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

// Independent numeric inventory before any UnityArchive or UnityAsset Map.
// The caller has checked exact catalog digests on the same arrays. No I/O here.
private const val EXPANDED_LIMIT=4_194_304
private const val SUPPORTED_UNITY="6000.3.27f2"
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
private data class ObjectRow(val id:Long,val type:Int,val span:Span)
private data class CabInventory(val ids:List<ObjectRow>,val externalWire:List<String>)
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
private fun checkCab(buf:ByteBuffer):CabInventory{
    val size=buf.limit()
    buf.move(8);check(buf.int==22)
    buf.move(4);val end=buf.u8();check(end==0||end==1)
    buf.move(7);check(buf.long==size.toLong())
    val offset=Math.toIntExact(buf.long)
    buf.move(8)
    check(offset in buf.position()..size && offset<size)
    buf.limit(offset)
    buf.order(if(end==0)ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
    check(buf.z(64)==SUPPORTED_UNITY);buf.int;check(buf.u8()==1)
    val types=List(buf.count(512)){
        val cls=buf.int
        buf.move(3);buf.move(if(cls==114)32 else 16)
        val nodes=buf.count(8192);check(nodes>0)
        val text=buf.count(1_048_576)
        buf.move(Math.multiplyExact(nodes,32));buf.move(text)
        buf.move(Math.multiplyExact(buf.count(8192),4))
        cls
    }
    val rows=List(buf.count(8192)){
        buf.aligned(4)
        val id=buf.long
        val off=Math.toIntExact(Math.addExact(offset.toLong(),buf.long))
        val len=buf.int
        val typ=buf.int;check(typ in types.indices && off in offset until size)
        ObjectRow(id,types[typ],Span(off,len))
    }
    strictObjectRows(rows,size)
    repeat(buf.count(8192)){buf.int;buf.aligned(4);buf.long}
    val external=List(buf.count(256)){
        buf.z(256);buf.move(20);buf.z(512)
    }
    strictNames(external)
    return CabInventory(rows,external)
}
private fun inventory(bytes:ByteArray):Inventory{
    check(bytes.size in 1..EXPANDED_LIMIT)
    val bin=ByteBuffer.wrap(bytes)
    check(bin.z(16)=="UnityFS")
    val format=bin.int;check(format in 7..8)
    bin.z(128);val unity=bin.z(128);check(unity==SUPPORTED_UNITY)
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
        table.int
        Entry(table.z(512),Span(off,len))
    }
    check(entries.isNotEmpty() && table.remaining()==0)
    strictNames(entries.map {it.wire})
    noOverlap(entries.map {it.span},sum.toInt())
    val payload=ByteBuffer.allocate(sum.toInt())
    for((out,k,method) in blocks)payload.put(expandStrict(bin.contents(k),out,method))
    val cabs=entries.mapNotNull{ e->
        val n=normalized(e.wire)
        if(!n.startsWith("cab-") || '.' in n)null
        else n to checkCab(payload.sub(e.span.off,e.span.size))
    }.toMap()
    check(cabs.isNotEmpty())
    return Inventory(entries,cabs,format,unity)
}
private fun digest(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString("") {
    (it.toInt() and 255).toString(16).padStart(2,'0')
}


private val cabName=Regex("cab-[0-9a-f]{32}")
private val hexSha=Regex("[0-9a-f]{64}")
private val wordPath=Regex("[a-z0-9_-]+(?:[.-][a-z0-9_-]+)*")
private fun logicalPath(s:String)=s.length in 1..240 && s.split('/').all(wordPath::matches)
private fun propertyKey(s:String)=s.toIntOrNull()?.let{it!=0 && it.toString()==s}==true
private fun validRef(r:NestedObjectV1,id:Int)=r.pathId!=0L && r.classId==id && cabName.matches(r.cab)
private fun roleRef(r:NestedObjectV1,id:Int,role:NestedBundleRoleV1)=validRef(r,id) && r.role==role
internal fun validateNestedCatalogV1(lease:FullCutCatalogLeaseV1):Boolean {
    val v=lease.bindings;val s=lease.stamps
    if(s.map {it.role}!=listOf(NestedBundleRoleV1.INNER,NestedBundleRoleV1.OUTER) ||
        s.any {!logicalPath(it.logicalKey) || it.size !in 1..EXPANDED_LIMIT || !hexSha.matches(it.sha256)} ||
        s[0].logicalKey==s[1].logicalKey || s[0].sha256==s[1].sha256 ||
        lease.addresses.size !in 4..128 || lease.addresses.any {!it.address.startsWith("assets/") ||
            !logicalPath(it.address) || it.classId<=0} ||
        lease.addresses.map {it.role to it.address}.toSet().size!=lease.addresses.size)return false
    val assets=listOf(v.donor,v.outerTimeline,v.nestedPrefab,v.innerTimeline)
    val roleInner=NestedBundleRoleV1.INNER;val roleOuter=NestedBundleRoleV1.OUTER
    val kinds=listOf(1,114,1,114);val roles=listOf(roleOuter,roleOuter,roleInner,roleInner)
    for(i in assets.indices) {
        val a=assets[i]
        if(a.declaring !in lease.addresses || a.declaring.classId!=kinds[i] || a.declaring.role!=roles[i] ||
            !roleRef(a.target,kinds[i],roles[i]) ||
            !a.declaring.address.endsWith(if(kinds[i]==1)".prefab" else ".playable"))return false
    }
    return assets.map {it.target}.distinct().size==4 && roleRef(v.stageDirector,320,roleOuter) &&
        roleRef(v.childDirector,320,roleInner) && v.orderedRoots.size in 1..16 &&
        v.orderedRoots.map{it.ref}.distinct().size==v.orderedRoots.size &&
        v.orderedRoots.all {it.kind!=NestedTrackKindV1.MarkerTrack && roleRef(it.ref,114,roleOuter)} &&
        v.orderedRoots.count {it.kind==NestedTrackKindV1.ControlTrack && it.ref==v.selectedTrack}==1 &&
        v.orderedRoots.count {it.kind==NestedTrackKindV1.ControlTrack}==1 &&
        roleRef(v.separateMarker,114,roleOuter) && v.orderedRoots.none {it.ref==v.separateMarker} &&
        roleRef(v.selectedControl,114,roleOuter) && v.selectedControl!=v.separateMarker &&
        v.orderedRoots.none{it.ref==v.selectedControl} && roleRef(v.stageMount,1,roleOuter) && propertyKey(v.propertyKey)
}
private typealias ExactRecord=Map<String,Any>
private fun rec(v:Any?):ExactRecord {
    val raw=v as? Map<*,*> ?: error("record shape")
    check(raw.keys.all{it is String} && raw.values.none{it==null})
    @Suppress("UNCHECKED_CAST")
    return raw as ExactRecord
}
private fun ExactRecord.list(k:String,limit:Int=64):List<ExactRecord> {
    val x=getValue(k) as? List<*> ?: error("row vector shape")
    check(x.size<=limit)
    return x.map(::rec)
}
private fun ExactRecord.flag(k:String)=when(getValue(k)){true,1->true;false,0->false;else->error("flag encoding")}
private fun ExactRecord.d(k:String)=(getValue(k) as Double).also {check(it.isFinite())}
private fun UnityObject.exact()=fieldsExactForVerifiedExposure()
private data class RawPtr(val file:Int,val path:Long){val zero get()=file==0 && path==0L}
private fun pointer(entry:Any?)=rec(entry).let {RawPtr(it.getValue("m_FileID") as Int,it.getValue("m_PathID") as Long)}
private fun bits(d:Double)=java.lang.Long.toUnsignedString(d.toRawBits(),16).padStart(16,'0')
private class VerifiedCatalogGraph(private val roles:Map<UnityAsset,NestedBundleRoleV1>,archives:List<UnityArchive>){
    val lib=UnityLibrary(archives,external=null)
    private val assets=roles.keys.associateBy{it.name.lowercase(java.util.Locale.ROOT)}.also{check(it.size==roles.size)}
    fun ref(o:UnityObject)=NestedObjectV1(roles.getValue(o.asset),o.asset.name.lowercase(java.util.Locale.ROOT),o.id,o.classId)
    fun resolve(owner:UnityAsset,entry:Any?,clazz:Int?=null,nil:Boolean=false):UnityObject? {
        val p=pointer(entry)
        check(p.file in 0..owner.externals.size)
        if(p.zero){check(nil);return null}
        check(p.path!=0L)
        val expected=if(p.file==0)owner else assets.getValue(owner.externals[p.file-1])
        return checkNotNull(lib.resolve(owner,rec(entry))).also {check(it.asset===expected && it.id==p.path &&
            (clazz==null || it.classId==clazz))}
    }
    fun member(o:UnityObject,field:String,clazz:Int)=checkNotNull(resolve(o.asset,o.exact().getValue(field),clazz))
    fun parts(o:UnityObject)=o.exact().list("m_Component").map{checkNotNull(resolve(o.asset,it.getValue("component")))}
        .also{check(it.distinct().size==it.size)}
    fun kind(o:UnityObject):String {
        check(o.classId==114)
        val tag=member(o,"m_Script",115).exact()
        check(tag["m_Namespace"]=="UnityEngine.Timeline" && tag["m_AssemblyName"] in setOf("Unity.Timeline","Unity.Timeline.dll"))
        return tag.getValue("m_ClassName") as String
    }
    fun closure(root:UnityObject):Set<UnityObject> {
        val seen=linkedSetOf<UnityObject>()
        fun visit(o:UnityObject,parent:UnityObject?,d:Int) {
            check(seen.size<256 && d<32 && o.classId==1 && seen.add(o))
            val tr=parts(o).single {it.classId==4}; val f=tr.exact()
            check(member(tr,"m_GameObject",1)===o && resolve(tr.asset,f.getValue("m_Father"),4,nil=true)===parent)
            for(child in f.list("m_Children"))visit(member(checkNotNull(resolve(tr.asset,child,4)),"m_GameObject",1),tr,d+1)
        }
        visit(root,null,0);return seen
    }
    fun addr(allowed:Set<NestedAddressKeyV1>):Map<NestedAddressKeyV1,UnityObject> {
        val found=linkedMapOf<NestedAddressKeyV1,UnityObject>()
        val names=linkedSetOf<Pair<NestedBundleRoleV1,String>>()
        for(owner in roles.keys){
            val role=roles.getValue(owner)
            val bundle=owner.objects.values.single{it.classId==142}
            for(row in bundle.exact().list("m_Container",128)){
                val name=row.getValue("first") as String
                check(name.startsWith("assets/") && logicalPath(name) && names.add(role to name))
                val p=rec(row.getValue("second")).getValue("asset")
                check(pointer(p).file==0)
                val o=checkNotNull(resolve(owner,p)); val k=NestedAddressKeyV1(role,name,o.classId)
                check(k in allowed && found.put(k,o)==null)
            }
        }
        check(found.keys==allowed)
        return found
    }
}

internal fun verifyNestedExposureV1(lease:FullCutCatalogLeaseV1,inner:ByteArray,outer:ByteArray):NestedExposureDtoV1? {
    val pinned=lease.stamps;val buffers=listOf(inner,outer)
    fun sameReads()=lease.active() && buffers.zip(pinned).all{(b,p)->b.size==p.size && digest(b)==p.sha256}
    if(!sameReads())return null
    // Independent complete UnityFS/object inventory, before the C11 maps can fold names or PathIDs.
    val raw=buffers.map(::inventory)
    check(raw.all {it.format==8 && it.cabs.size==1 && it.directory.size==1})
    val s=raw[0].cabs.entries.single();val t=raw[1].cabs.entries.single()
    check(s.key!=t.key && s.value.externalWire.isEmpty() && t.value.externalWire.map(::normalized)==listOf(s.key))
    val roles=linkedMapOf<UnityAsset,NestedBundleRoleV1>()
    val parsed=buffers.zip(pinned).zip(raw).map{ (pair,pre)->
        UnityArchive(pair.second.logicalKey,pair.first,EXPANDED_LIMIT).also {bundle->
            val one=bundle.assets.single()
            check(bundle.resources.isEmpty() && one.name.lowercase(java.util.Locale.ROOT)==pre.cabs.keys.single())
            val checked=pre.cabs.values.single()
            check(checked.ids.associate{it.id to it.type}==one.objects.mapValues{it.value.classId} &&
                checked.externalWire.map(::normalized)==one.externals)
            check(roles.put(one,pair.second.role)==null)
        }
    }
    val g=VerifiedCatalogGraph(roles,parsed);val want=lease.bindings
    val add=g.addr(lease.addresses)
    fun key(a:NestedAddressV1):UnityObject=add.getValue(a.declaring).also{o->
        check(g.ref(o)==a.target && add.values.count {it===o}==1)
    }
    val donor=key(want.donor);val timeline=key(want.outerTimeline);val prefab=key(want.nestedPrefab);val childTimeline=key(want.innerTimeline)
    check(g.kind(timeline)=="TimelineAsset" && g.kind(childTimeline)=="TimelineAsset")
    val stage=g.parts(donor).single{it.classId==320};val nested=g.parts(prefab).single{it.classId==320}
    check(g.ref(stage)==want.stageDirector && g.ref(nested)==want.childDirector &&
        g.member(stage,"m_GameObject",1)===donor && g.member(nested,"m_GameObject",1)===prefab &&
        g.member(stage,"m_PlayableAsset",114)===timeline && g.member(nested,"m_PlayableAsset",114)===childTimeline)
    val fields=timeline.exact()
    check(fields.getValue("m_DurationMode")==0) // fixed/unknown duration is out of v1 scope
    val roots=fields.list("m_Tracks",16).map{checkNotNull(g.resolve(timeline.asset,it,114))}
    val separately=g.member(timeline,"m_MarkerTrack",114)
    check(separately !in roots && g.kind(separately)=="MarkerTrack" && g.ref(separately)==want.separateMarker)
    fun emptyMarkers(t:ExactRecord)=rec(t.getValue("m_Markers")).list("m_Objects").isEmpty()
    check(separately.exact().let{it.list("m_Clips").isEmpty() && it.list("m_Children").isEmpty() &&
        emptyMarkers(it) && pointer(it.getValue("m_Curves")).zero})
    val typed=roots.map {o->NestedRootV1(g.ref(o),NestedTrackKindV1.valueOf(g.kind(o)))}
    check(typed==want.orderedRoots && roots.distinct().size==roots.size)
    val selected=roots.single{g.ref(it)==want.selectedTrack}
    var rawEnd=0.0
    val decoded=roots.map { root->
        val f=root.exact()
        check(!f.flag("m_Muted") && f.list("m_Children").isEmpty() && emptyMarkers(f) &&
            pointer(f.getValue("m_Curves")).zero)
        if(root!==selected)check(pointer(f.getValue("m_InfiniteClip")).zero)
        val track=requireNotNull(g.lib.readDirectorTrack(root,includeChildren=false))
        check(track.pathId==root.id && track.sourceCab==root.asset.name && track.children.isEmpty())
        val clips=f.list("m_Clips",32);check(clips.isNotEmpty() && clips.size==track.clips.size)
        val slots=hashSetOf<UnityObject>()
        for(rawClip in clips){
            val slot=checkNotNull(g.resolve(root.asset,rawClip.getValue("m_Asset"),114))
            check(slots.add(slot))
            val x=rawClip.d("m_Start");val length=rawClip.d("m_Duration")
            val offset=rawClip.d("m_ClipIn");val speed=rawClip.d("m_TimeScale")
            val pre=rawClip.getValue("m_PreExtrapolationMode") as Int
            val post=rawClip.getValue("m_PostExtrapolationMode") as Int
            check(x>=0.0 && length>0.0 && (x+length).isFinite() && speed>0.0)
            // Preserved AnimationTracks may use an authored extrapolation mode;
            // Timeline 1.8.13 evaluates their extent from actual clip ends.
            // The selected Control alone must have zero pre/post extrapolation.
            if(root===selected)check(pre==0 && post==0) else check(pre in 0..4 && post in 0..4)
            rawEnd=maxOf(rawEnd,x+length)
            val exact=if(root===selected) {
                check(g.kind(slot)=="ControlPlayableAsset")
                track.clips.single{it.controlAsset===slot}
            }else{
                check(g.kind(slot)=="AnimationPlayableAsset")
                val clip=g.member(slot,"m_Clip",74)
                track.clips.single{it.animation===clip}
            }
            check(exact.start.toRawBits()==x.toFloat().toRawBits() && exact.length.toRawBits()==length.toFloat().toRawBits() &&
                exact.offset.toRawBits()==offset.toFloat().toRawBits() && exact.speed.toRawBits()==speed.toFloat().toRawBits())
        }
        track
    }
    val parsedEnd=decoded.flatMap{it.clips}.maxOf{it.start+it.length}
    check(parsedEnd.toRawBits()==rawEnd.toFloat().toRawBits())
    val rawClip=selected.exact().list("m_Clips").single()
    val slot=checkNotNull(g.resolve(selected.asset,rawClip.getValue("m_Asset"),114))
    val c=decoded.single{it.pathId==selected.id && it.sourceCab==selected.asset.name}.clips.single()
    check(g.ref(slot)==want.selectedControl && c.controlAsset===slot && c.control===prefab &&
        g.member(slot,"prefabGameObject",1)===prefab)
    val clk=NestedClockBitsV1(bits(rawClip.d("m_Start")),bits(rawClip.d("m_Duration")),
        bits(rawClip.d("m_ClipIn")),bits(rawClip.d("m_TimeScale")))
    check(clk.start=="0000000000000000" && clk.clipIn==clk.start && clk.speed=="3ff0000000000000" &&
        rawClip.d("m_Duration").toRawBits()==rawEnd.toRawBits() && rawEnd>0.0 && rawEnd.toFloat().isFinite())
    val config=slot.exact()
    check(config.flag("active") && config.flag("updateDirector") &&
        !config.flag("updateITimeControl") && !config.flag("updateParticle"))
    val source=rec(config.getValue("sourceGameObject"))
    val key=source.getValue("exposedName") as String
    check(propertyKey(key) && key==want.propertyKey && pointer(source.getValue("defaultValue")).zero)
    val table=rec(stage.exact().getValue("m_ExposedReferences")).list("m_References")
    // First supported shape is exactly one resolved owner-local Class1 row.
    // Incomplete, duplicate, absent, explicit zero and multirow tables cannot enter this route.
    val row=table.single()
    check(row.getValue("first")==key)
    val rawMount=row.getValue("second");val p=pointer(rawMount)
    check(p.file==0 && p.path!=0L)
    val mount=checkNotNull(g.resolve(stage.asset,rawMount,1))
    check(g.ref(mount)==want.stageMount && mount!==donor && mount in g.closure(donor))
    if(!sameReads())return null
    return NestedExposureDtoV1(lease.sessionToken,pinned,want,clk,NestedRawPointerV1(0,p.path,1))
}
