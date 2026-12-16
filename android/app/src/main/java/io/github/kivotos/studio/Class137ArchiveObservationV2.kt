package io.github.kivotos.studio

import java.util.Collections
import java.util.Locale
import java.util.concurrent.CancellationException

/** Observed archive coordinates, never a native instance ID or an actor/Body authority. */
internal data class ArchiveComponentIdV2(val bundle:String,val cab:String,val pathId:Long,val classId:Int)
internal data class RawComponentPointerV2(val fileId:Int,val pathId:Long)
internal enum class ArchiveSlotStateV2 { LOCAL, NIL, MISSING, MALFORMED, EXTERNAL_UNPROVED, UNRESOLVED, WRONG_CLASS }
internal data class ArchiveSlotV2(
    val raw:RawComponentPointerV2?,val state:ArchiveSlotStateV2,val target:ArchiveComponentIdV2?=null
)
internal enum class ArchiveVectorStateV2 { PRESENT, MISSING, MALFORMED, OVER_LIMIT }
internal data class ArchiveSlotsV2(val state:ArchiveVectorStateV2,val slots:List<ArchiveSlotV2>)
internal data class ArchiveSkinFieldsV2(
    val ownerLink:ArchiveSlotV2,val returnsToExactOwner:Boolean,
    val mesh:ArchiveSlotV2,val materialSlots:ArchiveSlotsV2,
    val rootBone:ArchiveSlotV2,val bones:ArchiveSlotsV2,val rendererEnabled:Boolean?
)
internal enum class ArchiveComponentKindV2 { SKIN_137, STATIC_23, OTHER, UNKNOWN }
internal data class ArchiveComponentOccurrenceV2(
    val ordinal:Int,val reference:ArchiveSlotV2,val kind:ArchiveComponentKindV2,val skin:ArchiveSkinFieldsV2?
)
internal data class ArchiveClass137CensusV2(
    val owner:ArchiveComponentIdV2,val ownerActive:Boolean?,
    val occurrences:List<ArchiveComponentOccurrenceV2>,val distinctKnownOccurrences:Boolean
)

/** Backend reads only the pinned CAB. It never opens a dependency by a filename or object name. */
internal interface MountedComponentTableV2<T:Any> {
    fun identity(obj:T):ArchiveComponentIdV2
    fun local(owner:T,pathId:Long):T?
    fun externals(owner:T):Int
    fun fields(obj:T):Map<String,Any>?
}

private fun <T> List<T>.freezeComponentsV2():List<T> = Collections.unmodifiableList(ArrayList(this))
private fun componentBoolV2(value:Any?)=when(value){true,1->true;false,0->false;else->null}

private class OneOwnerComponentsV2<T:Any>(private val table:MountedComponentTableV2<T>){
    private data class Seen<T:Any>(val observation:ArchiveSlotV2,val value:T?=null)
    private fun knownId(id:ArchiveComponentIdV2)=id.pathId!=0L && id.classId>0 &&
        id.bundle.isNotBlank() && id.cab.isNotBlank()
    private fun typedField(owner:T,v:Any?,klass:Int?=null):Seen<T> {
        if(v==null)return Seen(ArchiveSlotV2(null,ArchiveSlotStateV2.MISSING))
        val row=v as? Map<*,*> ?: return Seen(ArchiveSlotV2(null,ArchiveSlotStateV2.MALFORMED))
        val file=row["m_FileID"] as? Int
        val path=row["m_PathID"] as? Long
        if(file==null || path==null)return Seen(ArchiveSlotV2(null,ArchiveSlotStateV2.MALFORMED))
        val raw=RawComponentPointerV2(file,path)
        if(file==0 && path==0L)return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.NIL))
        if(file<0 || file>table.externals(owner) || path==0L)
            return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.MALFORMED))
        if(file!=0)return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.EXTERNAL_UNPROVED))
        val target=table.local(owner,path) ?: return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.UNRESOLVED))
        val actual=table.identity(target);val source=table.identity(owner)
        if(!knownId(actual) || actual.pathId!=path || actual.bundle!=source.bundle || actual.cab!=source.cab)
            return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.UNRESOLVED))
        if(klass!=null && actual.classId!=klass)return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.WRONG_CLASS,actual))
        return Seen(ArchiveSlotV2(raw,ArchiveSlotStateV2.LOCAL,actual),target)
    }
    private fun vector(owner:T,v:Any?,klass:Int,cap:Int):ArchiveSlotsV2 {
        if(v==null)return ArchiveSlotsV2(ArchiveVectorStateV2.MISSING,emptyList())
        val items=v as? List<*> ?: return ArchiveSlotsV2(ArchiveVectorStateV2.MALFORMED,emptyList())
        if(items.size>cap)return ArchiveSlotsV2(ArchiveVectorStateV2.OVER_LIMIT,emptyList())
        return ArchiveSlotsV2(ArchiveVectorStateV2.PRESENT,items.map {typedField(owner,it,klass).observation}.freezeComponentsV2())
    }
    private fun skin(owner:T,renderer:T):ArchiveSkinFieldsV2? {
        val f=table.fields(renderer) ?: return null
        val back=typedField(renderer,f["m_GameObject"],1)
        return ArchiveSkinFieldsV2(back.observation,back.value===owner,
            typedField(renderer,f["m_Mesh"],43).observation,
            vector(renderer,f["m_Materials"],21,128),
            typedField(renderer,f["m_RootBone"],4).observation,
            vector(renderer,f["m_Bones"],4,2048),
            componentBoolV2(f["m_Enabled"]))
    }
    fun observe(owner:T,current:()->Boolean):ArchiveClass137CensusV2? {
        if(!current())return null
        val id=table.identity(owner)
        if(id.classId!=1 || !knownId(id) || table.local(owner,id.pathId)!==owner)return null
        val f=table.fields(owner) ?: return null
        val slots=f["m_Component"] as? List<*> ?: return null
        if(slots.isEmpty() || slots.size>256)return null
        val seen=HashSet<ArchiveComponentIdV2>()
        var distinct=true
        val out=ArrayList<ArchiveComponentOccurrenceV2>(slots.size)
        for((ordinal,slot) in slots.withIndex()){
            if(!current())return null
            val row=slot as? Map<*,*>
            val hit=if(row==null)Seen<T>(ArchiveSlotV2(null,ArchiveSlotStateV2.MALFORMED))
                else typedField(owner,row["component"])
            val target=hit.observation.target
            if(target==null || !seen.add(target))distinct=false
            val kind=when(target?.classId){
                137->ArchiveComponentKindV2.SKIN_137
                23->ArchiveComponentKindV2.STATIC_23
                null->ArchiveComponentKindV2.UNKNOWN
                else->ArchiveComponentKindV2.OTHER
            }
            val fields=if(kind==ArchiveComponentKindV2.SKIN_137)skin(owner,checkNotNull(hit.value)) else null
            out.add(ArchiveComponentOccurrenceV2(ordinal,hit.observation,kind,fields))
        }
        if(!current())return null
        return ArchiveClass137CensusV2(id,componentBoolV2(f["m_IsActive"]),out.freezeComponentsV2(),distinct)
    }
}

internal fun <T:Any> observeClass137ArchiveV2(knownOwner:T,table:MountedComponentTableV2<T>,
                                           current:()->Boolean):ArchiveClass137CensusV2? =
    OneOwnerComponentsV2(table).observe(knownOwner,current)

/**
 * C11 caller must already possess the exact selected class1 object and current
 * authorized bytes. Off route: do not assign certificates to the fallback-selected
 * ActorReader root; this observation doesn't prove whole-rig, external or native identity.
 */
internal fun observeMountedClass137V2(knownOwner:UnityObject,current:()->Boolean):ArchiveClass137CensusV2? =
    observeClass137ArchiveV2(knownOwner,object:MountedComponentTableV2<UnityObject>{
        override fun identity(obj:UnityObject)=ArchiveComponentIdV2(obj.asset.sourceBundle,
            obj.asset.name.lowercase(Locale.ROOT),obj.id,obj.classId)
        override fun local(owner:UnityObject,pathId:Long)=owner.asset.objects[pathId]?.takeIf {it.asset===owner.asset}
        override fun externals(owner:UnityObject)=owner.asset.externals.size
        override fun fields(obj:UnityObject)=try{obj.fieldsExactForVerifiedExposure()}
            catch(e:CancellationException){throw e}
            catch(e:InterruptedException){Thread.currentThread().interrupt();throw e}
            catch(_:Exception){null}
    },current)
