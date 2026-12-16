package io.github.kivotos.studio

import java.util.Collections
import java.util.Locale
import java.util.PriorityQueue

private fun <T> closedList(xs:Collection<T>):List<T> = Collections.unmodifiableList(ArrayList(xs))
private val strictCabV2=Regex("cab-[0-9a-f]{32}")
private val scopeDigestV2=Regex("[0-9a-f]{64}")
private val rawPartV2=Regex("[A-Za-z0-9_.-]{1,240}")
private val rawFieldV2=Regex("[A-Za-z0-9_./\\[\\]-]{1,240}")
private fun foldV2(s:String)=s.lowercase(Locale.ROOT)
private fun safeRelativeV2(s:String)=s.length in 1..1024 && s.split('/').all {
    rawPartV2.matches(it) && it!="." && it!=".." && !it.endsWith(".")
}
private const val MAX_ROWS_V2=8_192
private const val MAX_CABS_PER_ROW_V2=64
private const val MAX_CABS_IN_SCOPE_V2=32_768
private const val MAX_EXTERNAL_ROWS_V2=65_536
private const val MAX_SELECTED_FACTS_V2=65_536

internal data class ScopedCabIdentityV2(val row:ScopedCutRowV2,val canonicalCab:String)
internal data class ScopedDeclaredCabEdgeV2(
    val declaring:ScopedCabIdentityV2,val fileId:Int,val rawExternal:String,val target:ScopedCabIdentityV2
)
internal data class ScopedObservedBundleStampV2(val row:ScopedCutRowV2,val observedTransferSha256:String)
internal enum class ScopedRawClosureIssueV2 {
    BAD_MANIFEST, MISSING_OR_EXTRA_BUNDLE, WRONG_OBSERVED_ROW, MALFORMED_OBSERVED_SHA,
    MISSING_CAB_TABLE, DUPLICATE_OR_MALFORMED_CAB, UNRECOGNIZED_EXTERNAL_FORM,
    DUPLICATE_EXTERNAL_ROW, UNRESOLVED_EXTERNAL, DECLARED_PHYSICAL_CYCLE, TOO_MANY_FACTS, BAD_OBJECT_FACT,
    UNKNOWN_SOURCE_OBJECT, DUPLICATE_SELECTED_FACT, MALFORMED_NULL, UNRESOLVED_FILE_ID,
    UNKNOWN_TARGET_OBJECT, WRONG_TARGET_CLASS, BAD_ADDRESS, MISSING_PAYLOAD, BAD_PAYLOAD_RANGE,
    INCOMPLETE_ROLE_ROOTS, WRONG_ROLE_ROOT
}
private class StopScopedRawV2(val issue:ScopedRawClosureIssueV2):IllegalArgumentException()
private fun needRawV2(ok:Boolean,why:ScopedRawClosureIssueV2){if(!ok)throw StopScopedRawV2(why)}
internal sealed interface ScopedDeclaredClosureResultV2 {
    data class Accepted(val audit:ScopedDeclaredClosureAuditV2):ScopedDeclaredClosureResultV2
    data class Refused(val issue:ScopedRawClosureIssueV2):ScopedDeclaredClosureResultV2
}
internal class ScopedDeclaredClosureAuditV2 internal constructor(
    bundles:List<ScopedObservedBundleStampV2>,cabs:List<ScopedCabIdentityV2>,edges:List<ScopedDeclaredCabEdgeV2>,
    prerequisites:List<Collection<Int>>,loadOrdinals:List<Int>
) {
    val bundles=closedList(bundles)
    val cabs=closedList(cabs)
    val declaredExternalEdges=closedList(edges)
    /** Indexed by unchanged source ordinal. Same-file CAB links remain in declaredExternalEdges. */
    val declaredPrerequisites:List<List<Int>> = closedList(prerequisites.map(::closedList))
    /** Dependency-first proposal from the observed CAB tables, tie-break by exact physical key.
     * This does not mutate selection order or authorize loading. */
    val stablePhysicalLoadOrdinals=closedList(loadOrdinals)
    val legacyOrderRespectsDeclaredEdges=declaredPrerequisites.withIndex().all{(owner,pre)->pre.all{it<owner}}
    val verifiedFromNativeGraph get()=false
    val issuerAuthorized get()=false
}
private fun externalTargetV2(raw:String):String? {
    if(raw.length !in 36..98)return null
    // Narrow observed Unity wire shape: bare CAB, archive:/CAB or archive:/CAB/CAB.
    // Do not discard arbitrary directories or accept a mismatched parent as an alias.
    val parts=if(raw.startsWith("archive:/"))raw.removePrefix("archive:/").split('/') else listOf(raw)
    if(parts.size !in 1..2)return null
    val ids=parts.map(::foldV2)
    if(ids.any{!strictCabV2.matches(it)} || (ids.size==2 && ids[0]!=ids[1]))return null
    return ids.last()
}

/** Consume complete typed CAB observations from an independently checked current scope.
 * No native acknowledgment is required (and post-ack results cannot prove preflight occurred).
 * Empty external list is valid only for an explicitly observed CAB table.
 * This function cannot prove producer completeness, byte provenance, roots or native usage.
 */
internal fun validateScopedDeclaredClosureV2(
    expectedRows:List<ScopedCutRowV2>,observations:List<ScopedBundleObservationV2>
):ScopedDeclaredClosureResultV2 = try {
    needRawV2(expectedRows.size in 1..MAX_ROWS_V2,ScopedRawClosureIssueV2.BAD_MANIFEST)
    needRawV2(observations.size==expectedRows.size,ScopedRawClosureIssueV2.MISSING_OR_EXTRA_BUNDLE)
    val rows=expectedRows.toList()
    val seen=HashSet<String>();var mask=0
    for((i,r) in rows.withIndex()){
        needRawV2(r.ordinal==i && r.roleMask in 1..7 && r.size>0 && safeRelativeV2(r.exactKey) &&
            r.exactKey.endsWith(".bundle",true) && seen.add(foldV2(r.exactKey)),ScopedRawClosureIssueV2.BAD_MANIFEST)
        mask=mask or r.roleMask
    }
    needRawV2((mask and 3)==3,ScopedRawClosureIssueV2.BAD_MANIFEST)
    val stamps=ArrayList<ScopedObservedBundleStampV2>(rows.size)
    val observed=linkedMapOf<String,Pair<ScopedCabIdentityV2,List<String>>>()
    var externalTotal=0
    for((i,o) in observations.withIndex()){
        needRawV2(o.row==rows[i],ScopedRawClosureIssueV2.WRONG_OBSERVED_ROW)
        needRawV2(scopeDigestV2.matches(o.transferSha256),ScopedRawClosureIssueV2.MALFORMED_OBSERVED_SHA)
        needRawV2(o.cabs.size in 1..MAX_CABS_PER_ROW_V2,ScopedRawClosureIssueV2.MISSING_CAB_TABLE)
        stamps.add(ScopedObservedBundleStampV2(o.row,o.transferSha256))
        for(c in o.cabs){
            needRawV2(observed.size<MAX_CABS_IN_SCOPE_V2,ScopedRawClosureIssueV2.TOO_MANY_FACTS)
            needRawV2(strictCabV2.matches(c.name) && c.name !in observed,ScopedRawClosureIssueV2.DUPLICATE_OR_MALFORMED_CAB)
            needRawV2(c.externals.size<=MAX_EXTERNAL_ROWS_V2-externalTotal,ScopedRawClosureIssueV2.TOO_MANY_FACTS)
            externalTotal+=c.externals.size
            observed[c.name]=ScopedCabIdentityV2(o.row,c.name) to c.externals.toList()
        }
    }
    val edges=ArrayList<ScopedDeclaredCabEdgeV2>(externalTotal)
    for((declaring,wires) in observed.values){
        val targets=hashSetOf<String>()
        for((i,raw) in wires.withIndex()){
            val targetName=externalTargetV2(raw) ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.UNRECOGNIZED_EXTERNAL_FORM)
            needRawV2(targetName!=declaring.canonicalCab && targets.add(targetName),ScopedRawClosureIssueV2.DUPLICATE_EXTERNAL_ROW)
            val target=observed[targetName]?.first ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.UNRESOLVED_EXTERNAL)
            edges.add(ScopedDeclaredCabEdgeV2(declaring,i+1,raw,target))
        }
    }
    val prerequisites=List(rows.size){linkedSetOf<Int>()}
    for(e in edges){
        val from=e.declaring.row.ordinal; val to=e.target.row.ordinal
        if(from!=to)prerequisites[from].add(to)
    }
    val consumers=List(rows.size){ArrayList<Int>()}
    val remaining=IntArray(rows.size)
    for((owner,dependencies) in prerequisites.withIndex()){
        remaining[owner]=dependencies.size
        for(d in dependencies)consumers[d].add(owner)
    }
    val available=PriorityQueue<Int>(compareBy {rows[it].exactKey})
    for(i in rows.indices)if(remaining[i]==0)available.add(i)
    val order=ArrayList<Int>(rows.size)
    while(available.isNotEmpty()){
        val next=available.remove()
        order.add(next)
        for(owner in consumers[next])if(--remaining[owner]==0)available.add(owner)
    }
    needRawV2(order.size==rows.size,ScopedRawClosureIssueV2.DECLARED_PHYSICAL_CYCLE)
    ScopedDeclaredClosureResultV2.Accepted(
        ScopedDeclaredClosureAuditV2(stamps,observed.values.map{it.first},edges,prerequisites,order))
}catch(e:StopScopedRawV2){ScopedDeclaredClosureResultV2.Refused(e.issue)}

internal data class ScopedQualifiedRawObjectV2(val physical:ScopedCabIdentityV2,val signedPathId:Long,val classId:Int) {
    val pathIdDecimal get()=signedPathId.toString()
}
/** Actual parsed class142 entry. Caller retains exact address; no basename selection. */
internal data class ScopedObservedAddressV2(
    val declaringContainer:ScopedObservedRawObjectV2,val exactAssetAddress:String,val rawFileId:Int,
    val signedTargetPathId:Long,val expectedTargetClass:Int
)
internal data class ScopedBundlePayloadEntryV2(val ordinal:Int,val exactEntry:String,val size:Long)
internal data class ScopedObservedPayloadUseV2(
    val source:ScopedObservedRawObjectV2,val field:String,val rawResourcePath:String,val payloadOrdinal:Int,
    val offset:Long,val length:Long
)
internal data class ScopedResolvedPPtrV2(
    val source:ScopedQualifiedRawObjectV2,val field:String,val fileId:Int,val signedPathId:Long,
    val target:ScopedQualifiedRawObjectV2?
)
internal data class ScopedResolvedAddressV2(
    val declaringContainer:ScopedQualifiedRawObjectV2,val exactAssetAddress:String,val rawFileId:Int,
    val target:ScopedQualifiedRawObjectV2
)
internal data class ScopedResolvedPayloadV2(
    val source:ScopedQualifiedRawObjectV2,val field:String,val rawResourcePath:String,
    val physical:ScopedCutRowV2,val exactEntry:String,val offset:Long,val length:Long
)
internal sealed interface ScopedObservedUsesResultV2 {
    data class Accepted(val audit:ScopedObservedUsesAuditV2):ScopedObservedUsesResultV2
    data class Refused(val issue:ScopedRawClosureIssueV2):ScopedObservedUsesResultV2
}
internal class ScopedObservedUsesAuditV2 internal constructor(
    links:List<ScopedResolvedPPtrV2>,addresses:List<ScopedResolvedAddressV2>,payloads:List<ScopedResolvedPayloadV2>,
    used:List<ScopedDeclaredCabEdgeV2>
) {
    val selectedLinks=closedList(links)
    val exactAddresses=closedList(addresses)
    val selectedPayloads=closedList(payloads)
    val externalsUsedByTheseFacts=closedList(used)
    /** A selected raw use is never proof of renderer, native owner, or unstated uses. */
    val nativeOwnerVerified get()=false
    val completeRuntimeUseSet get()=false
}

/** Optional deeper step, after declared closure. A caller missing a referenced object/payload
 * cannot fill it with a guessed path or ask this validator to open another package. */
internal fun verifyScopedObservedUsesV2(
    declared:ScopedDeclaredClosureAuditV2,objects:List<ScopedObservedRawObjectV2>,
    pptrs:List<ScopedObservedPPtrV2>,addresses:List<ScopedObservedAddressV2>,
    payloadEntries:List<ScopedBundlePayloadEntryV2>,payloadUses:List<ScopedObservedPayloadUseV2>
):ScopedObservedUsesResultV2 = try {
    needRawV2(listOf(objects.size,pptrs.size,addresses.size,payloadEntries.size,payloadUses.size).sumOf {it.toLong()}
        <=MAX_SELECTED_FACTS_V2.toLong(),ScopedRawClosureIssueV2.TOO_MANY_FACTS)
    val cabs=declared.cabs.associateBy {it.canonicalCab}
    val table=linkedMapOf<Pair<String,Long>,ScopedQualifiedRawObjectV2>()
    for(o in objects){
        val key=o.cab to o.signedPathId
        val cab=cabs[o.cab] ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.BAD_OBJECT_FACT)
        needRawV2(o.signedPathId!=0L && o.classId>0 && key !in table,ScopedRawClosureIssueV2.BAD_OBJECT_FACT)
        table[key]=ScopedQualifiedRawObjectV2(cab,o.signedPathId,o.classId)
    }
    val externalByIndex=declared.declaredExternalEdges.associateBy{it.declaring.canonicalCab to it.fileId}
    val resourceTargets=declared.declaredExternalEdges.groupBy {it.declaring.canonicalCab}
    val used=linkedSetOf<ScopedDeclaredCabEdgeV2>()
    fun source(o:ScopedObservedRawObjectV2):ScopedQualifiedRawObjectV2 =
        table[o.cab to o.signedPathId]?.takeIf {it.classId==o.classId}
            ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.UNKNOWN_SOURCE_OBJECT)
    fun target(from:ScopedQualifiedRawObjectV2,fileId:Int,id:Long,clazz:Int,allowExactZero:Boolean):ScopedQualifiedRawObjectV2? {
        if(id==0L){
            needRawV2(fileId==0 && allowExactZero && clazz>0,ScopedRawClosureIssueV2.MALFORMED_NULL)
            return null
        }
        val cab=if(fileId==0)from.physical else {
            val edge=externalByIndex[from.physical.canonicalCab to fileId]
                ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.UNRESOLVED_FILE_ID)
            used.add(edge);edge.target
        }
        val o=table[cab.canonicalCab to id] ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.UNKNOWN_TARGET_OBJECT)
        needRawV2(clazz>0 && o.classId==clazz,ScopedRawClosureIssueV2.WRONG_TARGET_CLASS)
        return o
    }
    val selected=HashSet<Pair<ScopedObservedRawObjectV2,String>>()
    val links=pptrs.map {u->
        needRawV2(rawFieldV2.matches(u.field) && selected.add(u.source to u.field),ScopedRawClosureIssueV2.DUPLICATE_SELECTED_FACT)
        val from=source(u.source)
        ScopedResolvedPPtrV2(from,u.field,u.fileId,u.signedPathId,
            target(from,u.fileId,u.signedPathId,u.expectedTargetClass,u.allowExactZero))
    }
    val declaredKeys=HashSet<Pair<Int,String>>()
    val resolvedAddresses=addresses.map {a->
        val from=source(a.declaringContainer)
        needRawV2(from.classId==142 && safeRelativeV2(a.exactAssetAddress) &&
            declaredKeys.add(from.physical.row.ordinal to foldV2(a.exactAssetAddress)),ScopedRawClosureIssueV2.BAD_ADDRESS)
        val to=checkNotNull(target(from,a.rawFileId,a.signedTargetPathId,a.expectedTargetClass,false))
        ScopedResolvedAddressV2(from,a.exactAssetAddress,a.rawFileId,to)
    }
    val physical=declared.bundles.map{it.row}
    val payloadIndex=linkedMapOf<Pair<Int,String>,ScopedBundlePayloadEntryV2>()
    for(e in payloadEntries){
        val key=e.ordinal to foldV2(e.exactEntry)
        needRawV2(e.ordinal in physical.indices && safeRelativeV2(e.exactEntry) &&
            (e.exactEntry.endsWith(".ress",true)||e.exactEntry.endsWith(".resource",true)) &&
            e.size>=0 && key !in payloadIndex,ScopedRawClosureIssueV2.MISSING_PAYLOAD)
        payloadIndex[key]=e
    }
    val payloads=payloadUses.map{u->
        needRawV2(rawFieldV2.matches(u.field) && selected.add(u.source to u.field),ScopedRawClosureIssueV2.DUPLICATE_SELECTED_FACT)
        val from=source(u.source)
        val raw=u.rawResourcePath
        val name=if(raw.startsWith("archive:/")){
            val rest=raw.removePrefix("archive:/")
            val cab=cabs[foldV2(rest.substringBefore('/'))] ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.MISSING_PAYLOAD)
            needRawV2('/' in rest && cab.row.ordinal==u.payloadOrdinal,ScopedRawClosureIssueV2.MISSING_PAYLOAD)
            if(cab!=from.physical){
                val e=resourceTargets[from.physical.canonicalCab].orEmpty().singleOrNull {it.target==cab}
                    ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.MISSING_PAYLOAD)
                used.add(e)
            }
            rest.substringAfter('/')
        }else{
            needRawV2(from.physical.row.ordinal==u.payloadOrdinal,ScopedRawClosureIssueV2.MISSING_PAYLOAD)
            raw
        }
        val payload=payloadIndex[u.payloadOrdinal to foldV2(name)] ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.MISSING_PAYLOAD)
        needRawV2(payload.exactEntry==name,ScopedRawClosureIssueV2.MISSING_PAYLOAD)
        needRawV2(u.offset>=0L && u.length>0L && u.length<=payload.size &&
            u.offset<=payload.size-u.length,ScopedRawClosureIssueV2.BAD_PAYLOAD_RANGE)
        ScopedResolvedPayloadV2(from,u.field,raw,physical[u.payloadOrdinal],name,u.offset,u.length)
    }
    ScopedObservedUsesResultV2.Accepted(ScopedObservedUsesAuditV2(links,resolvedAddresses,payloads,used.toList()))
}catch(e:StopScopedRawV2){ScopedObservedUsesResultV2.Refused(e.issue)}

/** C11 directory suffix probes are not accepted here. An independent current request holder
 * supplies the three exact container address pins before this join. This code does not issue it.
 */
internal data class ScopedRequestedRoleRootV2(val roleBit:Int,val declaringOrdinal:Int,val exactAssetAddress:String)
internal data class ScopedMatchedRoleRootV2(val requested:ScopedRequestedRoleRootV2,val resolved:ScopedResolvedAddressV2)
internal sealed interface ScopedRoleRootsResultV2 {
    data class Matched(val roots:List<ScopedMatchedRoleRootV2>):ScopedRoleRootsResultV2
    data class Refused(val issue:ScopedRawClosureIssueV2):ScopedRoleRootsResultV2
}
internal fun matchScopedRoleRootsV2(
    requested:List<ScopedRequestedRoleRootV2>,uses:ScopedObservedUsesAuditV2
):ScopedRoleRootsResultV2 = try {
    needRawV2(requested.size==3 && requested.map{it.roleBit}.toSet()==setOf(1,2,4),
        ScopedRawClosureIssueV2.INCOMPLETE_ROLE_ROOTS)
    val resolved=requested.map { p->
        val suffix=if(p.roleBit==2)".playable" else ".prefab"
        val clazz=if(p.roleBit==2)114 else 1
        needRawV2(p.exactAssetAddress.startsWith("assets/") && p.exactAssetAddress.endsWith(suffix) &&
            safeRelativeV2(p.exactAssetAddress),ScopedRawClosureIssueV2.WRONG_ROLE_ROOT)
        val r=uses.exactAddresses.singleOrNull{
            it.declaringContainer.physical.row.ordinal==p.declaringOrdinal && it.exactAssetAddress==p.exactAssetAddress
        } ?: throw StopScopedRawV2(ScopedRawClosureIssueV2.WRONG_ROLE_ROOT)
        needRawV2(r.target.classId==clazz &&
            (r.declaringContainer.physical.row.roleMask and p.roleBit)!=0 &&
            (r.target.physical.row.roleMask and p.roleBit)!=0,ScopedRawClosureIssueV2.WRONG_ROLE_ROOT)
        ScopedMatchedRoleRootV2(p,r)
    }
    needRawV2(resolved.single{it.requested.roleBit==1}.resolved.target !=
        resolved.single{it.requested.roleBit==4}.resolved.target,ScopedRawClosureIssueV2.WRONG_ROLE_ROOT)
    ScopedRoleRootsResultV2.Matched(closedList(resolved))
}catch(e:StopScopedRawV2){ScopedRoleRootsResultV2.Refused(e.issue)}
