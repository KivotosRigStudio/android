package io.github.kivotos.studio

import java.util.Collections
import java.util.Locale
import java.util.concurrent.CancellationException

/** Local metadata only. This describes a C11 selection, not a loader grant or a native identity. */
internal enum class LocalExSelectionRole { ORIGINAL_ACTOR, TIMELINE, RECIPIENT_ACTOR }
internal data class LocalExBundleFact(val path:String,val size:Long)
internal data class LocalExTimelineFact(
    val exactAssetAddress:String,val declaring:LocalExBundleFact,val physical:LocalExBundleFact,val signedPathId:Long
)
internal class LocalExRoleGroup internal constructor(
    val role:LocalExSelectionRole,val requestedAddress:String,val catalogOwner:LocalExBundleFact,
    orderedClosure:List<LocalExBundleFact>,val exactAddress:String?=null
) {
    /** Owner-first Addressables declaration; not inferred CAB edges or load authority. */
    val orderedClosure:List<LocalExBundleFact> = Collections.unmodifiableList(ArrayList(orderedClosure))
}
internal data class LocalExV1NumericShape(val bundleCount:Int,val totalBytes:Long,val aboveFourMiB:Int) {
    /** A count/size hint only: does not certify format, resources, CABs, SHA or native authorization. */
    val fitsTwoBundleCeiling get()=bundleCount==2 && aboveFourMiB==0
}
internal enum class LocalExProofGap {
    EXACT_ADDRESSABLE_LOCATION_UNPROVEN,
    ORIGINAL_AUTHORED_PREFAB_ROOT_UNPROVEN,
    INDEPENDENT_RECIPIENT_PREFAB_ROOT_UNPROVEN,
    TIMELINE_PHYSICAL_CAB_UNPROVEN,
    LOADER_SAME_BUFFER_DIGESTS_UNPROVEN,
    LIVE_NATIVE_GRAPH_UNPROVEN
}
internal class LocalExSelectionDescription internal constructor(
    private val snapshot:GameCatalog,val originalActorKey:String,val recipientActorKey:String?,
    val timeline:LocalExTimelineFact,roles:List<LocalExRoleGroup>,orderedBundles:List<LocalExBundleFact>,
    val v1Shape:LocalExV1NumericShape,missingProofs:Set<LocalExProofGap>
) {
    val region get()=snapshot.region
    val catalogVersion get()=snapshot.version
    val roles:List<LocalExRoleGroup> = Collections.unmodifiableList(ArrayList(roles))
    val orderedBundles:List<LocalExBundleFact> = Collections.unmodifiableList(ArrayList(orderedBundles))
    val missingProofs:Set<LocalExProofGap> = Collections.unmodifiableSet(LinkedHashSet(missingProofs))
    /** Identity of the selected catalog object, not permission, epoch or bundle immutability. */
    fun isFor(current:GameCatalog)=snapshot===current
}
internal enum class LocalExSelectionIssue {
    CAPABILITY_OFF, CATALOG_STALE, INVALID_SELECTION, MISSING_OR_AMBIGUOUS_ROWS,
    INCOMPLETE_OR_AMBIGUOUS_FILES, TIMELINE_OWNER_MISMATCH
}
internal sealed interface LocalExSelectionPreview {
    data class Described(val value:LocalExSelectionDescription):LocalExSelectionPreview
    data class Declined(val issue:LocalExSelectionIssue):LocalExSelectionPreview
}
/** The foreground owner returns its actual authorized current catalog or null.
 * This must never be inferred from a saved receipt, version string, or a packet.
 */
internal fun interface LocalExPreviewCapability {
    fun currentAuthorizedCatalog():GameCatalog?
}
internal data class LocalExResolvedAddressRow(val requestedAddress:String,val ownerFirstNames:List<String>,
    val exactAddress:String?=null)
private class DeclineLocalEx(val issue:LocalExSelectionIssue):IllegalArgumentException()
private fun needLocal(v:Boolean,why:LocalExSelectionIssue){if(!v)throw DeclineLocalEx(why)}
private val localActorId=Regex("[A-Za-z0-9_-]{1,128}")
private val localPart=Regex("[A-Za-z0-9_.-]{1,240}")
private fun relativeLocalPath(p:String)=p.length in 1..1024 &&
    p.split('/').all {s->localPart.matches(s) && s!="." && s!=".." && !s.endsWith(".")}
private fun logicalUnityAddress(p:String)=relativeLocalPath(p.removePrefix("/"))
private fun fileKey(p:String)=p.lowercase(Locale.ROOT)
private const val FOUR_MIB=4_194_304L
private const val MAX_SELECTION_ROWS=8_192
private val invalid=LocalExSelectionIssue.INVALID_SELECTION
private val noRows=LocalExSelectionIssue.MISSING_OR_AMBIGUOUS_ROWS
private val noFiles=LocalExSelectionIssue.INCOMPLETE_OR_AMBIGUOUS_FILES
internal fun summarizeLocalExBundleFootprint(files:List<LocalExBundleFact>):LocalExV1NumericShape {
    require(files.size in 1..MAX_SELECTION_ROWS)
    val keys=HashSet<String>()
    var total=0L;var oversized=0
    for(f in files){
        require(relativeLocalPath(f.path) && f.path.endsWith(".bundle",true) && f.size>0 &&
            keys.add(fileKey(f.path)))
        total=Math.addExact(total,f.size)
        if(f.size>FOUR_MIB)oversized++
    }
    return LocalExV1NumericShape(files.size,total,oversized)
}

/**
 * Off-route preview of the already-selected local EX. No I/O, new scan, BundleReader, JNI,
 * fallback, runtime token, or proof that Addressables suffix lookup chose a unique raw location.
 *
 * A future opt-in caller can pass the three retained rows adjacent to cutBundlePlan, after
 * unityDependencies and before flattening; mapped requests must be the actual chosen query.
 * It must use the same authorized catalog snapshot as launchCut, and never open bytes with this.
 */
internal fun describeLocalExSelection(
    catalog:GameCatalog,key:String,cutName:String,chosenKey:String,cut:DecodedUnityCut,
    capability:LocalExPreviewCapability?=null,
    resolvedRows:(List<String>)->List<LocalExResolvedAddressRow>
):LocalExSelectionPreview {
    if(capability==null)return LocalExSelectionPreview.Declined(LocalExSelectionIssue.CAPABILITY_OFF)
    val stale=LocalExSelectionIssue.CATALOG_STALE
    val mismatch=LocalExSelectionIssue.TIMELINE_OWNER_MISMATCH
    return try{
        needLocal(capability.currentAuthorizedCatalog()===catalog,stale)
        needLocal(catalog.version.isNotBlank() && localActorId.matches(key) && localActorId.matches(chosenKey) &&
            localPart.matches(cutName) && cutName!="." && cutName!=".." &&
            logicalUnityAddress(cut.address) && cut.address.endsWith(".playable",true) && cut.playableId!=0L,invalid)
        val origin=catalog.region.name+"/"+catalog.version
        needLocal(cut.origin==origin && cut.address.substringAfterLast('/').equals(cutName+".playable",true),mismatch)
        val recipient=chosenKey.takeUnless{it.equals(key,true)}
        val roles=buildList {
            add(LocalExSelectionRole.ORIGINAL_ACTOR to "/$key/$key.prefab")
            add(LocalExSelectionRole.TIMELINE to cut.address)
            if(recipient!=null)add(LocalExSelectionRole.RECIPIENT_ACTOR to "/$recipient/$recipient.prefab")
        }
        val requests=roles.map{it.second}
        val observed=resolvedRows(Collections.unmodifiableList(ArrayList(requests)))
        needLocal(capability.currentAuthorizedCatalog()===catalog,stale)
        needLocal(observed.size==requests.size && observed.map{it.requestedAddress}==requests &&
            observed.all {it.ownerFirstNames.size in 1..MAX_SELECTION_ROWS},noRows)
        val rows=observed.map {it.copy(ownerFirstNames=it.ownerFirstNames.toList())}
        val groups=rows.map{it.ownerFirstNames}
        needLocal(groups.all{names->
            names.size in 1..MAX_SELECTION_ROWS && names.all {n->localPart.matches(n) && n.endsWith(".bundle",true)} &&
                names.map(::fileKey).toSet().size==names.size
        },noRows)
        val legacy=unityCutBundlePlan(groups)
        needLocal(legacy.ordered.size in 1..MAX_SELECTION_ROWS &&
            legacy.ordered.map(::fileKey).toSet().size==legacy.ordered.size,noRows)
        needLocal(cut.addressBundle==legacy.owners.timeline && cut.playableBundle in legacy.timelineDependencies,mismatch)
        val selectedNames=legacy.ordered.mapTo(hashSetOf(),::fileKey)
        val found=linkedMapOf<String,GameBundle>()
        for(f in catalog.bundles){
            if(fileKey(f.name) !in selectedNames)continue
            needLocal(f.region==catalog.region && f.available && f.size>0 && relativeLocalPath(f.path) &&
                found.put(fileKey(f.name),f)==null,noFiles)
        }
        fun local(name:String):LocalExBundleFact{
            val f=found[fileKey(name)] ?: throw DeclineLocalEx(noFiles)
            needLocal(f.name==name,noFiles)
            return LocalExBundleFact(f.path,f.size)
        }
        val mapped=roles.zip(rows).map{(expected,row)->
            val files=row.ownerFirstNames.map(::local)
            row.exactAddress?.let {address->
                needLocal((address.startsWith("assets/") || address.startsWith("Assets/")) && relativeLocalPath(address) &&
                    (if(expected.first==LocalExSelectionRole.TIMELINE)address==cut.address
                     else address.endsWith(row.requestedAddress,true)),noRows)
            }
            LocalExRoleGroup(expected.first,row.requestedAddress,files.first(),files,row.exactAddress)
        }
        val ordered=legacy.ordered.map(::local)
        val size=summarizeLocalExBundleFootprint(ordered)
        val missing=linkedSetOf(LocalExProofGap.EXACT_ADDRESSABLE_LOCATION_UNPROVEN,
            LocalExProofGap.ORIGINAL_AUTHORED_PREFAB_ROOT_UNPROVEN,LocalExProofGap.TIMELINE_PHYSICAL_CAB_UNPROVEN,
            LocalExProofGap.LOADER_SAME_BUFFER_DIGESTS_UNPROVEN,LocalExProofGap.LIVE_NATIVE_GRAPH_UNPROVEN)
        if(recipient!=null)missing.add(LocalExProofGap.INDEPENDENT_RECIPIENT_PREFAB_ROOT_UNPROVEN)
        if(mapped.all {it.exactAddress!=null})missing.remove(LocalExProofGap.EXACT_ADDRESSABLE_LOCATION_UNPROVEN)
        needLocal(capability.currentAuthorizedCatalog()===catalog,stale)
        LocalExSelectionPreview.Described(LocalExSelectionDescription(catalog,key,recipient,
            LocalExTimelineFact(cut.address,local(cut.addressBundle),local(cut.playableBundle),cut.playableId),
            mapped,ordered,size,missing))
    }catch(e:DeclineLocalEx){LocalExSelectionPreview.Declined(e.issue)}
     catch(e:CancellationException){throw e}
     catch(e:InterruptedException){Thread.currentThread().interrupt();throw e}
     catch(_:Exception){LocalExSelectionPreview.Declined(noRows)}
}
