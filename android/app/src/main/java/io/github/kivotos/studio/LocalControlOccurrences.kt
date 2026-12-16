package io.github.kivotos.studio

import java.util.Collections
import java.security.MessageDigest

// Unity asks for dependencies in loader order, which need not match pointer traversal.
internal class NestedDelivery {
    private val hashes=linkedMapOf<String,String>()
    fun record(bundle:GameBundle,bytes:ByteArray){
        val digest=digest(bytes)
        val earlier=hashes.put(bundle.path,digest)
        check(earlier==null || earlier==digest){"本机时间轴已变化，请重新选择演出"}
    }
    fun seal()=hashes.toMap().also {require(it.isNotEmpty())}
    companion object {
        fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).scopedHexV2()
    }
}

// Addressables can put the declaring container in a different CAB from its target.
// Resolve even same-address clip subassets by the declaring CAB's PPtr, never by name.
internal fun resolvedTimelineEntry(
    address:String,rows:List<ScopedContainerEntryV2>,
    resolve:(ScopedContainerEntryV2)->ScopedObservedRawObjectV2
):ScopedObservedRawObjectV2 {
    val seen=hashSetOf<Pair<String,Long>>()
    return rows.asSequence().filter {it.exactAssetAddress.equals(address,true)}.map {row->
        require(address==row.exactAssetAddress && row.declaringContainer.classId==142 &&
            row.rawFileId>=0 && row.signedTargetPathId!=0L)
        resolve(row).also {obj->
            require(obj.signedPathId==row.signedTargetPathId && obj.cab.isNotBlank() &&
                (row.rawFileId!=0 || row.declaringContainer.cab==obj.cab) &&
                (obj.classId==74 || obj.classId==114) && seen.add(obj.cab to obj.signedPathId))
        }
    }.single {it.classId==114}
}


internal data class SelectedControlTimeline(
    val address:String,val cabName:String,val pathId:Long,val externalCabs:List<String>,
    val clips:List<LocalControlOccurrence>,val externalControlScript:UnityObject?=null,
    val delivery:Map<String,String> = emptyMap()
) {
    companion object {
        fun captureGraph(lib:UnityLibrary,owners:List<UnityAsset>,address:String,playable:UnityObject,
                         inputs:NestedDelivery,current:()->Boolean):SelectedControlTimeline {
            check(current())
            val cabs=owners.associateBy {it.name.lowercase()}
            require(cabs.size==owners.size && owners.isNotEmpty())
            val rows=owners.flatMap {cab->
                check(current())
                cab.objects.values.filter {it.classId==142}.flatMap {container->
                    val source=ScopedObservedRawObjectV2(cab.name.lowercase(),container.id,142)
                    container.fieldsExactForVerifiedExposure().getValue("m_Container").rows()
                        .filter {address.equals(it["first"] as String,true)}.map {row->
                            val ref=row.getValue("second").fields().getValue("asset").fields()
                            ScopedContainerEntryV2(source,row.getValue("first") as String,ref.i("m_FileID"),
                                ref.getValue("m_PathID") as Long)
                        }
                }
            }
            var chosen:UnityObject?=null
            val typed=resolvedTimelineEntry(address,rows){row->
                val from=cabs.getValue(row.declaringContainer.cab)
                val obj=requireNotNull(lib.resolve(from,mapOf("m_FileID" to row.rawFileId,
                    "m_PathID" to row.signedTargetPathId)))
                if(obj.classId==114)chosen=obj
                ScopedObservedRawObjectV2(obj.asset.name.lowercase(),obj.id,obj.classId)
            }
            val target=requireNotNull(chosen).asset
            require(typed.signedPathId==playable.id && playable.classId==114 && target.sameCab(playable.asset))
            val clips=readControlOccurrences(target,playable.id,null,lib,current)
            return SelectedControlTimeline(address,typed.cab,playable.id,target.externals.toList(),clips,delivery=inputs.seal())
        }
        fun capture(cab:UnityAsset,address:String,pathId:Long,externalControlScript:UnityObject?=null,
                    current:()->Boolean):SelectedControlTimeline {
            check(current())
            val name=cab.name.lowercase()
            val container=cab.objects.values.single {it.classId==142}
            val source=ScopedObservedRawObjectV2(name,container.id,142)
            val rows=container.fieldsExactForVerifiedExposure().getValue("m_Container").rows().map {row->
                val ref=row.getValue("second").fields().getValue("asset").fields()
                ScopedContainerEntryV2(source,row.getValue("first") as String,ref.i("m_FileID"),ref.getValue("m_PathID") as Long)
            }
            val objects=cab.objects.values.map {ScopedObservedRawObjectV2(name,it.id,it.classId)}
            val entry=requireNotNull(localTimelineEntry(address,rows,objects))
            require(entry.signedTargetPathId==pathId)
            val controls=localControlOccurrences(cab,entry,externalControlScript,current)
            return SelectedControlTimeline(address,name,pathId,cab.externals.toList(),controls,externalControlScript)
        }
    }

    fun verifyDelivery(key:String,bytes:ByteArray,current:()->Boolean) {
        check(current())
        if(delivery.isNotEmpty()){
            check(delivery.getValue(key)==NestedDelivery.digest(bytes) && current()){"本机时间轴已变化，请重新选择演出"}
            return
        }
        val cab=UnityArchive(key,bytes,16*1024*1024).assets.single {it.name.equals(cabName,true)}
        check(capture(cab,address,pathId,externalControlScript,current)==this && current()){"本机时间轴已变化，请重新选择演出"}
    }
}

internal data class ScopedObservedRawObjectV2(val cab:String,val signedPathId:Long,val classId:Int)

internal data class ScopedObservedPPtrV2(
    val source:ScopedObservedRawObjectV2,val field:String,val fileId:Int,val signedPathId:Long,
    val expectedTargetClass:Int,val allowExactZero:Boolean=false
)

// PPtr<Object> in m_Container is untyped. It is NOT an assertion about the target class.
internal data class ScopedContainerEntryV2(
    val declaringContainer:ScopedObservedRawObjectV2,val exactAssetAddress:String,
    val rawFileId:Int,val signedTargetPathId:Long
)

// A CN playable can share its exact container address with AnimationClip subassets.
internal fun localTimelineEntry(
    address:String,addresses:List<ScopedContainerEntryV2>,objects:List<ScopedObservedRawObjectV2>
):ScopedContainerEntryV2? {
    val hits=addresses.filter {it.exactAssetAddress.equals(address,true)}
    if(hits.isEmpty())return null
    val byId=objects.associateBy {it.cab to it.signedPathId}
    val seen=HashSet<ScopedObservedRawObjectV2>()
    return hits.filter {entry->
        require(entry.exactAssetAddress==address && entry.rawFileId==0)
        val obj=byId.getValue(entry.declaringContainer.cab to entry.signedTargetPathId)
        require(seen.add(obj) && (obj.classId==74 || obj.classId==114))
        obj.classId==114
    }.single()
}


internal data class ScopedClockV24(
    val startBits:Long,val durationBits:Long,val clipInBits:Long,val speedBits:Long,
    val preMode:Int,val postMode:Int
)

internal data class LocalControlOccurrence(
    val trackId:Long,val clipOrdinal:Int,val clock:ScopedClockV24,val prefab:ScopedObservedPPtrV2,
    val active:Boolean,val updateDirector:Boolean,val updateParticle:Boolean,val updateITimeControl:Boolean
)

// Read the already selected CAB only. Subassets can share a container address, and
// control clips can share a prefab. Neither the address nor clip order identifies an actor.
internal fun localControlOccurrences(cab:UnityAsset,entry:ScopedContainerEntryV2,
                                     externalControlScript:UnityObject?=null,current:()->Boolean):List<LocalControlOccurrence> {
    require(entry.declaringContainer.cab==cab.name.lowercase() && entry.rawFileId==0)
    return readControlOccurrences(cab,entry.signedTargetPathId,externalControlScript,null,current)
}

private fun readControlOccurrences(cab:UnityAsset,pathId:Long,externalControlScript:UnityObject?,
                                   lib:UnityLibrary?,current:()->Boolean):List<LocalControlOccurrence> {
    fun resolve(owner:UnityAsset,ref:Map<String,Any>,cls:Int):UnityObject {
        val file=ref.i("m_FileID")
        require(file in 0..owner.externals.size && ref.getValue("m_PathID") as Long!=0L)
        val obj=if(file==0)owner.objects.getValue(ref.getValue("m_PathID") as Long)
            else requireNotNull(lib?.resolve(owner,ref))
        require(obj.classId==cls && (file==0 || obj.asset.name.equals(owner.externals[file-1],true)))
        return obj
    }
    fun script(owner:UnityAsset,fields:Map<String,Any>,type:String){
        val ref=fields.getValue("m_Script").fields()
        val file=ref.i("m_FileID")
        val script=if(file==0 || lib!=null)resolve(owner,ref,115) else {
            // Some JP controls share their MonoScript with a different CAB.
            val obj=requireNotNull(externalControlScript)
            require(type=="ControlPlayableAsset" && obj.classId==115 && obj.id==ref["m_PathID"] &&
                obj.asset.name.equals(owner.externals[file-1],true))
            obj
        }
        val info=script.fieldsExactForVerifiedExposure()
        require(info["m_ClassName"]==type && info["m_Namespace"]=="UnityEngine.Timeline" &&
            info["m_AssemblyName"]==(if(script.asset.version=="2021.3.56f2")"Unity.Timeline.dll" else "Unity.Timeline"))
    }
    val timeline=cab.objects.getValue(pathId)
    require(timeline.classId==114 && current())
    val root=timeline.fieldsExactForVerifiedExposure()
    script(cab,root,"TimelineAsset")
    val seen=HashSet<Pair<String,Long>>()
    val result=ArrayList<LocalControlOccurrence>()
    fun visit(ref:Map<String,Any>,parent:UnityObject,depth:Int){
        check(current())
        val track=resolve(parent.asset,ref,114)
        require(depth<=32 && seen.add(track.asset.name.lowercase() to track.id))
        val fields=track.fieldsExactForVerifiedExposure()
        require(resolve(track.asset,fields.getValue("m_Parent").fields(),114)===parent)
        for((index,clip) in fields.getValue("m_Clips").rows().withIndex()){
            check(current())
            require(resolve(track.asset,clip.getValue("m_ParentTrack").fields(),114)===track)
            val asset=resolve(track.asset,clip.getValue("m_Asset").fields(),114)
            val config=asset.fieldsExactForVerifiedExposure()
            val ptr=config["prefabGameObject"]?.fields() ?: continue
            script(asset.asset,config,"ControlPlayableAsset")
            val file=ptr.getValue("m_FileID") as Int
            val id=ptr.getValue("m_PathID") as Long
            if(file==0 && id==0L)continue // Control of an existing scene object, no prefab instance.
            require(file in 0..asset.asset.externals.size && id!=0L)
            if(file==0 || lib!=null)resolve(asset.asset,ptr,1)
            fun number(key:String)=(clip.getValue(key) as Double).also {require(it.isFinite())}
            fun flag(key:String)=when(config.getValue(key)){
                0,false->false
                1,true->true
                else->error("Invalid control flag")
            }
            val start=number("m_Start");val duration=number("m_Duration");val speed=number("m_TimeScale")
            require(start>=0 && duration>0 && speed>0 && (start+duration).isFinite())
            val clock=ScopedClockV24(start.toRawBits(),duration.toRawBits(),number("m_ClipIn").toRawBits(),
                speed.toRawBits(),clip.getValue("m_PreExtrapolationMode") as Int,clip.getValue("m_PostExtrapolationMode") as Int)
            val source=ScopedObservedRawObjectV2(asset.asset.name.lowercase(),asset.id,114)
            result.add(LocalControlOccurrence(track.id,index,clock,ScopedObservedPPtrV2(source,"prefabGameObject",file,id,1),
                flag("active"),flag("updateDirector"),flag("updateParticle"),flag("updateITimeControl")))
        }
        for(child in fields.getValue("m_Children").rows())visit(child,track,depth+1)
    }
    for(track in root.getValue("m_Tracks").rows())visit(track,timeline,0)
    check(current())
    return Collections.unmodifiableList(result)
}
