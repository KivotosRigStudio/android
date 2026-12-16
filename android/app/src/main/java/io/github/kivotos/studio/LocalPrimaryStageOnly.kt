package io.github.kivotos.studio

import java.util.Locale
import java.util.zip.CRC32

/** Do not count a physically identified scene light as a top body track.
 * Limited to two captures in the CN73 game. Names are never proof of ownership. */
private data class PrimaryStageReceipt(val key:String,val scene:String,val track:PrimaryRef,
                                       val recording:PrimaryRef,val length:Float,val scenePrefab:PrimaryRef,val sceneDirector:PrimaryRef)
private val stageReceipts=listOf(
    PrimaryStageReceipt("ch0069","CH0069_Exs_Cutin",
        PrimaryRef("cab-92c3a49acf435bad9a759685558ca000",-4122014537746092095L,114),
        PrimaryRef("cab-92c3a49acf435bad9a759685558ca000",-4453557521756262463L,74),3.5f,
        PrimaryRef("cab-61c3b9a27965ef3e9804a643ff30bff6",7765707188110305836L,1),
        PrimaryRef("cab-61c3b9a27965ef3e9804a643ff30bff6",8944543788049967660L,320)),
    PrimaryStageReceipt("ch0082","CH0082_EX1_Cutin",
        PrimaryRef("cab-1450383df4b8ba22b248bab45ed7ed20",6536685560936171055L,114),
        PrimaryRef("cab-1450383df4b8ba22b248bab45ed7ed20",-5552796075264604625L,74),6.6666665f,
        PrimaryRef("cab-702a29c16b7eeb1b82e19d735da1af27",-7941957657026098425L,1),
        PrimaryRef("cab-702a29c16b7eeb1b82e19d735da1af27",4678810688783190791L,320)),
)

private fun UnityObject.pair()=asset.name.lowercase(Locale.ROOT) to id
private fun PrimaryRef.pair()=cab.lowercase(Locale.ROOT) to id
private fun UnityObject.rawPointer(raw:Any?):Pair<String,Long>? {
    val data=raw as? Map<*,*> ?: return null
    val id=data["m_PathID"] as? Long ?: return null
    val file=data["m_FileID"] as? Int ?: return null
    if(id==0L || file<0)return null
    val cab=if(file==0)asset.name else asset.externals.getOrNull(file-1) ?: return null
    return cab.lowercase(Locale.ROOT) to id
}
private fun UnityLibrary.stageComponents(go:UnityObject)=go.fields()["m_Component"].rows().map {
    requireNotNull(resolve(go.asset,it["component"].fields()))
}
private fun UnityLibrary.stageInPrefab(go:UnityObject,root:UnityObject):Boolean {
    var node=go
    val seen=mutableSetOf<UnityObject>()
    while(seen.size<64 && seen.add(node)) {
        if(node===root)return true
        val transform=stageComponents(node).singleOrNull {it.classId==4} ?: return false
        if(resolve(transform.asset,transform.fields()["m_GameObject"].fields())!==node)return false
        val parent=resolve(transform.asset,transform.fields()["m_Father"].fields())?.takeIf {it.classId==4}
            ?: return false
        val fields=parent.fields()
        if(fields["m_Children"].rows().count {resolve(parent.asset,it)===transform}!=1)return false
        node=resolve(parent.asset,fields["m_GameObject"].fields())?.takeIf {it.classId==1} ?: return false
        if(stageComponents(node).singleOrNull {it.classId==4}!==parent)return false
    }
    return false
}

private fun UnityLibrary.primaryLightAnimator(cut:DirectorAsset,k:Pair<String,Long>,
                                               root:UnityObject,director:UnityObject):UnityObject? {
    val bindings=director.fields()["m_SceneBindings"]?.rows() ?: return null
    val direct=bindings.filter {director.rawPointer(it["key"])==k}
    if(direct.isNotEmpty()) {
        val row=direct.singleOrNull() ?: return null
        val key=resolve(director.asset,row["key"].fields()) ?: return null
        if(key.classId!=114 || key.pair()!=k)return null
        return resolve(director.asset,row["value"].fields())?.takeIf {it.classId==95}
    }
    // Same order/ordinal contract as existing authored output resolution.
    // No partial sets, name search, case-label inference, or unknown references.
    val localIdBindings=mutableListOf<UnityObject>()
    val expected=cut.outputSlots.count {it.second=="AnimationTrack" || it.second=="ActivationTrack"}
    val complete=stageComponents(root).filter {it.classId==114}.flatMap {comp ->
        comp.fields()["exSkillCutInBindingData"]?.rows().orEmpty().mapNotNull sequence@{entry ->
            val table=entry["valueList"]?.rows() ?: return@sequence null
            if(table.size>4096)return null
            for(row in table)if(row["localId"]==k.second) {
                val target=resolve(comp.asset,row["binding"].fields()) ?: return null
                if(target.classId!=95)return null
                localIdBindings+=target
            }
            val ordinal=entry["keyList"] as? IntArray ?: return@sequence null
            if(table.size!=expected || expected==0 || ordinal.size!=table.size ||
                ordinal.toSet().size!=ordinal.size)return@sequence null
            table.mapIndexed {i,row ->
                val objectRef=resolve(comp.asset,row["binding"].fields()) ?: return@sequence null
                ordinal[i] to objectRef
            }
        }
    }
    val byOrdinal=complete.mapNotNull {set ->
        val mapping=matchLocalOutputs(cut.outputSlots,listOf(set)){target,kind->
            target.classId==95 && kind=="AnimationTrack" || target.classId==1 && kind=="ActivationTrack"
        }
        if(mapping.isEmpty())null else {
            val found=mapping[k] ?: return null
            if(found.classId!=95)return null
            found
        }
    }
    return uniquePrimaryLightTarget(localIdBindings,byOrdinal)
}

/** No fallback from a contested complete source map to a convenient local ID. */
internal fun <T:Any> uniquePrimaryLightTarget(local:List<T>,ordinal:List<T>):T? =
    (local+ordinal).distinct().singleOrNull()

internal data class PrimaryLightNode(val crc:Int,val parent:Int,val physicalLight:Boolean,val affectsActor:Boolean)
internal data class PrimaryLightChannel(val path:Int,val type:Int,val property:Int,val pointer:Boolean)

/** Strict ownership test for a pure scene-fixture Animator. A transform on
 * an ancestor can move all descendants, so reject any body/skin/render node
 * it could ever affect, not just those that happen to be visible now. */
internal fun actorFreeLightRecording(nodes:List<PrimaryLightNode>,channels:List<PrimaryLightChannel>):Boolean {
    if(nodes.isEmpty() || nodes.size>128 || channels.isEmpty() || channels.size>128 ||
        nodes[0].parent!=-1 || nodes[0].crc!=0 || nodes.withIndex().any {(i,n)->i>0 && n.parent !in 0 until i})
        return false
    fun under(i:Int,ancestor:Int):Boolean {
        var p=i
        while(p!=-1){if(p==ancestor)return true;p=nodes[p].parent}
        return false
    }
    return channels.all {c ->
        val target=nodes.indices.singleOrNull {nodes[it].crc==c.path} ?: return@all false
        if(c.pointer || c.property==0 || nodes.indices.any {under(it,target) && nodes[it].affectsActor})
            return@all false
        when(c.type) {
            108->nodes[target].physicalLight
            4->c.property in 1..4 && nodes.indices.any {under(it,target) && nodes[it].physicalLight}
            else->false
        }
    }
}

private fun UnityLibrary.primaryLightTree(root:UnityObject,animator:UnityObject):List<PrimaryLightNode>? {
    val out=mutableListOf<PrimaryLightNode>()
    val seen=mutableSetOf<UnityObject>()
    fun visit(go:UnityObject,path:String,parent:Int,expectedFather:UnityObject?,depth:Int):Boolean {
        if(out.size>=128 || depth>32 || go.classId!=1 || !seen.add(go))return false
        val cs=stageComponents(go)
        val t=cs.singleOrNull {it.classId==4} ?: return false
        val fields=t.fields()
        if(resolve(t.asset,fields["m_GameObject"].fields())!==go ||
            expectedFather!=null && resolve(t.asset,fields["m_Father"].fields())!==expectedFather)
            return false
        val light=cs.filter {it.classId==108}
        if(light.size>1 || light.any {resolve(it.asset,it.fields()["m_GameObject"].fields())!==go})return false
        val index=out.size
        val crc=CRC32().apply {update(path.toByteArray(Charsets.UTF_8))}.value.toInt()
        val actor=cs.any {it.classId in setOf(20,23,33,120,137,198,199,212) || it.classId==95 && it!==animator}
        out+=PrimaryLightNode(crc,parent,light.isNotEmpty(),actor)
        for(row in fields["m_Children"].rows()) {
            val child=resolve(t.asset,row)?.takeIf {it.classId==4} ?: return false
            val childGo=resolve(child.asset,child.fields()["m_GameObject"].fields()) ?: return false
            if(stageComponents(childGo).singleOrNull {it.classId==4}!==child)return false
            val name=childGo.fields()["m_Name"] as? String ?: return false
            if(name.isBlank() || '/' in name || !visit(childGo,if(path.isEmpty())name else "$path/$name",index,t,depth+1))
                return false
        }
        return true
    }
    if(stageComponents(root).count {it===animator}!=1 || !visit(root,"",-1,null,0))return null
    return out
}

internal fun UnityLibrary.provenPrimaryStageLanes(cut:DirectorAsset,source:NativeActor):Set<DirectorTrack> =
    optionalLampInfo {
        if(source.origin!="CHINA/73" || verifiedPrimaryReceipt(cut,source)==null)return@optionalLampInfo emptySet()
        val cert=stageReceipts.singleOrNull {it.key==source.key && it.scene.equals(cut.name,true)}
            ?: return@optionalLampInfo emptySet()
        val k=cert.track.pair()
        val lane=cut.tracks.singleOrNull {it.sourceCab?.lowercase(Locale.ROOT)==k.first && it.pathId==k.second &&
            it.kind=="角色" && it.simpleRecording && !it.activation && it.avatarMask==null && it.children.isEmpty()}
            ?: return@optionalLampInfo emptySet()
        val playable=cut.playable ?: return@optionalLampInfo emptySet()
        val ptr=playable.fields()["m_Tracks"].rows().singleOrNull {playable.rawPointer(it)==k}
            ?: return@optionalLampInfo emptySet()
        val track=resolve(playable.asset,ptr)?.takeIf(cert.track::matches) ?: return@optionalLampInfo emptySet()
        val fields=track.fields()
        if(fields["m_Muted"].directorFlag()!=false || fields["m_Clips"].rows().isNotEmpty() ||
            !fields.simpleLampOffsets())return@optionalLampInfo emptySet()
        val clip=lane.clips.singleOrNull()?.takeIf {it.start==0f && it.offset==0f && it.speed==1f &&
            it.noOffset && it.length==cert.length && it.length<=cut.duration &&
            !it.emptyAnimation && it.blendIn==0f && it.blendOut==0f}
            ?: return@optionalLampInfo emptySet()
        val ref=fields["m_InfiniteClip"].fields()
        val animation=resolve(track.asset,ref)?.takeIf {cert.recording.matches(it) && it===clip.animation}
            ?: return@optionalLampInfo emptySet()
        val root=containers().filter {(path,obj)->obj.classId==1 && path.endsWith("/${cert.key}/${cert.key}.prefab",true)}
            .map {it.second}.distinct().singleOrNull()?.takeIf(cert.scenePrefab::matches) ?: return@optionalLampInfo emptySet()
        val directors=mutableListOf<Pair<String,UnityObject>>()
        visitPrefabComponents(this,listOf(root)){path,o->if(o.classId==320)directors+=path to o}
        val owned=directors.filter {(_,o)->o.fields()["m_PlayableAsset"]?.fields()?.let {resolve(o.asset,it)}===playable}
        val selected=if(owned.isNotEmpty())owned.singleOrNull()?.second else directors.singleOrNull {
            it.first.substringAfterLast('/').trim().equals("Ex_Root",true)
        }?.second
        val director=selected?.takeIf(cert.sceneDirector::matches) ?: return@optionalLampInfo emptySet()
        val animator=primaryLightAnimator(cut,k,root,director) ?: return@optionalLampInfo emptySet()
        val bound=resolve(animator.asset,animator.fields()["m_GameObject"].fields())?.takeIf {it.classId==1}
            ?: return@optionalLampInfo emptySet()
        if(bound===root || !stageInPrefab(bound,root))return@optionalLampInfo emptySet()
        val hierarchy=primaryLightTree(bound,animator) ?: return@optionalLampInfo emptySet()
        val a=animation.fields()
        if(a["m_Events"]?.rows()?.isNotEmpty()!=false ||
            listOf("m_HasGenericRootTransform","m_HasMotionFloatCurves","m_HasMotionCurves").any {
                a[it].directorFlag()==true
            } || animator.fields()["m_ApplyRootMotion"].directorFlag()==true)return@optionalLampInfo emptySet()
        val rows=a["m_ClipBindingConstant"].fields()["genericBindings"].rows()
        val channels=rows.map {row->
            PrimaryLightChannel(row.i("path"),row.i("typeID"),row.i("attribute"),
                row["isPPtrCurve"].directorFlag()!=false)
        }
        if(actorFreeLightRecording(hierarchy,channels))setOf(lane) else emptySet()
    }.orEmpty()
