package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections

private typealias Obj24=ScopedObservedRawObjectV2
private typealias Ref24=ScopedObservedPPtrV2
private fun <T> freeze24(xs:List<T>):List<T> = Collections.unmodifiableList(ArrayList(xs))

// Exact producer profiles of the sealed, author-created outer fixture. These include the
// serialized type header, including scriptIndex and scriptID, and the COMPLETE TypeTree.
// A profile match never stands in for checking the actual m_Script reference and identity.
internal enum class ScopedTimelineTypeV24(val cls:Int,val digest:String) {
    MonoScript(115,"dce7222b0f9a9ddd6e215d490f68134f9e7475330f48bc083314a1390b0a56ec"),
    TimelineAsset(114,"0345553e8f7bfb6f8e6136b9e679739cc1edeb809bcfbe38adf1f47142791c14"),
    ControlTrack(114,"962ab4b6d70ed8e9288d61ed17b51dd61a08d71e35bea2e49278c6ba3d68de22"),
    AnimationTrack(114,"23cea802afa7a4c8e8aed75c163dda5ca81c3e2b8a3d859dc2e82114f27dd45c"),
    MarkerTrack(114,"9b013e14665493c2df6cdb3dbb2ca670d40ddbbb6229e85c3861b45177e006fb"),
    ControlPlayableAsset(114,"e57128b795404f6dd95f15cd2483066121df3e8572aae714e4f0c4c25cd9f97a"),
    AnimationPlayableAsset(114,"c6474e21d5b358dd0e0abf6bef43c31aceae1d4473cf74ce6ab7fbb7c9cba3f1"),
    PlayableDirector(320,"51e0eb75ee741a0d1d5b2e62b6b3b8e4d47fe7c2ee1e44407c9d91138b99bec2")
}

private typealias Tag24=ScopedTimelineTypeV24

internal fun scopedControlTypeV24(cls:Int,type:ByteBuffer):ScopedTimelineTypeV24? {
    if(cls!=114 && cls!=115 && cls!=320)return null
    val digest=MessageDigest.getInstance("SHA-256")
    digest.update(type.duplicate())
    val signature=digest.digest().scopedHexV2()
    return Tag24.entries.singleOrNull {it.cls==cls && it.digest==signature}
}

internal data class ScopedControlConfigV24(
    val propertyKey:String,val defaultValue:Ref24,val prefabGameObject:Ref24,
    val updateParticle:Boolean,val particleRandomSeed:Int,val updateDirector:Boolean,
    val updateITimeControl:Boolean,val searchHierarchy:Boolean,val active:Boolean,
    val postPlayback:Int,val directorOnClipEnd:Int
)
internal data class ScopedClipV24(
    val ordinal:Int,val assetRef:Ref24,val asset:Obj24,val assetKind:ScopedTimelineTypeV24,
    val clock:ScopedClockV24,val animation:Ref24?,val control:ScopedControlConfigV24?
)
internal class ScopedTrackV24(
    val ordinal:Int,val rootRef:Ref24,val target:Obj24,val kind:ScopedTimelineTypeV24,clips:List<ScopedClipV24>
) {
    val clips=freeze24(clips)
}
internal data class ScopedDirectorBindingV24(val ordinal:Int,val key:Ref24,val value:Ref24)
internal class ScopedStageMountV24(
    val actor:ScopedActorWalkV23,val componentOrdinal:Int,val director:Obj24,val gameObject:Ref24,
    val playableAsset:Ref24,bindings:List<ScopedDirectorBindingV24>,val exposedName:String,
    val mount:Ref24,val mountNode:ScopedActorNodeV23
) {
    val bindings=freeze24(bindings)
}
internal class ScopedControlSourceV24(
    val requested:ScopedCutAddressV2,val declaration:ScopedContainerEntryV2,
    val timeline:Obj24,tracks:List<ScopedTrackV24>,val separateMarker:ScopedTrackV24,
    val controlTrack:ScopedTrackV24,val controlClip:ScopedClipV24,
    val stage:ScopedStageMountV24?,pointers:List<Ref24>
) {
    val tracks=freeze24(tracks)
    val pointers=freeze24(pointers)
    // The external prefab is NOT the recipient by implication. A current post-ack closure
    // must resolve the original raw pointer. Even that does not establish a native scene.
    val nativeOwnerVerified get()=false
}

private class ReadControlV24(
    private val objects:Map<Long,Obj24>,private val external:Int,private val live:()->Boolean,
    private val take:(Obj24)->Pair<ScopedTimelineTypeV24,ByteBuffer>
) {
    private val pointers=ArrayList<Ref24>()
    private val seen=HashSet<Pair<Obj24,String>>()
    private val scripts=HashMap<Long,Tag24>()
    private var left=160
    private var clipBudget=48
    private fun local(p:Ref24):Obj24 {
        require(p.fileId==0 && p.signedPathId!=0L)
        return objects.getValue(p.signedPathId).also{require(it.classId==p.expectedTargetClass && it.cab==p.source.cab)}
    }
    private fun view(o:Obj24):Pair<Tag24,ByteBuffer> {
        require(live() && --left>=0 && objects[o.signedPathId]===o)
        return take(o).also { (kind,b)->
            require(kind.cls==o.classId && b.order()==ByteOrder.LITTLE_ENDIAN && b.position()==0 && b.remaining() in 1..65536)
        }
    }
    private fun ByteBuffer.count(cap:Int)=int.also {require(it in 0..cap)}
    private fun ByteBuffer.jump(n:Int){require(n in 0..remaining());position(position()+n)}
    private fun ByteBuffer.align(){jump((-position()) and 3)}
    private fun ByteBuffer.text(max:Int=1024):String {
        val n=count(max)
        require(n<=remaining())
        val s=Charsets.UTF_8.newDecoder().decode(slice().apply{limit(n)}).toString()
        require('\u0000' !in s)
        jump(n);align()
        return s
    }
    private fun ByteBuffer.bit():Boolean {
        val flag=get().toInt()
        require(flag in 0..1)
        align()
        return flag==1
    }
    private fun ByteBuffer.number()=double.also {require(it.isFinite())}
    private fun ByteBuffer.floats(n:Int){repeat(n){require(float.isFinite())}}
    private fun ByteBuffer.nil(){require(int==0 && long==0L)}
    private fun ByteBuffer.done(){require(live() && !hasRemaining())}
    private fun ByteBuffer.ptr(o:Obj24,name:String,type:Int,zero:Boolean=false):Ref24 {
        require(pointers.size<512 && seen.add(o to name))
        val result=ScopedObservedPPtrV2(o,name,int,long,type,zero)
        require(result.fileId in 0..external)
        if(result.signedPathId==0L)require(zero && result.fileId==0)
        else if(result.fileId==0)local(result)
        pointers.add(result)
        return result
    }
    private fun ByteBuffer.mono(o:Obj24,kind:Tag24){
        require(kind.cls==114)
        nil() // Standalone scriptables only.
        require(bit())
        val script=local(ptr(o,"m_Script",115))
        val prior=scripts.put(script.signedPathId,kind)
        if(prior==null){
            val (tag,b)=view(script)
            require(tag==Tag24.MonoScript && b.text(128)==kind.name)
            b.int;b.jump(16)
            require(b.text(128)==kind.name && b.text(128)=="UnityEngine.Timeline" && b.text(128)=="Unity.Timeline")
            b.done()
        }else require(prior==kind)
        text() // m_Name never chooses an object.
    }
    private fun canonical(value:String)=value.toIntOrNull()?.let{it!=0 && it.toString()==value}==true
    private fun ByteBuffer.control(o:Obj24):ScopedControlConfigV24 {
        val key=text(11)
        require(canonical(key))
        val fallback=ptr(o,"sourceGameObject.defaultValue",1,true)
        require(fallback.fileId==0 && fallback.signedPathId==0L)
        val prefab=ptr(o,"prefabGameObject",1)
        val result=ScopedControlConfigV24(key,fallback,prefab,bit(),int,bit(),bit(),bit(),bit(),int,int)
        require(result.active && result.updateDirector && !result.updateITimeControl && !result.updateParticle)
        return result
    }
    private fun ByteBuffer.curve(){
        // Both weight curves have a typed vector<Keyframe> (28 bytes per element).
        jump(Math.multiplyExact(count(64),28));align()
        repeat(3){int}
    }
    private fun ByteBuffer.animation(o:Obj24):Ref24 {
        val ref=ptr(o,"m_Clip",74)
        floats(6);bit();int;bit();bit();int;int;floats(4)
        return ref
    }
    private fun ByteBuffer.clip(track:Obj24,ordinal:Int,control:Boolean):ScopedClipV24 {
        require(live() && --clipBudget>=0)
        val base="m_Clips[$ordinal]"
        int
        val start=number();val clipIn=number()
        val assetRef=ptr(track,"$base.m_Asset",114)
        val duration=number();val speed=number()
        require(start>=0.0 && duration>0.0 && (start+duration).isFinite() && speed>0.0)
        require(local(ptr(track,"$base.m_ParentTrack",114))===track)
        repeat(4){number()}
        curve();curve()
        int;int
        require(int==0) // only empty exposed parameter lists
        nil();bit()
        val post=int;val pre=int
        require(pre in 0..4 && post in 0..4 && (!control || pre==0 && post==0))
        number();number();text()
        val asset=local(assetRef)
        val (kind,b)=view(asset)
        require(kind==(if(control)Tag24.ControlPlayableAsset else Tag24.AnimationPlayableAsset))
        b.mono(asset,kind)
        val c=if(control)b.control(asset) else null
        val a=if(!control)b.animation(asset) else null
        b.done()
        val clock=ScopedClockV24(start.toRawBits(),duration.toRawBits(),clipIn.toRawBits(),speed.toRawBits(),pre,post)
        return ScopedClipV24(ordinal,assetRef,asset,kind,clock,a,c)
    }

    private fun ByteBuffer.animationTail(){
        int;int;floats(6);number();bit();bit();int;int;floats(6)
        nil();bit();int;nil() // no avatar mask or infinite clip in this profile
        floats(8);bit()
    }
    private fun track(timeline:Obj24,ordinal:Int,ref:Ref24):ScopedTrackV24 {
        val obj=local(ref)
        val (kind,b)=view(obj)
        if(ordinal<0)require(kind==Tag24.MarkerTrack)
        else require(kind==Tag24.ControlTrack || kind==Tag24.AnimationTrack)
        b.mono(obj,kind)
        b.int;b.nil();b.bit();require(!b.bit());require(b.text().isEmpty());b.nil()
        require(local(b.ptr(obj,"m_Parent",114))===timeline && b.int==0)
        val count=b.count(32)
        when(kind){
            Tag24.MarkerTrack->require(count==0)
            Tag24.ControlTrack->require(count==1)
            else->require(count>0)
        }
        val clips=List(count){b.clip(obj,it,kind==Tag24.ControlTrack)}
        require(b.int==0) // MarkerList.m_Objects
        if(kind==Tag24.AnimationTrack)b.animationTail()
        b.done()
        return ScopedTrackV24(ordinal,ref,obj,kind,clips)
    }
    private fun stage(
        actor:ScopedActorWalkV23,timeline:Obj24,roots:List<ScopedTrackV24>,key:String
    ):ScopedStageMountV24 {
        // Only the exact root's direct component table can supply a Director. An unrelated
        // child can contain a second Director and the very same property key.
        val root=actor.nodes.single {it.childOrdinals.isEmpty()}
        val slot=root.owner.occurrences.single {it.reference.target?.classId==320}
        val raw=requireNotNull(slot.reference.raw)
        val link=ScopedObservedPPtrV2(actor.root,"m_Component[${slot.ordinal}].component",raw.fileId,raw.pathId,320)
        require(seen.add(actor.root to link.field) && slot.reference.target?.pathId==raw.pathId)
        pointers.add(link)
        val owner=local(link)
        val (tag,b)=view(owner)
        require(tag==Tag24.PlayableDirector)
        val go=b.ptr(owner,"m_GameObject",1)
        require(local(go)===actor.root && b.bit())
        val asset=b.ptr(owner,"m_PlayableAsset",114)
        require(local(asset)===timeline)
        b.int;b.int;b.int;b.number()
        val allowed=roots.filter {it.kind==Tag24.AnimationTrack}.map {it.target}.toMutableSet()
        val bindings=List(b.count(16)){i->
            val name="m_SceneBindings[$i]"
            val track=b.ptr(owner,"$name.key",114)
            require(allowed.remove(local(track)))
            val value=b.ptr(owner,"$name.value",95)
            val animator=local(value)
            require(actor.nodes.singleOrNull {n->n.owner.occurrences.any {it.reference.target?.pathId==animator.signedPathId}}!=null)
            ScopedDirectorBindingV24(i,track,value)
        }
        require(allowed.isEmpty() && b.int==1 && b.text(11)==key)
        val mount=b.ptr(owner,"m_ExposedReferences.m_References[0].second",1)
        val mounted=local(mount)
        require(mounted!==actor.root)
        val node=actor.nodes.single {it.owner.owner.pathId==mounted.signedPathId}
        b.done()
        return ScopedStageMountV24(actor,slot.ordinal,owner,go,asset,bindings,key,mount,node)
    }
    fun read(q:ScopedCutAddressV2,d:ScopedContainerEntryV2,actor:ScopedActorWalkV23?):ScopedControlSourceV24 {
        val timeline=objects.getValue(d.signedTargetPathId)
        require(timeline.classId==114 && timeline.cab==d.declaringContainer.cab)
        val (type,b)=view(timeline)
        require(type==Tag24.TimelineAsset)
        b.mono(timeline,type);b.int
        val roots=List(b.count(16)){b.ptr(timeline,"m_Tracks[$it]",114)}
        require(roots.isNotEmpty() && roots.map {local(it)}.distinct().size==roots.size)
        b.number();b.number();b.bit()
        require(b.int==0)
        val marker=b.ptr(timeline,"m_MarkerTrack",114)
        require(roots.none {local(it)===local(marker)})
        b.done()
        val separate=track(timeline,-1,marker)
        val tracks=roots.mapIndexed {index,r->track(timeline,index,r)}
        // This narrow proof is for the sole unambiguous control. No selecting 'first',
        // suffix, arbitrary exposed name, unrelated mount, or unlicensed dependency load.
        val track=tracks.single {it.kind==Tag24.ControlTrack}
        val clip=track.clips.single()
        val selected=checkNotNull(clip.control)
        val director=actor?.let {stage(it,timeline,tracks,selected.propertyKey)}
        require(live())
        return ScopedControlSourceV24(q,d,timeline,tracks,separate,track,clip,director,pointers)
    }
}

// Address is independently selected by the authorized snapshot and must also be an exact
// class-142 row of this CAB. An external timeline is NOT resolved by guessing a physical key.
// The outer TimelineAsset/Track/PlayableAsset themselves must be local; prefabGameObject
// can be external and remains just (source,FileID,PathID,expected class) until post-ack.
internal fun scopedSourceControlV24(
    row:ScopedCutRowV2,requested:List<ScopedCutAddressV2>,addresses:List<ScopedContainerEntryV2>,
    objects:List<Obj24>,external:Int,actors:List<ScopedActorWalkV23>,live:()->Boolean,
    take:(Obj24)->Pair<ScopedTimelineTypeV24,ByteBuffer>
):ScopedControlSourceV24? {
    if(row.roleMask and 2==0)return null
    val q=requested.singleOrNull {it.role==LocalExSelectionRole.TIMELINE} ?: return null
    if(q.classId!=114 || q.declaringKey!=row.exactKey || q.physicalKey!=row.exactKey)return null
    val d=localTimelineEntry(q.exactAddress,addresses,objects) ?: return null
    val table=objects.associateBy {it.signedPathId}
    require(table.size==objects.size)
    val actor=actors.singleOrNull {it.requested.role==LocalExSelectionRole.ORIGINAL_ACTOR}
    return ReadControlV24(table,external,live,take).read(q,d,actor)
}
