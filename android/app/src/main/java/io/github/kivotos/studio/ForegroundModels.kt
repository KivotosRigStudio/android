package io.github.kivotos.studio

import android.app.Application
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku

// A superseded scan is still the handoff for the next resume or manual load.
// Enter before dispatch and keep only the predecessor join alive, never scan I/O.
internal fun CoroutineScope.launchForegroundScan(prior:Job?,scan:suspend CoroutineScope.()->Unit):Job =
    launch(start=CoroutineStart.UNDISPATCHED) {
        if(prior!=null)withContext(NonCancellable){prior.join()}
        ensureActive()
        scan()
    }

/** UI-owned one-shot foreground job. Never asks for a grant, launches a game,
 * starts Shizuku, starts a recurring check, or publishes catalog data from a former lease. */
internal class ForegroundModels(
    app:Application,private val scope:CoroutineScope,private val files:GameFiles,
    private val web:StudioWeb,private val snapshot:()->GameCatalog?,private val busy:()->Boolean,
    private val publish:(GameScan,Set<GameRegion>)->Unit,
    private val lost:()->Unit
) {
    private val preferences=app.getSharedPreferences("local-connection",0)
    private val cache=LocalRefreshCache(app.cacheDir)
    private val baselines=mutableMapOf<GameRegion,LocalRefreshBaseline>()
    private val cacheWrites=PendingIndexWrites()
    private val fence=LocalUpdateFence(preferences.getBoolean("scan-when-opened",true))
    var enabled by mutableStateOf(fence.enabled)
        private set
    var checking by mutableStateOf(false)
        private set
    var notices by mutableStateOf<Map<GameRegion,LocalUpdateNotice>>(emptyMap())
        private set
    var lastNotice by mutableStateOf<String?>(null)
        private set
    internal var checkCount by mutableIntStateOf(0)
        private set
    internal var authorizedChecks by mutableIntStateOf(0)
        private set
    private var pending=false
    private var job:Job?=null
    private var owner:Any?=null

    fun resume(token:Any){
        owner=token
        fence.resume()
        pending=true
        launchIfReady()
    }
    fun pause(token:Any){
        if(owner!==token)return
        owner=null
        fence.pause()
        cancel()
    }
    fun toggle(value:Boolean){
        if(value==enabled)return
        enabled=value
        preferences.edit().putBoolean("scan-when-opened",value).apply()
        fence.enable(value)
        cancel()
        lastNotice=null
        if(value){pending=true;launchIfReady()}
    }
    fun disconnect(){
        fence.disconnect()
        cancel()
        baselines.clear();cacheWrites.clear()
        notices=emptyMap()
        lastNotice=null
    }
    fun onManualConnect(){
        fence.manualConnect()
        pending=enabled
    }
    /** A manual command always wins. Joining the old job prevents two readers
     * from replacing the same binder while the UI is selecting an actor. */
    fun yieldToUser():Job? {
        val restart=pending || checking
        cancel()
        pending=restart && fence.permitted
        return job
    }
    fun afterWork(){if(pending)launchIfReady()}
    fun close(){disconnect();owner=null}
    private fun cancel(){
        fence.invalidate()
        job?.cancel()
        checking=false
        pending=false
    }
    private fun launchIfReady(){
        if(!pending || busy() || !fence.permitted)return
        val tick=fence.claim() ?: return
        val active=snapshot()
        val prior=job
        val existing=baselines.toMap()
        val previous=notices
        val starting=files.connected
        prior?.cancel()
        pending=false
        checking=true
        checkCount++
        fun valid()=fence.accepts(tick) && !busy() && active===snapshot()
        job=scope.launchForegroundScan(prior) {
            try{

                // Let the screen paint first; this is a single foreground pass,
                // not an unbounded wait for either a service or permission.
                yield()
                if(!valid())return@launchForegroundScan
                val lease=withContext(Dispatchers.IO){
                    // Observe late delivery of an already-running service just for this pass.
                    // Read authorization still comes exclusively from GameFiles.
                    val ready=waitForForegroundBinder(
                        ping=Shizuku::pingBinder,
                        listen={arrived->
                            val listener=Shizuku.OnBinderReceivedListener {arrived()}
                            val remove:()->Unit={Shizuku.removeBinderReceivedListener(listener)}
                            Shizuku.addBinderReceivedListenerSticky(listener)
                            remove
                        },
                    )
                    ensureActive()
                    if(!ready || !files.connectIfAuthorized())null else files.authorizedAssetLease()
                }
                if(!valid())return@launchForegroundScan
                if(lease==null || !lease.isCurrent()){
                    if(starting || active!=null)lost()
                    baselines.clear();cacheWrites.clear()
                    notices=emptyMap()
                    lastNotice="未连接已授权的 Shizuku，已跳过检查"
                    return@launchForegroundScan
                }
                authorizedChecks++
                val data=runInterruptible(Dispatchers.IO) {
                    // Restrict the scan to the two supported packages. A rejected
                    // or changing region is never a source for the other one.
                    val installed=files.installedGames().keys
                    val (result,reports)=scan(lease,installed,existing,previous,active)
                    val selected=chooseRefreshRegion(active?.region,result.filterValues {it.freshBaseline()!=null}.keys)
                    if(selected!=null)result[selected]?.freshBaseline()?.catalog?.let {web.deviceRoster(it)}
                    Triple(installed,result,reports)
                }
                if(!valid())return@launchForegroundScan
                if(!lease.isCurrent()){
                    lost()
                    baselines.clear();cacheWrites.clear()
                    notices=emptyMap()
                    lastNotice=LocalRefreshReason.SOURCE_CHANGED.label
                    return@launchForegroundScan
                }
                val (installed,result,reports)=data
                if(result.keys!=installed)return@launchForegroundScan
                val selected=chooseRefreshRegion(active?.region,
                    result.filterValues {it.freshBaseline()!=null}.keys)
                val selectedResult=result[selected]
                val selectedBase=selectedResult?.freshBaseline()
                val fresh=selectedBase?.catalog
                val current=when{
                    fresh!=null->fresh
                    active!=null && active.region in installed->active
                    else->null
                }
                val noticesForScan=reports.values.mapNotNull {it.note?.let {note->it.region.label+" · "+note}}
                lastNotice=when {
                    installed.isEmpty()->"未检测到日服或国服游戏。"
                    selected!=null && selected !in installed->"所选游戏当前未安装"
                    else->null
                }
                accept(GameScan(installed,current,noticesForScan),result,lease,tick,reports)
            }catch(e:CancellationException){throw e}
             catch(_:Exception){
                if(valid()){
                    if(!files.connected && (active!=null || starting))lost()
                    lastNotice="未能完成检查，请手动刷新"
                }
             }finally{
                if(fence.accepts(tick))checking=false
            }
        }
    }

    /** Called by the serialized Studio job after yieldToUser() has joined the old reader. */
    suspend fun refreshNow(requested:GameRegion?,keepPrevious:Boolean):GameScan {
        val active=snapshot()
        val old=baselines.toMap()
        val prior=notices
        val lease=withContext(Dispatchers.IO){requireNotNull(files.authorizedAssetLease()){"请先授权 Shizuku"}}
        val (installed,result,reports)=runInterruptible(Dispatchers.IO) {
            val installed=files.installedGames()
            val (result,reports)=scan(lease,installed.keys,old,prior,active,true,requested)
            result.values.firstNotNullOfOrNull {it.freshBaseline()}?.catalog?.let {web.deviceRoster(it)}
            Triple(installed,result,reports)
        }
        currentCoroutineContext().ensureActive()
        check(lease.isCurrent() && active===snapshot()){"本机资源连接已变化，请重新刷新"}
        val catalog=result.values.firstNotNullOfOrNull {it.freshBaseline()}?.catalog
        val raw=GameScan(installed.keys,catalog,reports.values.mapNotNull {it.note?.let {note->it.region.label+" · "+note}})
        val next=if(keepPrevious)raw.afterServerChoice(active,requested,installed) else raw
        lastNotice=null
        accept(next,result,lease,null,(prior+reports).filterKeys {it in installed})
        return raw
    }

    private fun scan(lease:LocalAssetLease,installed:Set<GameRegion>,existing:Map<GameRegion,LocalRefreshBaseline>,
                     previous:Map<GameRegion,LocalUpdateNotice>,active:GameCatalog?,manual:Boolean=false,
                     requested:GameRegion?=null):Pair<Map<GameRegion,LocalRefreshResult>,Map<GameRegion,LocalUpdateNotice>> {
        val old=mutableMapOf<GameRegion,LocalRefreshBaseline?>()
        val result=scanLocalRegions(lease,installed,manual,requested){region->
            (existing[region] ?: cache.read(region)).also {old[region]=it}
        }
        val reports=result.mapValues {(region,value)->
            value.notice(region,active?.takeIf {it.region==region} ?: old[region]?.catalog,previous[region]?.recent.orEmpty())
        }
        return result to reports
    }

    private suspend fun accept(next:GameScan,result:Map<GameRegion,LocalRefreshResult>,lease:LocalAssetLease,
                               tick:Long?,reports:Map<GameRegion,LocalUpdateNotice>){
        publish(next,result.replacedRegions())
        notices=reports
        val installed=next.installed
        baselines.keys.retainAll(installed)
        val verified=linkedSetOf<GameRegion>()
        for((region,value) in result){
            val b=value.freshBaseline() ?: continue
            verified+=region
            val prior=baselines.put(region,b)
            if(value is LocalRefreshResult.Updated ||
                (b.partials.isNotEmpty() && prior?.cursor!=b.cursor))cacheWrites.mark(region)
        }
        // Capture immutable work for the current lease. A manual actor
        // choice may cancel this I/O after we publish; an unchanged
        // check must still retry the unacknowledged region next time.
        val due=cacheWrites.plan(installed,verified)
        if(due.isNotEmpty()){
            val stored=runInterruptible(Dispatchers.IO){
                val written=linkedSetOf<GameRegion>()
                for(region in due){
                    if(Thread.currentThread().isInterrupted || !lease.isCurrent())break
                    val b=result[region]?.freshBaseline() ?: continue
                    if(cache.write(b))written+=region
                }
                written
            }
            if((tick==null || fence.accepts(tick)) && lease.isCurrent())cacheWrites.stored(stored)
        }
    }
}
