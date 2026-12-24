package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class MusicPlaylist(
    val id:String=UUID.randomUUID().toString(),
    val name:String,
    val tracks:List<String> = emptyList(),
    val updatedAt:Long=System.currentTimeMillis()
) {
    fun json()=JSONObject().put("id",id).put("name",name).put("tracks",JSONArray(tracks)).put("updatedAt",updatedAt)
    fun edit(name:String=this.name,tracks:List<String> = this.tracks)=
        copy(name=name.trim(),tracks=tracks.distinct(),updatedAt=System.currentTimeMillis())
    fun move(path:String,step:Int):MusicPlaylist {
        val at=tracks.indexOf(path)
        if(at<0 || at+step !in tracks.indices)return this
        return edit(tracks=tracks.toMutableList().apply {add(at+step,removeAt(at))})
    }
    companion object {
        fun read(array:JSONArray):List<MusicPlaylist> = List(array.length()){i->
            val item=array.getJSONObject(i)
            val tracks=item.getJSONArray("tracks")
            MusicPlaylist(item.getString("id"),item.getString("name"),
                List(tracks.length()){tracks.getString(it)}.distinct(),item.getLong("updatedAt"))
        }
    }
}

internal enum class MusicMode(val label:String){LIST("列表循环"),SHUFFLE("随机播放"),ONE("单曲循环")}

internal fun recentTracks(paths:List<String>,path:String)=(listOf(path)+paths.filterNot {it==path}).take(30)

// Original order is kept separately so shuffle can be turned off at the same song.
internal data class MusicQueue(
    val original:List<JSONObject>,
    val queue:List<JSONObject>,
    val queueIndex:Int,
    val inserted:Boolean=false
) {
    val current get()=queue[queueIndex]
    val following get()=queue.size-queueIndex
    fun jump(index:Int)=copy(queueIndex=index,inserted=false)
    fun step(direction:Int)=jump((queueIndex+direction+queue.size)%queue.size)
    fun reordered(mode:MusicMode):MusicQueue {
        val result=from(original,current,mode)
        return if(inserted)result.next(queue[queueIndex+1]) else result
    }
    fun next(song:JSONObject):MusicQueue {
        fun insert(list:List<JSONObject>):List<JSONObject> {
            val items=list.toMutableList()
            items.remove(song)
            items.add(items.indexOf(current)+1,song)
            return items
        }
        if(song===current)return this
        val ordered=insert(queue)
        return MusicQueue(insert(original),ordered,ordered.indexOf(current),true)
    }
    fun remove(index:Int):MusicQueue {
        if(index<=queueIndex || index !in queue.indices)return this
        return copy(original=original-queue[index],queue=queue-queue[index],inserted=inserted && index!=queueIndex+1)
    }
    fun clearNext():MusicQueue {
        val keep=queue.take(queueIndex+1)
        return MusicQueue(original.filter {it in keep},keep,queueIndex)
    }
    fun refreshed(byPath:Map<String,JSONObject>):MusicQueue? {
        val song=byPath[current.trackPath()]?:return null
        fun refresh(rows:List<JSONObject>)=rows.mapNotNull {byPath[it.trackPath()]}
        val ordered=refresh(queue)
        return MusicQueue(refresh(original),ordered,ordered.indexOf(song),inserted && queue[queueIndex+1].trackPath() in byPath)
    }
    companion object {
        fun from(rows:List<JSONObject>,song:JSONObject,mode:MusicMode):MusicQueue {
            val ordered=if(mode==MusicMode.SHUFFLE)listOf(song)+(rows-song).shuffled() else rows
            return MusicQueue(rows,ordered,ordered.indexOf(song))
        }
    }
}
