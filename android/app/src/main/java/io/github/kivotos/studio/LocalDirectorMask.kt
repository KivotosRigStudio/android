package io.github.kivotos.studio

import java.util.concurrent.CancellationException
import java.util.zip.CRC32

/** Only serialized Transform rows are consumed. Humanoid body bits, unresolved
 * references and unsupported channel kinds must never become a full-body override. */
class DirectorAvatarMask internal constructor(
    private val paths:Map<String,Boolean> = emptyMap(),
    private val issue:String?=null
) {
    internal fun filter(actor:NativeActor,clip:UnityObject,fixed:Map<Int,Int>?):Map<Int,Int> {
        if(issue!=null)error(issue)
        val t=clip.fields()
        val rows=t["m_ClipBindingConstant"].fields()["genericBindings"].rows()
        require(rows.all {it.i("typeID")==4 && it.i("attribute") in 1..4} &&
            t["m_Events"]?.rows().isNullOrEmpty()){"仅支持无事件的通用 Transform 动画"}
        val bindings=rows.map {it.i("path")}.toSet()
        // Pick the unfiltered Animator root first. A tiny mask can otherwise
        // shift a clip to a different bone hierarchy with the same leaf name.
        val map=fixed ?: run {
            val scores=actor.pathMaps.map {m->bindings.count {it in m}}
            val best=scores.maxOrNull()
            val candidates=actor.pathMaps.filterIndexed {i,_->scores[i]==best}
            require(candidates.size==1){"动画根节点不唯一"}
            candidates.single()
        }
        val root=actor.nodes[requireNotNull(map[0]){"缺少动画根节点"}].path
        // Check collisions on the actual subtree, including duplicate names,
        // not just the already-compacted CRC map. A matching CRC alone is not
        // sufficient to authorize a bone, and parents don't imply children.
        val seen=mutableSetOf<Int>()
        val allowed=mutableMapOf<Int,Int>()
        for((index,node) in actor.nodes.withIndex()){
            if(node.path!=root && !node.path.startsWith("$root/"))continue
            val path=node.path.removePrefix(root).removePrefix("/")
            val key=maskCrc(path)
            if(key !in bindings)continue
            require(seen.add(key) && map[key]==index){"骨架路径不唯一"}
            if(paths[path]==true)allowed[key]=index
        }
        return allowed
    }
}

private fun maskCrc(path:String)=CRC32().apply {update(path.toByteArray(Charsets.UTF_8))}.value.toInt()

internal fun UnityLibrary.directorAvatarMask(owner:UnityObject,fields:Map<String,Any>):DirectorAvatarMask? {
    val raw=fields["m_AvatarMask"] ?: return null
    val enabled=fields["m_ApplyAvatarMask"]
    if(enabled==false || (enabled as? Number)?.toInt()==0)return null
    return try {
        val ref=raw.fields()
        if(ref["m_PathID"]==0L)return null
        val mask=resolve(owner.asset,ref)
        require(mask?.classId==319){"资源未解析或类型不符"}
        val rows=checkNotNull(mask).fields()["m_Elements"]?.rows().orEmpty()
        require(rows.isNotEmpty()){"缺少 Transform 列表"}
        val paths=linkedMapOf<String,Boolean>()
        val hashes=mutableSetOf<Int>()
        for(row in rows){
            val path=row["m_Path"] as? String ?: error("缺少骨骼路径")
            require(path.isEmpty() || !path.startsWith("/") && !path.endsWith("/") && "//" !in path){"骨骼路径无效"}
            val weight=(row["m_Weight"] as? Number)?.toDouble()
            require(weight==0.0 || weight==1.0){"非二值权重"}
            require(hashes.add(maskCrc(path))){"骨骼路径重复或冲突"}
            paths[path]=weight==1.0
        }
        DirectorAvatarMask(paths)
    }catch(e:Exception){
        if(e is CancellationException || e is InterruptedException)throw e
        DirectorAvatarMask(issue=e.message ?: "资源无效")
    }
}

/** Skip the whole masked lane atomically on unsupported data. In particular a
 * missing clip in an override must not erase the existing unmasked base pose. */
internal fun DirectorTrack.directorAnimations(actor:NativeActor,paths:Map<Int,Int>?,
                                              warn:(String)->Unit):List<Pair<DirectorClip,UnityAnimation>> {
    val decoded=mutableListOf<Pair<DirectorClip,UnityAnimation>>()
    for(clip in clips){
        val asset=clip.animation ?: continue
        val map=if(avatarMask==null)paths else try {
            avatarMask.filter(actor,asset,paths)
        }catch(e:Exception){
            if(e is CancellationException || e is InterruptedException)throw e
            warn("未应用 AvatarMask 动画层 · $name · "+(e.message ?: "不可用"))
            return emptyList()
        }
        decoded+=clip to UnityAnimation(actor,asset,map)
    }
    return decoded.sortedBy {it.first.start}
}
