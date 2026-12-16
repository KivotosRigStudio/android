package io.github.kivotos.studio

import java.lang.ref.WeakReference

/** The index is a hint about this scan, not a compatibility or playback guarantee. */
internal data class CafeNotice @JvmOverloads constructor(
    val label:String,val detail:String="",val blocked:Boolean=true,val hint:String=""
)
internal data class CafeRoster @JvmOverloads constructor(
    val models:Map<String,String?>,val sources:Map<String,String?>,
    val modelHints:Map<String,String> = emptyMap(),val sourceHints:Map<String,String> = emptyMap()
)

/** Keep actor IDs and student motion IDs in separate namespaces, with the same eligibility
 * predicate and wording as the normal model reader. Never infer download state from IDs. */
internal fun GameCatalog.cafeActorRoster(models:Map<String,String>,sources:Map<String,String>):CafeRoster {
    fun resolve(keys:Map<String,String>,hints:MutableMap<String,String>)=keys.mapValues {(id,key)->
        val status=modelStatus(key)
        if(status==LocalModelStatus.READY)key else {
            hints[id]=status.hint
            null
        }
    }
    val modelHints=mutableMapOf<String,String>()
    val sourceHints=mutableMapOf<String,String>()
    return CafeRoster(resolve(models,modelHints),resolve(sources,sourceHints),modelHints,sourceHints)
}

internal data class CafeSelectionCheck(
    val actorId:String?=null,
    val existingOrigin:String?=null,
    val motionSource:String?=null,
    val presetSource:String?=null,
    val partnerPicks:Map<String,String?> = emptyMap(),
    val custom:Boolean=false
) {
    // User-supplied actor + user-supplied pack must still work offline.
    val usesCatalog get()=!custom || actorId!=null

    fun check(catalog:GameCatalog?,roster:CafeRoster?,failed:Boolean=false):List<CafeNotice> = buildList {
        if(!usesCatalog)return@buildList
        if(catalog==null){
            add(CafeNotice("请先授权 Shizuku 并读取本机游戏资源"))
            return@buildList
        }
        if(!custom && actorId==null && existingOrigin!=null && existingOrigin!="外部 GLB" &&
            existingOrigin!="${catalog.region.name}/${catalog.version}")add(CafeNotice("请选择当前服演员"))
        if(roster==null){
            add(if(failed)cafeIndexWarning else CafeNotice("正在核对当前服角色"))
            return@buildList
        }
        if(actorId!=null && roster.models[actorId]==null)add(CafeNotice("当前服缺少所选学生",actorId,hint=roster.modelHints[actorId].orEmpty()))
        if(presetSource!=null && roster.models[presetSource]==null)add(CafeNotice("当前服缺少动作来源",presetSource,hint=roster.modelHints[presetSource].orEmpty()))
        if(motionSource!=null && roster.sources[motionSource]==null)add(CafeNotice("当前服缺少动作来源",motionSource,hint=roster.sourceHints[motionSource].orEmpty()))
        for((seat,pick) in partnerPicks){
            val donor=seat.substringBefore('_')
            // Replacing a partner changes only its visible actor. Its original skeleton is still required.
            if(roster.sources[donor]==null)add(CafeNotice("当前服缺少搭档动作来源",donor,hint=roster.sourceHints[donor].orEmpty()))
            if(pick!=null && roster.models[pick]==null)add(CafeNotice("当前服缺少搭档",pick,hint=roster.modelHints[pick].orEmpty()))
        }
    }
}

internal val cafeIndexWarning=CafeNotice("目录预检失败，播放时重试",blocked=false)
internal data class CafePrefabIndex(val issues:Map<String,CafeNotice>)

/** Only the exact selected prefab address and primary bundle are mandatory at this stage.
 * A missing optional dependency may belong to an unused branch; let the actual reader decide. */
internal fun cafePrefabIndex(catalog:GameCatalog,addresses:Map<String,String>,
                             dependencies:Map<String,List<String>>):CafePrefabIndex {
    val warnings=mutableMapOf<String,CafeNotice>()
    for((id,address) in addresses){
        val files=dependencies[address]
        val owner=files?.firstOrNull()
        val bundle=owner?.let(catalog.byName::get)
        // An unmatched Addressables entry is not evidence of an interrupted download.
        // scanGameSources marks both missing and wrong-size packing-list entries unavailable.
        when {
            files==null->warnings[id]=CafeNotice("当前服目录未匹配此家具",id)
            owner.isNullOrBlank()->warnings[id]=CafeNotice("家具条目缺少主包引用",id)
            bundle==null->warnings[id]=CafeNotice("目录已收录，本机未找到家具主包",id)
            !bundle.available->warnings[id]=CafeNotice("家具主包未下载或不完整",id)
            else->{
                val absent=files.asSequence().distinct().count {catalog.byName[it]?.available!=true}
                if(absent!=0)warnings[id]=CafeNotice("部分家具依赖未就绪",absent.toString(),blocked=false)
            }
        }
    }
    return CafePrefabIndex(warnings.toMap())
}

/** Cache only the small display metadata. A new scan, even with the same revision, invalidates
 * the index. No game bytes, activity, binder or screen references are kept. Calls run off main. */
internal class CafeScanCache<T:Any> {
    private var scan=WeakReference<GameCatalog>(null)
    private var cached:T?=null

    @Synchronized fun read(source:GameCatalog,retry:Boolean=false,load:()->T):T {
        if(!retry && scan.get()===source)cached?.let {return it}
        if(retry && scan.get()===source)cached=null
        val value=load()
        scan=WeakReference(source)
        cached=value
        return value
    }
}

private val rosterCache=CafeScanCache<CafeRoster>()
private val prefabCache=CafeScanCache<CafePrefabIndex>()

internal fun StudioWeb.cafeRoster(source:GameCatalog,retry:Boolean=false):CafeRoster =
    rosterCache.read(source,retry) {
        check(catalog===source)
        fun keys(rows:List<org.json.JSONObject>)=rows.associate {it.getString("id") to actorKey(it)}
        val index=source.cafeActorRoster(keys(wikiCatalog),keys(students))
        check(catalog===source)
        index
    }

internal fun cafePrefabAddress(key:String)="/AddressableAsset/Cafe/$key.prefab"

internal fun StudioWeb.cafePrefabs(source:GameCatalog,retry:Boolean=false):CafePrefabIndex =
    prefabCache.read(source,retry) {
        check(catalog===source)
        val addresses=cafeCatalog.associate {
            val id=it.getString("id")
            id to cafePrefabAddress(cafeKey(id))
        }
        val index=unityDependencyIndex(files.playerCatalog(source.region),source.region,addresses.values.distinct())
        check(catalog===source)
        // If a new catalog format silently fails, let the normal exact-address reader decide.
        check(index.isNotEmpty()){"家具目录未匹配任何地址"}
        cafePrefabIndex(source,addresses,index)
    }


/** Only an explicit picker selection takes precedence over the current slot. Never persist an
 * implicit local default: a GLB loaded later in the same slot must work with an offline pack. */
internal fun cafeLeadId(picked:String,current:NativeActor?,available:Set<String>):String? =
    picked.takeIf {it.isNotBlank()} ?: "Hina (Dress)".takeIf {current==null && it in available}

private const val cafeSlotLimit=4

/** Same predicate as releaseCafe. Count live, owned partners exactly once. Transferred slots,
 * disconnected actors and unrelated (even empty) slots do not make room for a new performer. */
internal fun cafeCapacityIssue(slot:ActorSlot,slots:List<ActorSlot>,newPartners:Int):CafeNotice? {
    require(newPartners>=0)
    if(slot !in slots)return CafeNotice("请重新选择演员槽位")
    if(newPartners==0)return null
    val old=slot.cafe
    val released=old?.partners?.mapIndexedNotNull {i,(partner,_)->
        partner.takeIf {it!==slot && it in slots && old.ownsCafePartner(i)}
    }?.toSet().orEmpty()
    val count=slots.size-released.size+newPartners
    return if(count>cafeSlotLimit)CafeNotice("槽位不足，请先移除其他演员","$count / $cafeSlotLimit") else null
}

internal fun requireCafeCapacity(slot:ActorSlot,slots:List<ActorSlot>,newPartners:Int){
    cafeCapacityIssue(slot,slots,newPartners)?.let {issue->
        throw IllegalArgumentException(if(issue.detail.isBlank())issue.label else issue.label+" · "+issue.detail)
    }
}
