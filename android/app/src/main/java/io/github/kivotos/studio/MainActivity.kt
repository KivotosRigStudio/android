package io.github.kivotos.studio

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val STUDIO_UNITY_CLASS="io.github.kivotos.studio.StudioUnityActivity"
internal const val STUDIO_RETURN_LINK="io.github.kivotos.studio.RETURN_LINK"
private const val ordinaryExCameraNotice="EX 镜头片段，请在 EX 演出中播放"

// This exact CN73 camera take was selectable as a body action on both original and borrowed actors.
internal fun isKnownLocalArisCameraPick(driverKey:String,origin:String,clipId:String,external:Boolean):Boolean {
    if(external || driverKey!="aris_original" || origin!="CHINA/73")return false
    val prefix=driverKey+"_"
    val local=if(clipId.startsWith(prefix,true))clipId.substring(prefix.length) else clipId
    return local.equals("Exs_Cam",true)
}

internal class ExLink(uri: android.net.Uri) {
    val donor = uri.getQueryParameter("ex")?.trim()?.takeIf { it.isNotEmpty() }
    val wikiId = uri.getQueryParameter("wiki")?.trim()?.takeIf { it.isNotEmpty() }
        ?: donor.takeIf { uri.getQueryParameter("source")=="wiki" }
    val websiteId = uri.getQueryParameter("jp")?.trim()?.takeIf { it.isNotEmpty() }
    val actor = uri.getQueryParameter("actor")?.trim()?.takeIf { it.isNotEmpty() }
    val cut = uri.getQueryParameter("clip")?.trim()?.takeIf { it.isNotEmpty() }
    val sequence = uri.getQueryParameter("sequence")?.trim()?.takeIf { it.isNotEmpty() }
}

class MainActivity : ComponentActivity() {
    private var exLink by mutableStateOf<ExLink?>(null)

    private fun receiveExLink(intent: Intent, newActivity:Boolean=false):Boolean {
        val uri = intent.data ?: return false
        if(intent.action!=Intent.ACTION_VIEW)return false
        val localScheme=BuildConfig.STUDIO_URI_SCHEME
        // Only an explicit, local studio command. A web URL is never opened
        // or treated as a source; parameters are looked up in local catalogs.
        if(uri.scheme!=localScheme || uri.encodedAuthority!="studio" ||
            !uri.path.isNullOrEmpty() && uri.path!="/" || uri.fragment!=null)return false
        val request=ExLink(uri).takeIf { it.websiteId != null || it.donor != null || it.wikiId!=null } ?: return false
        if(UnityBundleBridge.active) {
            // Do not forward any URI to Unity's setLaunchURL. This private
            // activity just returns the validated request to this screen.
            startActivity(Intent(STUDIO_RETURN_LINK).putExtra(STUDIO_RETURN_LINK,uri.toString())
                .setClassName(this,STUDIO_UNITY_CLASS)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            if(newActivity)finish()
            return true
        }
        val studio=ViewModelProvider(this)[ResourceModel::class.java]
        if(studio.busy && studio.canSelect)studio.cancelLoad()
        exLink=request
        return false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveExLink(intent)
    }

    private fun consumeExLink(link: ExLink) {
        if (link !== exLink) return
        exLink = null
        setIntent(Intent(intent).setData(null))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        window.statusBarColor=android.graphics.Color.TRANSPARENT
        window.navigationBarColor=android.graphics.Color.TRANSPARENT
        window.isNavigationBarContrastEnforced=false
        if(receiveExLink(intent,newActivity=true))return
        val studio = ViewModelProvider(this)[ResourceModel::class.java]
        val permissionListener=rikka.shizuku.Shizuku.OnRequestPermissionResultListener { code,result ->
            if(code==42){
                if(result==PackageManager.PERMISSION_GRANTED)studio.connect()
                else studio.permissionDeclined()
            }
        }
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(permissionListener)
        lifecycle.addObserver(object:androidx.lifecycle.DefaultLifecycleObserver {
            private val ticket=Any()
            override fun onResume(owner:androidx.lifecycle.LifecycleOwner){studio.updates.resume(ticket)}
            override fun onPause(owner:androidx.lifecycle.LifecycleOwner){studio.updates.pause(ticket)}
            override fun onDestroy(owner:androidx.lifecycle.LifecycleOwner){rikka.shizuku.Shizuku.removeRequestPermissionResultListener(permissionListener)}
        })
        setContent {
            val settings=remember {getSharedPreferences("workbench",MODE_PRIVATE)}
            val systemDark = isSystemInDarkTheme()
            var language by rememberSaveable {mutableStateOf(settings.getString("language","auto") ?: "auto")}
            val deviceLocale=androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
            val locale=if(language=="auto") deviceLocale.takeIf {it in listOf("zh","ja","ko","en")} ?: "en" else language
            val labels=remember(locale){StudioLabels(this,locale)}
            var dark by rememberSaveable { mutableStateOf(settings.getBoolean("dark",systemDark)) }
            var adaptive by rememberSaveable { mutableStateOf(settings.getBoolean("systemColors",false)) }
            val palette=if(android.os.Build.VERSION.SDK_INT>=31)StudioPalette(adaptive){
                adaptive=it;settings.edit().putBoolean("systemColors",it).apply()
            }else null
            val colors=if(android.os.Build.VERSION.SDK_INT>=31 && adaptive){
                if(dark)dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            }else studioColors(dark)
            SideEffect {
                androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            CompositionLocalProvider(LocalLabels provides labels,LocalStudioPalette provides palette) { MaterialTheme(colorScheme = colors, shapes=studioShapes, typography=studioType) {
                Workbench(studio,exLink,::consumeExLink,dark,{dark=!dark;settings.edit().putBoolean("dark",dark).apply()},language,{language=it;settings.edit().putString("language",it).apply()}) { close ->
                ResourceScreen(studio,close) {
                    try {
                        if(rikka.shizuku.Shizuku.pingBinder() && rikka.shizuku.Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)
                            rikka.shizuku.Shizuku.requestPermission(42)
                        else studio.connect()
                    } catch(_:Exception){studio.status("本机游戏资源连接已断开")}
                }
                }
            }
        } }
    }
}

class ActorSlot(initial:Placement=Placement()) {
    var actor by mutableStateOf<NativeActor?>(null)
    var driver by mutableStateOf<NativeActor?>(null)
    var externalClips by mutableStateOf<Map<String,RigClip>>(emptyMap())
    var clipName by mutableStateOf("")
    internal var jointIdentity:String?=null
    var jointClips:Pair<String,String>?=null
    var jointInstruments:Set<Int> = emptySet()
    internal val hiddenProps=mutableStateMapOf<String,Boolean>()
    var playback by mutableStateOf<RigPlayback?>(null)
    var place by mutableStateOf(initial)
    internal var cafe:CafeMount?=null
    internal var rootBeforeScene:Boolean?=null
    internal var recast by mutableStateOf<RecastRole?>(null)
    internal var pickup by mutableStateOf<PickupSession?>(null)
    var socket by mutableStateOf<Pair<ActorSlot,String>?>(null)
    var borrowed by mutableStateOf<NativeActor?>(null)
    var weapon by mutableStateOf(Equipment())
    var halo by mutableStateOf(Equipment())
}

/** Session-only document references; never persist a grant or retain a second
 * copy of the model. A new selection re-opens exactly the picked document. */
internal data class SessionGlb(val document:android.net.Uri,val label:String,val body:Boolean)
class ResourceModel(application: Application) : AndroidViewModel(application) {
    private val documents=mutableStateListOf<SessionGlb>()
    internal val localDocuments:List<SessionGlb> get()=documents
    private fun rememberDocument(uri:android.net.Uri,model:NativeActor,body:Boolean){
        val known=documents.firstOrNull {it.document==uri}
        if(known!=null)documents.remove(known)
        documents.add(0,SessionGlb(uri,model.key,body || known?.body==true))
        while(documents.size>32)documents.removeAt(documents.lastIndex)
    }
    internal fun clearLocalDocuments(){documents.clear()}
    private val adb = GameFiles(application)
    val web=StudioWeb(application,adb) { active }
    private var actorNotice by mutableStateOf<LocalActorNotice?>(null)
    internal fun actorHint(key:String?)=actorNotice?.hintFor(active,key)
    val busy:Boolean get()=loads.busy
    var connected by mutableStateOf(false)
        private set
    var message by mutableStateOf("导入本地文件无需额外权限。读取已安装游戏时才需要 Shizuku。")
        private set
    internal var loadFailure by mutableStateOf<StudioLoadFailure?>(null)
        private set
    var failure:String?
        get()=loadFailure?.text
        private set(value){loadFailure=value?.let(::StudioLoadFailure)}
    var scan by mutableStateOf<GameScan?>(null,referentialEqualityPolicy())
        private set

    internal val updates=ForegroundModels(application,viewModelScope,adb,web,
        {active},{busy},::acceptRefresh,::connectionLost)
    private val retired=java.util.WeakHashMap<NativeActor,Boolean>()
    private fun displayedActors()=slots.flatMap {s->
        listOfNotNull(s.actor,s.driver,s.borrowed,s.weapon.donor,s.halo.donor)
    }+props.map {it.rig}
    private fun acceptRefresh(next:GameScan,replaced:Set<GameRegion>){
        val old=active
        val current=next.catalog
        // The actor on stage can belong to the non-selected server.
        if(replaced.isNotEmpty())displayedActors().filter {rig->
            replaced.any {rig.origin.startsWith(it.name+"/")}
        }.forEach {retired[it]=true}
        connected=adb.connected
        scan=next
        if(old!==current)clearEx()
        if(old==null && current!=null && !busy && failure==null)message="已读取本机资源目录。"
    }
    private val loads=StudioLoads(viewModelScope,{
        failure=null
        actorNotice=null
        updates.yieldToUser()
    },updates::afterWork)
    val canSelect get()=loads.canSelect
    internal val canChangeActorTab get()=canSwitchActorTab(busy,loads.loadingActor,hasPriorGameScene)
    internal val canPickClip get()=loads.canPickClip
    internal val pendingClip get()=loads.pendingClip
    fun cancelLoad() { if(loads.cancel())message="已取消加载" }
    internal fun cancelClip(ticket:Any) { if(loads.cancel(ticket))message="已取消加载" }

    private fun work(replace:Boolean=false, resource:String?=null, actorPick:Boolean?=null,
                     onPicked:(()->Unit)?=null,clipPick:Boolean=false,action:suspend ()->Unit) {
        loads.start(replace,actorPick,clipPick,onPicked,{e,queued->
            if(e is LocalActorDiagnostic)actorNotice=active?.let {LocalActorNotice(it,e)}
            val detail=e.localizedMessage ?: e.javaClass.simpleName
            val source=active?.region?.label
            if(connected && !adb.connected)connectionLost()
            message=if(resource==null || source==null || detail.startsWith("$source · $resource"))detail
                else "$source · $resource · $detail"
            if(queued)message+="\n排队角色未切换。"
            failure=message
        },action)
    }

    fun permissionDeclined(){
        updates.disconnect()
        message="未授予游戏资源读取权限，仍可导入本地文件。"
    }
    // Explicit connection can request a grant through the activity. Foreground
    // refresh uses a separate already-authorized, no-prompt entry point.
    fun connect() = work {
        connectAndScan()
        updates.onManualConnect()
    }

    private suspend fun connectAndScan() {
        connected = false
        withContext(Dispatchers.IO) { adb.connect() }
        connected = true
        loadCatalogs()
    }

    /** Non-persistent selection for one verified device run. Do not change
     * the user's default server from a test. */
    internal fun inspectLocalCatalog(region:GameRegion?)=work {
        // This in-memory host belongs to one explicit inspection only. Pin
        // its region until the host is closed; do not persist preferences.
        updates.disconnect()
        if(!adb.connected)withContext(Dispatchers.IO){adb.connect()}
        connected=adb.connected
        check(connected){"请先授权 Shizuku"}
        if(region==null)loadCatalogs() else loadCatalogs(region)
    }

    fun refresh() = work { loadCatalogs(active?.region) }
    fun chooseRegion(region:GameRegion)=work { loadCatalogs(region,keepPrevious=true) }

    private suspend fun loadCatalogs(region:GameRegion?=null,keepPrevious:Boolean=false):Boolean {
        check(adb.connected){"请先授权 Shizuku"}
        message = "正在识别游戏并读取本机资源目录…"
        val result=updates.refreshNow(region,keepPrevious)
        message=when {
            result.installed.isEmpty()->"未检测到日服或国服游戏。"
            result.catalog==null->listOfNotNull(region?.label,"本机游戏资源不可用",
                active?.let {"保留原资源目录 · "+it.region.label}).joinToString(" · ")
            hasPriorGameScene->"已读取本机资源目录。 · 已保留原舞台"
            else->"已读取本机资源目录。"
        }
        if(result.catalog==null)failure=message
        return result.catalog!=null
    }

    private fun connectionLost(){
        connected=false
        scan=null
        clearEx()
    }
    fun disconnect() = work {
        updates.disconnect()
        withContext(Dispatchers.IO) { adb.disconnect() }
        connectionLost()
        message="已断开 Shizuku 资源读取。"
    }

    fun read(bundle:GameBundle)=work {
        require(connected && active?.region==bundle.region){"请先授权 Shizuku 并读取游戏资源"}
        require(bundle.available){"当前服缺少此资源 · ${bundle.name}"}
        val readable=withContext(Dispatchers.IO){adb.canReadBundle(bundle.region.packageId,bundle.gamePath)}
        check(readable){"无法从游戏目录读取 UnityFS 文件头 · ${bundle.name}"}
        message="UnityFS 文件可读 · ${bundle.size} 字节\n${bundle.name}"
    }

    val active: GameCatalog? get() = scan?.catalog

    /** Never add a different installation's live content to a retained stage.
     * A local GLB is origin-neutral. Recast and Joint replace every seat atomically. */
    internal val hasPriorGameScene:Boolean get(){
        val source=active ?: return false
        return displayedActors().any {source.isOtherVersion(it.origin) || retired.containsKey(it)}
    }
    private fun requireCurrentStage(){
        require(!hasPriorGameScene){"舞台来自其他服或版本，请先在角色 A 中选择新建舞台"}
    }
    private suspend fun startWithActor(model:NativeActor){
        val source=web.catalog
        require(model.meshes.isNotEmpty() && model.origin=="${source.region.name}/${source.version}"){"请选择当前服演员"}
        val slot=initialSlot(model)
        check(active===source){"请重新选择本机资源"}
        slotIndex=0;slots.clear();slots+=slot;props.clear();clearEx()
        chainStartEnd=false;recastRequest=null;borrowTarget=null
        message=source.region.label+" · "+model.key+" · 已新建舞台"
    }

    internal val recastIndex by lazy {
        val files=getApplication<Application>().assets
        files.open("recast-lookup.tsv").bufferedReader().use {lookup->
            files.open("recast-scenes.tsv").bufferedReader().use {scenes->RecastIndex.read(lookup,scenes)}
        }
    }
    internal var recastRequest by mutableStateOf<RecastRequest?>(null)
        private set
    internal val recastShelf=RecastShelf()
    private var workbenchSceneEpoch by mutableLongStateOf(0L)
    private var backdropSetting by mutableStateOf<StoryBackdropSetting?>(null)
    internal fun workbenchMotionKey()=strictWorkbenchMotionKey(workbenchSceneEpoch,chainStartEnd,slots)
    internal fun workbenchPlaybackIdentity()=workbenchResetIdentity(workbenchMotionKey(),recastRequest?.id,slots)
    internal val recastBackgroundRequested:Boolean get()=
        backdropSetting?.forScene(workbenchSceneEpoch) ?: recastRequest?.includeBackground ?: false
    internal fun playRecast(request:RecastRequest,opened:()->Unit,launchUnity:(()->Unit)?=null)=work(replace=true,resource=request.id) {
        check(connected && adb.connected){"请先授权 Shizuku 并读取本机游戏资源"}
        if(UnityExRoute.isRecastCut(request.id)){
            val path=request.id.split('/')
            require(path.size==3 && request.overrides.keys.all {it=="main"}){
                "原演出暂只支持更换选中的主角"}
            val row=web.students.singleOrNull {it.getString("id")==path[1]}
                ?: error("当前服缺少所选片段 · ${request.id}")
            val cuts=exEntries(row,"cutins")
            val index=path[2].toIntOrNull()
            require(index!=null && index in cuts.indices && index.toString()==path[2]){"选角与演出角色不符"}
            val key=web.localKey(row)
            val catalog=requireNotNull(active){"请先授权 Shizuku 并读取游戏资源"}
            val assigned=actor?.takeIf {request.keepCast && request.overrides["main"]==null}
            if(assigned!=null)require(assigned.origin=="${catalog.region.name}/${catalog.version}"){
                "原演出换人需要同服已安装角色"}
            // A null target preserves the current slot. An explicit key is always an isolated cast.
            val target=request.overrides["main"] ?: key.takeIf {assigned==null}
            openCatalogCut(row,cuts[index].getString("source"),request.battleTail,null,opened,launchUnity,target)
            return@work
        }
        loadLocalRecast(request,opened)
    }

    internal fun startPickup(language:String,choose:()->Unit,opened:()->Unit)=work(replace=true) {
        val student=actor
        val catalog=active
        if(catalog==null || !connected || !adb.connected || student==null ||
            student.origin!="${catalog.region.name}/${catalog.version}"){
            choose()
            return@work
        }
        val clip=kotlinx.coroutines.runInterruptible(Dispatchers.IO){recastIndex.pickupFor(student.key)}
        if(clip==null){
            choose()
            return@work
        }
        if(actor!==student || active!==catalog || slots.size!=1 || props.isNotEmpty())return@work
        val place=currentSlot.place
        loadLocalRecast(RecastRequest(clip.id,keepCast=true,language=language)){
            currentSlot.place=place
            opened()
        }
    }

    private suspend fun loadLocalRecast(request:RecastRequest,opened:()->Unit){
        val prior=slots.toList();val chosen=slotIndex
        val files=jointFiles.toMap()
        val stale=retired.keys.toSet()
        val catalog=web.catalog
        message="匹配本机片段 · "+catalog.region.label+" · "+request.id
        val result=kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            RecastLocal(getApplication(),web,recastIndex,request,prior,chosen,files,stale).load()
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(active===catalog){"请重新选择本机资源"}
        for(slot in result.slots){
            slot.rootBeforeScene=prior.firstOrNull {it.actor===slot.actor}?.ordinaryRoot ?: false
        }
        slotIndex=0;props.clear();slots.clear();slots.addAll(result.slots);props.addAll(result.props)
        clearEx();chainStartEnd=result.chain;workbenchSceneEpoch++;backdropSetting=null
        recastRequest=request;message=result.message
        opened()
    }
    private fun rebindPerformance(slot:ActorSlot,target:NativeActor):RigPlayback {
        val src=requireNotNull(slot.playback)
        require(target.canRecastCafeWith(src.driver,active,src.actor)){"请选择当前服演员"}
        val edits=if(src.actor.nodes===target.nodes)src.edits else src.edits.copy(
            secondary="",overrides=emptyMap(),hidden=emptySet())
        return RigPlayback(target,src.driver,src.animation,edits).also {it.pose(slot.recast?.firstEntry ?: 0f)}
    }
    internal val recastBackdrop:SceneProp?
        get()=recastRequest?.let {current->props.firstOrNull {
            it.storyOwner==current.id && it.host==null && (!it.sync || it.motion.animation is StoryEnvironment)
        }}
    internal fun recastBackground(enabled:Boolean) {
        if(busy)return
        val current=recastRequest ?: return
        val prop=recastBackdrop
        if(prop!=null || !enabled) {
            prop?.visible=enabled
            backdropSetting=StoryBackdropSetting(workbenchSceneEpoch,enabled)
            return
        }
        val ticket=StoryBackdropLoad(workbenchMotionKey(),current)
        // A new performance can preempt a background-only load. Never
        // apply a stage or an old camera/time snapshot to the next scene.
        work(replace=true,resource=current.id){
            requireCurrentStage()
            val region=web.catalog
            val next=current.copy(includeBackground=true)
            val staged=slots.toList()
            val cursor=slotIndex
            val fresh=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                RecastLocal(getApplication(),web,recastIndex,next,staged,cursor,emptyMap()).backgroundOnly()
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if(!ticket.accepts(workbenchMotionKey(),recastRequest,active===region) ||
                slots.none {it.recast?.scene==next.id})return@work
            props.add(fresh)
            backdropSetting=StoryBackdropSetting(workbenchSceneEpoch,true)
            message=region.region.label+" · "+fresh.label
        }
    }
    private fun releaseRecastIfEmpty(){
        if(slots.any {it.recast!=null})return
        val id=recastRequest?.id ?: return
        // Only our still-detached backdrop leaves with its last performer.
        props.removeAll {it.storyOwner==id && it.host==null && (!it.sync || it.motion.animation is StoryEnvironment)}
        props.forEach {if(it.storyOwner==id)it.storyOwner=null}
        backdropSetting=null;recastRequest=null
    }
    internal fun recastCamera(enabled:Boolean) {
        if(busy)return
        recastRequest=recastRequest?.copy(useCamera=enabled)
        for(slot in slots){
            val p=slot.playback ?: continue
            if((p.animation is RecastCameraTrack || slot.recast!=null && p.animation.localDirector!=null) && p.edits.exCamera!=enabled)
                slot.playback=RigPlayback(p.actor,p.driver,p.animation,p.edits.copy(exCamera=enabled))
        }
    }
    internal fun restoreRecast(index:Int)=work(replace=true) {
        val slot=slots[index]
        val role=requireNotNull(slot.recast)
        val original=role.originalKey
        if(hasPriorGameScene){
            // Restoring one face onto a retired driver would keep the old motion and scenery.
            val request=requireNotNull(recastRequest)
            loadLocalRecast(request.copy(keepCast=true,includeBackground=recastBackgroundRequested,
                overrides=mapOf(role.role to original))){
                slotIndex=slots.indexOfFirst {it.recast?.role==role.role}.coerceAtLeast(0)
            }
            return@work
        }
        val catalog=web.catalog
        val source="${catalog.region.name}/${catalog.version}"
        val model=slot.driver?.takeIf {it.key==original && it.origin==source && it.meshes.isNotEmpty()}
            ?: kotlinx.coroutines.runInterruptible(Dispatchers.IO){web.loadLocalActor(original)}
        slotIndex=index;retainPerformance(model)
    }
    internal fun exchangeRecast(a:Int,b:Int)=work(replace=true) {
        requireCurrentStage()
        require(a!=b)
        val left=slots[a];val right=slots[b]
        require(left.recast!=null && right.recast!=null)
        val x=requireNotNull(left.actor);val y=requireNotNull(right.actor)
        val (first,second)=withContext(Dispatchers.Default){
            rebindPerformance(left,y) to rebindPerformance(right,x)
        }
        left.actor=y;left.playback=first;right.actor=x;right.playback=second
        message="已换人 · "+y.key+" ↔ "+x.key
    }
    val slots = mutableStateListOf(ActorSlot())
    var chainStartEnd by mutableStateOf(false)
        private set
    fun toggleClipChain(enabled:Boolean){
        if(enabled)try {
            for(slot in slots){
                val chain=slot.playback?.animation as? ClipChain ?: continue
                if(!chain.joint && slot.cafe==null && slot.recast==null)chain.copy(enabled=true).requireUsableOrdinaryTake()
            }
        } catch(e:IllegalArgumentException) {
            status(e.message ?: "当前角色没有可用的动作轨道")
            return
        }
        chainStartEnd=enabled
        updateClipChains(slots,enabled)
    }
    val props=mutableStateListOf<SceneProp>()
    internal var borrowTarget:String?=null
    private fun selectDonor(rig:NativeActor){
        val slot=currentSlot
        val kind=when(borrowTarget){"武器"->"weapon";"光环"->"halo";else->null}
        if(kind!=null)require(equipmentMeshes(rig,kind).isNotEmpty()){"${rig.origin} · ${rig.key} · 缺少$borrowTarget"}
        slot.borrowed=rig
        when(borrowTarget){
            "武器"->slot.weapon=slot.weapon.copy(source="C",donor=rig)
            "光环"->slot.halo=slot.halo.copy(source="C",donor=rig)
        }
        borrowTarget=null
    }
    var slotIndex by mutableIntStateOf(0)
        private set
    val currentSlot get() = slots[slotIndex]
    var actor:NativeActor?
        get()=currentSlot.actor
        private set(value){currentSlot.actor=value}
    var driver:NativeActor?
        get()=currentSlot.driver
        private set(value){currentSlot.driver=value}
    var clipName:String
        get()=currentSlot.clipName
        private set(value){currentSlot.clipName=value}
    var playback:RigPlayback?
        get()=currentSlot.playback
        private set(value){currentSlot.playback=value}
    fun changeSlot(index:Int) {if(!busy && index in slots.indices)slotIndex=index}
    private suspend fun initialSlot(rig:NativeActor,place:Placement=Placement())=
        kotlinx.coroutines.runInterruptible(Dispatchers.Default) {
            val initial=rig.initialClip()
            val preferred=rig.clips.entries.firstOrNull {it.value===initial}?.key
            val (name,motion)=if(preferred==null)"静止" to restPose else
                rig.defaultOrdinaryTake(preferred,rig.clips.keys){key->rig.clips.getValue(key).open(rig)}
            motion.markOrdinaryTakes()
            val body=RigPlayback(rig,rig,motion).also {it.pose(0f)}
            ActorSlot(place).apply {actor=rig;driver=rig;clipName=name;playback=body}
        }
    fun addSlot()=work {
        if(slots.size>=4)return@work
        val place=Placement(x=slots.minOf {it.place.x}-1.25f)
        val slot=actor?.let {initialSlot(it,place)} ?: ActorSlot(place)
        slots+=slot;slotIndex=slots.lastIndex
    }
    fun removeSlot() {
        if(busy || slots.size<=1)return
        releaseCafe(currentSlot)
        if(slots.size==1)return
        val removed=slots.removeAt(slotIndex)
        slotIndex=0
        detachCafePartner(removed,slots,props)
        updateClipChains(slots,chainStartEnd)
    }
    fun status(text:String) { message=text;failure=text }
    private val restPose=object:SampledAnimation {
        override val duration=1f
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.map {LocalPose(it.position,it.rotation,it.scale)}
    }
    fun openDefault()=work(replace=true,resource="CH0230 · Cafe_Reaction"){
        if(actor!=null)return@work
        val row=web.students.first {it.getString("id")=="10086"}
        val model=kotlinx.coroutines.runInterruptible(Dispatchers.IO){web.actor(row,false)}
        val clip=model.matchingClip("Cafe_Reaction")
            ?: error("${active?.region?.label} · ${model.key} · 缺少动作 Cafe_Reaction")
        if(actor==null)setScene(model,model,clip)
        message="${active?.region?.label} · ${model.key} · $clip"
    }
    fun select(key:String, parts:List<GameBundle>, isActor:Boolean, borrow:Boolean=false, freshScene:Boolean=false,onPicked:(()->Unit)?=null) = work(replace=true,resource=key,actorPick=isActor.takeUnless {borrow || freshScene},onPicked=onPicked) {
        if(!freshScene || !isActor || borrow)requireCurrentStage()
        val catalog=requireNotNull(active){"请先授权 Shizuku 并读取游戏资源"}
        require(parts.any {it.region==catalog.region}){"${catalog.region.label} · 缺少角色 $key"}
        message="正在读取本机${catalog.region.label} · $key"
        val result=kotlinx.coroutines.runInterruptible(Dispatchers.IO){web.loadLocalActor(key)}
        if(freshScene && isActor && !borrow){startWithActor(result);return@work}
        if(borrow){selectDonor(result);message="借用角色 C · $key";return@work}
        if(isActor && retainPerformance(result))return@work
        fun same(rig:NativeActor?)=rig?.key==result.key && rig.origin==result.origin
        val a=if(isActor || same(actor))result else actor ?: result
        val b=if(!isActor || same(driver))result else driver ?: result
        setScene(a,b,clipName,keepDriver=b===driver || same(driver))
        message="本机${catalog.region.label} · $key · ${result.nodes.size} 个节点"
    }
    var timelines by mutableStateOf<List<DirectorAsset>>(emptyList())
        private set
    var timelineDonor by mutableStateOf<String?>(null)
        private set
    var battleClips by mutableStateOf<List<String>>(emptyList())
        private set
    private var loadingEx=false
    private fun readDirectors(catalog:GameCatalog,key:String):Pair<List<DirectorAsset>,List<String>> {
        val library=adb.directorLibrary(catalog,key)
        val cuts=localDirectors(library) {it.contains("cutin",true)}.uniqueMainCuts(key)
            .sortedByDescending {it.cameraClips.any {clip->clip.animation!=null}}
        require(cuts.isNotEmpty()) { "${catalog.region.label} · $key · 缺少 EX 导演时间轴" }
        val names=cuts.map {it.name.lowercase()}.toSet()
        val linked=web.students.filter {row->
            val list=row.getJSONArray("cutins")
            (0 until list.length()).any {list.getJSONObject(it).getString("source").lowercase() in names}
        }.flatMap {row->
            val list=row.getJSONArray("battles")
            List(list.length()){list.getJSONObject(it).getString("source").lowercase()}
        }.toSet()
        val battles=library.animationClips().keys.filter {
            it.lowercase() in linked || it.startsWith("${key}_",true) && wikiBattle.matches(it.substring(key.length+1))
        }.sorted()
        val origin="${catalog.region.name}/${catalog.version}"
        return cuts.map {it.copy(bindings=cutInBindings(library,key,it),sourceOrigin=origin)} to battles
    }

    fun loadEx(key:String) = work(replace=true,resource="$key · EX") {
        val catalog=requireNotNull(active) { "请先授权 Shizuku 并读取游戏资源" }
        clearEx()
        message="正在读取本机${catalog.region.label} EX · $key"
        loadingEx=true
        val (assets,battles)=try {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) { readDirectors(catalog,key) }
        } finally {loadingEx=false}
        battleClips=battles
        timelines=assets
        timelineDonor=key
        message="本机${catalog.region.label} · ${assets.size} 个导演时间轴"
    }

    internal fun localStageCut(key:String,name:String,opened:()->Unit,battle:String?=null,linkedActor:String?=null,previewWithoutCamera:Boolean=false)=work(replace=true,resource="$key · $name") {
        openStageCut(key,name,battle,linkedActor,previewWithoutCamera)
        opened()
    }

    private suspend fun openStageCut(key:String,name:String?,battle:String?,linkedActor:String?,previewWithoutCamera:Boolean=false) {
        requireCurrentStage()
        val route=stageExPlayback(name!=null,battle!=null,previewWithoutCamera).requirePlayable()
        val catalog=requireNotNull(active){"请先授权 Shizuku 并读取游戏资源"}
        val previous=actor
        val label=listOfNotNull(name,battle).joinToString(" → ")
        message="${route.label} · 正在读取本机${catalog.region.label} · $key · $label"
        val (source,motion,target)=kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            val (source,motion)=web.readStageMotion(catalog,key,name,battle,previewWithoutCamera)
            if(linkedActor==null && previous!=null)
                require(previous.origin==source.origin || previous.origin=="外部 GLB"){
                    "${catalog.region.label} · $key · $label · ${previous.key} · 请选择当前服演员"
                }
            val target=when {
                linkedActor==null && previous!=null && (previous.origin!=source.origin || previous.key!=key) -> previous
                linkedActor==null || linkedActor.equals(key,true) -> source
                else -> web.loadLocalActor(linkedActor)
            }
            Triple(source,motion,target)
        }
        check(active===catalog){"请重新选择本机资源"}
        presentCut(target,source,label,motion)
        val warnings=motion.localDirector?.controlWarnings.orEmpty()
        val status=if(previewWithoutCamera)"${route.label} · 本机原镜头为空" else route.label
        message=if(warnings.isEmpty())"$status · $label" else
            (listOf(status,catalog.region.label,key,label)+warnings.distinct()).joinToString(" · ")
        if(linkedActor!=null && target!==source)currentSlot.weapon=currentSlot.weapon.copy(source="B").forDriver(source,"weapon")
    }

    fun websiteCut(row:org.json.JSONObject,cut:org.json.JSONObject?,battle:org.json.JSONObject?,opened:()->Unit,
                   linkedActor:org.json.JSONObject?=null,launchUnity:(()->Unit)?=null,fromPicker:Boolean=false)=work(replace=true,clipPick=fromPicker,
        resource=listOfNotNull(row.optString("dev"),cut?.optString("source"),battle?.optString("source")).joinToString(" · ")) {
        openCatalogCut(row,cut?.getString("source"),battle?.getString("source"),linkedActor,opened,launchUnity)
    }

    private fun unityRoute(hasCut:Boolean,hasBattle:Boolean,launchUnity:(()->Unit)?)=
        exPlayback(hasCut,hasBattle,BuildConfig.HAS_UNITY_PLAYER,launchUnity!=null).requirePlayable()

    private suspend fun openCatalogCut(row:org.json.JSONObject,name:String?,battle:String?,linkedActor:org.json.JSONObject?,
                                       opened:()->Unit,launchUnity:(()->Unit)?,targetKey:String?=null) {
        val route=unityRoute(name!=null,battle!=null,launchUnity)
        val catalog=requireNotNull(active){"请先授权 Shizuku 并读取游戏资源"}
        val key=web.localKey(row)
        val target=targetKey ?: linkedActor?.let(web::localKey)
        if(route==ExPlayback.NATIVE_SINGLE) {
            val cut=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                readDirectors(catalog,key).first.singleOrNull {it.name.equals(name,true)}
                    ?: error("${catalog.region.label} · $key · 缺少导演时间轴 $name")
            }
            check(active===catalog){"请重新选择本机资源"}
            if(cut.canPreviewWithoutCamera){
                openStageCut(key,cut.name,null,target,previewWithoutCamera=true)
                opened()
            }else launchCut(key,cut,target,requireNotNull(launchUnity))
        }else{
            val wanted=requireNotNull(battle)
            val entries=exEntries(row,"battles")
            val cast=(entries.singleOrNull {it.getString("source").equals(wanted,true)} ?:
                entries.singleOrNull {matchesExBattle(it.getString("source"),wanted)})?.getString("source")
                ?: error("${catalog.region.label} · $key · 缺少战斗动作 $battle")
            openStageCut(key,name,cast,target)
            opened()
        }
    }

    internal fun playLooseBattle(key:String,battle:String,opened:()->Unit)=work(replace=true,resource="$key · $battle"){
        require(key==timelineDonor && battle in battleClips){"请重新选择本机技能动作"}
        openStageCut(key,null,battle,null)
        opened()
    }

    private fun presentCut(target:NativeActor,source:NativeActor,name:String,motion:SampledAnimation) {
        val result=RigPlayback(target,source,motion,currentSlot.ordinaryEditsFor(target))
        if((motion as? ClipChain)?.joint!=true){
            currentSlot.jointClips=null;currentSlot.jointIdentity=null;currentSlot.jointInstruments=emptySet()
        }
        releaseCafe(currentSlot)
        if(driver!==source){
            currentSlot.externalClips=emptyMap()
            currentSlot.hiddenProps.clear()
        }
        currentSlot.rootBeforeScene=null
        actor=target;driver=source;clipName=name;playback=result
        currentSlot.reconcileEquipment(source)
        updateClipChains(slots,chainStartEnd)
        message=name
    }

    fun playUnityCutIn(key:String,cut:DirectorAsset,linkedActor:String?=null,launch:()->Unit) = work(replace=true,resource="$key · ${cut.name}") {
        check(unityRoute(true,false,launch)==ExPlayback.NATIVE_SINGLE)
        require(cut in timelines && timelineDonor==key) { "请重新选择本机 EX" }
        launchCut(key,cut,linkedActor,launch)
    }

    /** Dormant nested-only route: no C11 UI, intent or direct playback selects it. */
    internal fun playUnityNestedCutInV1(key:String,cut:DirectorAsset,linkedActor:String,
        nested:NestedPacketCoordinatorV1<GameScan>,epoch:NestedLaunchLease.Scan<GameScan>,launch:()->Unit) =
        work(replace=true,resource="$key · ${cut.name}") {
            require(timelineDonor==key && timelines.any {it===cut}) {"请重新选择本机 EX"}
            require(!linkedActor.equals(key,true)) {"嵌套换人需要不同角色"}
            val scope=checkNotNull(scan)
            check(scope.catalog!=null && scope.catalog===active)
            val request=checkNotNull(nested.prepare(epoch,scope))
            try {
                launchCut(key,cut,linkedActor,launch,nestedOnly=request.wire)
            } finally {
                nested.cancelPrepare(request)
            }
        }

    /** Unity original and recast are the same session and export entry.
     * The replacement reads live motion; it never builds an EX on GLES. */
    private suspend fun launchCut(key:String,cut:DirectorAsset,linkedActor:String?,launch:()->Unit,
                                  nestedOnly:UnityNestedWireV1?=null) {
        // Explicit nested-only intent must never become a legacy Session.
        if(nestedOnly!=null)UnityBundleBridge.rejectNestedWithoutConsumerV1(nestedOnly)
        requireCurrentStage()
        check(BuildConfig.HAS_UNITY_PLAYER){"此构建未包含 Unity 播放器，不能播放本机原演出"}
        check(!UnityBundleBridge.active){"请先退出当前 Unity 演出"}
        val catalog=requireNotNull(active){"请先授权 Shizuku 并读取游戏资源"}
        check(connected && adb.connected){"请先授权 Shizuku"}
        cut.requireAuthoredMotion()
        val origin="${catalog.region.name}/${catalog.version}"
        val selected=actor.takeIf {linkedActor==null}
        if(selected!=null)require(selected.origin==origin){"原演出换人需要同服已安装角色"}
        val chosen=linkedActor ?: selected?.key ?: key
        val borrowing=!chosen.equals(key,true)
        val current=playback // Snapshot the selected slot before loading the new driver off-thread.
        message="${ExPlayback.NATIVE_SINGLE.label} · 正在读取本机演出依赖 · ${cut.name}"
        val (input,live,evidence)=kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            val files=localUnityCutInput(adb,catalog,key,cut.name,chosen,cut.unityCutReceipt())
            val nested=adb.nestedPerformer(catalog,key,cut,files)
            // The selected cut owns its actor even when the workbench still shows another model.
            fun performer()=nested?.actor ?: adb.loadRecastPrefab(catalog,key,files.prefabGroups.getValue(key))
            val replacement=if(borrowing){
                val target=adb.loadRecastPrefab(catalog,chosen,files.prefabGroups.getValue(chosen))
                val source=performer()
                require(source.origin==origin && target.origin==origin){"原演出换人需要同服已安装角色"}
                UnityLiveRecast.build(target,source,cut.duration,unityRecastAppearance(selected,current,source))
            }else null
            val sticker=if(borrowing)null else optionalLampInfo {
                UnityLiveRecast.originalSticker(performer(),key,origin,cut.name)
            }
            val bindings=if(!borrowing && nested!=null)nested.actor.withNestedHalo(cut.bindings) else cut.bindings
            Triple(files,replacement,Triple(sticker,nested?.timeline,bindings))
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(active===catalog && connected && adb.connected){"请重新选择本机资源"}
        val reader=kotlinx.coroutines.runInterruptible(Dispatchers.IO) { adb.BundleReader(catalog.region.packageId) }
        var opened=false
        try {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            check(active===catalog && connected && adb.connected){"请重新选择本机资源"}
            val (sticker,controlTimeline,bindings)=evidence
            val session=UnityBundleBridge.Session(key,cut.name,input.bundles.associateBy {it.path},
                reader::read,{status->message=status},reader::close,
                replacement=live?.playback,bindings=bindings,timelinePath=cut.assetPath,
                edits=live?.playback?.edits ?: RigEdits(),region=catalog.region.label,weapon=Equipment("B"),live=live,
                primaryTrackProof=live?.let {unitySourcePrimaryTrackProof(cut,it,controlTimeline)}.orEmpty(),originalSticker=sticker,
                originalCutOwners=input.owners,controlTimeline=controlTimeline)
            UnityBundleBridge.open(session)
            opened=true
            launch()
        }catch(e:Exception){
            if(opened)UnityBundleBridge.finished()
            else kotlin.concurrent.thread {reader.close()}
            throw e
        }
    }

    fun clearEx() {
        if(loadingEx)cancelLoad()
        timelines=emptyList()
        battleClips=emptyList()
        timelineDonor=null
    }

    fun website(row:org.json.JSONObject,isActor:Boolean,borrow:Boolean=false,freshScene:Boolean=false,onPicked:(()->Unit)?=null) = work(replace=true,resource=row.optString("dev"),actorPick=isActor.takeUnless {borrow || freshScene},onPicked=onPicked) {
        if(!freshScene || !isActor || borrow)requireCurrentStage()
        val motionOnly=!borrow && !isActor && actor!=null && !currentSlot.needsDriverEquipment
        message="正在读取本机${active?.region?.label.orEmpty()} · "+row.getString("zh")
        val rig=kotlinx.coroutines.runInterruptible(Dispatchers.IO){web.actor(row,motionOnly)}
        if(freshScene && isActor && !borrow)startWithActor(rig) else selectCatalogModel(rig,isActor,borrow)
    }
    fun wiki(row:org.json.JSONObject,isActor:Boolean,story:Boolean,borrow:Boolean=false,freshScene:Boolean=false,onPicked:(()->Unit)?=null) = work(replace=true,resource=row.optString("id"),actorPick=isActor.takeUnless {borrow || freshScene},onPicked=onPicked) {
        if(!freshScene || !isActor || borrow)requireCurrentStage()
        val motionOnly=!borrow && !isActor && actor!=null && !row.optBoolean("props") && !currentSlot.needsDriverEquipment
        val rig=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            if(story)web.storyActor(row,false) else web.wikiActor(row.getString("file"),motionOnly)
        }
        if(freshScene && isActor && !borrow)startWithActor(rig) else selectCatalogModel(rig,isActor,borrow)
    }
    private suspend fun selectCatalogModel(rig:NativeActor,isActor:Boolean,borrow:Boolean){
        if(borrow){selectDonor(rig);return}
        if(isActor && retainPerformance(rig))return
        val a=if(isActor)rig else actor ?: rig
        val b=if(isActor)driver ?: rig else rig
        // Native sampling needs one rig for the same model selected separately in A and B.
        val motion=if(a.key==b.key && a.origin==b.origin)a else b
        setScene(a,motion,if(isActor)clipName else "",keepDriver=b===driver)
        message="${rig.origin} · ${rig.key}"
    }
    internal val jointFiles=mutableStateMapOf<String,android.net.Uri>()
    internal val jointFileLabels=mutableStateMapOf<String,String>()
    internal var jointDocumentsOnly by mutableStateOf(false)
    internal val useJointDocumentsOnly get()=jointDocumentsOnly || !connected || active==null
    internal val currentJoint:String? get(){
        val id=slots.firstOrNull()?.jointIdentity ?: return null
        val combo=web.combinations.singleOrNull {it.getString("id")==id} ?: return null
        if(combo.getJSONArray("members").length()!=slots.size)return null
        return id.takeIf {slots.all {s->s.jointIdentity==id && s.jointClips!=null &&
            (s.playback?.animation as? ClipChain)?.joint==true && s.recast==null}}
    }
    internal fun clearJointFile(key:String?=null){
        if(busy)return
        if(key==null){jointFiles.clear();jointFileLabels.clear()}
        else {jointFiles.remove(key);jointFileLabels.remove(key)}
    }
    /** Keep documents in this session only. A file can be mapped to a seat
     * explicitly, even when its user-supplied name differs from the model. */
    internal fun jointOverrides(uris:List<android.net.Uri>,member:String?,selection:String?,loaded:(String)->Unit){
        if(uris.isEmpty())return
        val app=getApplication<Application>()
        work(replace=true){
            require(uris.all {it.isLocalDocumentResult()}){"请选择本机文件"}
            val chosen=web.combinations.singleOrNull {it.getString("id")==selection}
            val (checked,names)=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                require(uris.size<=64){"一次最多选择 64 个联合文件"}
                val titles=uris.associateWith {displayName(app,it)}
                val docs=if(member!=null)jointMemberDocument(uris,member,chosen?.jointMembers().orEmpty(),titles::getValue)
                    else jointDocuments(uris,titles::getValue)
                require(docs.keys.all {key->web.combinations.any {key in it.jointMembers()}}){"请按成员名选择 GLB 或 .joint.br"}
                docs to docs.mapValues {titles.getValue(it.value)}
            }
            jointFiles.putAll(checked)
            jointFileLabels.putAll(names)
            message="已选择联合文件 · "+checked.size
            val primary=chosen ?: web.combinations.firstOrNull {combo->
                val cast=combo.jointMembers()
                cast.any(checked::containsKey) && cast.all(jointFiles::containsKey)
            }
            if(primary!=null && primary.jointMembers().any(checked::containsKey) &&
                primary.jointMembers().all(jointFiles::containsKey)){
                mountJoint(primary)
                loaded(primary.getString("id"))
            }
        }
    }
    fun joint(combo:org.json.JSONObject,played:()->Unit={})=work(replace=true){
        mountJoint(combo)
        played()
    }
    private suspend fun mountJoint(combo:org.json.JSONObject){
        message="正在读取联合成员…"
        val filesOnly=useJointDocumentsOnly
        val selected=jointFiles.toMap()
        val source=active
        val result=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            readJointSlots(getApplication(),web,combo,selected,filesOnly)
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(filesOnly || source===active){"请重新选择本机资源"}
        slotIndex=0;props.clear();slots.clear();slots.addAll(result);clearEx();chainStartEnd=true
        recastRequest=null
        message="已载入联合 · "+combo.getJSONObject("title").getString("zh")
    }
    internal val cafePacks=mutableStateListOf<Furniture>()
    internal fun importCafePack(uris:List<android.net.Uri>,selected:(Int)->Unit)=work(replace=true){
        val pack=readFurnitureUris(uris)
        require(pack.student!=null && pack.clip.isNotBlank()){"自定义家具包缺少学生动作"}
        cafePacks+=pack;message=pack.prop.label;selected(cafePacks.lastIndex)
    }
    private suspend fun readFurnitureUris(uris:List<android.net.Uri>):Furniture {
        val app=getApplication<Application>()
        return kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            require(uris.all {it.isLocalDocumentResult()}){"请选择本机文件"}
            readFurniture(readCafeDocuments(uris,{displayName(app,it)},{requireNotNull(app.contentResolver.openInputStream(it))}))
        }
    }
    private fun releaseCafe(slot:ActorSlot){
        slot.pickup=null
        slot.recast=null
        releaseRecastIfEmpty()
        val old=slot.cafe ?: return
        slot.cafe=null
        if(slot.place==old.applied)slot.place=old.origin
        old.releaseCafeProp(props)
        val active=currentSlot
        for((i,pair) in old.partners.withIndex())if(old.ownsCafePartner(i)){
            val partner=pair.first
            if(slots.remove(partner))detachCafePartner(partner,slots,props)
        }
        slotIndex=slots.indexOf(active).takeIf {it>=0} ?: slots.indexOf(slot).coerceAtLeast(0)
        releaseRecastIfEmpty()
    }
    internal fun playCafe(row:org.json.JSONObject?,preset:CafePreset?,entry:org.json.JSONObject?,variant:Int,pack:Furniture?,
                          language:String,partnerIds:Map<String,String> = emptyMap(),
                          partnerActors:Map<String,NativeActor> = emptyMap(),leadActor:NativeActor?=null,played:()->Unit)=work(replace=true,
        resource=listOfNotNull(row?.optString("id") ?: actor?.key,entry?.optString("id"),
            entry?.optJSONArray("motions")?.optJSONObject(variant)?.optString("clip") ?: preset?.clip ?: pack?.clip).joinToString(" · ")){
        val slot=currentSlot
        val existing=slot.actor
        if(entry!=null || preset!=null || row!=null)requireCurrentStage()
        if(leadActor!=null)require(row==null && leadActor.origin==cafeImported &&
            leadActor.meshes.isNotEmpty() && slots.any {it.actor===leadActor}){"请重新选择演员槽位"}
        message="正在读取咖啡厅互动…"
        val scene=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            val target=leadActor ?: if(row==null)requireNotNull(existing){"请选择学生"} else web.catalogActor(row)
            when{
                preset!=null->web.cafePreset(target,preset)
                entry!=null->web.cafeOfficial(target,entry,variant,language,partnerIds,partnerActors)
                else->requireNotNull(pack).cafeCustom(target)
            }
        }
        requireCafeCapacity(slot,slots,scene.partners.size)
        val edits=(slot.playback?.edits ?: RigEdits()).copy(lockedRoot=scene.locked,secondary="",overrides=emptyMap(),
            hidden=slot.playback?.takeIf {it.actor.nodes===scene.lead.actor.nodes}?.edits?.hidden.orEmpty())
        val lead=scene.lead
        val p=RigPlayback(lead.actor,lead.driver,lead.animation,edits)
        p.pose(0f)
        val partners=scene.partners.map {part->
            ActorSlot().apply {
                rootBeforeScene=false
                actor=part.actor;driver=part.driver;clipName=part.clip
                playback=RigPlayback(part.actor,part.driver,part.animation,RigEdits(lockedRoot=true)).also {it.pose(0f)}
            }
        }
        slot.rootBeforeScene=slot.ordinaryRoot
        releaseCafe(slot)
        val origin=slot.place
        slot.place=cafePlacement(origin,lead.offset)
        slot.socket=null;slot.jointClips=null;slot.jointIdentity=null;slot.jointInstruments=emptySet()
        slot.externalClips=emptyMap()
        slot.hiddenProps.clear()
        slot.actor=lead.actor;slot.driver=lead.driver;slot.clipName=lead.clip;slot.playback=p
        slot.reconcileEquipment(lead.driver)
        scene.prop?.let {it.place=origin.copy(pitch=0f,roll=0f);props+=it}
        partners.forEachIndexed {i,partner->partner.place=cafePlacement(origin,scene.partners[i].offset);slots+=partner}
        slot.cafe=CafeMount(scene.prop,partners.map {it to requireNotNull(it.driver)},origin,slot.place,scene.exclude,
            cafeSelection(entry,preset,pack,cafePacks,variant,partnerIds))
        toggleClipChain(false)
        timelines=emptyList();message=scene.status
        played()
    }
    fun furniture(uris:List<android.net.Uri>)=work {
        mountFurniture(readFurnitureUris(uris))
    }
    private suspend fun mountFurniture(bundle:Furniture){
        if(bundle.student!=null){
            val a=requireNotNull(actor){"家具包包含角色动作，请先选择演员 A"}
            require(bundle.clip.isNotBlank() && bundle.clip in bundle.student.clips){"自定义家具包缺少学生动作"}
            val edits=(playback?.edits ?: RigEdits()).copy(lockedRoot=bundle.locked,secondary="",overrides=emptyMap())
            setScene(a,bundle.student,bundle.clip,keepDriver=false,editsOverride=edits)
            val base=currentSlot.place
            currentSlot.socket=null
            currentSlot.jointInstruments=emptySet()
            bundle.prop.place=base.copy(pitch=0f,roll=0f)
            currentSlot.place=cafePlacement(base,bundle.place)
            toggleClipChain(false)
        }
        if(bundle.student==null)bundle.prop.place=bundle.place
        props+=bundle.prop;message="已载入家具 · ${bundle.prop.label}"
    }
    fun propClip(prop:SceneProp,clip:String)=work {
        val p=withContext(Dispatchers.Default){propMotion(prop.rig,clip)}
        prop.clip=clip;prop.motion=p
    }
    internal fun libraryProp(row:org.json.JSONObject,mesh:String,withMotion:Boolean,done:(SceneProp?)->Unit)=work(replace=true) {
        requireCurrentStage()
        val id=row.getString("id")
        val source=web.wikiCatalog.first {it.getString("id")==id}
        val model=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            val key=web.localKey(source)
            actor?.takeIf {it.key==key && it.origin=="${active?.region?.name}/${active?.version}"} ?: web.catalogActor(source)
        }
        val requested=row.getString("clip")
        val clip=model.matchingClip(requested)
            ?: if(withMotion)error("${active?.region?.label} · $id · 缺少动作 $requested") else ""
        if(withMotion){
            val target=actor ?: model
            val edits=currentSlot.ordinaryEditsFor(target).copy(lockedRoot=true,overrides=emptyMap())
            setScene(target,model,clip,keepDriver=false,editsOverride=edits)
            currentSlot.socket=null
            done(null)
        }else{
            val prop=withContext(Dispatchers.Default){borrowedProp(model,mesh,clip)}
            props+=prop;done(prop)
        }
        message="$id · $clip"
    }
    internal fun loadDriverProps(done:()->Unit)=work {
        val slot=currentSlot
        val p=requireNotNull(slot.playback)
        val full=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            requireNotNull(p.driver.loadModel){"动作文件缺少演员模型"}.invoke().also {
                require(it.meshes.isNotEmpty()){"动作文件缺少演员模型"}
            }
        }
        val next=withContext(Dispatchers.Default){
            val rebound=RigPlayback(p.actor,full,p.animation,p.edits)
            if(rebound.animation!==p.animation)rebound.animation.requireUsableOrdinaryTake()
            rebound
        }
        if(slot===currentSlot && slot.playback===p){
            if(p.animation is CafeTrack)transferLoadedCafeDriver(slots,slot,p,full)
            slot.driver=full
            slot.playback=next
            done()
        }
    }
    internal fun borrowMesh(model:NativeActor,group:String,done:(SceneProp)->Unit)=work {
        val prop=withContext(Dispatchers.Default){borrowedProp(model,group,"")}
        props+=prop;message=prop.label;done(prop)
    }
    private suspend fun readGlb(uri:android.net.Uri,motionOnly:Boolean,appendTo:NativeActor?=null)=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
        val app=getApplication<Application>()
        require(uri.isLocalDocumentResult()){"请选择本机文件"}
        val label=displayName(app,uri).removeSuffix(".glb")
        val reader=openGlbDocument(app.cacheDir){requireNotNull(app.contentResolver.openInputStream(uri))}
        fun full()=reader.read(label).apply {origin="外部 GLB"}
        when {
            appendTo!=null -> reader.readForDriver(label,appendTo).apply {origin="外部 GLB"}
            motionOnly -> reader.read(label,true).apply {origin="外部 GLB";loadModel=::full}
            else -> full()
        }
    }
    fun importClips(uri:android.net.Uri,opened:()->Unit)=work(replace=true,clipPick=true,onPicked=opened){
        val a=requireNotNull(actor){"请先选择角色 A"}
        val b=requireNotNull(driver)
        val model=readGlb(uri,true,appendTo=b)
        val added=appendGlbClips(b,currentSlot.externalClips,model)
        setScene(a,b,added.selected,external=added.external)
        rememberDocument(uri,model,false)
        message="导入 GLB 动作 · ${model.clips.size} 条 · 当前绑定 ${playback?.animation?.animatedNodes?.size ?: 0} 个节点"
    }
    fun importGlb(uri:android.net.Uri,isActor:Boolean,borrow:Boolean=false,onPicked:(()->Unit)?=null) = work(replace=true,onPicked=onPicked) {
        val rig=try {readGlb(uri,!isActor && !borrow && !currentSlot.needsDriverEquipment)}
            catch(e:java.io.FileNotFoundException){documents.removeAll {it.document==uri};throw IllegalArgumentException("请重新选择本机文件",e)}
            catch(e:SecurityException){documents.removeAll {it.document==uri};throw IllegalArgumentException("请重新选择本机文件",e)}
        when {
            borrow->selectDonor(rig)
            isActor && retainPerformance(rig)->Unit
            else->{
                val a=if(isActor)rig else requireNotNull(actor) { "请先选择角色 A" }
                val b=if(isActor)driver ?: rig else rig
                setScene(a,b,if(isActor)clipName else "")
                message="已载入外部 GLB · ${rig.key}"
            }
        }
        rememberDocument(uri,rig,isActor || borrow)
    }
    private suspend fun retainPerformance(target:NativeActor):Boolean {
        val current=playback ?: return false
        val slot=currentSlot
        if(slot.recast!=null || current.animation is RecastTrack || slot.cafe!=null || current.animation is CafeTrack){
            require(target.canRecastCafeWith(current.driver,active,current.actor)){"请选择当前服演员"}
            slot.pickup?.recast(target)?.let {slot.pickup=it;message="已换人 · "+target.key;return true}
            val next=withContext(Dispatchers.Default){rebindPerformance(slot,target)}
            slot.actor=target;slot.playback=next
            slot.cafe=slot.cafe?.forCafeActor(target,current.driver)
            message="已换人 · "+target.key
            return true
        }
        if(current.animation !is ShotCamera && (current.animation as? ClipChain)?.joint!=true)return false
        require(target.canRecastCafeWith(current.driver,active,current.actor)){"请选择当前服演员"}
        presentCut(target,current.driver,clipName,current.animation)
        adjust(requireNotNull(playback).edits.copy(exCamera=current.edits.exCamera,exEffects=current.edits.exEffects,
            eyeSource=current.edits.eyeSource,mouthSource=current.edits.mouthSource,faceDonor=current.edits.faceDonor))
        return true
    }

    fun selectFaceModel(row:org.json.JSONObject)=work(replace=true,resource="${row.optString("id")} · 面部") {
        requireCurrentStage()
        val p=playback ?: return@work
        val face=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
            val donor=if(row.has("cutins"))web.actor(row,false) else web.catalogActor(row)
            requireNotNull(web.loadFace(donor)){"${active?.region?.label} · ${donor.key} · 缺少面部贴图"}
        }
        if(playback===p)adjust(p.edits.copy(faceDonor=face))
    }
    fun adjust(edits:RigEdits) {
        val p=playback ?: return
        val next=RigPlayback(p.actor,p.driver,p.animation,edits)
        if(currentSlot.rootBeforeScene!=null && p.edits.lockedRoot!=edits.lockedRoot)
            currentSlot.rootBeforeScene=edits.lockedRoot
        playback=next
    }
    fun swap() = work {
        val a=actor ?: return@work
        val b=driver ?: return@work
        val model=if(b.meshes.isNotEmpty())b else withContext(Dispatchers.IO){requireNotNull(b.loadModel){"动作文件缺少演员模型"}.invoke()}
        val current=cleanClip(clipName.substringAfterLast(" → ")).removePrefix(cleanClip(b.key)+"_")
        val match=a.matchingClip(current)
        setScene(model,a,match.orEmpty())
    }
    fun selectClip(name:String,opened:()->Unit={})=work(replace=true,clipPick=true,onPicked=opened,resource="${driver?.key} · $name") {
        val a=requireNotNull(actor)
        val b=requireNotNull(driver)
        require(name in currentSlot.externalClips || name in b.clips){"${b.origin} · ${b.key} · 缺少动作 $name"}
        require(!isKnownLocalArisCameraPick(b.key,b.origin,name,name in currentSlot.externalClips)) {ordinaryExCameraNotice}
        // The ordinary commit tears down a mount. Replaying its current synthetic clip
        // only needs the picker's successful playOpened() callback, not a scene change.
        if(!currentSlot.replaysCafe(name))setScene(a,b,name,fromOrdinaryPicker=true)
    }
    private suspend fun setScene(a:NativeActor,b:NativeActor,requested:String,keepDriver:Boolean=b===driver,
                                 external:Map<String,RigClip> = if(keepDriver)currentSlot.externalClips else emptyMap(),
                                 editsOverride:RigEdits?=null,fromOrdinaryPicker:Boolean=false) {
        val slot=currentSlot
        val previous=slot.playback
        val ordinary=slot.ordinaryEditsFor(a)
        val available=b.clips+external
        val clips=available.keys.filterNot {it.contains("cutin",true) && it !in external}
        val preferred=requested.takeIf {it in available} ?: b.matchingClip("Normal_Idle") ?: clips.firstOrNull()
            ?: "静止"
        val member=slot.jointClips.takeIf {keepDriver && requested !in external}
        val local=active?.let {catalog->"${catalog.region.name}/${catalog.version}"}
        val chain=chainStartEnd
        val (name,p)=kotlinx.coroutines.runInterruptible(Dispatchers.Default) {
            fun open(key:String):SampledAnimation {
                val first=available[key]?.open?.invoke(b) ?: restPose
                if(key in external)require(first.animatedNodes.isNotEmpty()){"GLB 动作与当前动作 B 的骨架不匹配（0 个有效节点）"}
                val inFormation=member?.first==key
                val next=if(inFormation)listOfNotNull(member?.second?.takeIf {it.isNotBlank() && it!=key})
                    else followingClips(key,clips,b.key)
                val motion=if(next.isEmpty() && !inFormation)first else
                    ClipChain(listOf(first)+next.map {available.getValue(it).open(b)},joint=inFormation,enabled=chain)
                if(!inFormation && editsOverride==null && key !in external && next.none {it in external} &&
                    local!=null && a.origin==local && b.origin==local)motion.markOrdinaryTakes()
                return motion
            }
            val fallback=!fromOrdinaryPicker && requested !in available && editsOverride==null && member==null &&
                external.isEmpty() && clips.isNotEmpty() && local!=null && b.origin==local
            val (chosen,motion)=if(fallback)b.defaultOrdinaryTake(preferred,clips,a,::open) else {
                val take=open(preferred)
                if(editsOverride==null && preferred !in external && (fromOrdinaryPicker || local!=null && b.origin==local))
                    take.requireUsableOrdinaryTake()
                preferred to take
            }
            chosen to RigPlayback(a,b,motion,editsOverride ?: ordinary).also {it.pose(0f)}
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(slot===currentSlot && previous===slot.playback){"请重新选择演员槽位"}
        // The timeline switch may have changed while this clip was decoding.
        val pendingChain=p.animation as? ClipChain
        if(chainStartEnd && pendingChain!=null && !pendingChain.enabled && !pendingChain.joint && editsOverride==null)
            pendingChain.copy(enabled=true).requireUsableOrdinaryTake()
        slot.rootBeforeScene=if(editsOverride!=null)ordinary.lockedRoot else null
        releaseCafe(slot)
        if(!keepDriver)slot.hiddenProps.clear()
        currentSlot.externalClips=external
        currentSlot.jointClips=member
        if(member==null){
            currentSlot.jointIdentity=null
            currentSlot.jointInstruments=emptySet()
        }
        actor=a;driver=b;clipName=name;playback=p
        currentSlot.reconcileEquipment(b)
        updateClipChains(slots,chainStartEnd)
    }
    override fun onCleared() {
        updates.close()
        adb.close()
        super.onCleared()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ResourceScreen(studio: ResourceModel, close: ()->Unit, authorize: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val ready = !studio.busy
    val scan = studio.scan
    val active = studio.active
    val bundles = remember(active, search) {
        if (search.isBlank()) active?.bundles.orEmpty()
        else active?.bundles.orEmpty().filter { it.path.contains(search.trim(), ignoreCase = true) }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Label("本机游戏资源",style=MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, LocalLabels.current.text("返回工作台"))
                    }
                },
            )
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {ModelRefreshSettings(studio)}
            if (!studio.connected) item {
                OutlinedCard {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(authorize,enabled=ready){Label("通过 Shizuku 授权读取")}
                    }
                }
            } else item {
                Glass(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp)){Row {Text("●  ",color=Emerald);Label(LocalLabels.current.text("已连接")+" · "+(active?.region?.label ?: ""),style=MaterialTheme.typography.titleMedium)}
                active?.let {Label("资源版本 "+it.version+" · "+it.bundles.count {b->b.available}+"/"+it.bundles.size)}
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(studio::refresh, enabled = ready) { Label("刷新资源") }
                    TextButton(studio::disconnect, enabled = ready) { Label("断开连接") }
                }}}
            }
            item {
                if (studio.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if(studio.busy)TextButton(studio::cancelLoad){Label("取消加载")}
                Label("只读游戏资源包和资源目录，不读取账号或存档。",style=MaterialTheme.typography.bodySmall)
                Label(studio.message, style = MaterialTheme.typography.bodyMedium)
                if(studio.hasPriorGameScene)Label("舞台来自其他服或版本，请先在角色 A 中选择新建舞台",style=MaterialTheme.typography.labelMedium)
                scan?.installed?.forEach { game ->
                    FilterChip(active?.region==game,{studio.chooseRegion(game)},enabled=ready,
                        label={Label("本机${game.label} · ${game.packageId}")})
                }
                if (scan != null && scan.installed.isNotEmpty() && scan.unavailable.isNotEmpty()) {
                    Label(scan.unavailable.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (active != null) {
                item {
                    StudioSearch(search,{search=it},"搜索资源包")
                    Label("点选可检查游戏目录中的文件", style = MaterialTheme.typography.labelMedium)
                }
                items(bundles, key = { "${it.region.name}/${it.path}" }) { bundle ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = ready) { studio.read(bundle) }.padding(vertical = 6.dp)) {
                        Row { Text("●  ",color=if(bundle.available)Emerald else MaterialTheme.colorScheme.outline);Label(bundle.path,style=MaterialTheme.typography.bodyMedium) }
                        Label(if (bundle.available) "${bundle.size} 字节" else "当前服缺少此资源 · 尚未完整下载", style = MaterialTheme.typography.labelSmall)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
