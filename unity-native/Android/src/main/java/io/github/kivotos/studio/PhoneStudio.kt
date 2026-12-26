package io.github.kivotos.studio

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import com.unity3d.player.UnityPlayer
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

internal const val LockedSeatHint="该席位已锁定，可在换件中解锁"

internal class PhoneStudio(val activity: StudioActivity) {
    val prefs = activity.getSharedPreferences("studio",0)
    val performance=StudioPerformance(activity)
    val look=PhoneLook(this)
    val music=PhoneMusic.get(activity).also {it.attached=true}
    val files=music.files
    var dark by mutableStateOf(prefs.getBoolean("dark",false))
    var language by mutableStateOf(prefs.getString("lang","zh")!!)
    var graphics by mutableStateOf("")
    var gpu by mutableStateOf("")
    var hints by mutableStateOf<Boolean?>(null)
    var waitingForView=false
    var notice by mutableStateOf("请启动 Shizuku 并授权读取本机资源")
    var service by mutableStateOf("未启动")
    var requestedRegion:GameRegion?=null
    var installed by mutableStateOf(files.installedGames().keys.toList())
    var region by mutableStateOf(installed.firstOrNull { it.name==prefs.getString("region","") }
        ?: installed.firstOrNull() ?: GameRegion.JAPAN)
    var version by mutableStateOf("")
    var scanningRegion by mutableStateOf<GameRegion?>(null)
        private set
    val scanning get()=scanningRegion!=null
    var catalog by mutableStateOf<GameCatalog?>(null)
    val store=IndexStore(activity)
    val portraits=mutableStateMapOf<Int,ImageBitmap?>()
    private val portraitOrder=ArrayDeque<Int>()

    fun portrait(id:Int,displayWidth:Int) {
        if(id in portraits || graphics.isEmpty())return
        val item=index?.resources?.get(id)?:return
        val owner=item.files.first()
        portraits[id]=null
        val job=JSONObject().put("id",id).put("displayWidth",displayWidth).put("region",region.slug).put("path",owner.path)
            .put("asset",item.path).put("size",owner.size)
        UnityPlayer.UnitySendMessage("Studio","Portrait",job.toString())
    }

    fun keepPortrait(id:Int,image:ImageBitmap) {
        portraits[id]=image
        portraitOrder.addLast(id)
        if(portraitOrder.size>(if(performance.light)32 else 64)){
            val actors=index?.actors
            val a=actors?.get(role.body)?.optInt("portrait")
            val b=actors?.get(role.source)?.optInt("portrait")
            val evict=portraitOrder.first {it!=a && it!=b}
            portraitOrder.remove(evict)
            portraits.remove(evict)
        }
    }

    private var viewport=""
    fun setViewport(x:Float,y:Float,width:Float,height:Float){
        val rect="""{"x":$x,"y":$y,"z":$width,"w":$height}"""
        if(rect==viewport || graphics.isEmpty())return
        viewport=rect
        UnityPlayer.UnitySendMessage("Studio","SetViewport",rect)
    }

    val export=PhoneExport(this)
    var index by mutableStateOf<MobileIndex?>(null)
    var endpoint by mutableStateOf(prefs.getString("endpoint",indexEndpoint)!!)
    var updating by mutableStateOf(false)
    var updateNote by mutableStateOf("")
    var revision by mutableIntStateOf(store.builtIn(region).getInt("revision"))
    var cast by mutableStateOf(listOf(CastRole()))
    var seat by mutableIntStateOf(0)
    var role:CastRole
        get()=cast[seat]
        set(value){cast=cast.toMutableList().also {it[seat]=value}}
    private data class CastStep(val actors:List<CastRole>,val seat:Int)
    private val history=mutableStateListOf<CastStep>()
    private var pendingEdit:CastStep?=null
    val canUndo get()=history.isNotEmpty()

    private fun clearEdits(){
        pendingEdit=null
        history.clear()
    }
    fun finishEdit(){
        val step=pendingEdit?:return
        pendingEdit=null
        if(step.actors==cast)return
        if(history.size==15)history.removeAt(0)
        history.add(step)
    }
    private fun editCast(next:List<CastRole>,continuous:Boolean=false){
        if(next==cast)return
        if(!continuous)finishEdit()
        // CastRole and its nested values are replaced, never mutated in place.
        if(pendingEdit==null)pendingEdit=CastStep(cast,seat)
        cast=next
        if(!continuous)finishEdit()
    }
    fun editRole(next:CastRole,continuous:Boolean=false){
        if(next!=role)editCast(cast.toMutableList().also {it[seat]=next},continuous)
    }
    fun undo(){
        if(loading)return
        finishEdit()
        if(!canUndo)return
        val step=history.removeAt(history.lastIndex)
        cast=step.actors
        seat=step.seat
        open()
    }
    var lockedSeats by mutableStateOf(emptySet<Int>())
    var afterEx by mutableStateOf(false)
    var skill by mutableIntStateOf(0)
    var cut by mutableStateOf<JSONObject?>(null)
    var stage by mutableStateOf<JSONObject?>(null)
    var group by mutableStateOf<JSONObject?>(null)
    var imports by mutableStateOf(emptyList<ImportedRig>())
    val groupKind get()=group?.optString("kind")
    val propOnly get()=groupKind=="prop" && group?.optBoolean("only")==true
    private class BeforeProp(s:PhoneStudio) {
        val cast=s.cast
        val seat=s.seat
        val locked=s.lockedSeats
        val group=s.group
        val imports=s.imports
        val stage=s.stage
        val segment=s.segment
        val cut=s.cut
        val afterEx=s.afterEx
        val skill=s.skill
        val bones=s.bones
        val time=s.now
        val playing=s.playing
        val actor=if(s.fixed || s.role.body==0)null else s.role
    }
    private var beforeProp:BeforeProp?=null
    val mountTarget get()=if(groupKind=="prop")beforeProp?.actor else role.takeUnless {fixed || it.body==0}
    val mountBones get()=beforeProp?.bones?:bones
    val editable get()=groupKind=="team" || groupKind=="joint"
    var pickAddedSeat by mutableStateOf(false)
    var segment by mutableIntStateOf(-1)
    val fixed get()=stage!=null && stage!!.items("roles").isEmpty() || groupKind=="object" || groupKind=="local" && role.body==0
    var seatParts by mutableStateOf(emptyList<JSONObject>())
    private fun nodes(key:String):List<String>{
        val array=seatParts.getOrNull(seat)?.optJSONArray(key)?:return emptyList()
        return List(array.length()){array.getString(it)}
    }
    val parts get()=nodes("renderers")
    val defaultHiddenParts get()=nodes("defaultHidden").toSet()
    val bones get()=nodes("bones")
    val motionBones get()=nodes("drivers")
    var loading by mutableStateOf(false)
    var tuningSeat=-1
    var status by mutableStateOf("")
    var ready by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var now by mutableFloatStateOf(0f)
    var duration by mutableFloatStateOf(0f)
    var speed by mutableFloatStateOf(1f)
    var looping by mutableStateOf(true)
    var dynamics by mutableStateOf(true)
    var dragging=false
    var formationClip by mutableIntStateOf(0)
    var refresh=false
    @Volatile var payload=""
    var panel by mutableStateOf("资源与设置")
    var side by mutableStateOf("身体")
    var camera by mutableIntStateOf(0)
    var renderedPerformance by mutableStateOf(false)
    val cinema get()=ready && renderedPerformance && camera==0
    var drawer by mutableIntStateOf(1)
    var motionTab by mutableStateOf("EX 演出")
    var stageTab by mutableStateOf("三维演出")
    var pickingPart by mutableStateOf(false)
    var advanced by mutableStateOf(false)
    val hasSeats get()=stage!=null || group!=null || cast.size>1
    var left by mutableStateOf(true)
    var right by mutableStateOf(false)
    var full by mutableStateOf(false)
    var locks by mutableStateOf(emptySet<String>())
    var favorites by mutableStateOf(prefs.getStringSet("favorites",emptySet())!!.toSet())
    var recent by mutableStateOf(prefs.getString("recent","")!!.split(",").mapNotNull {it.toIntOrNull()})
    var help by mutableStateOf(false)
    private var scan: Job? = null

    fun binderReady() {
        if (Shizuku.checkSelfPermission()==0) connect()
        else { service="等待授权"; notice="点击连接，在 Shizuku 弹窗中允许读取游戏资源" }
    }

    fun disconnected() {
        scan?.cancel()
        files.disconnect()
        service="已断开"
        notice="请启动 Shizuku，再点连接"
    }

    fun connect(chosen:GameRegion?=null, force:Boolean=false) {
        if (scanning || loading) return
        if (!Shizuku.pingBinder()) { notice="请先在 Shizuku 中启动服务"; return }
        if (Shizuku.checkSelfPermission()!=0) { requestedRegion=chosen; Shizuku.requestPermission(42); return }
        scanningRegion=chosen?:region
        scan=activity.lifecycleScope.launch {
            try {
                notice="正在连接 Shizuku"
                files.connect()
                service="已连接"
                installed=files.installedGames().keys.toList()
                check(installed.isNotEmpty()) { "未检测到国服或日服，请先安装并下载游戏资源" }
                val target=chosen ?: region.takeIf { it in installed } ?: installed.first()
                scanningRegion=target
                notice="正在读取"+target.label+"资源清单"
                val result=withContext(performance.catalog) {
                    val lease=checkNotNull(files.authorizedAssetLease()) { "Shizuku 连接已断开" }
                    val cache=LocalRefreshCache(activity.cacheDir)
                    val current=when (val found=refreshLocalCatalog(lease,target,if(force)null else cache.read(target),force=force)) {
                        is LocalRefreshResult.Deferred -> error(found.reason.label)
                        is LocalRefreshResult.Updated -> found.baseline.also { cache.write(it) }
                        is LocalRefreshResult.Unchanged -> found.baseline
                    }
                    current.catalog to merge(current.catalog,store.read(target))
                }
                version=activity.packageManager.getPackageInfo(target.packageId,0).versionName.orEmpty()
                region=target
                prefs.edit().putString("region",region.name).apply()
                bind(result.first,result.second)
                checkUpdate(true)
            } catch (e:CancellationException) { throw e }
              catch (e:Exception) { notice=e.message ?: e.javaClass.simpleName }
            finally { scanningRegion=null }
        }
    }

    fun merge(local:GameCatalog,data:JSONObject):MobileIndex {
        val lib=MobileIndex(local.region,data,local,files.playerCatalog(local.region))
        val lease=files.authorizedAssetLease()
        if(lease!=null)lib.downloaded=lib.music.map {it.trackPath()}.distinct().chunked(96).flatMap { paths->
            lease.marks(local.region,emptyList(),paths).filterValues { (it?.size?:0)>0 }.keys
        }.toSet()
        return lib
    }
    fun bind(local:GameCatalog,merged:MobileIndex) {
        val changed=catalog?.region!=local.region
        if(changed)clearEdits()
        music.bind(merged)
        catalog=local
        revision=merged.revision
        portraits.clear()
        portraitOrder.clear()
        index=merged
        refresh=true
        if((changed || role.body !in merged.actors) && !(groupKind=="local" && role.body==0)){
            if(ready){
                loading=true
                UnityPlayer.UnitySendMessage("Studio","OpenTake","close")
            }
            solo(CastRole())
            ready=false
            right=false
            side="身体"
        }
        notice="已读取 ${local.bundles.count { it.available }} 个本机资源包 · 资源版本 "+local.version
        pickingPart=false
        panel=if(merged.actors.isEmpty())"资源与设置" else "角色"
        if(openMusicWhenReady)showMusic()
    }

    fun checkUpdate(auto:Boolean=false) {
        if(updating)return
        val target=region
        val local=catalog
        if(!auto)prefs.edit().putString("endpoint",endpoint.trim()).apply()
        updating=true
        updateNote="正在检查 GitHub"
        activity.lifecycleScope.launch {
            try {
                var next:MobileIndex?=null
                val latest=withContext(performance.catalog) {
                    val rev=index?.revision ?: store.read(target).getInt("revision")
                    activity.runOnUiThread {if(region==target)revision=rev}
                    store.update(target,endpoint.trim(),rev,{data->
                        if(local!=null)next=merge(local,data)
                    }){ note->activity.runOnUiThread {if(region==target)updateNote=note} }
                }
                if(latest!=null && region==target) {
                    revision=latest.getInt("revision")
                    if(catalog===local && next!=null)index=next
                }
            } catch(e:CancellationException){ throw e }
              catch(e:Exception){
                val reason=when(e){
                    is java.net.UnknownHostException,is java.net.ConnectException->"无法连接索引服务器"
                    is java.net.SocketTimeoutException->"检查索引超时"
                    else->e.message?:e.javaClass.simpleName
                }
                if(region==target)updateNote=(if(auto)"沿用本地索引 · " else "更新失败，已保留本地索引 · ")+reason
            } finally {
                updating=false
                if(region!=target)checkUpdate(true)
            }
        }
    }

    fun open(at:Float=now,run:Boolean=playing || !ready) {
        val lib=index
        if(lib==null && imports.isEmpty())return
        if(role.body==0 && stage==null && group==null || loading)return
        if(graphics.isEmpty()){waitingForView=true;status="请稍候，正在启动 Unity";return}
        loading=true
        status="正在准备资源"
        try {
            val request=lib?.take(if(fixed)emptyList() else cast,cut,if(afterEx)skill else 0,stage,segment,group)
                ?:JSONObject().put("region","local").put("group",group).also { o->
                    for(name in listOf("actors","actions","files","entries","roles","slots"))o.put(name,JSONArray())
                }
            payload=request.put("imports",JSONArray(imports.map {it.json()}))
                .put("time",at).put("playing",run).put("speed",speed)
                .put("master",music.level).put("fxLevel",music.effects).put("voiceLevel",music.voice).put("bgmLevel",music.bgm)
                .put("loop",looping).put("dynamics",dynamics).put("refresh",refresh).toString()
            refresh=false
            UnityPlayer.UnitySendMessage("Studio","OpenTake","")
        } catch(e:Exception){loading=false; status=e.message?:e.javaClass.simpleName}
    }

    private var openMusicWhenReady=false
    var musicRequest by mutableIntStateOf(0)
    fun showMusic(){
        openMusicWhenReady=index==null
        if(openMusicWhenReady)return
        full=false
        help=false
        right=false
        if(export.visible && !export.busy && !export.cropping)export.close()
        browse("音乐")
        drawer=2
        musicRequest++
    }

    fun browse(name:String,slot:String="身体",part:Boolean=false){
        pickAddedSeat=false
        panel=name
        side=slot
        pickingPart=part
        left=true
        if(name=="动作" || name=="EX 演出")motionTab=name
        if(name in stageTabs)stageTab=name
        if(drawer==0)drawer=1
    }

    fun selectSeat(i:Int) {
        finishEdit()
        seat=i
        if(pickingPart)browse("换件") else side="身体"
        if(i in lockedSeats)status=LockedSeatHint
        else if(status==LockedSeatHint)status=""
    }

    fun choose(id:Int) {
        val lib=index ?: return
        if(loading)return
        recent=(listOf(id)+recent.filterNot {it==id}).take(30)
        prefs.edit().putString("recent",recent.joinToString(",")).apply()
        if(propOnly)restorePreview()
        if(fixed)solo(CastRole())
        val before=role
        val idle=lib.actions[id]?.firstOrNull()?:0
        if(side=="动作来源"){
            if(motionTab=="EX 演出"){
                val ex=lib.ex.firstOrNull {it.getInt("root")==id}
                if(ex!=null){
                    browse("EX 演出")
                    openCut(ex,carry=before.takeIf {it.body in lib.actors})
                    return
                }
            }
            val motion=before.copy(body=before.body.takeIf {it in lib.actors}?:id,source=id,clip=idle,next=0)
            if(editable)role=motion else solo(motion)
            browse("动作")
            open(0f,true)
            return
        }
        val next=when(side) {
            "头部"->role.copy(head=id)
            "眼睛"->role.copy(eyeSource=id)
            "口型"->role.copy(mouthSource=id)
            "武器"->role.copy(weapon=id,hideWeapon=false)
            "光环"->role.copy(halo=id,hideHalo=false)
            else->if(role.source==0 && !hasSeats)CastRole(id,id,idle) else role.copy(body=id)
        }
        val chosen=if(side=="身体")exWeapon(next,before) else next
        if(before.body==0)role=chosen else editRole(chosen)
        if(pickingPart){browse("换件");left=false;right=true;look.panel=false}
        open(if(role.source==before.source)now else 0f)
    }

    private fun restorePreview():BeforeProp? {
        val previous=beforeProp
        if(previous==null){solo(CastRole());return null}
        beforeProp=null
        cast=previous.cast
        seat=previous.seat
        lockedSeats=previous.locked
        group=previous.group
        imports=previous.imports
        stage=previous.stage
        segment=previous.segment
        cut=previous.cut
        afterEx=previous.afterEx
        skill=previous.skill
        return previous
    }

    fun mount(person:CastRole,withMotion:Boolean=false){
        if(loading)return
        val previous=if(groupKind=="prop")restorePreview() else null
        if(withMotion && !editable)solo(person) else editRole(person)
        when {
            withMotion->open(0f,true)
            previous!=null->open(previous.time,previous.playing)
            else->open()
        }
    }

    fun unmount(){
        val target=mountTarget?:return
        mount(target.copy(prop=0,mount="",meshes=emptyList()))
    }

    fun exitPerformance(){
        if(loading)return
        if(groupKind=="prop"){
            val previous=restorePreview()
            if(previous!=null && (role.body!=0 || stage!=null || group!=null)){
                open(previous.time,previous.playing)
            }else{
                ready=false
                loading=true
                UnityPlayer.UnitySendMessage("Studio","OpenTake","close")
                browse("角色")
            }
            return
        }
        val lib=index
        val body=role.body.takeIf {lib?.actors?.containsKey(it)==true}
            ?:recent.firstOrNull {lib?.actors?.containsKey(it)==true}
            ?:lib?.actors?.keys?.firstOrNull()
        if(body==null){
            solo(CastRole())
            loading=true
            UnityPlayer.UnitySendMessage("Studio","OpenTake","close")
            browse("资源与设置")
            return
        }
        val source=role.source.takeIf {!lib?.actions?.get(it).isNullOrEmpty()}?:body
        val clip=role.clip.takeIf {lib?.actions?.get(source)?.contains(it)==true}?:lib?.actions?.get(source)?.firstOrNull()?:0
        val model=if(role.body==body)role else CastRole(body)
        solo(model.at(CastRole(body,source,clip)))
        browse("角色")
        open(0f,playing)
    }

    fun actorName(id:Int)=index?.actors?.get(id)?.title(language)?:
        index?.people?.get(id)?.title(language)?:"—"
    fun solo(person:CastRole){
        clearEdits()
        beforeProp=null
        pickAddedSeat=false
        seat=0
        cast=listOf(person)
        cut=null
        stage=null
        group=null
        imports=emptyList()
        segment=-1
        lockedSeats=emptySet()
        afterEx=false
        skill=0
    }
    private fun exWeapon(r:CastRole,previous:CastRole):CastRole {
        if(cut==null)return r
        val weapon=when {
            "武器" in locks->previous.weapon.takeIf {it!=0}?:previous.body
            r.weapon==previous.source->0
            else->r.weapon
        }
        if(weapon!=0 || r.body==r.source || r.hideWeapon)return r.copy(weapon=weapon)
        val rig=index?.actors?.get(r.source)?.optString("rig").orEmpty()
        return r.copy(weapon=if(rig.contains("\"part\":\"weapon\""))r.source else 0)
    }

    fun openCut(ex:JSONObject,reset:Boolean=false,carry:CastRole?=null){
        if(loading)return
        beforeProp=null
        motionTab="EX 演出"
        if(!reset) {
            clearEdits()
            afterEx=false
            skill=index?.battles(ex)?.firstOrNull()?:0
            lockedSeats=emptySet()
        }
        cut=ex
        imports=emptyList()
        stage=null
        group=null
        segment=-1
        side="身体"
        val actors=ex.items("roles").map {slot->
            val id=slot.getInt("actor")
            CastRole(id,id,index?.actions?.get(id)?.firstOrNull()?:0)
        }
        if(reset)editCast(actors) else cast=actors
        seat=0
        if(carry!=null)role=exWeapon(carry.at(role),carry)
        right=cast.size>1
        look.panel=false
        if(right)left=false
        open(if(reset)now else 0f,!reset || playing)
    }

    fun openStage(scene:JSONObject,part:Int=-1,reset:Boolean=false){
        if(loading)return
        val same=stage===scene
        if(!same || reset){
            if(!same)solo(CastRole())
            stage=scene
            val actors=scene.items("roles").map {slot->
                val id=slot.getInt("actor")
                CastRole(id,id)
            }.ifEmpty {listOf(CastRole())}
            if(same)editCast(actors) else cast=actors
            seat=0
            side="身体"
        }
        segment=part
        right=false
        left=false
        open(if(reset)now else 0f,!reset || playing)
    }

    private fun randomPool()=index?.actors?.values.orEmpty()
        .filter {it.optString("rigKind")=="biped" && it.optString("kind")=="student"}

    fun randomSeats(){
        val pool=randomPool()
        if(pool.isEmpty()||loading)return
        editCast(cast.mapIndexed {i,item->if(i in lockedSeats)item else exWeapon(CastRole(body=pool.random().id()).at(item),item)})
        open()
    }

    fun swapSeat(other:Int){
        if(loading || seat in lockedSeats || other in lockedSeats)return
        val a=role
        val b=cast[other]
        editCast(cast.toMutableList().also { it[seat]=exWeapon(b.at(a),b);it[other]=exWeapon(a.at(b),a) })
        open()
    }

    fun saveCast(){
        val data=JSONObject().put("cast",JSONArray(cast.map {it.json()})).put("seat",seat)
            .put("cut",cut?.id()).put("stage",stage?.id()).put("part",segment).put("group",group)
            .put("battle",afterEx).put("skill",skill).put("time",now).put("dynamics",dynamics)
            .put("locks",JSONArray(locks)).put("seats",JSONArray(lockedSeats))
        prefs.edit().putString("cast."+region.slug,data.toString()).apply()
        status="已保存组合"
    }

    fun loadCast(){
        val lib=index?:return
        val saved=prefs.getString("cast."+region.slug,null)
        if(saved==null){status="还没有保存的组合";return}
        val data=JSONObject(saved)
        val ex=lib.ex.find {it.id()==data.optInt("cut")}
        val scene=lib.scenes.find {it.id()==data.optInt("stage")}
        val slots=data.items("cast").map {CastRole.from(it)}
        if((data.has("cut") && ex==null) || (data.has("stage") && scene==null) || slots.isEmpty() ||
            (ex?:scene)?.items("roles")?.size?.let {it!=slots.size}==true){
            status="缺少组合所需的资源"
            return
        }
        solo(slots.first())
        cast=slots
        cut=ex
        stage=scene
        segment=data.getInt("part")
        group=data.optJSONObject("group")
        seat=data.getInt("seat")
        side="身体"
        locks=data.getJSONArray("locks").let {a->List(a.length()){a.getString(it)}.toSet()}
        lockedSeats=data.getJSONArray("seats").let {a->List(a.length()){a.getInt(it)}.toSet()}
        dynamics=data.getBoolean("dynamics")
        val choices=ex?.let(lib::battles).orEmpty()
        skill=data.optInt("skill").takeIf {it in choices}?:choices.firstOrNull()?:0
        afterEx=skill!=0 && data.getBoolean("battle")
        open(data.value("time"),false)
    }

    private fun presetRole(v:JSONObject):CastRole {
        if(v.has("body"))return CastRole.from(v)
        val id=v.getInt("actor")
        return CastRole(id,id,v.optInt("clip"),v.optInt("next"),x=v.value("x"),y=v.value("y"),
            z=v.value("z"),yaw=v.value("yaw"),scale=v.value("scale",1f),flip=v.optBoolean("flip"))
    }

    fun originalSeat():CastRole? {
        val v=(cut?:stage?:group)?.optJSONArray("roles")?.optJSONObject(seat)?:return null
        val id=v.optInt("actor")
        if(id==0 || id==role.body)return null
        return if(cut!=null)CastRole(id,id,index?.actions?.get(id)?.firstOrNull()?:0) else presetRole(v)
    }

    fun openGroup(preset:JSONObject,reset:Boolean=false,models:List<ImportedRig> = if(reset)imports else emptyList()) {
        if(loading)return
        val previous=if(preset.optString("kind")=="prop")beforeProp?:BeforeProp(this) else null
        if(!reset)solo(CastRole())
        beforeProp=previous
        group=preset
        imports=models
        side="身体"
        val actors=preset.items("roles").map(::presetRole).ifEmpty {listOf(CastRole())}
        if(reset)editCast(actors) else cast=actors
        seat=0
        right=false
        left=propOnly || (editable && panel=="同台")
        open(if(reset)now else 0f,!reset || playing)
    }

    fun team(add:Boolean=false,drop:Boolean=false) {
        if(loading)return
        val library=index?:return
        val team=when {
            editable->cast.toMutableList()
            role.source in library.actors && role.clip!=0-> mutableListOf(role)
            else->mutableListOf()
        }
        val initial=if(editable)group!!.items("roles").map(::presetRole).toMutableList() else team.toMutableList()
        val locks=if(editable)lockedSeats else emptySet()
        val removed=if(drop && team.size>1)seat else -1
        if(removed>=0){team.removeAt(removed);initial.removeAt(removed)}
        val keepPlacement=editable && team.size>1
        if(add || team.isEmpty()){
            val id=library.actors.keys.firstOrNull { library.actions[it].orEmpty().isNotEmpty() && team.none {r->r.body==it} }
                ?:library.actors.keys.firstOrNull { library.actions[it].orEmpty().isNotEmpty() }?:return
            team.add(CastRole(id,id,library.actions.getValue(id).first(),x=(team.minOfOrNull {it.x}?:.86f)-.86f))
        }
        solo(CastRole())
        cast=if(keepPlacement)team else team.mapIndexed {i,r->r.copy(x=((team.size-1)*.5f-i)*.86f)}
        seat=if(add)cast.lastIndex else removed.coerceIn(0,cast.lastIndex)
        lockedSeats=if(removed<0)locks else locks.filterNot {it==removed}.map {if(it>removed)it-1 else it}.toSet()
        group=JSONObject().put("kind","team").put("name","自由同台")
            .put("roles",JSONArray(cast.mapIndexed {i,r->
                val original=initial.getOrNull(i)?.at(r)?:r
                original.json().put("actor",original.body)
            }))
        side="身体"
        right=false
        left=panel=="同台"
        pickAddedSeat=add && panel=="同台"
        open(0f,true)
    }

    fun place(person:CastRole,continuous:Boolean=false) {
        if(loading || !ready)return
        editRole(person,continuous)
        UnityPlayer.UnitySendMessage("Studio","PlaceActor",person.json().put("seat",seat).toString())
    }

    fun setPiece(node:String,visible:Boolean) {
        if(loading || !ready)return
        val accessory=node in defaultHiddenParts
        editRole(role.copy(hidden=if(!accessory && !visible)role.hidden+node else role.hidden-node,
            shown=if(accessory && visible)role.shown+node else role.shown-node))
        applyRigEdit(seat)
    }
    fun applyRigEdit(index:Int) {
        UnityPlayer.UnitySendMessage("Studio","ApplyRigEdit",cast[index].json().put("seat",index).toString())
    }
    fun randomCast() {
        val all=randomPool()
        if(all.isEmpty() || loading)return
        fun pick(name:String,id:Int):Int{
            if(name in locks)return id
            val part=when(name){"武器"->"weapon";"光环"->"halo";else->"body"}
            return all.filter {it.getString("rig").contains("\"part\":\"$part\"")}.randomOrNull()?.id()?:id
        }
        val head=role.head.takeIf {it!=0}?:role.body
        editRole(role.copy(body=pick("身体",role.body),head=pick("头部",head),
            weapon=pick("武器",role.weapon.takeIf {it!=0}?:role.body),halo=pick("光环",role.halo.takeIf {it!=0}?:role.body),
            eyeSource=pick("眼睛",role.eyeSource.takeIf {it!=0}?:head),mouthSource=pick("口型",role.mouthSource.takeIf {it!=0}?:head)))
        open()
    }

    fun control(op:String,value:Float=0f,enabled:Boolean=false,x:Float=0f,y:Float=0f) {
        if(!ready || loading)return
        when(op){
            "camera"->camera=value.toInt()
            "orbit","zoom"->if(camera!=4)camera=3
        }
        val input=JSONObject().put("op",op).put("value",value).put("enabled",enabled).put("x",x).put("y",y)
        if(op=="mix")input.put("bgm",music.bgm)
        UnityPlayer.UnitySendMessage("Studio","Transport",input.toString())
    }

    fun media(path:String):android.os.ParcelFileDescriptor {
        check(path in index?.downloaded.orEmpty()){"本机未下载此音乐"}
        return files.openAsset(region,path)
    }

    fun openAsset(path:String):Int {
        val active=checkNotNull(catalog) { "请连接本机游戏" }
        val bundle=active.byName[path.substringAfterLast('/')]
        require(bundle!=null && bundle.available && bundle.path==path) { "本机资源已变化，请刷新 · $path" }
        return files.openAsset(active.region,bundle.gamePath).detachFd()
    }
}
