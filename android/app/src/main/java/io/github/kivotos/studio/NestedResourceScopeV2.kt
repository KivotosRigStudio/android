package io.github.kivotos.studio

/**
 * Revocable host identity only, not permission, catalog proof, or load ownership.
 * Created per ResourceModel. All state changes are O(1) and local; no Binder,
 * disk, user callbacks, or cleanup under this monitor. I must be a small immutable
 * value (the Android caller uses LocalInstallation).
 * A retained Scope/Generation cannot publish itself after its owner has moved on.
 */
internal class NestedResourceScopeV2<S:Any,R:Any,I:Any,D:Any> {
    internal class Transition internal constructor(internal val number:Long)
    internal class Scan<S:Any> internal constructor(internal val transition:Transition,internal val snapshot:S)
    internal class Choice<S:Any> internal constructor(internal val scan:Scan<S>)
    internal class Generation<S:Any,R:Any,I:Any,D:Any> internal constructor(
        private val owner:NestedResourceScopeV2<S,R,I,D>,
        internal val choice:Choice<S>,internal val reader:R,
        internal val installation:I,internal val selection:D,
    ) {
        /** Fresh physical authorization/install checks still belong to the scoped reader/transport. */
        fun isCurrent(scan:S,reader:R,installation:I,selection:D):Boolean =
            owner.checkCurrent(this,scan,reader,installation,selection)
    }

    private var number=0L
    private var pendingScan:Transition?=null
    private var scan:Scan<S>?=null
    private var pendingChoice:Choice<S>?=null
    private var selected:Generation<S,R,I,D>?=null
    private var stopped=false

    /** Real host transition: revoke before async scan/accepted region switch, not UI rendering. */
    @Synchronized fun beginTransition():Transition {
        check(!stopped)
        clear()
        val next=Transition(Math.incrementExact(number))
        number=next.number
        pendingScan=next
        return next
    }

    /** Old scan callbacks cannot reauthorize a retained catalog, even after CN -> JP -> CN. */
    @Synchronized fun publishScan(expected:Transition,snapshot:S):Scan<S>? {
        if(stopped || pendingScan!==expected)return null
        pendingScan=null
        return Scan(expected,snapshot).also {scan=it}
    }

    @Synchronized fun currentScan(snapshot:S):Scan<S>? =
        scan?.takeIf {it.snapshot===snapshot && !stopped}

    /** Explicit candidate selection. Preparing or cancelling it leaves the old good selection current. */
    @Synchronized fun beginChoice(expected:Scan<S>):Choice<S>? {
        if(stopped || scan!==expected)return null
        return Choice(expected).also {pendingChoice=it}
    }

    @Synchronized fun cancelChoice(expected:Choice<S>):Boolean {
        if(pendingChoice!==expected)return false
        pendingChoice=null
        return true
    }

    /** Only the host's accepted explicit selection may publish, never a stale I/O callback. */
    @Synchronized fun publishSelection(expected:Choice<S>,reader:R,installation:I,selection:D):Generation<S,R,I,D>? {
        if(stopped || pendingChoice!==expected || scan!==expected.scan)return null
        pendingChoice=null
        return Generation(this,expected,reader,installation,selection).also {selected=it}
    }

    /** This is authorization revocation only. A retired native owner still owns its separate cleanup ticket. */
    @Synchronized fun revokeSelection(expected:Generation<S,R,I,D>):Boolean {
        if(selected!==expected)return false
        selected=null
        return true
    }

    @Synchronized private fun checkCurrent(expected:Generation<S,R,I,D>,actualScan:S,
                                          reader:R,installation:I,selection:D):Boolean =
        !stopped && selected===expected && scan===expected.choice.scan &&
            expected.choice.scan.snapshot===actualScan && expected.reader===reader &&
            expected.installation==installation && expected.selection===selection

    /** Loss/revocation leaves no resumable scope. Renew with a fresh authoritative transition. */
    @Synchronized fun invalidate()=clear()

    @Synchronized fun close() {
        stopped=true
        clear()
    }

    private fun clear() {
        pendingScan=null;scan=null;pendingChoice=null;selected=null
    }
}
