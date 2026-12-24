package io.github.kivotos.studio

import android.util.JsonReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.BitSet
import java.util.zip.ZipInputStream

internal val GameRegion.playerCatalogPath:String get()=when(this) {
    GameRegion.JAPAN -> "catalog_Remote.bin"
    GameRegion.CHINA -> "catalog_Remote.zip"
}

internal data class UnityCutOwners(val actor:String,val timeline:String)
internal data class UnityCutInput(val bundles:List<GameBundle>,val owners:UnityCutOwners,
    val localSelectionPreview:LocalExSelectionPreview?=null,
    val prefabGroups:Map<String,List<String>> = emptyMap())

/** Identifies the directory that declares the address and the serialized PPtr's
 * actual file. They can differ when the declared asset points into a dependency. */
internal data class DecodedUnityCut(
    val origin:String,val address:String,val addressBundle:String,val playableBundle:String,val playableId:Long
) {
    fun requireCurrent(origin:String, cutName:String) {
        check(this.origin==origin && origin.isNotEmpty() && playableId!=0L &&
            addressBundle.isNotBlank() && playableBundle.isNotBlank() &&
            address.substringAfterLast('/').equals("$cutName.playable",true)) {
            "原 EX 时间轴与当前安装资源不一致，请重新选择本机资源"
        }
    }
}

internal data class UnityCutBundlePlan(
    val ordered:List<String>,val owners:UnityCutOwners,val timelineDependencies:List<String>,
    val selectionRows:List<LocalExResolvedAddressRow>?=null,
    val prefabGroups:Map<String,List<String>> = emptyMap()
)

internal fun unityCutBundlePlan(groups:List<List<String>>):UnityCutBundlePlan {
    require(groups.size>=2 && groups.all {list->list.isNotEmpty() && list.all {it.isNotBlank()}})
    // BundledAssetProvider stores the owner first. Preserve the existing
    // dependency-before-owner load order and each owner separately, including a shared owner.
    val owners=groups.map {it.first()}.distinct()
    return UnityCutBundlePlan(groups.flatten().distinct().filterNot {it in owners}+owners,
        UnityCutOwners(groups[0][0],groups[1][0]),groups[1])
}

internal fun UnityCutBundlePlan.resolve(catalog:GameCatalog,cut:DecodedUnityCut):UnityCutInput {
    check(cut.origin=="${catalog.region.name}/${catalog.version}" &&
        cut.addressBundle==owners.timeline && cut.playableBundle in timelineDependencies) {
        "本机原 EX 时间轴所在包与游戏目录不一致"
    }
    // Do not let GameCatalog.byName choose the last of two same-named owner files.
    // Other dependencies keep the loader's original lookup and ordering.
    val ownerFiles=catalog.bundles.filter {it.name==owners.actor || it.name==owners.timeline}
    fun owner(name:String):GameBundle = requireNotNull(ownerFiles.singleOrNull {it.name==name}
        ?.takeIf {it.region==catalog.region && it.available}) {"当前服缺少唯一原演出资源包 · $name"}
    val a=owner(owners.actor)
    val t=if(owners.timeline==owners.actor)a else owner(owners.timeline)
    return UnityCutInput(ordered.map {name->when(name) {
        a.name->a
        t.name->t
        else -> requireNotNull(catalog.byName[name]?.takeIf {it.available}) {"当前服缺少 EX 依赖包 · $name"}
    }},UnityCutOwners(a.path,t.path),prefabGroups=prefabGroups)
}

internal fun localUnityCutInput(adb:GameFiles,catalog:GameCatalog,key:String,cutName:String,actorKey:String,cut:DecodedUnityCut,
                                localSelectionCapability:LocalExPreviewCapability?=null):UnityCutInput {
    check(adb.connected) {"请先授权 Shizuku"}
    cut.requireCurrent("${catalog.region.name}/${catalog.version}",cutName)
    val plan=cutBundlePlan(adb.playerCatalog(catalog.region),catalog.region,key,actorKey,cut.address,emptyList(),
        retainSelectionRows=localSelectionCapability!=null)
    val current=plan.resolve(catalog,cut)
    if(localSelectionCapability==null)return current
    val local=describeLocalExSelection(catalog,key,cutName,actorKey,cut,localSelectionCapability) { requested->
        // Use the existing resolved lookup exactly once. Do not reread catalog or asset bytes.
        plan.selectionRows.orEmpty().takeIf {rows->rows.map{it.requestedAddress}==requested}.orEmpty()
    }
    return current.copy(localSelectionPreview=local)
}

// Pure bundle input probe; the product player uses the owner-checked route above.
internal fun localUnityBundles(adb:GameFiles,catalog:GameCatalog,key:String,cutName:String,actorKey:String=key,cutPath:String="/$key/$cutName.playable",donors:List<String> = emptyList()):List<GameBundle> {
    check(adb.connected) {"请先授权 Shizuku"}
    val paths=unityBundleNames(adb.playerCatalog(catalog.region),catalog.region,key,cutName,actorKey,cutPath,donors)
    val files=catalog.byName
    return paths.map {name->
        requireNotNull(files[name]?.takeIf {it.available}) {"当前服缺少 EX 依赖包 · $name"}
    }
}

internal fun unityBundleNames(bytes:ByteArray,region:GameRegion,key:String,cutName:String,actorKey:String=key,cutPath:String="/$key/$cutName.playable",donors:List<String> = emptyList()):List<String> =
    cutBundlePlan(bytes,region,key,actorKey,cutPath,donors).ordered

internal fun cutBundlePlan(bytes:ByteArray,region:GameRegion,key:String,actorKey:String,cutPath:String,donors:List<String>,
                          retainSelectionRows:Boolean=false):UnityCutBundlePlan {
    val targets=buildList {
        add("/$key/$key.prefab");add(cutPath)
        for(actor in (listOf(actorKey)+donors).distinct())if(!actor.equals(key,true))add("/$actor/$actor.prefab")
    }
    val locations=if(retainSelectionRows)mutableMapOf<String,String?>() else null
    val groups=unityDependencies(bytes,region,targets,locations)
    val plan=unityCutBundlePlan(groups).copy(prefabGroups=buildMap {
        put(key,groups[0])
        if(!actorKey.equals(key,true))put(actorKey,groups[2])
    })
    if(locations==null || targets.any {locations[it]==null} || locations[cutPath]!=cutPath)return plan
    return plan.copy(selectionRows=targets.zip(groups){path,names->LocalExResolvedAddressRow(path,names,locations[path])})
}

internal fun unityDependencies(bytes:ByteArray,region:GameRegion,targets:List<String>,
                               locations:MutableMap<String,String?>?=null):List<List<String>> {
    val entries=unityDependencyIndex(bytes,region,targets,locations)
    return targets.map {target->
        requireNotNull(entries[target]?.takeIf {it.isNotEmpty()}) {"${region.label} Unity 依赖目录缺少资源 · $target"}
    }
}

// A bundle can contain internal-only child directors which aren't Addressables keys.
// Discover dependencies for the actual exported keys together. Playback still uses
// unityDependencies() above and requires every explicitly requested asset.
internal fun unityDependencyIndex(bytes:ByteArray,region:GameRegion,targets:List<String>,
                                  locations:MutableMap<String,String?>?=null):Map<String,List<String>> =
    when(region) {
        GameRegion.JAPAN -> binaryDependencies(bytes,targets,locations)
        GameRegion.CHINA -> jsonDependencies(bytes,targets,locations)
    }

// A suffix can name several locations. Only a single ordered dependency chain
// is usable: the first file is the owner. Don't drop other lookups in the batch
// or same-owner subassets and aliases when omitting a conflicting binding.
private class DependencyRows {
    private val rows=mutableMapOf<String,List<String>>()
    private val conflicts=mutableSetOf<String>()
    fun add(target:String,names:List<String>){
        if(target in conflicts)return
        val previous=rows[target]
        if(previous==null)rows[target]=names
        else if(previous!=names){
            conflicts+=target
            rows.remove(target)
        }
    }
    fun result():Map<String,List<String>> = rows
}

// A repeated location remains ambiguous even when both rows spell the same InternalId.
private fun MutableMap<String,String?>.observe(target:String,address:String) {
    this[target]=if(containsKey(target))null else address
}

// Addressables often contains hundreds of thousands of unrelated keys. For a
// batch of paths the entire final component must match. Retain input order in
// each bucket, suffix semantics for bare names, and the caller's spelling.
internal class UnityAddressSuffixes(private val targets:List<String>) {
    private val byName=if(targets.size>=4 && targets.all {'/' in it})
        targets.groupBy {it.substringAfterLast('/').lowercase()} else null
    private val names=if(byName==null)targets.map {it.substringAfterLast('/')} else emptyList()
    fun mayMatch(last:String):Boolean =
        byName?.containsKey(last.substringAfterLast('/').lowercase()) ?: names.any {last.endsWith(it,true)}
    fun match(asset:String):String? {
        val candidates=if(byName!=null)byName[asset.substringAfterLast('/').lowercase()] ?: return null else targets
        return candidates.firstOrNull {asset.endsWith(it,true)}
    }
}

// Unity Addressables ContentCatalogData.ResourceLocator and BinaryStorageBuffer, binary catalog v2.
private fun binaryDependencies(bytes:ByteArray,targets:List<String>,observed:MutableMap<String,String?>?):Map<String,List<String>> {
    val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(data.getInt(0)==0x0de38942 && data.getInt(4)==2) {"不支持的 Addressables 二进制目录版本"}
    fun number(pos:Int)=data.getInt(pos)
    fun string(id:Int):String {
        val pos=id and 0x3fffffff
        return String(bytes,pos,number(pos-4),if(id<0)Charsets.UTF_16LE else Charsets.US_ASCII)
    }
    fun lastPart(id:Int)=string(if(id and 0x40000000!=0)number(id and 0x3fffffff) else id)
    fun path(id:Int):String {
        if(id and 0x40000000==0)return string(id)
        val parts=mutableListOf<String>()
        var link=id
        while(link!=-1) {
            val pos=link and 0x3fffffff
            parts+=string(number(pos))
            link=number(pos+4)
        }
        return parts.asReversed().joinToString("/")
    }

    val entries=DependencyRows()
    val visited=BitSet()
    val bundleNames=HashMap<Int,String>()
    val keys=number(8)
    val suffixes=UnityAddressSuffixes(targets)
    for(keyOffset in keys until keys+number(keys-4) step 8) {
        val locations=number(keyOffset+4)
        for(offset in locations until locations+number(locations-4) step 4) {
            val location=number(offset)
            if(visited[location])continue
            visited.set(location)
            val internalId=number(location+4)
            val last=lastPart(internalId)
            if(!suffixes.mayMatch(last))continue
            val asset=path(internalId)
            val target=suffixes.match(asset) ?: continue
            observed?.observe(target,asset)
            val dependencies=number(location+12)
            if(dependencies==-1)continue
            entries.add(target,(dependencies until dependencies+number(dependencies-4) step 4).map {
                val id=number(number(it)+4)
                bundleNames.getOrPut(id){lastPart(id).substringAfterLast('/')}
            })
        }
    }
    return entries.result()
}

// The legacy JSON catalog addresses its dependency lists by bucket index, then location index.
private fun jsonDependencies(bytes:ByteArray,targets:List<String>,observed:MutableMap<String,String?>?):Map<String,List<String>> {
    val ids=mutableListOf<String>()
    val prefixes=mutableListOf<String>()
    lateinit var locations:ByteBuffer
    lateinit var buckets:ByteBuffer
    ZipInputStream(bytes.inputStream()).use {zip->
        require(zip.nextEntry?.name=="catalog_Remote.json") {"国服 Unity 依赖目录缺少 catalog_Remote.json"}
        JsonReader(zip.reader(Charsets.UTF_8)).use {reader->
            fun strings(values:MutableList<String>) {
                reader.beginArray()
                while(reader.hasNext())values+=reader.nextString()
                reader.endArray()
            }
            fun table()=ByteBuffer.wrap(Base64.getDecoder().decode(reader.nextString())).order(ByteOrder.LITTLE_ENDIAN)
            reader.beginObject()
            while(reader.hasNext())when(reader.nextName()) {
                "m_InternalIds" -> strings(ids)
                "m_InternalIdPrefixes" -> strings(prefixes)
                "m_EntryDataString" -> locations=table()
                "m_BucketDataString" -> buckets=table()
                else -> reader.skipValue()
            }
            reader.endObject()
        }
    }
    return jsonDependencyRows(ids,prefixes,locations,buckets,targets,observed)
}

internal fun jsonDependencyRows(ids:List<String>,prefixes:List<String>,locations:ByteBuffer,buckets:ByteBuffer,
                                targets:List<String>,observed:MutableMap<String,String?>?):Map<String,List<String>> {
    fun path(id:String):String {
        if(prefixes.isEmpty())return id
        val split=id.lastIndexOf('#')
        if(split<0)return id
        val index=id.substring(0,split).toIntOrNull() ?: return id
        return prefixes[index]+id.substring(split+1)
    }
    val assets=mutableMapOf<Int,String>()
    val suffixes=UnityAddressSuffixes(targets)
    for((i,id) in ids.withIndex()) {
        val asset=path(id)
        suffixes.match(asset)?.let {assets[i]=it}
    }
    val needed=mutableMapOf<Int,MutableSet<String>>()
    val firstLocation=if(observed!=null)mutableMapOf<String,Int>() else null
    val types=if(observed!=null)mutableMapOf<String,MutableSet<Int>>() else null
    repeat(locations.getInt(0)) {i->
        val offset=4+i*28
        val id=locations.getInt(offset)
        assets[id]?.let {target->
            val dependencyKey=locations.getInt(offset+8)
            if(observed!=null){
                // CN subassets share the InternalId, primary key, provider and dependency bucket.
                val first=firstLocation!!.getOrPut(target){offset}
                val uniqueType=types!!.getOrPut(target){mutableSetOf()}.add(locations.getInt(offset+24))
                if(first==offset)observed[target]=path(ids[id])
                else if(!uniqueType || locations.getInt(first)!=id ||
                    locations.getInt(first+4)!=locations.getInt(offset+4) ||
                    locations.getInt(first+8)!=dependencyKey ||
                    locations.getInt(first+20)!=locations.getInt(offset+20))observed[target]=null
            }
            if(dependencyKey>=0)needed.getOrPut(dependencyKey){mutableSetOf()}.add(target)
        }
    }
    val found=DependencyRows()
    var offset=4
    repeat(buckets.getInt(0)) {i->
        val count=buckets.getInt(offset+4)
        needed[i]?.let {targetsForBucket->
            val dependencies=List(count) {j->
                val location=buckets.getInt(offset+8+4*j)
                path(ids[locations.getInt(4+location*28)]).substringAfterLast('/')
            }
            for(target in targetsForBucket)found.add(target,dependencies)
        }
        offset+=8+4*count
    }
    return found.result()
}
