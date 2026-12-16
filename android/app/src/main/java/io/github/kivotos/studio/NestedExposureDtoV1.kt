package io.github.kivotos.studio

import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** Archive evidence only. The product has no default capability or caller. */
internal enum class NestedBundleRoleV1 { INNER, OUTER }
internal enum class NestedTrackKindV1 { ControlTrack, AnimationTrack, MarkerTrack }
internal data class NestedBundleStampV1(val role:NestedBundleRoleV1,val logicalKey:String,val size:Int,val sha256:String)
internal data class NestedObjectV1(val role:NestedBundleRoleV1,val cab:String,val pathId:Long,val classId:Int) {
    // JSON/FFI adapters must carry this signed decimal, never a JS Number.
    val pathIdDecimal get()=pathId.toString()
}
internal data class NestedAddressKeyV1(val role:NestedBundleRoleV1,val address:String,val classId:Int)
internal data class NestedAddressV1(val declaring:NestedAddressKeyV1,val target:NestedObjectV1)
internal data class NestedRootV1(val ref:NestedObjectV1,val kind:NestedTrackKindV1)
internal data class NestedBindingsV1(val donor:NestedAddressV1,val outerTimeline:NestedAddressV1,
    val nestedPrefab:NestedAddressV1,val innerTimeline:NestedAddressV1,val stageDirector:NestedObjectV1,
    val childDirector:NestedObjectV1,val orderedRoots:List<NestedRootV1>,val separateMarker:NestedObjectV1,
    val selectedTrack:NestedObjectV1,val selectedControl:NestedObjectV1,val stageMount:NestedObjectV1,val propertyKey:String)
internal data class NestedClockBitsV1(val start:String,val duration:String,val clipIn:String,val speed:String)
internal data class NestedRawPointerV1(val fileId:Int,val pathId:Long,val classId:Int)

/** Only the local authorized catalog/selection owner can supply an active lease.
 * The host source proof does not install a production provider. */
internal fun interface FullCutProducerCapabilityV1 {
    fun claimAuthorizedCatalog(sessionToken:String):FullCutCatalogLeaseV1?
}
internal class FullCutCatalogLeaseV1(
    val sessionToken:String, stamps:List<NestedBundleStampV1>, addresses:Set<NestedAddressKeyV1>,
    bindings:NestedBindingsV1, private val stillCurrent:()->Boolean
) {
    val stamps:List<NestedBundleStampV1> = Collections.unmodifiableList(ArrayList(stamps))
    val addresses:Set<NestedAddressKeyV1> = Collections.unmodifiableSet(LinkedHashSet(addresses))
    val bindings=bindings.copy(orderedRoots=Collections.unmodifiableList(ArrayList(bindings.orderedRoots)))
    private val phase=AtomicInteger(0)
    internal fun enter(token:String)=token==sessionToken && stillCurrent() && phase.compareAndSet(0,1)
    internal fun active()=phase.get()==1 && stillCurrent()
    internal fun seal()=active() && phase.compareAndSet(1,2) && stillCurrent()
    internal fun retire(){phase.set(3)}
}

/** Adopt the same arrays exclusively owned by the existing loader for this lease.
 * No copy is made; the owner must not mutate them during the synchronous borrow.
 * Only one borrow is permitted; neither array is returned or retained in a DTO. */
internal class FullCutOwnedPairV1(private val ownerLease:FullCutCatalogLeaseV1,
    private val inner:ByteArray,private val outer:ByteArray) {
    private val phase=AtomicInteger(0)
    internal fun <T> borrowOnce(expectedLease:FullCutCatalogLeaseV1,use:(ByteArray,ByteArray)->T):T? =
        if(expectedLease===ownerLease && ownerLease.active() && inner!==outer && phase.compareAndSet(0,1))
            try{use(inner,outer)}finally{phase.set(2)} else null
}
internal class NestedExposureDtoV1 internal constructor(
    val sessionToken:String, stamps:List<NestedBundleStampV1>, bindings:NestedBindingsV1,
    val clock:NestedClockBitsV1, val mountPointer:NestedRawPointerV1
) {
    val protocolVersion get()=1
    val nativeIdentityVerified get()=false
    val defaultPointer get()=NestedRawPointerV1(0,0,0)
    val bundles:List<NestedBundleStampV1> = Collections.unmodifiableList(ArrayList(stamps))
    val bindings=bindings.copy(orderedRoots=Collections.unmodifiableList(ArrayList(bindings.orderedRoots)))
}

/** No default capability, no playback fallback and no filesystem or JNI API. */
internal class VerifiedNestedExposureDtoProducer(private val capability:FullCutProducerCapabilityV1?=null) {
    private val tokenPattern=Regex("[a-f0-9]{32}")
    fun produce(sessionToken:String,acquireOwnedPair:(FullCutCatalogLeaseV1)->FullCutOwnedPairV1?):NestedExposureDtoV1? {
        if(!tokenPattern.matches(sessionToken) || capability==null)return null
        return try{
            val lease=capability.claimAuthorizedCatalog(sessionToken) ?: return null
            if(!lease.enter(sessionToken))return null
            try {
                if(!lease.active() || !validateNestedCatalogV1(lease))return null
                acquireOwnedPair(lease)?.borrowOnce(lease) {inner,outer->
                    if(!lease.active())null
                    else verifyNestedExposureV1(lease,inner,outer)?.takeIf {lease.seal()}
                }
            }finally{lease.retire()}
        }catch(_:InterruptedException){
            Thread.currentThread().interrupt()
            null
        }catch(_:Exception){null}
    }
}
