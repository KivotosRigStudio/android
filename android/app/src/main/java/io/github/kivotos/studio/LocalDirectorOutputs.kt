package io.github.kivotos.studio

/** TimelineAsset.GetOutputTracks indexes are before filtering muted or
 * unsupported tracks. Never shift a slot if an earlier script is unresolved.
 * The stored shape stays data-only so the archive is not opened on GL. */
internal typealias LocalOutputSlot=Pair<Pair<String,Long>,String>

internal fun UnityLibrary.directorOutputSlots(playable:UnityObject):List<LocalOutputSlot> = optionalLampInfo {
    val seen=mutableSetOf<Pair<String,Long>>()
    val result=mutableListOf<LocalOutputSlot>()
    fun level(parent:UnityObject,refs:List<Map<String,Any>>,type:String?,depth:Int) {
        require(depth<=64 && refs.size<=4096-seen.size)
        val children=mutableListOf<Triple<UnityObject,List<Map<String,Any>>,String>>()
        for(ref in refs){
            val obj=requireNotNull(resolve(parent.asset,ref))
            val key=obj.asset.name.lowercase() to obj.id
            require(obj.classId==114 && seen.add(key))
            val data=obj.fields()
            val script=requireNotNull(resolve(obj.asset,data["m_Script"].fields()))
            require(script.classId==115)
            val info=script.fields()
            val name=(info["m_ClassName"] as? String)?.takeIf {it.isNotBlank()} ?: info["m_Name"] as String
            require(name.isNotBlank())
            if(name!="GroupTrack" && name!=type)result+=key to name
            val sub=data["m_Children"]?.rows().orEmpty()
            if(sub.isNotEmpty())children+=Triple(obj,sub,name)
        }
        for((obj,sub,name) in children)level(obj,sub,name,depth+1)
    }
    val data=playable.fields()
    val marker=data["m_MarkerTrack"]?.fields()?.takeUnless {it["m_PathID"]==0L}
    level(playable,listOfNotNull(marker)+data["m_Tracks"].rows(),null,0)
    result
}.orEmpty()

/** Match the player's BindGameOutputs, but never accept a partial set:
 * replacing a light on the wrong actor is worse than retaining Unity only.
 * Equally complete candidates may agree about a single output and disagree
 * on others; intersect those bindings independently. */
internal fun <T:Any> matchLocalOutputs(outputs:List<LocalOutputSlot>,sets:List<List<Pair<Int,T>>>,
                                      fits:(T,String)->Boolean):Map<Pair<String,Long>,T> {
    if(outputs.isEmpty() || sets.isEmpty())return emptyMap()
    val bindable=outputs.filter {it.second=="AnimationTrack" || it.second=="ActivationTrack"}
    fun resolve(set:List<Pair<Int,T>>,useOrder:Boolean):Map<Pair<String,Long>,T>? {
        if(set.isEmpty() || set.size>outputs.size || useOrder && set.size!=bindable.size)return null
        val out=linkedMapOf<Pair<String,Long>,T>()
        for((pos,pair) in set.withIndex()){
            val slot=if(useOrder)bindable[pos] else outputs.getOrNull(pair.first) ?: return null
            if(!fits(pair.second,slot.second) || out.put(slot.first,pair.second)!=null)return null
        }
        return out
    }
    val all=sets.mapNotNull {resolve(it,false)}.ifEmpty {sets.mapNotNull {resolve(it,true)}}
    val best=all.maxByOrNull {it.size} ?: return emptyMap()
    return best.filter {(key,target)->all.all {it.size<best.size || it[key]==target}}
}
