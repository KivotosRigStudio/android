package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject

/** Locally indexed candidates, never a statement that decoding or playback succeeded.
 * No untrusted key becomes a path; the actor loader still resolves through GameCatalog. */
internal object LocalRosterKeys {
    private val format=Regex("[a-z0-9][a-z0-9_]{0,95}")
    private val assetOnly=Regex("(?:^|_)(?:fx|ex|cutin|camera|cam|weapon|halo|bg|mesh|shadow|effect|common|box|texture|prop)(?:_?[0-9]+)?(?:$|_)")
    fun eligible(key:String):Boolean = format.matches(key) && !assetOnly.containsMatchIn(key)
    fun candidates(ready:Set<String>,known:Set<String>):List<String> =
        ready.asSequence().filter {it !in known && eligible(it)}.sorted().toList()

    // Never count the whole library as a game update on the first baseline.
    fun additions(current:Set<String>,prior:Set<String>?,unseen:Set<String> = emptySet()):Set<String> {
        if(prior==null)return emptySet()
        return current.filterTo(sortedSetOf()) {eligible(it) && (it !in prior || it in unseen)}
    }
}

internal const val DISCOVERED_TAG="本机发现"
internal const val FRESH_TAG="本次新增"

internal class DeviceRoster private constructor(
    val all:List<JSONObject>,private val added:Map<String,Pair<JSONObject,String>>
) {
    /** Dynamic rows come only from the current local roster. A stale or copied JSON
     * object cannot silently select the same named actor in another installation. */
    fun resolve(row:JSONObject):String? {
        val (actual,key)=added[row.optString("id")] ?: return null
        return key.takeIf {actual===row}
    }
    companion object {
        fun create(region:GameRegion,ready:Set<String>,known:Set<String>,base:List<JSONObject>,names:JSONObject):DeviceRoster {
            val added=linkedMapOf<String,Pair<JSONObject,String>>()
            for(key in LocalRosterKeys.candidates(ready,known)){
                val id="device:"+region.name+":"+key
                val label=names.optJSONArray(key)
                fun name(index:Int)=label?.optString(index)?.takeIf(String::isNotBlank) ?: key
                val text=JSONObject().put("zh",name(0)).put("ja",name(1)).put("en",name(2)).put("ko",name(4))
                val row=JSONObject().put("id",id).put("deviceKey",key).put("names",text)
                    .put("tags",JSONArray().put(DISCOVERED_TAG)).put("school",DISCOVERED_TAG)
                    .put("student",key).put("search",listOf(key,name(0),name(1),name(2),name(4)).distinct().joinToString(" "))
                added[id]=row to key
            }
            return DeviceRoster(if(added.isEmpty())base else base+added.values.map {it.first},added)
        }
    }
}

/** Keep both displayed and pending identities while the I/O worker builds
 * the next roster. The worker must not invalidate a tap on the displayed row
 * if its own generation is later cancelled. Never pin the game catalogs. */
internal class DeviceRosterIndex {
    private val windows=RosterWindows<GameCatalog,DeviceRoster>()
    fun select(current:GameCatalog,load:()->DeviceRoster)=windows.select(current,load)
}

internal class RosterWindows<K:Any,V:Any> {
    private val windows=ArrayList<Pair<java.lang.ref.WeakReference<K>,V>>(2)
    @Synchronized
    fun select(current:K,load:()->V):V {
        windows.removeAll {it.first.get()==null}
        val index=windows.indexOfFirst {it.first.get()===current}
        if(index>=0){
            val value=windows.removeAt(index)
            windows+=value
            return value.second
        }
        val fresh=load()
        if(windows.size>=2)windows.removeAt(0)
        windows+=java.lang.ref.WeakReference(current) to fresh
        return fresh
    }
}
