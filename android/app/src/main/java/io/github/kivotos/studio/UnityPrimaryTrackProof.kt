package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.CRC32

/** Evidence for one native direct role, not a claim that the live Unity actor
 * was successfully bound. Scene IDs are not a production allow-list. */
internal fun unitySourcePrimaryTrackProof(cut:DirectorAsset,live:UnityLiveRecast,
                                         timeline:SelectedControlTimeline?=null):String =
    optionalLampInfo { buildUnitySourcePrimaryTrackProof(cut,live,timeline) }.orEmpty()

private fun buildUnitySourcePrimaryTrackProof(cut:DirectorAsset,live:UnityLiveRecast,timeline:SelectedControlTimeline?):String {
    val source=live.playback.driver
    val target=live.playback.actor
    val origin=source.origin
    if(origin!=target.origin ||
        !(origin.startsWith("CHINA/") || origin.startsWith("JAPAN/")) || origin.substringAfter('/').isBlank() ||
        !cut.assetPath.endsWith("/${cut.name}.playable",true) || cut.bodyPreview!=null ||
        cut.authoredMotionIssue!=null)return ""
    val playable=cut.playable?.takeIf {it.classId==114} ?: return ""

    fun body(rig:NativeActor,shapes:Array<String>):Set<Int>? {
        val root=rig.nodes.first().path+"/"
        val selected=shapes.mapTo(hashSetOf()) {root+it}
        val weighted=linkedSetOf<Int>()
        for(mesh in rig.meshes){
            if(mesh.sourceSkin==null || rig.nodes[mesh.node].path !in selected)continue
            if(mesh.positions.size%3!=0 || mesh.positions.size>300_000 ||
                mesh.parts.sumOf {it.indices.size.toLong()}>500_000L ||
                mesh.weights.size!=mesh.positions.size/3*4 || mesh.indices.size!=mesh.weights.size)return null
            for(part in mesh.parts)for(v in part.indices){
                if(v !in 0 until mesh.positions.size/3)return null
                for(i in v*4 until v*4+4){
                    val w=mesh.weights[i]
                    if(!w.isFinite() || w<0f)return null
                    if(w<=0f)continue
                    val bone=mesh.bones.getOrNull(mesh.indices[i]) ?: return null
                    if(bone !in rig.nodes.indices)return null
                    weighted+=bone
                }
            }
        }
        return weighted.takeIf {it.size>=12}
    }

    fun ancestors(rig:NativeActor,start:Int):List<Int> {
        val result=ArrayList<Int>()
        var at=start
        while(at in rig.nodes.indices && result.size<96){
            result+=at
            val parent=rig.nodes[at].parent
            if(parent !in -1 until at)break
            at=parent
        }
        return result
    }
    fun anchor(rig:NativeActor,weighted:Set<Int>):Int? {
        val candidate=rig.nodes.indices.singleOrNull {canonical(rig.nodes[it].name)=="bip001"} ?: return null
        return candidate.takeIf {weighted.count {b->candidate in ancestors(rig,b)}>=12 &&
            ancestors(rig,candidate).lastOrNull()==0}
    }
    fun skeletonRegions(rig:NativeActor,index:Int):Int {
        for(i in ancestors(rig,index)){
            when(canonical(rig.nodes[i].name)){
                "bip001_head","bip001_neck"->return 1
                "bip001_pelvis","bip001_spine","bip001_spine1","bip001_spine2"->return 2
                "bip001_l_upperarm","bip001_l_forearm","bip001_l_hand"->return 4
                "bip001_r_upperarm","bip001_r_forearm","bip001_r_hand"->return 8
                "bip001_l_thigh","bip001_l_calf","bip001_l_foot"->return 16
                "bip001_r_thigh","bip001_r_calf","bip001_r_foot"->return 32
            }
        }
        return 0
    }

    val b=body(source,live.driverRenderers) ?: return ""
    val a=body(target,live.actorRenderers) ?: return ""
    val bAnchor=anchor(source,b) ?: return ""
    val aAnchor=anchor(target,a) ?: return ""
    if(live.playback.pairs.getOrNull(aAnchor)!=bAnchor || bAnchor !in live.required)return ""
    val bPath=live.sourcePaths.getOrNull(bAnchor)?.takeIf {it.isNotBlank()} ?: return ""
    val targetRoot=target.nodes.first().path+"/"
    val aPath=target.nodes[aAnchor].path.takeIf {it.startsWith(targetRoot)}
        ?.removePrefix(targetRoot)?.takeIf {it.isNotBlank()} ?: return ""

    val proof=JSONObject().put("origin",origin).put("actor",source.key).put("cut",cut.name)
        .put("sourceAnchorPath",bPath).put("targetAnchorPath",aPath)
    if(timeline!=null && timeline.pathId==playable.id && timeline.address==cut.assetPath &&
        timeline.cabName==playable.asset.name.lowercase() && timeline.clips.any {it.active && it.updateDirector &&
            it.prefab.signedPathId!=0L && (it.prefab.fileId>0 || timeline.delivery.isNotEmpty())}){
        proof.put("nestedControls",true)
        source.linkedHaloSocket?.let {socket->
            val pose=source.nodes[socket.rigIndex]
            proof.put("followPosition",JSONArray(pose.position.toList()))
                .put("followRotation",JSONArray(pose.rotation.toList()))
        }
    }
    // A physical authored binding may still use the anchor when no unique
    // primary clip locator is proved. No label may turn a blank into authority.
    fun withoutClip()=proof.put("parts",JSONArray()).put("clip","").put("clipStart",0).put("clipDuration",0)
        .put("clipIn",0).put("timeScale",1).toString()
    if(cut.performers.isNotEmpty() || cut.cameraClips.none {it.animation?.classId==74 && !it.emptyAnimation})
        return withoutClip()
    val roots=playable.fields()["m_Tracks"]?.rows()?.takeIf {it.size<=512} ?: return withoutClip()
    fun crc(s:String)=CRC32().apply {update(s.toByteArray(Charsets.UTF_8))}.value.toInt()
    // Accept a legitimate relative authored root without translating a
    // stage mount into the actor. A CRC collision on a used path never proves.
    val maps=ancestors(source,bAnchor).take(32).map {root->
        val prefix=source.nodes[root].path
        live.sourcePaths.indices.filter {i->source.nodes[i].path==prefix || source.nodes[i].path.startsWith("$prefix/")}
            .groupBy {i->crc(source.nodes[i].path.removePrefix(prefix).removePrefix("/"))}
    }
    val weighted=b.filterTo(HashSet()) {bAnchor in ancestors(source,it)}
    fun onePhysicalBodyClip(clip:DirectorClip):Boolean {
        val animation=clip.animation?.takeIf {it.classId==74} ?: return false
        if(clip.emptyAnimation || !clip.start.isFinite() || clip.start<0f || !clip.length.isFinite() ||
            clip.length<=0f || !clip.offset.isFinite() || clip.offset<0f || !clip.speed.isFinite() || clip.speed<=0f)
            return false
        val rows=animation.fields()["m_ClipBindingConstant"]?.fields()?.get("genericBindings")?.rows()
            ?.takeIf {it.size in 12..8192} ?: return false
        if(rows.any {(it["typeID"] as? Number)?.toInt()==20})return false
        val animated=rows.mapNotNull {row->
            if((row["typeID"] as? Number)?.toInt()==4 && ((row["attribute"] as? Number)?.toInt() ?: 0) in 1..4)
                (row["path"] as? Number)?.toInt() else null
        }.toSet()
        return maps.any {paths->
            if(animated.any {paths[it]?.size?.let {n->n!=1}==true})return@any false
            val joints=animated.mapNotNull {paths[it]?.singleOrNull()}.filterTo(HashSet()) {it in weighted}
            val bits=joints.fold(0){acc,i->acc or skeletonRegions(source,i)}
            UnityPrimaryTrackClock.ownsBody(joints.size,bits)
        }
    }
    val lane=cut.roots.asSequence().filter {it.kind=="角色" && !it.activation && it.recordingCab==null && it.clips.size in 1..64}
        .filter {track->
            val cab=track.sourceCab ?: return@filter false
            roots.count {ref->
                val file=ref["m_FileID"] as? Int ?: return@count false
                val owner=if(file==0)playable.asset.name else playable.asset.externals.getOrNull(file-1)
                file>=0 && ref["m_PathID"]==track.pathId && cab.equals(owner,true)
            }==1
        }.mapNotNull {track->
            val parts=track.clips.sortedBy {it.start}
            val layout=parts.map {doubleArrayOf(it.start.toDouble(),it.length.toDouble(),it.offset.toDouble(),it.speed.toDouble())}.toTypedArray()
            parts.takeIf {UnityPrimaryTrackClock.orderedParts(layout) && it.all(::onePhysicalBodyClip)}
        }.take(2).toList().singleOrNull() ?: return withoutClip()
    fun report(row:JSONObject,clip:DirectorClip)=row.put("clip",requireNotNull(clip.animation).name)
        .put("clipStart",clip.start.toDouble()).put("clipDuration",clip.length.toDouble())
        .put("clipIn",clip.offset.toDouble()).put("timeScale",clip.speed.toDouble())
    val parts=JSONArray()
    for(clip in lane)parts.put(report(JSONObject(),clip))
    return report(proof,lane.first()).put("parts",parts).toString()
}
