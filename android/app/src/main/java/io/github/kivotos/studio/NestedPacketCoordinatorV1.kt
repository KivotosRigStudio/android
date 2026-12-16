package io.github.kivotos.studio

import java.util.concurrent.atomic.AtomicReference

/** Load/close only. A cursor alone cannot be installed or authorize native playback. */
internal class NestedPacketCursorV1(
    private val innerKey:String, private val outerKey:String, val duration:Double,
    draft:ByteArray, inner:ByteArray, outer:ByteArray
) {
    private var metadata:ByteArray?=draft
    private var first:ByteArray?=inner
    private var second:ByteArray?=outer
    private var phase=0
    init {
        require(innerKey.isNotEmpty() && outerKey.isNotEmpty() && innerKey!=outerKey)
        require(inner!==outer && draft!==inner && draft!==outer && draft.isNotEmpty())
        require(inner.isNotEmpty() && outer.isNotEmpty() && duration.isFinite() && duration>0.0)
    }
    fun claim():ByteArray? {
        if(phase!=0)return null
        phase=1
        return metadata.also {metadata=null}
    }
    fun take(key:String?):ByteArray?=when {
        phase==1 && key==innerKey -> first.also {first=null;phase=2}
        phase==2 && key==outerKey -> second.also {second=null;phase=3}
        else -> null
    }
    val transferred get()=phase==3
    fun discard(){phase=4;metadata=null;first=null;second=null}
}

/**
 * Only the still-missing authorized local loader may issue this capture when it
 * creates the exact proof sublease. Move both fresh arrays in at that boundary.
 * No DTO bytes, arbitrary JNI key, or synthetic authority can mint a publication.
 * The independent parent remains alive after the producer retires its child.
 */
internal class NestedOwnedCaptureV1<C:Any>(
    val expected:UnityNestedTransportV1.Prepared<C>,
    private val child:FullCutCatalogLeaseV1, inner:ByteArray, outer:ByteArray,
    val closeOwned:()->Unit
) {
    private val bytes=AtomicReference<Triple<ByteArray,ByteArray,FullCutOwnedPairV1>?>(
        Triple(inner,outer,FullCutOwnedPairV1(child,inner,outer)))

    internal fun proveOnce():NestedPacketCursorV1? {
        val (inner,outer,pair)=bytes.getAndSet(null) ?: return null
        val token=expected.wire.sessionToken
        if(child.sessionToken!=token || inner===outer || child.bindings.orderedRoots.size !in 2..8 ||
            inner.size !in 32..4_194_304 || outer.size !in 32..4_194_304)return null
        val producer=VerifiedNestedExposureDtoProducer(FullCutProducerCapabilityV1 {asked->
            child.takeIf {asked==token}
        })
        val dto=producer.produce(token) {locked->pair.takeIf {locked===child}} ?: return null
        if(dto.sessionToken!=token || dto.nativeIdentityVerified || dto.bundles!=child.stamps)return null
        val packet=NestedExposureWireEncoderV1.encode(dto)
        return NestedPacketCursorV1(dto.bundles[0].logicalKey,dto.bundles[1].logicalKey,
            Double.fromBits(dto.clock.duration.toULong(16).toLong()),packet,inner,outer)
    }
}

/** One posted command; dispatch is intentionally absent until the native graph is authenticated. */
internal class NestedSeekV1<C:Any>(val owner:UnityNestedTransportV1.Owner<C>,val millis:Int)

/** All cursor/command mutations are serialized by the coordinator; no I/O here. */
internal class NestedPacketSlotV1<C:Any>(
    val owner:UnityNestedTransportV1.Owner<C>, private val cursor:NestedPacketCursorV1
) {
    private var pending:NestedSeekV1<C>?=null
    private var closed=false
    fun matches(version:Int,token:String?)=!closed && !owner.handle.isRetired && owner.wire.matches(version,token)
    fun claim(version:Int,token:String?)=if(matches(version,token))cursor.claim() else null
    fun take(version:Int,token:String?,key:String?)=if(matches(version,token))cursor.take(key) else null
    fun postSeek(captured:UnityNestedTransportV1.Owner<C>,millis:Int):NestedSeekV1<C>? {
        if(closed || owner!==captured || owner.handle.isRetired || !cursor.transferred ||
            millis<0 || millis/1000.0>=cursor.duration)return null
        return NestedSeekV1(owner,millis).also {pending=it}
    }
    fun consumeSeek(command:NestedSeekV1<C>):Boolean {
        if(closed || owner.handle.isRetired || owner!==command.owner || pending!==command)return false
        pending=null
        return true
    }
    fun discard(){closed=true;pending=null;cursor.discard()}
}

/**
 * One coordinator per retained host, never per JNI invocation. The host supplies
 * a fresh Scan on every actual scope replacement and invalidates it on loss.
 * A replaced publication's retired handle belongs only to the old owner; call
 * releaseRetired outside this lock, after its native teardown. No global Session.
 */
internal class NestedPacketCoordinatorV1<C:Any> {
    private val transport=UnityNestedTransportV1<C>()
    private var pending:UnityNestedTransportV1.Prepared<C>?=null
    private var active:NestedPacketSlotV1<C>?=null

    @Synchronized fun replaceScan(scope:C):NestedLaunchLease.ScanReplacement<C> {
        val result=transport.replaceScan(scope)
        pending=null
        active?.discard();active=null
        return result
    }
    @Synchronized fun invalidateScan(scan:NestedLaunchLease.Scan<C>):NestedLaunchLease.Invalidated<C>? {
        val result=transport.invalidateScan(scan) ?: return null
        pending=null
        active?.discard();active=null
        return result
    }
    @Synchronized fun prepare(epoch:NestedLaunchLease.Scan<C>,scope:C):UnityNestedTransportV1.Prepared<C>? {
        val request=transport.prepare(epoch,scope) ?: return null
        pending=request
        return request
    }
    @Synchronized fun cancelPrepare(request:UnityNestedTransportV1.Prepared<C>):Boolean {
        if(pending===request)pending=null
        return transport.cancelPrepare(request)
    }

    // Null/throw: source owner still owns cleanup. Success: the new handle owns
    // it. The producer's strict byte verification can run outside the state lock.
    fun publish(capture:NestedOwnedCaptureV1<C>):UnityNestedTransportV1.Published<C>? {
        val request=capture.expected
        synchronized(this){
            if(pending!==request)return null
            pending=null // one in-flight proof per request, never cancel a winner on duplicate claim
        }
        try {
            val cursor=capture.proveOnce() ?: return null
            synchronized(this){
                val next=transport.publishTransport(request,request.ticket.scan.catalog,capture.closeOwned)
                if(next==null){cursor.discard();return null}
                active?.discard()
                active=NestedPacketSlotV1(next.owner,cursor)
                return next
            }
        }finally {cancelPrepare(request)}
    }

    private fun live(version:Int,token:String?):NestedPacketSlotV1<C>? {
        val slot=active ?: return null
        val owner=slot.owner
        return slot.takeIf {it.matches(version,token) &&
            transport.accepts(owner,owner.handle.request.scan.catalog,version,token)}
    }
    @Synchronized fun isCurrentV1(version:Int,token:String?)=live(version,token)!=null
    @Synchronized fun claimDraftV1(version:Int,token:String?):ByteArray? {
        val slot=live(version,token) ?: return null
        return slot.claim(version,token)?.takeIf {live(version,token)===slot}
    }
    @Synchronized fun takeBundleV1(version:Int,token:String?,key:String?):ByteArray? {
        val slot=live(version,token) ?: return null
        return slot.take(version,token,key)?.takeIf {live(version,token)===slot}
    }

    // Never send the old player's unscoped Seek(ms). Recheck this exact ticket at
    // dequeue, then check token, command and graph again at the native sink.
    @Synchronized fun postSeek(owner:UnityNestedTransportV1.Owner<C>,millis:Int)=
        live(owner.wire.protocolVersion,owner.wire.sessionToken)?.postSeek(owner,millis)
    @Synchronized fun consumeSeek(command:NestedSeekV1<C>):Boolean {
        val w=command.owner.wire
        return live(w.protocolVersion,w.sessionToken)?.consumeSeek(command)==true
    }

    fun finishV1(version:Int,token:String?):Boolean {
        val retired=synchronized(this) {
            val current=live(version,token) ?: return false
            val handle=transport.finish(version,token) ?: return false
            current.discard();active=null
            handle
        }
        return retired.releaseRetired()
    }
}
