package io.github.kivotos.studio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection

internal const val indexEndpoint = "https://raw.githubusercontent.com/KivotosRigStudio/android/main/index/manifest.json"
internal val GameRegion.slug get()=if(this==GameRegion.JAPAN) "jp" else "cn"
internal fun JSONObject.items(key:String) = optJSONArray(key)?.let { a->List(a.length()){a.getJSONObject(it)} }.orEmpty()
internal fun JSONObject.id() = getInt("id")
internal fun JSONObject.trackPath()="MediaPatch/"+getString("media")
internal fun JSONObject.title(language:String):String {
    val col = when(language) { "ja"->1; "ko"->2; "en"->3; else->0 }
    return optJSONArray("names")?.optString(col)?.takeIf { it.isNotEmpty() } ?: optString("name",optString("code"))
}

internal class IndexStore(private val app:Context) {
    private val manifest by lazy { JSONObject(app.assets.open("manifest.json").bufferedReader().use { it.readText() }) }
    private fun local(region:GameRegion) = File(app.filesDir,region.slug+".json.gz")
    private fun decode(region:GameRegion,stream:InputStream):JSONObject {
        val data=stream.bufferedReader().use { JSONObject(it.readText()) }
        require(data.getString("region")==region.slug && data.getInt("revision")>0){"索引服区或版本不符"}
        require(data.getJSONObject("files").length()>0 && data.getJSONArray("actors").length()>0){"索引内容不完整"}
        for (key in listOf("clips","ex","scenes","cafe","joint","props","music")) data.getJSONArray(key)
        return data
    }
    fun builtIn(region:GameRegion)=manifest.getJSONObject(region.slug)
    fun read(region:GameRegion):JSONObject {
        val path=local(region)
        val original=builtIn(region)
        if (path.exists()) {
            val disk=decode(region,GZIPInputStream(path.inputStream().buffered()))
            if(disk.getInt("revision")>=original.getInt("revision"))return disk
        }
        // AGP expands .gz assets during mergeAssets and keeps the uncompressed name.
        return decode(region,app.assets.open(original.getString("index").removeSuffix(".gz")))
    }

    private fun download(url:URL,progress:((Int)->Unit)?=null):ByteArray {
        require(url.protocol=="https"){"请输入 HTTPS 索引地址"}
        val conn=url.openConnection() as HttpsURLConnection
        conn.connectTimeout=8000
        conn.readTimeout=15000
        conn.setRequestProperty("Accept-Encoding","identity")
        try {
            val status=conn.responseCode
            if(status==404) error("索引尚未发布或地址不存在")
            check(status==200){"GitHub HTTP $status"}
            val total=conn.contentLength
            return conn.inputStream.buffered().use { input ->
                val out=java.io.ByteArrayOutputStream(if(total>0) total else 32768)
                val block=ByteArray(32768)
                while(true) {
                    val n=input.read(block)
                    if(n<0)break
                    out.write(block,0,n)
                    if(total>0)progress?.invoke((out.size()*100L/total).toInt())
                }
                out.toByteArray()
            }
        } finally { conn.disconnect() }
    }

    fun update(region:GameRegion,endpoint:String,current:Int,checkCatalog:(JSONObject)->Unit,info:(String)->Unit):JSONObject? {
        val base=URL(endpoint)
        val manifest=JSONObject(download(base).toString(Charsets.UTF_8))
        require(manifest.getInt("version")==1){"需要支持此索引格式的播放器"}
        val next=manifest.getJSONObject(region.slug)
        val revision=next.getInt("revision")
        val changes=next.optString("changes").replace(" 学生、服装和 NPC 的本机头像映射"," · 学生、服装和 NPC 的本机头像映射")
        val label="当前 $current · 最新 $revision\n"+changes
        if(revision<=current) { info(label+"\n已是最新"); return null }
        info(label)
        val bytes=download(URL(base,next.getString("index"))) { info(label+"\n下载 $it%") }
        val index=decode(region,GZIPInputStream(bytes.inputStream()))
        require(index.getInt("revision")==revision){"下载内容与清单版本不一致"}
        checkCatalog(index)
        return index.also {
            // Validate before writing so a disconnected download leaves the working catalog intact.
            val file=local(region)
            val part=File(file.parentFile,file.name+".part")
            part.writeBytes(bytes)
            check(part.renameTo(file)){"无法保存索引"}
            info(label+"\n已更新")
        }
    }
}

internal data class DeviceAsset(val path:String,val files:List<GameBundle>)

internal class MobileIndex(val region:GameRegion, data:JSONObject, catalog:GameCatalog, addressables:ByteArray) {
    val revision=data.getInt("revision")
    val resources=HashMap<Int,DeviceAsset>()
    val actors=linkedMapOf<Int,JSONObject>()
    val people=data.items("actors").associateBy {it.id()}
    val clips=HashMap<Int,JSONObject>()
    val actions=HashMap<Int,List<Int>>()
    val ex:List<JSONObject>
    val scenes:List<JSONObject>
    val joint:List<JSONObject>
    val cafe:List<JSONObject>
    val props:List<JSONObject>
    val music=data.items("music")
    var downloaded=emptySet<String>()
    val labels=HashMap<Pair<Int,Int>,String>()
    init {
        val paths=data.getJSONObject("files")
        val actorsInIndex=people.values
        val covered=actorsInIndex.mapTo(hashSetOf()){it.getString("code").lowercase()}
        val added=catalog.prefabKeys.asSequence().filter { it.startsWith("character-") }
            .map { it.removePrefix("character-") }.filter { it !in covered && catalog.hasModel(it) }.sorted().toList()
        val requests=paths.keys().asSequence().associate { it.toInt() to paths.getString(it) }.toMutableMap()
        added.forEachIndexed { i,key -> requests[-1-i]="/Character/$key/$key.prefab" }
        val targets=requests.values.distinct()
        val found=unityDependencyIndex(addressables,region,targets)
        val byName=catalog.byName
        for ((id,path) in requests) {
            val names=found[path] ?: continue
            if (names.isEmpty() || names.any { byName[it]?.available!=true })continue
            resources[id]=DeviceAsset(path,names.map { byName.getValue(it) })
        }
        for (clip in data.items("clips")) if(clip.id() in resources) clips[clip.id()]=clip
        for (actor in actorsInIndex) {
            val id=actor.id()
            if(id !in resources)continue
            actors[id]=actor
            val list=actor.getJSONArray("actions")
            actions[id]=buildList {
                for (i in 0 until list.length()) {
                    val row=list.getJSONArray(i)
                    val clip=row.getInt(0)
                    if(clip in clips) {
                        add(clip)
                        labels[id to clip]=row.getString(1)
                    }
                }
            }
        }
        for((i,key) in added.withIndex()){
            val id=-1-i
            if(id !in resources)continue
            actors[id]=JSONObject().put("id",id).put("code",key).put("kind","special").put("rig","{}")
            actions[id]=emptyList()
        }
        ex=data.items("ex").filter { it.id() in resources && it.getInt("root") in actors }
        for(item in ex){
            val roles=item.getJSONArray("roles")
            for(i in roles.length()-1 downTo 1){
                val slot=roles.getJSONObject(i)
                if(slot.has("riderTrack") && slot.getInt("actor") !in actors)roles.remove(i)
            }
        }
        scenes=data.items("scenes").filter { scene ->
            scene.getInt("root") in resources &&
            (!scene.has("timeline") || scene.getInt("timeline") in resources) &&
            (!scene.has("environment") || scene.getInt("environment") in resources) &&
            (!scene.has("setRoot") || scene.getInt("setRoot") in resources) &&
            scene.items("shots").all { it.getInt("clip") in resources } &&
            scene.items("roles").all { r->!r.has("moves") || (r.getInt("actor") in actors &&
                r.items("moves").all {it.getInt("clip") in clips}) }
        }
        joint=data.items("joint").filter { it.items("roles").all { slot ->
            slot.getInt("actor") in actors && slot.getInt("clip") in clips && (slot.optInt("next")==0 || slot.getInt("next") in clips)
        } }
        cafe=data.items("cafe").filter { it.getInt("root") in resources }
        props=data.items("props").filter { it.getInt("root") in actors }
    }

    fun interactions(item:JSONObject)=item.items("variants").filter { group->
        item.getInt("timeline") in resources && group.items("roles").all { r->
            r.getInt("actor") in actors && r.items("moves").all {it.getInt("clip") in clips}
        }
    }
}
