package io.github.kivotos.studio

import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Opaque transport correlation only: not proof of bytes, availability or native ownership. */
internal class UnityNestedWireV1 private constructor(val sessionToken:String) {
    val protocolVersion get()=PROTOCOL_VERSION
    fun matches(version:Int,token:String?)=version==PROTOCOL_VERSION && sessionToken==token

    /** C11's AAR has no matching nested entry or consumption acknowledgement. */
    fun rejectWithoutNativeConsumer():Nothing =
        error("当前播放器未验证本机嵌套 EX v$protocolVersion，未启动演出")

    companion object {
        const val PROTOCOL_VERSION=1
        // One producer per app process. Refuse wraparound; never recycle a wire token.
        private val processTag=UUID.randomUUID().toString().replace("-","").take(20)
        private val serial=AtomicLong(0)
        fun issue():UnityNestedWireV1 {
            val next=serial.updateAndGet {
                check(it<0xffff_ffff_ffffL){"嵌套演出令牌已用尽"}
                it+1
            }
            return UnityNestedWireV1(processTag+next.toString(16).padStart(12,'0'))
        }
    }
}

/**
 * A nested-only transport owner. C11 does not instantiate this from its bridge.
 * A later native adapter must settle exact bytes/graph admission independently
 * before using publishTransport; this class does not grant access to renderers.
 *
 * This lock orders the private v1 token and lease together. No call made here can
 * touch UnityBundleBridge.Session, global progress, or unversioned finished().
 */
internal class UnityNestedTransportV1<C:Any> {
    internal class Prepared<C:Any> internal constructor(
        val wire:UnityNestedWireV1,
        internal val ticket:NestedLaunchLease.Request<C>,
    )
    internal class Owner<C:Any> internal constructor(
        val wire:UnityNestedWireV1,
        val handle:NestedLaunchLease.Handle<C>,
    )
    internal data class Published<C:Any>(
        val owner:Owner<C>,val retired:NestedLaunchLease.Handle<C>?,
    )

    private val leases=NestedLaunchLease<C>()
    private var preparing:Prepared<C>?=null
    private var owner:Owner<C>?=null

    @Synchronized fun replaceScan(catalog:C):NestedLaunchLease.ScanReplacement<C> {
        val change=leases.beginScanReplacement(catalog)
        preparing=null
        owner=null
        return change
    }

    @Synchronized fun invalidateScan(scan:NestedLaunchLease.Scan<C>):NestedLaunchLease.Invalidated<C>? {
        val retired=leases.invalidateScan(scan) ?: return null
        preparing=null
        owner=null
        return retired
    }

    @Synchronized fun prepare(scan:NestedLaunchLease.Scan<C>,catalog:C):Prepared<C>? {
        val wire=UnityNestedWireV1.issue()
        val ticket=leases.beginRequest(scan,catalog) ?: return null
        return Prepared(wire,ticket).also {preparing=it}
    }

    @Synchronized fun cancelPrepare(expected:Prepared<C>):Boolean {
        if(preparing!==expected || !leases.cancelPending(expected.ticket))return false
        preparing=null
        return true
    }

    /** Transfers only local resource ownership; neither current metadata nor this token is an engine grant. */
    @Synchronized fun publishTransport(
        expected:Prepared<C>,catalog:C,closeOwned:()->Unit,
    ):Published<C>? {
        if(preparing!==expected)return null
        val opened=leases.open(expected.ticket,catalog,closeOwned) ?: return null
        val replacement=Owner(expected.wire,opened.handle)
        owner=replacement
        preparing=null
        return Published(replacement,opened.retired)
    }

    /** Before and after async native work the callback still needs the exact owner and catalog. */
    @Synchronized fun accepts(expected:Owner<C>,catalog:C,version:Int,token:String?):Boolean =
        owner===expected && expected.wire.matches(version,token) && leases.isCurrent(expected.handle,catalog)

    /**
     * A native callback uses its captured token, not a lookup of the current token.
     * Only the exact retired handle may be scheduled for idempotent local cleanup.
     * This result never authorizes calling the legacy global finished().
     */
    @Synchronized fun finish(version:Int,token:String?):NestedLaunchLease.Handle<C>? {
        val current=owner ?: return null
        if(!current.wire.matches(version,token))return null
        val retired=leases.finish(current.handle) ?: return null
        owner=null
        return retired
    }
}
