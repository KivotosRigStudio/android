package io.github.kivotos.studio

/** Foreground/generation fence. No timers, receivers or services survive the activity. */
internal class LocalUpdateFence(enabled:Boolean) {
    var enabled=enabled
        private set
    var visible=false
        private set
    private var suppressed=false
    private var generation=0L
    val permitted get()=enabled && visible && !suppressed
    fun resume(){visible=true;invalidate()}
    fun pause(){visible=false;invalidate()}
    fun enable(value:Boolean){enabled=value;suppressed=false;invalidate()}
    fun disconnect(){suppressed=true;invalidate()}
    fun manualConnect(){suppressed=false;invalidate()}
    fun invalidate(){generation++}
    fun claim():Long?=if(permitted)++generation else null
    fun accepts(ticket:Long)=permitted && ticket==generation
}

/** Never jump to another server when a selected one disappears or a read is deferred. */
internal fun chooseRefreshRegion(active:GameRegion?,ready:Set<GameRegion>):GameRegion? =
    active ?: GameRegion.entries.firstOrNull {it in ready}

internal data class LocalUpdateNotice(
    val region:GameRegion,val version:String?,val recent:Set<String> = emptySet(),
    val note:String?=null,val candidateCount:Int=0,val probedAgain:Boolean=false,
)

/** Publication and a cache write are distinct. An interrupted cache write
 * must remain due even when the next validated metadata is unchanged.
 * This is a main-thread set of region tokens, never a lease or file list. */
internal class PendingIndexWrites {
    private val pending=mutableSetOf<GameRegion>()
    fun mark(region:GameRegion) { pending+=region }
    fun plan(installed:Set<GameRegion>,verified:Set<GameRegion>):Set<GameRegion> {
        pending.retainAll(installed)
        return pending.intersect(verified)
    }
    fun stored(regions:Set<GameRegion>){pending.removeAll(regions)}
    fun clear(){pending.clear()}
}

// Both entry points use the previous regional evidence. A manual pass forces a
// fresh listing but still checks the old complete models and lease before publishing.
internal fun scanLocalRegions(
    lease:LocalAssetLease,installed:Set<GameRegion>,manual:Boolean=false,requested:GameRegion?=null,
    previous:(GameRegion)->LocalRefreshBaseline?,
):Map<GameRegion,LocalRefreshResult> = buildMap {
    for(region in GameRegion.entries){
        if(region !in installed || requested!=null && region!=requested)continue
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
        val result=refreshLocalCatalog(lease,region,previous(region),allowMissingIndex=manual,force=manual)
        put(region,result)
        if(!lease.isCurrent() || manual && result.freshBaseline()!=null)break
    }
}

internal fun LocalRefreshResult.freshBaseline()=when(this){
    is LocalRefreshResult.Updated->baseline
    is LocalRefreshResult.Unchanged->baseline
    is LocalRefreshResult.Deferred->null
}

internal fun Map<GameRegion,LocalRefreshResult>.replacedRegions():Set<GameRegion> =
    filterValues {(it as? LocalRefreshResult.Updated)?.replacedOrRemoved==true}.keys

internal fun LocalRefreshResult.notice(region:GameRegion,before:GameCatalog?,recent:Set<String>):LocalUpdateNotice {
    if(this is LocalRefreshResult.Deferred)return LocalUpdateNotice(region,null,note=reason.label)
    val index=requireNotNull(freshBaseline()).catalog
    val ready=index.locallyReadyModels
    val note=if(this is LocalRefreshResult.Unchanged && downloading)LocalRefreshReason.DOWNLOADING.label else null
    return LocalUpdateNotice(region,index.version,LocalRosterKeys.additions(ready,before?.locallyReadyModels,recent),
        note,ready.count(LocalRosterKeys::eligible),this is LocalRefreshResult.Unchanged)
}
