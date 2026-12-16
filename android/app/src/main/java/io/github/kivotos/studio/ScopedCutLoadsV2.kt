package io.github.kivotos.studio

import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Off-route only. No default issuer, storage, permission request,
 * game launch, or original/Story callback. Never reuse the dual-bundle fixture grant.
 */
internal interface ScopedCutReaderV2:LocalAssetLease {
    fun boundV2():Boolean
    fun requireWorkerV2()
    fun readScopedV2(ticket:ScopedCutLoadsV2.Read):TransferredBufferV2
}

/** One per real scan, request, installation and chosen actors. Never re-publish a retired owner. */
internal class ScopedCutParentV2(
    val scan:GameScan,val reader:ScopedCutReaderV2,val installation:LocalInstallation,
    val selection:LocalExSelectionDescription,val maxBufferBytes:Long,val maxTotalBytes:Long,val maxExpandedBytes:Int,
    val generation:NestedResourceScopeV2.Generation<GameScan,ScopedCutReaderV2,LocalInstallation,LocalExSelectionDescription>
) {
    val catalog=checkNotNull(scan.catalog)
    // Shared process-wide unique generator only. Never route this V2 token to a V1 method.
    val token=UnityNestedWireV1.issue().sessionToken
    private val started=AtomicBoolean()
    fun claim()=started.compareAndSet(false,true)
}

/**
 * No production issuer. Real host atomically replaces its current parent on binding,
 * scan, selection, installation, or permission changes. This grants local I/O only.
 * Legacy owner-last submission order is not a verified CAB dependency graph.
 */
internal data class ScopedCutAddressV2(
    val role:LocalExSelectionRole,val query:String,val declaringKey:String,
    val physicalKey:String?,val exactAddress:String,val classId:Int
)
internal interface ScopedCutAuthorityV2 {
    val current:AtomicReference<ScopedCutParentV2?>
    fun authorizeSnapshot(owner:ScopedCutParentV2,rows:List<ScopedCutRowV2>):List<ScopedCutAddressV2>?
}

private fun localCurrentV2(host:ScopedCutAuthorityV2,s:ScopedCutParentV2):Boolean =
    host.current.get()===s && s.scan.catalog===s.catalog && s.selection.isFor(s.catalog) && s.reader.boundV2() &&
        s.generation.isCurrent(s.scan,s.reader,s.installation,s.selection) && host.current.get()===s

// Binder permission, install, marks and actual opens run on the worker only.
private fun checkWorkerV2(host:ScopedCutAuthorityV2,s:ScopedCutParentV2){
    s.reader.requireWorkerV2()
    check(!Thread.currentThread().isInterrupted && localCurrentV2(host,s) && s.reader.isCurrent() &&
        s.reader.installation(s.catalog.region)==s.installation && localCurrentV2(host,s))
}

private fun inventoryV2(host:ScopedCutAuthorityV2,s:ScopedCutParentV2,files:List<GameBundle>,
                        alive:()->Boolean):List<LocalAssetMark>{
    val out=ArrayList<LocalAssetMark>(files.size)
    for(batch in files.chunked(128)){
        check(alive());checkWorkerV2(host,s)
        val keys=batch.map {it.gamePath}
        val marks=s.reader.marks(s.catalog.region,emptyList(),keys)
        check(marks.keys==keys.toSet() && keys.size==marks.size)
        for(f in batch){
            val m=checkNotNull(marks[f.gamePath])
            require(m.size==f.size && m.inode!=0L && m.modifiedNanos in 0L..999_999_999L &&
                m.changedNanos in 0L..999_999_999L)
            out.add(m)
        }
        check(alive());checkWorkerV2(host,s)
    }
    return out
}

private fun scopeFilesV2(s:ScopedCutParentV2,rows:List<ScopedCutRowV2>):List<GameBundle>{
    val sel=s.selection
    require(rows.size in 1..1024 && rows.size==sel.orderedBundles.size &&
        sel.roles.map {it.role}==LocalExSelectionRole.entries.toList() && sel.recipientActorKey!=null &&
        !sel.originalActorKey.equals(sel.recipientActorKey,true))
    val byKey=rows.associateBy {it.exactKey}
    require(byKey.size==rows.size && s.maxBufferBytes in 32L..67_108_864L && s.maxTotalBytes>=s.maxBufferBytes &&
        s.maxExpandedBytes in 1..67_108_864)
    val matches=s.catalog.bundles.filter {it.path in byKey}.groupBy {it.path}
    var remaining=s.maxTotalBytes
    return rows.mapIndexed {i,r->
        val f=matches.getValue(r.exactKey).single()
        require(r.ordinal==i && r.size in 32L..s.maxBufferBytes && r.size<=remaining && r.roleMask in 1..7 && f.available &&
            f.region==s.catalog.region && f.size==r.size && sel.orderedBundles[i]==LocalExBundleFact(r.exactKey,r.size))
        remaining-=r.size
        f
    }
}

private fun checkAddressesV2(owner:ScopedCutParentV2,addresses:List<ScopedCutAddressV2>){
    val selection=owner.selection
    require(addresses.size==3)
    for((i,x) in addresses.withIndex()){
        val group=selection.roles[i]
        val timeline=x.role==LocalExSelectionRole.TIMELINE
        require(x.role==group.role && x.query==group.requestedAddress && x.declaringKey==group.catalogOwner.path)
        require(group.exactAddress==null || x.exactAddress==group.exactAddress)
        require(x.physicalKey==null || group.orderedClosure.any {it.path==x.physicalKey})
        require(x.classId==(if(timeline)114 else 1) && x.exactAddress.length in 1..1024 &&
            x.exactAddress.startsWith("assets/") && x.exactAddress.endsWith(if(timeline)".playable" else ".prefab") &&
            x.exactAddress.split('/').all {it.isNotEmpty() && it!="." && it!=".." &&
                it.all {ch->ch in '!'..'~' && ch!='\\' && ch!=':'}})
        if(timeline)require(x.physicalKey==selection.timeline.physical.path &&
            x.exactAddress==selection.timeline.exactAssetAddress)
    }
    require(addresses[0].declaringKey!=addresses[2].declaringKey || addresses[0].exactAddress!=addresses[2].exactAddress)
}

/** Length-prefixed metadata only. Not a publisher signature or a hash of bundle contents. */
private fun snapshotShaV2(s:ScopedCutParentV2,addresses:List<ScopedCutAddressV2>,
                          rows:List<ScopedCutRowV2>,marks:List<LocalAssetMark>):String {
    val hash=MessageDigest.getInstance("SHA-256")
    fun field(value:Any){
        val bytes=value.toString().toByteArray(Charsets.UTF_8)
        for(shift in 24 downTo 0 step 8)hash.update((bytes.size ushr shift).toByte())
        hash.update(bytes)
    }
    field("LOCAL-CUT-SNAPSHOT/2");field(s.token);field(s.catalog.region.name);field(s.catalog.version)
    field(s.maxBufferBytes);field(s.maxTotalBytes);field(s.maxExpandedBytes)
    for(x in addresses){
        field(x.role.name);field(x.query);field(x.declaringKey);field(x.physicalKey ?: "")
        field(x.exactAddress);field(x.classId)
    }
    field(s.installation.version);field(s.installation.updatedAt);field(s.installation.firstInstalledAt)
    field(s.selection.originalActorKey);field(checkNotNull(s.selection.recipientActorKey))
    val cut=s.selection.timeline
    field(cut.exactAssetAddress);field(cut.declaring.path);field(cut.physical.path);field(cut.signedPathId)
    field(s.selection.roles.size)
    for(g in s.selection.roles){
        field(g.role.name);field(g.requestedAddress);field(g.catalogOwner.path)
        field(g.orderedClosure.size);g.orderedClosure.forEach {field(it.path)}
    }
    field(rows.size)
    for((i,row) in rows.withIndex()){
        field(i);field(row.exactKey);field(row.size);field(row.roleMask)
        val m=marks[i]
        field(m.size);field(m.device);field(m.inode);field(m.modified);field(m.modifiedNanos);field(m.changed);field(m.changedNanos)
    }
    return hash.digest().scopedHexV2()
}

/**
 * The selected plan is the immutable pre-begin snapshot, not a transport token or a native grant.
 * Keep the actual reference and compare it against this same owner again before acting.
 */
internal class ScopedSelectedPlanV2 internal constructor(
    rows:List<ScopedCutRowV2>,requested:List<ScopedCutAddressV2>,val manifestSha:String
) {
    val rows=Collections.unmodifiableList(ArrayList(rows))
    val requested=Collections.unmodifiableList(ArrayList(requested))
}
/** V2 load/ack boundary. Never retains a delivered buffer or an open bundle archive. */
internal class ScopedCutLoadsV2 private constructor(
    private val host:ScopedCutAuthorityV2,private val owner:ScopedCutParentV2,
    private val rows:List<ScopedCutRowV2>,private val files:List<GameBundle>,
    private val marks:List<LocalAssetMark>,private val requested:List<ScopedCutAddressV2>,val manifestSha:String
) {
    companion object {
        fun prepare(host:ScopedCutAuthorityV2?,owner:ScopedCutParentV2):ScopedCutLoadsV2? {
            if(host==null || host.current.get()!==owner || !owner.claim())return null
            var accepted=false
            return try {
                owner.reader.requireWorkerV2()
                checkWorkerV2(host,owner)
                val rows=Collections.unmodifiableList(ArrayList(projectCutRowsV2(owner.selection,owner.catalog) ?: return null))
                val files=scopeFilesV2(owner,rows)
                val addresses=host.authorizeSnapshot(owner,rows)?.toList() ?: return null
                checkAddressesV2(owner,addresses)
                val marks=inventoryV2(host,owner,files){localCurrentV2(host,owner)}
                require(marks.map {it.device to it.inode}.toSet().size==marks.size)
                val sha=snapshotShaV2(owner,addresses,rows,marks)
                checkWorkerV2(host,owner)
                ScopedCutLoadsV2(host,owner,rows,files,marks,addresses,sha).also {accepted=true}
            }catch(_:InterruptedException){Thread.currentThread().interrupt();null}
             catch(_:Exception){null}
             finally{if(!accepted)host.current.compareAndSet(owner,null)}
        }
    }

    private enum class Phase { NEW, READY, READING, OFFERED, VERIFIED, LOADED, FAILED, FINISHED }
    private val lock=Any()
    private var phase=Phase.NEW
    private var next=0
    private var reading:Read?=null
    private var transferDigest:String?=null
    private var posted:Seek?=null
    private val quota=ScopedInventoryBudgetV2()
    private val observed=ArrayList<ScopedPhysicalFactsV2>(rows.size)
    private var sealedBatch:ScopedObservedBatchV2?=null
    private val plan=ScopedSelectedPlanV2(rows,requested,manifestSha)
    private fun prefix(v:Int,t:String?,m:String?)=v==2 && t==owner.token && m==manifestSha
    private fun exact(i:Int,key:String?,mask:Int)=next==i && i in rows.indices &&
        rows[i].exactKey==key && rows[i].roleMask==mask
    private fun current()=localCurrentV2(host,owner)
    private fun running()=phase!=Phase.NEW && phase!=Phase.FAILED && phase!=Phase.FINISHED && current()

    fun selectedPlan(expected:ScopedCutParentV2):ScopedSelectedPlanV2?=synchronized(lock){
        plan.takeIf {expected===owner && phase==Phase.NEW && current()}
    }
    fun isPlanCurrent(expected:ScopedCutParentV2,selected:ScopedSelectedPlanV2):Boolean=synchronized(lock){
        expected===owner && selected===plan && phase!=Phase.FAILED && phase!=Phase.FINISHED && current()
    }
    fun beginV2(v:Int,t:String?,m:String?):Boolean=synchronized(lock){
        if(!prefix(v,t,m) || phase!=Phase.NEW || !current())return false
        phase=Phase.READY
        true
    }
    fun isCurrentV2(v:Int,t:String?,m:String?)=synchronized(lock){prefix(v,t,m) && running()}

    internal inner class Read internal constructor(private val i:Int){
        private val io=ScopedReadIoV2()
        private var witnessed:TransferredBufferV2?=null
        private fun open()=synchronized(lock){reading===this && phase==Phase.READING && current()}
        fun cancel()=io.cancel()
        fun <B:Any,R:Any> through(reader:ScopedCutReaderV2,endpoint:PinnedCutEndpointV2<B,R>,
                                 openFile:(R,GameBundle)->ScopedInputV2<LocalAssetMark>):TransferredBufferV2 {
            check(reader===owner.reader && open())
            return endpoint.readOnce(io,rows[i].size,owner.maxBufferBytes,marks[i],::open){r->openFile(r,files[i])}
                .also {witnessed=it}
        }
        fun perform():Pair<TransferredBufferV2,ScopedPhysicalFactsV2> {
            check(open());checkWorkerV2(host,owner)
            val transfer=owner.reader.readScopedV2(this)
            check(transfer===witnessed && open() && transfer.bytes.size.toLong()==rows[i].size)
            witnessed=null
            val declaration=inspectScopedCabsV2(rows[i],transfer,owner.maxExpandedBytes,::open,quota,requested)
            // A class-142 address is not the signed path obtained by the independently
            // retained current selection. Check both before any bytes escape the first take.
            for(control in declaration.sourceControls){
                val selected=owner.selection.timeline
                check(open() && control.requested===requested[1] &&
                    control.requested.exactAddress==selected.exactAssetAddress &&
                    rows[i].exactKey==selected.declaring.path && rows[i].exactKey==selected.physical.path &&
                    control.timeline.signedPathId==selected.signedPathId)
            }
            // Re-check the path as well as the opened descriptor; detect rename-over or late drift.
            if(i==rows.lastIndex)check(inventoryV2(host,owner,files,::open)==marks)
            else check(inventoryV2(host,owner,listOf(files[i]),::open).single()==marks[i])
            check(open())
            return transfer to declaration
        }
    }

    /** One blocking, already-attached I/O worker call. Never hold lock across reader operations. */
    fun takeV2(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int):ByteArray? {
        val read=synchronized(lock){
            if(!prefix(v,t,m) || phase!=Phase.READY || !exact(i,key,mask) || !current())return null
            Read(i).also {reading=it;phase=Phase.READING}
        }
        var item:Pair<TransferredBufferV2,ScopedPhysicalFactsV2>?=null
        var result:ByteArray?=null
        try {item=read.perform()}
        catch(_:InterruptedException){Thread.currentThread().interrupt()}
        catch(_:Exception){/* fail closed; never fall back to a fresh service */}
        finally {
            synchronized(lock){
                val same=reading===read
                val verified=item
                if(same)reading=null
                if(same && phase==Phase.READING){
                    if(verified!=null && current() && exact(i,key,mask) && observed.size==i){
                        transferDigest=verified.first.transferSha256
                        observed.add(verified.second)
                        result=verified.first.bytes
                        phase=Phase.OFFERED
                    }else phase=Phase.FAILED
                }
            }
        }
        return result
    }

    private fun confirm(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int,sha:String?,ack:Boolean):Boolean =
        synchronized(lock){
            val required=if(ack)Phase.VERIFIED else Phase.OFFERED
            if(!prefix(v,t,m) || phase!=required || !exact(i,key,mask))return false
            if(!current() || sha==null || sha!=transferDigest){
                phase=Phase.FAILED;transferDigest=null;return false
            }
            if(ack){
                transferDigest=null;next++
                phase=if(next==rows.size)Phase.LOADED else Phase.READY
            }else phase=Phase.VERIFIED
            if(!current()){phase=Phase.FAILED;return false}
            true
        }
    fun matchesTransferV2(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int,sha:String?) =
        confirm(v,t,m,i,key,mask,sha,false)
    fun ackV2(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int,sha:String?) =
        confirm(v,t,m,i,key,mask,sha,true)

    // Non-authoritative, compact facts only. The external graph checker still has to prove all
    // physical edges and root/actor bindings. Nothing here authorizes scene instantiation.
    fun observations(expected:ScopedCutParentV2):List<ScopedBundleObservationV2>?=synchronized(lock){
        if(expected!==owner || phase!=Phase.LOADED || !current())return null
        Collections.unmodifiableList(observed.map {it.declaration}).takeIf {current()}
    }

    // Trusted Kotlin owner only. The DTO itself is not a grant. Compare its identity before and
    // after closure work, and again on the final native sink; never accept by digest alone.
    fun observedBatch(expected:ScopedCutParentV2):ScopedObservedBatchV2?=synchronized(lock){
        if(expected!==owner || phase!=Phase.LOADED || !current() ||
            observed.size!=rows.size || next!=rows.size)return null
        val batch=sealedBatch ?: ScopedObservedBatchV2(rows,requested,observed).also {sealedBatch=it}
        batch.takeIf {current()}
    }
    fun isBatchCurrent(expected:ScopedCutParentV2,batch:ScopedObservedBatchV2):Boolean=synchronized(lock){
        expected===owner && phase==Phase.LOADED && sealedBatch===batch && current()
    }

    // Raw timeline dependency only. This does not identify the recipient or grant a native stage.
    fun resolveControlPrefab(expected:ScopedCutParentV2,batch:ScopedObservedBatchV2):ScopedQualifiedRawObjectV2? {
        if(!isBatchCurrent(expected,batch))return null
        val source=batch.facts.flatMap {it.sourceControls}.singleOrNull() ?: return null
        val prefab=source.controlClip.control?.prefabGameObject ?: return null
        val joined=joinCurrentScopedCutPostAckV2(this,expected) as? ScopedCutBatchJoinV2.Observed ?: return null
        val target=joined.selectedUses.selectedLinks.singleOrNull {it.field==prefab.field}?.target ?: return null
        return target.takeIf {it.physical.row.roleMask and 2!=0 && isBatchCurrent(expected,batch)}
    }

    // LOADED does not imply a presentable graph. The separate actor owner must supply a new graph
    // identity after each discontinuity and recheck it at the native sink. No UI dispatch here.
    internal class Seek(val graph:Any,val millis:Int)
    fun postSeek(expected:ScopedCutParentV2,graph:Any,millis:Int):Seek?=synchronized(lock){
        if(expected!==owner || phase!=Phase.LOADED || !current() || millis<0)return null
        Seek(graph,millis).also {posted=it}
    }
    fun consumeSeek(expected:ScopedCutParentV2,graph:Any,command:Seek):Boolean=synchronized(lock){
        if(expected!==owner || phase!=Phase.LOADED || !current() || command!==posted || graph!==command.graph)return false
        posted=null;true
    }

    // The Android owner can interrupt a read before the native worker unwinds to finishV2.
    fun cancelFromHost(expected:ScopedCutParentV2):Boolean {
        val old=synchronized(lock){
            if(expected!==owner || phase==Phase.FINISHED || phase==Phase.FAILED)return false
            if(phase==Phase.NEW){phase=Phase.FINISHED;host.current.compareAndSet(owner,null);return true}
            phase=Phase.FAILED;transferDigest=null;posted=null;sealedBatch=null;observed.clear()
            reading
        }
        old?.cancel()
        return true
    }

    // Compare-close only this parent. A prior session may finish after a replacement was installed.
    // No shared binder disconnect, global finished(), main-thread I/O, or waiting on a native load.
    private fun close(beforeBegin:Boolean):Boolean=synchronized(lock){
        if(reading!=null || phase==Phase.FINISHED || beforeBegin!=(phase==Phase.NEW))return false
        phase=Phase.FINISHED;transferDigest=null;posted=null;sealedBatch=null;observed.clear()
        host.current.compareAndSet(owner,null)
        true
    }
    fun abandonBeforeBegin(expected:ScopedCutParentV2)=expected===owner && close(true)
    fun finishV2(v:Int,t:String?,m:String?)=prefix(v,t,m) && close(false)
}
