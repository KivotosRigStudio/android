package io.github.kivotos.studio

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Nested-only launch ownership. Tokens compare by instance, never catalog contents, names
 * or clip time. An active handle is not displaced by preparing, cancelling or rejecting
 * another request. No method here reads assets, calls bridge callbacks, or closes resources
 * while the state lock is held. All comparisons are local to this one owner.
 */
internal class NestedLaunchLease<C:Any> {
    internal class Scan<C:Any> internal constructor(internal val catalog:C)
    internal class Request<C:Any> internal constructor(internal val scan:Scan<C>)

    internal class Handle<C:Any> internal constructor(
        internal val request:Request<C>,
        private val retired:AtomicBoolean,
        private val closeOwned:()->Unit,
    ) {
        private val closeStarted=AtomicBoolean(false)
        val isRetired get()=retired.get()

        /**
         * Release only this handle's captured resources, outside the lease lock.
         * Safe for the old owner even when finish() now rejects it as stale.
         * Never consult the new current handle or call an unscoped bridge "finished".
         * A failing close is reported once; it never retries against another owner.
         */
        fun releaseRetired():Boolean {
            if(!isRetired || !closeStarted.compareAndSet(false,true))return false
            closeOwned()
            return true
        }
    }

    internal data class ScanReplacement<C:Any>(val current:Scan<C>,val retired:Handle<C>?)
    internal data class Invalidated<C:Any>(val retired:Handle<C>?)
    internal data class Opened<C:Any>(val handle:Handle<C>,val retired:Handle<C>?)

    private class Published<C:Any>(val handle:Handle<C>,val retired:AtomicBoolean)
    private var scan:Scan<C>?=null
    private var pending:Request<C>?=null
    private var published:Published<C>?=null

    /** Invoke only on a real scan/lease replacement, even if the catalog object is reused. */
    @Synchronized fun beginScanReplacement(catalog:C):ScanReplacement<C> {
        val next=Scan(catalog)
        val previous=published
        scan=next
        pending=null
        published=null
        return ScanReplacement(next,retire(previous))
    }

    /** A late invalidation for the previous scope cannot revoke the replacement scope. */
    @Synchronized fun invalidateScan(expected:Scan<C>):Invalidated<C>? {
        if(scan!==expected)return null
        val previous=published
        scan=null
        pending=null
        published=null
        return Invalidated(retire(previous))
    }

    @Synchronized fun beginRequest(expected:Scan<C>,catalog:C):Request<C>? {
        if(scan!==expected || expected.catalog!==catalog)return null
        return Request(expected).also {pending=it}
    }

    @Synchronized fun acceptsPending(expected:Request<C>,catalog:C):Boolean =
        pending===expected && scan===expected.scan && expected.scan.catalog===catalog

    @Synchronized fun cancelPending(expected:Request<C>):Boolean {
        if(pending!==expected)return false
        pending=null
        return true
    }

    /** On success only, transfers responsibility for closeOwned to the new handle. */
    @Synchronized fun open(expected:Request<C>,catalog:C,closeOwned:()->Unit):Opened<C>? {
        if(pending!==expected || scan!==expected.scan || expected.scan.catalog!==catalog)return null
        val retired=AtomicBoolean(false)
        val next=Handle(expected,retired,closeOwned)
        val previous=published
        pending=null
        published=Published(next,retired)
        return Opened(next,retire(previous))
    }

    /** Snapshot for checks, not permission to perform a later unscoped state mutation. */
    @Synchronized fun isCurrent(expected:Handle<C>,catalog:C):Boolean =
        published?.handle===expected && scan===expected.request.scan && expected.request.scan.catalog===catalog

    /** Compare-and-close; a stale callback returns no current-session effect. */
    @Synchronized fun finish(expected:Handle<C>):Handle<C>? {
        val previous=published ?: return null
        if(previous.handle!==expected)return null
        published=null
        return retire(previous)
    }

    private fun retire(previous:Published<C>?):Handle<C>? {
        if(previous==null)return null
        previous.retired.set(true)
        return previous.handle
    }
}
