package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections

/** Compact, exact, verified local *observations*. No native handles or rights to present a scene. */
internal class ScopedActorNodeV23(
    route:List<Int>,val transform:ScopedObservedRawObjectV2,val owner:ArchiveClass137CensusV2
) {
    val childOrdinals:List<Int> = Collections.unmodifiableList(ArrayList(route))
}
internal class ScopedActorWalkV23(
    val requested:ScopedCutAddressV2,val declaration:ScopedContainerEntryV2,
    val root:ScopedObservedRawObjectV2,nodes:List<ScopedActorNodeV23>
) {
    val nodes:List<ScopedActorNodeV23> = Collections.unmodifiableList(ArrayList(nodes))
    val nativeOwnerVerified get()=false
}

// Hash the complete class header and actual serialized TypeTree bytes through the last local
// string. The following are the precise profiles observed in the sealed synthetic inputs, not
// an assertion about CN/JP sources. No generic fallback field reader or guessed byte offsets.
internal fun actorTypeKnownV23(cls:Int,type:ByteBuffer):Boolean {
    val signature=when(cls){
        1->"0f4134b233e4669530088509f04a60403a95239f3d07b28a905e0275b63c7c02"
        4->"8a97b4a26d0769ea623bef7ccf8458ba6012ddd2cb85a8fcf9319f7808847a3f"
        137->"6af9d1be7da394e7747291516083d28a2d4fa4d33d41486c60355b3a94d297b1"
        else->return false
    }
    val digest=MessageDigest.getInstance("SHA-256")
    digest.update(type.duplicate())
    return digest.digest().scopedHexV2()==signature
}

private typealias Object23=ScopedObservedRawObjectV2
private typealias Pointer23=Map<String,Any>

private class LocalSelectionWalkV23(
    private val row:ScopedCutRowV2,private val byId:Map<Long,Object23>,private val external:Int,
    private val take:(Object23)->ByteBuffer,private val live:()->Boolean
):MountedComponentTableV2<Object23>{
    private var pointerBudget=8192
    private var objectBudget=1024
    private val seen=hashSetOf<Long>()
    private val components=hashSetOf<Long>()
    private val nodes=ArrayList<ScopedActorNodeV23>()

    override fun identity(obj:Object23)=ArchiveComponentIdV2(row.exactKey,obj.cab,obj.signedPathId,obj.classId)
    override fun local(owner:Object23,pathId:Long)=byId[pathId]?.takeIf {it.cab==owner.cab}
    override fun externals(owner:Object23)=external
    private fun ByteBuffer.jump(size:Int) {require(size in 0..remaining());position(position()+size)}
    private fun ByteBuffer.align4()=jump((-position()) and 3)
    private fun ByteBuffer.flag()=when(get().toInt()){1->true;0->false;else->error("bool")}
    private fun ByteBuffer.count(max:Int)=int.also {require(it in 0..max)}
    private fun ByteBuffer.floats(num:Int){repeat(num){require(float.isFinite())}}
    private fun ByteBuffer.ptr():Pointer23 {
        require(--pointerBudget>=0)
        val file=int;val path=long
        require(file in 0..external && (path!=0L || file==0))
        return mapOf("m_FileID" to file,"m_PathID" to path)
    }
    private fun ByteBuffer.ptrs(cap:Int)=List(count(cap)){ptr()}
    private fun resolve(p:Pointer23,klass:Int):Object23 {
        require(p["m_FileID"]==0)
        return requireNotNull(byId[p.getValue("m_PathID") as Long]).also {require(it.classId==klass)}
    }
    private fun buffer(obj:Object23):ByteBuffer {
        require(live() && --objectBudget>=0 && byId[obj.signedPathId]===obj)
        return take(obj).also {
            require(it.position()==0 && it.remaining() in 1..65536 && it.order()==ByteOrder.LITTLE_ENDIAN)
        }
    }

    override fun fields(obj:Object23):Map<String,Any> {
        val b=buffer(obj)
        val result=when(obj.classId){
            1->{
                val slots=List(b.count(256)){mapOf("component" to b.ptr())}
                b.int // layer
                b.jump(b.count(2048));b.align4() // do not decode or compare names
                b.short
                mapOf("m_Component" to slots,"m_IsActive" to b.flag())
            }
            137->{
                val owner=b.ptr()
                val enabled=b.flag()
                b.jump(12);b.align4() // cast/receive through SmallMeshCulling
                b.short;b.align4();b.floats(1)
                b.int;b.int;b.short;b.short;b.floats(8) // layer, priority, lightmap indices and scales
                val materials=b.ptrs(128)
                b.jump(4);repeat(3){b.ptr()} // static batch indices, root, probe and LPPV
                b.int;b.short;b.short;b.int;b.int // sorting fields, mask, quality
                b.flag();b.flag();b.align4()
                val mesh=b.ptr()
                val bones=b.ptrs(2048)
                b.floats(b.count(2048))
                val root=b.ptr()
                b.floats(6);b.flag();b.align4()
                mapOf("m_GameObject" to owner,"m_Enabled" to enabled,"m_Materials" to materials,
                    "m_Mesh" to mesh,"m_Bones" to bones,"m_RootBone" to root)
            }
            else->error("unselected type")
        }
        require(!b.hasRemaining())
        return result
    }

    // Traverse only the selected role's authored class-4 edges. No "first Renderer", no scan of
    // arbitrary GameObjects, no default transform and no filename or bone-name matching.
    private fun walk(owner:Object23,expected:Object23?,parent:Object23?,route:List<Int>) {
        require(route.size<=32 && nodes.size<256 && live() && seen.add(owner.signedPathId))
        val census=requireNotNull(observeClass137ArchiveV2(owner,this,live))
        require(census.ownerActive!=null && census.distinctKnownOccurrences)
        for(slot in census.occurrences){
            val target=requireNotNull(slot.reference.target)
            require(slot.reference.state==ArchiveSlotStateV2.LOCAL && components.add(target.pathId))
            if(target.classId==137)require(slot.skin?.returnsToExactOwner==true)
        }
        val id=census.occurrences.single {it.reference.target?.classId==4}.reference.target!!.pathId
        val tr=requireNotNull(byId[id])
        require(expected==null || tr===expected)
        val b=buffer(tr)
        require(resolve(b.ptr(),1)===owner)
        b.floats(10) // local rotation, position, scale
        val children=b.ptrs(256)
        val father=b.ptr()
        require(!b.hasRemaining())
        if(parent==null)require(father["m_FileID"]==0 && father["m_PathID"]==0L)
        else require(resolve(father,4)===parent)
        nodes.add(ScopedActorNodeV23(route,tr,census))
        for((index,p) in children.withIndex()){
            val child=resolve(p,4)
            val go=resolve(buffer(child).ptr(),1)
            walk(go,child,tr,route+index)
        }
    }
    fun observe(q:ScopedCutAddressV2,d:ScopedContainerEntryV2):ScopedActorWalkV23 {
        val root=requireNotNull(byId[d.signedTargetPathId])
        require(root.classId==1 && root.cab==d.declaringContainer.cab && d.rawFileId==0)
        walk(root,null,null,emptyList())
        require(live())
        return ScopedActorWalkV23(q,d,root,nodes)
    }
}

internal fun scopedActorWalksV23(
    row:ScopedCutRowV2,requested:List<ScopedCutAddressV2>,addresses:List<ScopedContainerEntryV2>,
    objects:List<ScopedObservedRawObjectV2>,external:Int,live:()->Boolean,take:(Object23)->ByteBuffer
):List<ScopedActorWalkV23> {
    require(requested.size<=3)
    val candidates=requested.filter {q->
        val bit=when(q.role){
            LocalExSelectionRole.ORIGINAL_ACTOR->1
            LocalExSelectionRole.RECIPIENT_ACTOR->4
            LocalExSelectionRole.TIMELINE->0
        }
        q.classId==1 && row.roleMask and bit!=0 && q.declaringKey==row.exactKey && q.physicalKey==row.exactKey
    }
    if(candidates.isEmpty())return emptyList()
    val byId=objects.associateBy {it.signedPathId}
    require(byId.size==objects.size)
    return candidates.mapNotNull {q->
        val hits=addresses.filter {it.exactAssetAddress.equals(q.exactAddress,true)}
        if(hits.isEmpty())return@mapNotNull null
        val d=hits.single()
        require(q.exactAddress==d.exactAssetAddress)
        if(d.rawFileId!=0)return@mapNotNull null // cannot observe a different buffer through a guess
        LocalSelectionWalkV23(row,byId,external,take,live).observe(q,d)
    }
}
