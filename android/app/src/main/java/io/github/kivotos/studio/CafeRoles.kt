package io.github.kivotos.studio

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** A student role is a seat, not the identity of the actor currently filling it. */
internal data class CafeWindow(val track:String,val role:String,val start:Float,val duration:Float) {
    val end get()=start+duration
    private val numeric=rolePattern.matchEntire(role)
    val student get()=numeric?.groupValues?.get(1) ?: role
    val branch get()=numeric?.groups?.get(2)?.value

    fun sharesStage(other:CafeWindow):Boolean {
        if(track.isEmpty() || track!=other.track || role.isEmpty() || other.role.isEmpty() || role==other.role)return false
        // RequiredTrack can hold simultaneous, mutually exclusive takes. Never double-book a seat.
        if(numeric!=null && other.numeric!=null && (student==other.student ||
                (branch!=null && other.branch!=null && branch!=other.branch)))return false
        return min(end,other.end)-max(start,other.start)>=.0001f
    }

    private companion object {
        val rolePattern=Regex("""(\d+)(?:_(\d+))?""")
    }
}

internal fun List<CafeWindow>.party(lead:CafeWindow):Map<String,List<CafeWindow>> =
    filter(lead::sharesStage).groupBy {it.role}.mapValues {(_,items)->items.sortedBy {it.start}}

internal fun JSONObject.cafeWindows():List<CafeWindow> {
    val motions=getJSONArray("motions")
    return List(motions.length()){i->
        val item=motions.getJSONObject(i)
        CafeWindow(item.optString("track"),item.optString("role"),
            item.getDouble("start").toFloat(),item.getDouble("duration").toFloat())
    }
}

internal data class CafeRecastRole(val key:String,val student:String)
internal fun JSONObject.cafeRecastRoles(index:Int):List<CafeRecastRole> {
    val rows=cafeWindows()
    val lead=rows[index]
    return listOf(CafeRecastRole("main",lead.student))+rows.party(lead).values.mapIndexed {i,parts->
        CafeRecastRole("partner"+(i+1),parts.first().student)
    }
}

internal fun cafeCamera(clip:String)=when {
    clip.contains("_idolstage_",ignoreCase=true)->"正面"
    clip.contains("_throne_02_",ignoreCase=true)->"侧面"
    else->"咖啡桌"
}

/** Put the start before long clip names so even a narrow menu distinguishes repeated takes. */
internal data class CafeTakeLabel(val count:Int,val clip:String,val start:Double)

internal fun List<CafeTakeLabel>.cafeTakeLabels():List<String> {
    val duplicates=groupingBy {it.clip}.eachCount()
    val labels=map {take->
        val timing=if(duplicates.getValue(take.clip)>1)
            " · %.2f s".format(java.util.Locale.ROOT,take.start) else ""
        "×"+take.count+timing+" · "+take.clip
    }
    val repeated=labels.groupingBy {it}.eachCount()
    return labels.mapIndexed {i,label->if(repeated.getValue(label)>1)"#"+(i+1)+" · "+label else label}
}

