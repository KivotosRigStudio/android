package io.github.kivotos.studio

import java.io.BufferedReader
import java.util.Locale

/** All information here is UI metadata, never animation, camera, UV or image data.
 * Playback always resolves a fresh clip from the selected device version. */
internal data class RecastTake(
    val id:String, val category:String, val name:String, val rig:String, val actor:String,
    val driver:String, val source:String="", val seconds:Float=0f,
) {
    val skeleton get()=driver.ifEmpty { rig }
    val search by lazy { normalizeRecast("$name $id $actor $driver $rig") }
}

internal data class RecastSeat(val role:String, val original:String)
internal data class RecastShow(
    val id:String, val name:String, val seats:List<RecastSeat>, val seconds:Float,
    val badge:String, val titles:List<String>,
) {
    val story get()=id.startsWith("scene/")
    val supplemental get()=badge=="supplemental"
    fun title(language:String)=titles.getOrNull(listOf("zh","ja","ko","en").indexOf(language)) ?: titles.first()
}

private val recastScreenSlots=mapOf(
    "group/racing" to listOf("ch0380","ch0379"),
    "group/swimsuit" to listOf("ch0347","ch0346"),
    "group/magical" to listOf("ch0325","ch0326","ch0327"),
)
internal fun RecastShow.screenSeats():List<RecastSeat>{
    val marks=recastScreenSlots[id] ?: return seats
    return seats.sortedBy {marks.indexOf(it.role).takeIf {n->n>=0} ?: Int.MAX_VALUE}
}

internal fun normalizeRecast(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).filter {it.isLetterOrDigit()}

internal class RecastIndex private constructor(val takes:List<RecastTake>,val shows:List<RecastShow>) {
    val byId=takes.associateBy {it.id}
    val byCategory=takes.groupBy {it.category}
    val byShow=shows.associateBy {it.id}
    val storyClips by lazy { byCategory["takes"].orEmpty().groupBy {cleanClip(it.name)} }
    val pickups by lazy { byCategory["formation"].orEmpty().groupBy {it.actor} }

    fun pairedTakes(show:RecastShow):List<RecastTake>{
        val pair=byCategory.getValue("takes").filter {it.source==show.id}
        return show.seats.map {seat->pair.single {it.rig==seat.role}}
    }

    fun pickupFor(actor:String):RecastTake? =
        pickups[actor.lowercase(Locale.ROOT)]?.singleOrNull()?.takeIf {pairedIdle(it)?.actor==it.actor}

    fun pairedIdle(held:RecastTake):RecastTake? {
        val key=formationPairName(held.name)
        val all=byCategory["idle"].orEmpty().filter {formationName(it.name)==key}
        return all.firstOrNull {it.rig==held.rig} ?: all.firstOrNull()
    }

    fun chain(clip:RecastTake):List<RecastTake> {
        val name=cleanClip(clip.name)
        val marker=Regex("(^|_)start(?=_|$)").find(name) ?: return listOf(clip)
        val peers=byCategory[clip.category].orEmpty().filter {it.rig==clip.rig && it.driver==clip.driver}
        return listOf(clip)+listOf("ing","end").mapNotNull {phase->
            val next=name.replaceRange(marker.range,marker.groupValues[1]+phase)
            peers.firstOrNull {cleanClip(it.name)==next}
        }
    }

    fun groupPhases(key:String):List<RecastTake> {
        val suffix=if(key=="ch0325" || key=="ch0326")"_02" else ""
        return listOf("start","end").map {phase->
            val name="${key}_victory_${phase}_interaction$suffix"
            requireNotNull(byCategory["joint"].orEmpty().firstOrNull {it.rig==key && cleanClip(it.name)==name}) {
                "缺少联合片段 · $name"
            }
        }
    }

    /** Same named roles keep their actors even if the scene changes seat order. */
    fun matchedGroup(ordered:List<RecastTake>):RecastShow? {
        if(ordered.size<2 || ordered.map {it.id}.toSet().size!=ordered.size || ordered.any {it.category!="joint"})return null
        val names=ordered.map {it.id}.toSet()
        return shows.firstOrNull {show->
            !show.story && show.seats.size==names.size && (0..1).any {phase->
                show.seats.all {seat->groupPhases(seat.role)[phase].id in names}
            }
        }
    }

    companion object {
        fun read(lookup:BufferedReader,scenes:BufferedReader):RecastIndex {
            val takes=lookup.useLines {seq->seq.filter {it.isNotBlank()}.map {line->
                val v=line.split('\t');require(v.size==8){"换人索引字段不完整"}
                RecastTake(v[0],v[1],v[2],v[3],v[4],v[5],v[6],v[7].toFloat()).also {
                    require(it.id.isNotBlank() && it.rig.isNotBlank() && it.name.isNotBlank() && it.seconds.isFinite() && it.seconds>=0f)
                }
            }.toList()}
            val shows=scenes.useLines {seq->seq.filter {it.isNotBlank()}.map {line->
                val v=line.split('\t'); require(v.size==9)
                val roles=v[2].split(',').map {RecastSeat(it.substringBefore(':'),it.substringAfter(':'))}
                require(roles.size in 1..4 && roles.distinctBy {it.role}.size==roles.size)
                RecastShow(v[0],v[1],roles,v[3].toFloat(),v[4],v.drop(5))
            }.toList()}
            return RecastIndex(takes,shows).also {idx->
                require(idx.byId.size==takes.size && idx.byShow.size==shows.size){"换人索引有重复条目"}
            }
        }
    }
}

internal const val RECAST_LINEUP="group/lineup"
internal val rideClips=listOf("Riding_Attack_Delay","Riding_Attack_End","Riding_Attack_Ing","Riding_Attack_Start",
    "Riding_Destroy","Riding_End_Normal","Riding_Ing","Riding_Panic","Riding_Reload",
    "Riding_Retreat","RidingEx01","RidingEx01_Cutin","RidingPublic01")

internal data class RecastRequest(
    val id:String,val keepCast:Boolean=false,val lineup:List<String> = emptyList(),val chain:Boolean=false,
    val requireCamera:Boolean=false,val useCamera:Boolean=true,val includeBackground:Boolean=id.startsWith("scene/") || id.startsWith("story/"),val overrides:Map<String,String> = emptyMap(),
    val language:String="zh",val battleTail:String?=null,
) {
    init {
        require(id.isNotBlank())
        require(battleTail==null || id.startsWith("ex/") && battleTail.isNotBlank())
        if(id==RECAST_LINEUP)require(lineup.size in 1..4){"同台需要一至四个片段"}
        else require(lineup.isEmpty())
    }
}

internal data class RecastRole(val scene:String,val role:String,val originalKey:String,val firstEntry:Float=0f,
                               val storyPlayable:StoryPlayableKey?=null)
internal data class PriorRole<T:Any>(val role:String?,val actor:T?,val x:Float)

/** Preserve exact labels first, then reuse remaining stage order. A solo uses the active slot. */
internal fun <T:Any> carryRecast(prior:List<PriorRole<T>>,current:Int,roles:List<String>):List<T?> {
    if(roles.size==1)return listOf(prior.getOrNull(current)?.actor)
    val pending=prior.filter {it.actor!=null}.sortedBy {it.x}.toMutableList()
    val chosen=roles.map {key->
        val index=pending.indexOfFirst {it.role==key}
        if(index==-1)null else pending.removeAt(index).actor
    }
    val remaining=pending.iterator()
    return chosen.map {it ?: if(remaining.hasNext())remaining.next().actor else null}
}

internal fun recastPlacement(group:String?,key:String,index:Int,count:Int):Placement=when(group){
    "group/racing","group/swimsuit"->Placement()
    "group/magical"->when(key) {
        "ch0325"->Placement(x=.46f)
        "ch0326"->Placement(x=.27f,z=-.045f)
        else->Placement(x=-.32f)
    }
    else->Placement(x=((count-1)*.5f-index)*.95f)
}
