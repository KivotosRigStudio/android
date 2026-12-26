package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject

internal data class CastRole(val body:Int=0,val source:Int=0,val clip:Int=0,val next:Int=0,
    val head:Int=0,val weapon:Int=0,val halo:Int=0,val mouth:Int=-1,val hideWeapon:Boolean=false,
    val hideHalo:Boolean=false,val hidden:Set<String> = emptySet(),
    val x:Float=0f,val y:Float=0f,val z:Float=0f,val yaw:Float=0f,val scale:Float=1f,val flip:Boolean=false,
    val tune:RigTune=RigTune(),val prop:Int=0,val mount:String="",val meshes:List<String> = emptyList(),
    val eyeSource:Int=0,val mouthSource:Int=0,val shown:Set<String> = emptySet()) {
    fun at(slot:CastRole)=copy(source=slot.source,clip=slot.clip,next=slot.next,
        x=slot.x,y=slot.y,z=slot.z,yaw=slot.yaw,scale=slot.scale,flip=slot.flip)
    fun json()=JSONObject().put("body",body).put("source",source).put("clip",clip).put("next",next)
        .put("head",head).put("weapon",weapon).put("halo",halo).put("mouth",mouth)
        .put("eyeSource",eyeSource).put("mouthSource",mouthSource)
        .put("hideWeapon",hideWeapon).put("hideHalo",hideHalo).put("hidden",JSONArray(hidden))
        .put("shown",JSONArray(shown))
        .put("x",x).put("y",y).put("z",z).put("yaw",yaw).put("scale",scale).put("flip",flip)
        .put("tune",tune.json()).put("prop",prop).put("mount",mount).put("meshes",JSONArray(meshes))
    companion object {
        fun from(j:JSONObject)=CastRole(j.getInt("body"),j.getInt("source"),j.getInt("clip"),j.optInt("next"),
            j.optInt("head"),j.optInt("weapon"),j.optInt("halo"),j.optInt("mouth",-1),j.optBoolean("hideWeapon"),
            j.optBoolean("hideHalo"),j.getJSONArray("hidden").let {a->List(a.length()){a.getString(it)}.toSet()},
            j.value("x"),j.value("y"),j.value("z"),j.value("yaw"),j.value("scale",1f),j.optBoolean("flip"),
            RigTune.from(j.optJSONObject("tune")),j.optInt("prop"),j.optString("mount"),
            j.optJSONArray("meshes")?.let {a->List(a.length()){a.getString(it)}}.orEmpty(),
            j.optInt("eyeSource"),j.optInt("mouthSource"),
            j.optJSONArray("shown")?.let {a->List(a.length()){a.getString(it)}.toSet()}.orEmpty())
    }
}

internal fun JSONObject.value(key:String,default:Float=0f)=optDouble(key,default.toDouble()).toFloat()

internal fun MobileIndex.battles(cut:JSONObject):List<Int> = cut.optJSONArray("battles")?.let { ids->
    List(ids.length()){ids.getInt(it)}.filter {it in clips}
}.orEmpty()

internal fun MobileIndex.take(roles:List<CastRole>,cut:JSONObject?,battle:Int,stage:JSONObject?,segment:Int,group:JSONObject?):JSONObject {
    val bundles=linkedMapOf<String,GameBundle>()
    val entries=linkedMapOf<Int,JSONObject>()
    val active=linkedMapOf<Int,MutableSet<Int>>()
    val actionsNeeded=linkedMapOf<Int,JSONObject>()
    fun use(id:Int):Boolean {
        if(id in entries)return true
        val res=resources[id] ?: return false
        for(b in res.files.asReversed())bundles[b.path]=b
        entries[id]=JSONObject().put("id",id).put("path",res.path).put("owner",res.files.first().path)
        return true
    }
    fun motion(person:Int,id:Int) {
        if(id==0)return
        val c=clips[id] ?: error("动作资源不可用 · $id")
        active.getValue(person).add(id)
        if(id in actionsNeeded)return
        check(use(id)){"找不到动作文件 · $id"}
        val fx=c.items("fx").filter { use(it.id()) }
        val audio=c.items("sounds").filter { use(it.id()) }
        actionsNeeded[id]=JSONObject().put("id",id).put("file",c.getString("name"))
            .put("label",labels[person to id]?:c.getString("name")).put("loop",c.optBoolean("loop"))
            .put("effects",JSONArray(fx)).put("sounds",JSONArray(audio))
    }
    val split=mutableSetOf<Int>()
    val seats=(cut?:stage?:group)?.items("roles").orEmpty()
    val propClips=IntArray(roles.size)
    for((i,r) in roles.withIndex()) {
        val moves=seats.getOrNull(i)?.items("moves").orEmpty()
        val guest=(cut!=null && i>0 && !seats[i].has("riderTrack")) || stage!=null && moves.isEmpty()
        if(guest && r==CastRole(r.source,r.source,r.clip))continue
        for(id in listOf(r.body,if(guest)0 else r.source,r.head,r.weapon,r.halo,r.prop,r.eyeSource,r.mouthSource).filter {it!=0}) {
            if(id in active)continue
            check(id in actors && use(id)){"角色未下载 · $id"}
            active[id]=linkedSetOf()
            val clips=actions[id].orEmpty()
            val first=clips.firstOrNull()?:continue
            // RigCast samples frame zero for bones not driven by the other actor.
            // A drone's entrance starts with the whole model out of view.
            val entering=id==r.body && id!=r.source && actors[id]?.optString("kind")=="special" &&
                labels[id to first].orEmpty().endsWith("Appear",true)
            val base=if(entering)clips.firstOrNull {labels[id to it].orEmpty().endsWith("Normal_Idle",true)} else null
            motion(id,base?:first)
        }
        if(r.head!=0 && r.head!=r.body)split+=listOf(r.body,r.head)
        if(r.prop!=0){
            val source=props.firstOrNull {it.getInt("root")==r.prop}
            val pose=source?.optInt("clip")?.takeIf { it in clips && r.meshes.any {name->source.getJSONArray("meshes").toString().contains(name)} }
                ?:actions[r.prop]?.firstOrNull()?:0
            propClips[i]=pose
            motion(r.prop,pose)
        }
        if(cut==null && stage==null){motion(r.source,r.clip);motion(r.source,r.next)}
        for(m in moves)motion(r.source,m.getInt("clip"))
    }
    if(cut!=null && battle!=0)motion(roles.first().source,battle)
    val take=JSONObject().put("region",region.slug).put("roles",JSONArray(roles.mapIndexed {seat,role->
        role.json().put("seat",seat).put("propClip",propClips[seat])
    }))
    if(cut==null && group==null && stage==null && roles.size==1){
        val r=roles.first()
        if(r.next==0 && clips[r.clip]?.optString("category")=="Pickup"){
            val name=formationPairName(labels[r.source to r.clip].orEmpty())
            actions[r.source]?.firstOrNull {formationName(labels[r.source to it].orEmpty())==name}?.let {
                motion(r.source,it)
                take.put("release",it)
            }
        }
    }
    val cast=active.map { (id,motions)->
        val person=actors.getValue(id)
        val rig=JSONObject(person.optString("rig","{}"))
        if(id in split)for(part in rig.items("parts")){
            val path=part.getString("path")
            // Some field NPCs wrap a complete character prefab with its own skin index.
            if(part.optInt("mesh")==0 && part.optString("part")=="body" && '/' in path){
                val child=people.values.firstOrNull {it.getString("code")==path.substringBefore('/')}
                if(child!=null){
                    val skin=JSONObject(child.getString("rig")).items("parts")
                        .firstOrNull {it.getString("path")==path.substringAfter('/')}
                    if(skin!=null)part.put("mesh",skin.optInt("mesh"))
                }
            }
            if(part.optInt("mesh")!=0)use(part.getInt("mesh"))
        }
        JSONObject().put("id",id).put("code",person.getString("code")).put("rig",rig).put("clips",JSONArray(motions))
    }
    if(group!=null){
        if(group.optString("kind") in listOf("cafe","object")){
            check(use(group.getInt("root"))){"家具模型未下载"}
            if(group.getString("kind")=="cafe")check(use(group.getInt("timeline"))){"家具动画未下载"}
        }
        take.put("group",group).put("slots",JSONArray(seats))
    }
    if(stage!=null){
        val selected=stage.items("parts").getOrNull(segment)
        val request=JSONObject(stage.toString())
            .put("offset",selected?.getDouble("start")?:0)
            .put("duration",(selected?:stage).getDouble("duration"))
            .put("cues",JSONArray(stage.items("cues").filter { use(it.id()) }))
        take.put("post",request.remove("post")?:JSONArray())
        for(key in listOf("root","timeline","environment","setRoot"))
            if(stage.has(key))check(use(stage.getInt(key))){"缺少场景资源 · $key"}
        for(shot in stage.items("shots"))check(use(shot.getInt("clip"))){"缺少分段动画"}
        take.put("slots",JSONArray(seats)).put("stage",request)
    }
    if(cut!=null){
        take.put("post",cut.optJSONArray("post")?:JSONArray()).put("shake",cut.optJSONArray("shake")?:JSONArray())
        take.put("slots",JSONArray(seats)).put("battle",battle)
        check(use(cut.id())){"缺少 EX 时间轴"}
        take.put("ex",JSONObject().put("id",cut.id()).put("key",cut.getString("key"))
            .put("duration",cut.getDouble("duration")).put("directorPath",cut.getString("director"))
            .put("cameraPath",cut.getString("camera")).put("bindings",cut.getJSONArray("bindings"))
            .put("cues",JSONArray(cut.items("cues").filter { use(it.id()) })))
    }
    return take.put("files",JSONArray(bundles.values.map {JSONObject().put("path",it.path).put("size",it.size)}))
        .put("entries",JSONArray(entries.values)).put("actors",JSONArray(cast)).put("actions",JSONArray(actionsNeeded.values))
}
