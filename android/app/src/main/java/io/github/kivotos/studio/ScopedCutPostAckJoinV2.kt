package io.github.kivotos.studio

import java.util.Collections

internal enum class ScopedCutBatchStopV2 {
    NO_CURRENT_ACKNOWLEDGED_BATCH, ROWS_OR_BATCH_CHANGED, DECLARATION_REFUSED,
    FACT_IN_WRONG_PHYSICAL_ROW, DUPLICATE_OBJECT_ROW, UNRESOLVED_CONTAINER_PPTR,
    ROLE_PIN_REFUSED, TIMELINE_PIN_MISMATCH, RAW_USES_REFUSED
}

internal data class ResolvedControlOccurrence(val clip:LocalControlOccurrence,val target:ScopedQualifiedRawObjectV2)

internal sealed interface ScopedCutBatchJoinV2 {
    data class Refused(val reason:ScopedCutBatchStopV2,val rawIssue:ScopedRawClosureIssueV2?=null):ScopedCutBatchJoinV2
    class Observed internal constructor(
        val declared:ScopedDeclaredClosureAuditV2,val selectedUses:ScopedObservedUsesAuditV2,
        roles:List<ScopedMatchedRoleRootV2>,clips:List<ResolvedControlOccurrence>
    ):ScopedCutBatchJoinV2 {
        val roleRoots:List<ScopedMatchedRoleRootV2> = Collections.unmodifiableList(ArrayList(roles))
        val controls:List<ResolvedControlOccurrence> = Collections.unmodifiableList(ArrayList(clips))
        val authorizesNativeStage get()=false
    }
}

private fun ScopedCutBatchStopV2.refuse(raw:ScopedRawClosureIssueV2?=null)=ScopedCutBatchJoinV2.Refused(this,raw)

private fun LocalExSelectionRole.roleBitV2()=when(this){
    LocalExSelectionRole.ORIGINAL_ACTOR->1
    LocalExSelectionRole.TIMELINE->2
    LocalExSelectionRole.RECIPIENT_ACTOR->4
}

/** Latest V2.2 exact holder + batch object; never fetch data on decline or reuse an old batch.
 * Post-ack typed metadata only; the native sink and role issuer must still make their own
 * bounded ownership/generation checks before scene use. Never call this in preflight.
 */
internal fun joinCurrentScopedCutPostAckV2(
    loads:ScopedCutLoadsV2,expected:ScopedCutParentV2
):ScopedCutBatchJoinV2 {
    val batch=loads.observedBatch(expected) ?: return ScopedCutBatchStopV2.NO_CURRENT_ACKNOWLEDGED_BATCH.refuse()
    if(!loads.isBatchCurrent(expected,batch))return ScopedCutBatchStopV2.ROWS_OR_BATCH_CHANGED.refuse()
    val rows=projectCutRowsV2(expected.selection,expected.catalog)
        ?: return ScopedCutBatchStopV2.ROWS_OR_BATCH_CHANGED.refuse()
    val joined=verifyScopedCutBatchFactsV2(rows,expected.selection.timeline,batch)
    if(!loads.isBatchCurrent(expected,batch))return ScopedCutBatchStopV2.ROWS_OR_BATCH_CHANGED.refuse()
    return joined
}

/** Same-read raw metadata from the retained full batch; no UI, file or Unity operations.
 * Synthesized type for non-selected entries below is their observed object class, never
 * an expected independent class or a grant. Only the three requested roles carry that.
 * Streamed resource entries are retained but actual payload uses are not yet proven here.
 */
internal fun verifyScopedCutBatchFactsV2(
    expectedRows:List<ScopedCutRowV2>,timeline:LocalExTimelineFact,batch:ScopedObservedBatchV2
):ScopedCutBatchJoinV2 {
    if(batch.rows!=expectedRows || batch.facts.size!=expectedRows.size)
        return ScopedCutBatchStopV2.ROWS_OR_BATCH_CHANGED.refuse()
    val facts=batch.facts
    val declared=when(val check=validateScopedDeclaredClosureV2(expectedRows,facts.map{it.declaration})){
        is ScopedDeclaredClosureResultV2.Accepted->check.audit
        is ScopedDeclaredClosureResultV2.Refused->return ScopedCutBatchStopV2.DECLARATION_REFUSED.refuse(check.issue)
    }
    if(facts.sumOf{it.objects.size.toLong()+it.addresses.size+it.payloadEntries.size}>65536L)
        return ScopedCutBatchStopV2.RAW_USES_REFUSED.refuse(ScopedRawClosureIssueV2.TOO_MANY_FACTS)
    val requested=batch.requested
    if(requested.size!=3 || requested.map{it.role}.toSet()!=LocalExSelectionRole.entries.toSet())
        return ScopedCutBatchStopV2.ROLE_PIN_REFUSED.refuse(ScopedRawClosureIssueV2.INCOMPLETE_ROLE_ROOTS)
    val byKey=expectedRows.associateBy{it.exactKey}
    val requestByAddress=linkedMapOf<Pair<String,String>,ScopedCutAddressV2>()
    val pins=ArrayList<ScopedRequestedRoleRootV2>(3)
    for(p in requested){
        val bit=p.role.roleBitV2()
        val clazz=if(bit==2)114 else 1
        val owner=byKey[p.declaringKey] ?: return ScopedCutBatchStopV2.ROLE_PIN_REFUSED.refuse()
        if((owner.roleMask and bit)==0 || p.classId!=clazz ||
            requestByAddress.put(p.declaringKey to p.exactAddress,p)!=null)
            return ScopedCutBatchStopV2.ROLE_PIN_REFUSED.refuse()
        pins.add(ScopedRequestedRoleRootV2(bit,owner.ordinal,p.exactAddress))
    }
    val requestTimeline=requested.single{it.role==LocalExSelectionRole.TIMELINE}
    if(requestTimeline.exactAddress!=timeline.exactAssetAddress || requestTimeline.declaringKey!=timeline.declaring.path ||
        (requestTimeline.physicalKey!=null && requestTimeline.physicalKey!=timeline.physical.path))
        return ScopedCutBatchStopV2.TIMELINE_PIN_MISMATCH.refuse()

    val cabByName=declared.cabs.associateBy{it.canonicalCab}
    val external=declared.declaredExternalEdges.associateBy{it.declaring.canonicalCab to it.fileId}
    val raw=HashMap<Pair<String,Long>,ScopedObservedRawObjectV2>()
    for(f in facts){
        val declaringCab=f.declaration.cabs.map{it.name}.toHashSet()
        if(f.objects.any{it.cab !in declaringCab} || f.addresses.any{it.declaringContainer.cab !in declaringCab} ||
            f.payloadEntries.any{it.ordinal!=f.declaration.row.ordinal})
            return ScopedCutBatchStopV2.FACT_IN_WRONG_PHYSICAL_ROW.refuse()
        for(o in f.objects){
            if(raw.put(o.cab to o.signedPathId,o)!=null)return ScopedCutBatchStopV2.DUPLICATE_OBJECT_ROW.refuse()
        }
    }
    val addresses=ArrayList<ScopedObservedAddressV2>()
    for(f in facts)for(a in f.addresses){
        val from=a.declaringContainer.cab
        val to=(if(a.rawFileId==0)cabByName[from] else external[from to a.rawFileId]?.target)
            ?: return ScopedCutBatchStopV2.UNRESOLVED_CONTAINER_PPTR.refuse()
        val actual=raw[to.canonicalCab to a.signedTargetPathId]
            ?: return ScopedCutBatchStopV2.UNRESOLVED_CONTAINER_PPTR.refuse()
        val independent=requestByAddress[f.declaration.row.exactKey to a.exactAssetAddress]
        if(independent?.role==LocalExSelectionRole.TIMELINE && actual.classId==74 && a.rawFileId==0)continue
        if(independent?.physicalKey!=null && independent.physicalKey!=to.row.exactKey)
            return ScopedCutBatchStopV2.ROLE_PIN_REFUSED.refuse()
        if(independent?.role==LocalExSelectionRole.TIMELINE && (
            actual.signedPathId!=timeline.signedPathId || to.row.exactKey!=timeline.physical.path ||
            to.row.size!=timeline.physical.size || f.declaration.row.size!=timeline.declaring.size))
            return ScopedCutBatchStopV2.TIMELINE_PIN_MISMATCH.refuse()
        addresses.add(ScopedObservedAddressV2(a.declaringContainer,a.exactAssetAddress,a.rawFileId,
            a.signedTargetPathId,independent?.classId ?: actual.classId))
    }
    val controls=facts.flatMap {it.sourceControls}
    if(controls.size>1 || controls.any {it.requested!==requestTimeline})
        return ScopedCutBatchStopV2.TIMELINE_PIN_MISMATCH.refuse()
    val local=facts.mapNotNull {it.localTimeline}
    if(local.size+controls.size>1)return ScopedCutBatchStopV2.TIMELINE_PIN_MISMATCH.refuse()
    val observation=local.singleOrNull()
    if(observation!=null){
        val entry=observation.entry
        val holder=facts.single {it.localTimeline===observation}
        if(holder.declaration.row.exactKey!=timeline.physical.path || entry.rawFileId!=0 ||
            entry.exactAssetAddress!=timeline.exactAssetAddress || entry.signedTargetPathId!=timeline.signedPathId ||
            holder.addresses.none {it===entry} ||
            observation.clips.any {it.prefab.source.cab!=entry.declaringContainer.cab})
            return ScopedCutBatchStopV2.TIMELINE_PIN_MISMATCH.refuse()
    }
    val clips=observation?.clips.orEmpty()
    val pointers=controls.flatMap {it.pointers}+clips.map {it.prefab}.distinct()
    val uses=when(val r=verifyScopedObservedUsesV2(declared,raw.values.toList(),pointers,addresses,
        facts.flatMap{it.payloadEntries},emptyList())){
        is ScopedObservedUsesResultV2.Accepted->r.audit
        is ScopedObservedUsesResultV2.Refused->return ScopedCutBatchStopV2.RAW_USES_REFUSED.refuse(r.issue)
    }
    val targets=pointers.zip(uses.selectedLinks).toMap()
    val resolved=clips.map {clip->
        val target=targets.getValue(clip.prefab).target
        if(target==null || target.classId!=1 || target.physical.row.roleMask and 2==0)
            return ScopedCutBatchStopV2.ROLE_PIN_REFUSED.refuse()
        ResolvedControlOccurrence(clip,target)
    }
    return when(val r=matchScopedRoleRootsV2(pins,uses)){
        is ScopedRoleRootsResultV2.Matched->ScopedCutBatchJoinV2.Observed(declared,uses,r.roots,resolved)
        is ScopedRoleRootsResultV2.Refused->ScopedCutBatchStopV2.ROLE_PIN_REFUSED.refuse(r.issue)
    }
}
