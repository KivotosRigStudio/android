package io.github.kivotos.studio

import java.util.Collections
import java.util.Locale
import java.util.concurrent.CancellationException

/** Input to independent V2 manifest authority, never an authorized manifest. */
internal data class ScopedCutRowV2(val ordinal:Int,val exactKey:String,val size:Long,val roleMask:Int)

/** Addressables group membership, not a raw CAB dependency edge or topology. */
internal data class ScopedCutRowSourceV2(
    val role:LocalExSelectionRole,
    val requestedAddress:String,
    val catalogOwnerKey:String,
    val ordinalInOwnerFirstRow:Int
) {
    val isReportedOwner get()=ordinalInOwnerFirstRow==0
}
internal class ScopedCutRowTraceV2 internal constructor(
    val row:ScopedCutRowV2,sources:List<ScopedCutRowSourceV2>
) {
    val sources:List<ScopedCutRowSourceV2> = Collections.unmodifiableList(ArrayList(sources))
}
private const val MAX_SCOPED_CUT_FILES=8_192
private val scopedPathPart=Regex("[A-Za-z0-9_.-]{1,240}")
private val scopedActorKey=Regex("[A-Za-z0-9_-]{1,128}")
private fun localFold(s:String)=s.lowercase(Locale.ROOT)
private fun safeKey(v:String)=v.length in 1..1024 && v.endsWith(".bundle",true) &&
    v.split('/').all {scopedPathPart.matches(it) && it!="." && it!=".." && !it.endsWith(".")}
private fun roleBit(role:LocalExSelectionRole):Int=when(role){
    LocalExSelectionRole.ORIGINAL_ACTOR->1
    LocalExSelectionRole.TIMELINE->2
    LocalExSelectionRole.RECIPIENT_ACTOR->4
}
private class LocalMember(val fact:LocalExBundleFact) {
    private val wanted=ArrayList<ScopedCutRowSourceV2>(3)
    fun retain(source:ScopedCutRowSourceV2){wanted.add(source)}
    val mask get()=wanted.fold(0){acc,s->acc or roleBit(s.role)}
    fun trace(ordinal:Int)=ScopedCutRowTraceV2(ScopedCutRowV2(ordinal,fact.path,fact.size,mask),wanted)
}

/** Exact Kotlin V2 input contract. No hash, authorization, edges or native receipt. */
internal fun projectCutRowsV2(selection:LocalExSelectionDescription,current:GameCatalog):List<ScopedCutRowV2>? =
    describeCutRowProvenanceV2(selection,current)?.let {Collections.unmodifiableList(it.map {t->t.row})}

/** Host-issued opaque non-reused identities. Views may be rebuilt, but the two token
 * references and catalog reference must be exact. The projector does not issue them,
 * vouch for liveness or serialize these objects. A reused GameCatalog is not an epoch. */
internal class ScopedCutProjectionStampV2(
    val catalog:GameCatalog,val scanEpoch:Any,val selectionRequestEpoch:Any
) {
    internal fun agrees(other:ScopedCutProjectionStampV2?)=other!=null && scanEpoch!==selectionRequestEpoch &&
        other.catalog===catalog && other.scanEpoch===scanEpoch && other.selectionRequestEpoch===selectionRequestEpoch
}

/** Metadata-local race fence. The issuer still must validate capability, install, Binder,
 * request ownership, real dependency evidence and current token at every handoff. */
internal fun projectCurrentCutRowsV2(
    selection:LocalExSelectionDescription,expected:ScopedCutProjectionStampV2,current:()->ScopedCutProjectionStampV2?
):List<ScopedCutRowV2>? {
    if(!expected.agrees(current()))return null
    val rows=projectCutRowsV2(selection,expected.catalog) ?: return null
    return rows.takeIf {expected.agrees(current())}
}

/** In-process audit. Retain all address-role memberships and their own paths/ordinals. */
internal fun describeCutRowProvenanceV2(
    selection:LocalExSelectionDescription,current:GameCatalog
):List<ScopedCutRowTraceV2>? =try {deriveCutRows(selection,current)}
catch(e:CancellationException){throw e}
catch(_:RuntimeException){null}

private fun deriveCutRows(selection:LocalExSelectionDescription,current:GameCatalog):List<ScopedCutRowTraceV2>? {
    if(!selection.isFor(current) || selection.region!=current.region || current.version.isBlank() ||
        selection.catalogVersion!=current.version)return null
    if(!scopedActorKey.matches(selection.originalActorKey))return null
    val recipient=selection.recipientActorKey
    if(recipient!=null && (!scopedActorKey.matches(recipient) || recipient.equals(selection.originalActorKey,true)))return null
    val expectedRoles=buildList {
        add(LocalExSelectionRole.ORIGINAL_ACTOR to "/"+selection.originalActorKey+"/"+selection.originalActorKey+".prefab")
        add(LocalExSelectionRole.TIMELINE to selection.timeline.exactAssetAddress)
        if(recipient!=null)add(LocalExSelectionRole.RECIPIENT_ACTOR to "/"+recipient+"/"+recipient+".prefab")
    }
    if(selection.roles.map {it.role to it.requestedAddress}!=expectedRoles)return null
    val timeline=selection.roles[1]
    if(selection.timeline.signedPathId==0L || selection.timeline.declaring!=timeline.catalogOwner ||
        selection.timeline.physical !in timeline.orderedClosure)return null
    val ownerKeys=LinkedHashSet<String>()
    val want=linkedMapOf<String,LocalMember>()
    for(group in selection.roles){
        val list=group.orderedClosure
        if(list.size !in 1..MAX_SCOPED_CUT_FILES || list.first()!=group.catalogOwner)return null
        ownerKeys.add(fileKey(group.catalogOwner.path))
        val seen=HashSet<String>()
        for((i,fact) in list.withIndex()){
            if(!safeKey(fact.path) || fact.size<=0)return null
            val folded=fileKey(fact.path)
            if(!seen.add(folded))return null
            val member=want.getOrPut(folded){LocalMember(fact)}
            // A single physical key can have several roles; case aliases/size drift cannot.
            if(member.fact!=fact || want.size>MAX_SCOPED_CUT_FILES)return null
            member.retain(ScopedCutRowSourceV2(group.role,group.requestedAddress,group.catalogOwner.path,i))
        }
    }
    val ordered=selection.orderedBundles
    // Compare, never re-sort. This is only the C11 owner-last submission convention.
    val legacyKeys=want.keys.filter {it !in ownerKeys}+ownerKeys
    if(ordered.map{fileKey(it.path)}!=legacyKeys || ordered.size!=want.size ||
        summarizeLocalExBundleFootprint(ordered)!=selection.v1Shape)return null
    val byName=linkedMapOf<String,LocalExBundleFact>()
    for(row in ordered){
        val m=want[fileKey(row.path)] ?: return null
        if(m.fact!=row || byName.put(fileKey(row.path.substringAfterLast('/')),row)!=null)return null
    }
    val observed=HashSet<String>()
    for(f in current.bundles){
        val name=fileKey(f.name)
        val need=byName[name] ?: continue
        if(!observed.add(name) || f.region!=current.region || !f.available ||
            f.path!=need.path || f.size!=need.size)return null
    }
    if(observed.size!=byName.size)return null
    return Collections.unmodifiableList(ordered.mapIndexed {idx,row->want.getValue(fileKey(row.path)).trace(idx)})
}
private fun fileKey(s:String)=localFold(s)
