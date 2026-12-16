package io.github.kivotos.studio

/** Original PlayableDirector samples the source. Kotlin receives the
 * resulting physical local transforms solely for cross-rig retargeting. */
internal class UnityLivePose(private val source:NativeActor, duration:Float):SampledAnimation {
    // The clip index can only estimate the span. A fixed Timeline may have a
    // silent tail (or truncate that estimate). Unity owns the evaluated pose
    // throughout it; never extrapolate the last clip in Kotlin.
    @Volatile override var duration:Float=duration
        private set
    internal fun bindTimelineDuration(seconds:Float) {
        require(seconds.isFinite() && seconds>0f)
        duration=seconds
    }
    private data class Frame(val seconds:Float,val local:List<LocalPose>)
    private val frame=ThreadLocal<Frame>()
    // Effects, props and halo prefabs can contain a second skeleton with the same names.
    val bodyNodes=source.nodes.indices.filter {i->
        val path=source.nodes[i].path
        "/HaloRoot/" !in path && !path.contains("/EX_Root/",true)
    }

    init{
        require(duration.isFinite() && duration>0f && source.nodes.size in 1..UnityPoseWire.MAX_NODES){
            "未验证本机原演员挂点"}
    }

    fun <T> withSample(seconds:Float,values:FloatArray,required:IntArray,retarget:()->T):T {
        require(seconds.isFinite() && seconds>=0f && seconds<=duration+Math.ulp(duration)*4f && frame.get()==null &&
            UnityPoseWire.valid(values,source.nodes.size,required)){"未验证本机原演员挂点"}
        val poses=source.nodes.mapIndexed {i,node->
            val at=i*UnityPoseWire.STRIDE
            if(values[at].isNaN())LocalPose(node.position,node.rotation,node.scale,node.morphWeights)
            else LocalPose(values.copyOfRange(at,at+3),values.copyOfRange(at+3,at+7),
                values.copyOfRange(at+7,at+10),node.morphWeights)
        }
        frame.set(Frame(seconds,poses))
        return try {retarget()} finally {frame.remove()}
    }

    override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> {
        val current=requireNotNull(frame.get()){"未验证本机原演员挂点"}
        check(nodes===source.nodes && current.seconds==seconds){"未验证本机原演员挂点"}
        return current.local
    }
}

/** A first live scene casts exactly one verified body in the real Animator
 * binding. A guessed renderer or wardrobe flag must never become ownership. */
internal class UnityLiveRecast private constructor(
    val pose:UnityLivePose,val playback:RigPlayback,
    val driverRenderers:Array<String>,val actorRenderers:Array<String>,val required:IntArray,
    val driverRegions:List<Int>,val actorRegions:List<Int>
) {
    val sourcePaths=relativePaths(playback.driver)

    companion object {
        fun build(target:NativeActor,source:NativeActor,duration:Float,edits:RigEdits):UnityLiveRecast {
            require(target.origin.isNotBlank() && target.origin==source.origin && target!==source){
                "原演出换人需要同服已安装角色"}
            val pose=UnityLivePose(source,duration)
            val playback=RigPlayback(target,source,pose,edits)
            val paths=relativePaths(source)
            val required=linkedSetOf(0)
            val mapped=playback.pairs.filterNotNull().distinct().filter {index->
                // ActorReader synthesizes HaloRoot under Head for local rigging;
                // the original Unity halo is not part of the selected body pose.
                paths.getOrNull(index)?.split('/')?.none {it=="HaloRoot"}==true
            }
            val canonicalNames=pose.bodyNodes.groupingBy {canonical(source.nodes[it].name)}.eachCount()
            require(mapped.all {canonicalNames[canonical(source.nodes[it].name)]==1}){
                "未验证本机原演员挂点"}
            for(index in mapped){
                var at=index
                while(at>=0 && required.add(at)){
                    val parent=source.nodes[at].parent
                    require(parent in -1 until at){"未验证本机原演员挂点"}
                    at=parent
                }
            }
            val unique=required.filter {at->paths.indices.count {paths[it]==paths[at]}==1}
            require(required.size>=12 && unique.size==required.size){"未验证本机原演员挂点"}
            val b=mutableListOf<Int>()
            val a=mutableListOf<Int>()
            val donorBody=physicalBody(source,donor=true,regionMasks=b)
            val receiverBody=physicalBody(target,regionMasks=a)
            return UnityLiveRecast(pose,playback,donorBody,receiverBody,required.sorted().toIntArray(),b,a)
        }

        // The original cast needs the same positive physical evidence as a live recast.
        // Never load a second model or block ordinary playback if it is missing.
        fun originalSticker(actor:NativeActor,key:String,origin:String,cut:String):OriginalStickerProof?=optionalLampInfo {
            if(key.isBlank() || cut.isBlank() || !actor.key.equals(key,true) || actor.origin!=origin ||
                !(origin.startsWith("CHINA/") || origin.startsWith("JAPAN/")) || origin.substringAfter('/').isBlank() ||
                actor.nodes.size !in 1..UnityPoseWire.MAX_NODES)return@optionalLampInfo null
            val halo=actor.personalHaloProof(live=true)
            if(halo.state==HaloState.Unproven)return@optionalLampInfo null
            val paths=relativePaths(actor)
            if(paths.any {it.length>4096} || paths.sumOf {it.length.toLong()}>262144L)return@optionalLampInfo null
            val socket=actor.linkedHaloSocket?.let {actor.nodes[it.rigIndex]}
            OriginalStickerProof(key,cut,paths,physicalBody(actor,donor=true),halo,socket?.position,socket?.rotation)
        }

        private fun relativePaths(actor:NativeActor):Array<String> {
            val root=actor.nodes.first().path
            require(actor.nodes[0].parent==-1 && actor.nodes.withIndex().all {(i,node)->
                node.name.isNotBlank() && '/' !in node.name &&
                    if(i==0)node.path==node.name else node.parent in 0 until i &&
                        node.path==actor.nodes[node.parent].path+"/"+node.name
            }){"未验证本机原演员挂点"}
            return actor.nodes.map {if(it.path==root)"" else it.path.removePrefix("$root/")}.toTypedArray()
        }

        private fun physicalBody(actor:NativeActor,donor:Boolean=false,regionMasks:MutableList<Int>?=null):Array<String> {
            val paths=relativePaths(actor)
            fun region(index:Int):Int{
                var i=index
                while(i>=0){
                    val node=actor.nodes.getOrNull(i) ?: return 0
                    val type=when(val n=canonical(node.name)){
                        "bip001_head","bip001_neck"->1
                        "bip001_pelvis","bip001_spine","bip001_spine1","bip001_spine2"->2
                        "bip001_l_thigh","bip001_l_calf","bip001_l_foot"->4
                        "bip001_r_thigh","bip001_r_calf","bip001_r_foot"->8
                        else->if(n.endsWith("_upperarm") && n.startsWith("bip001"))16 else 0
                    }
                    if(type!=0)return type
                    if(node.parent !in -1 until i)return 0
                    i=node.parent
                }
                return 0
            }
            val regions=IntArray(actor.nodes.size,::region)
            val parts=actor.meshes.mapNotNull {mesh->
                val node=actor.nodes[mesh.node]
                if(!donor && (!node.visible || !node.rendererEnabled))return@mapNotNull null
                if(mesh.sourceSkin==null || mesh.bones.isEmpty() || mesh.bones.any {it !in regions.indices} ||
                    mesh.positions.isEmpty() || mesh.positions.size>300_000 || mesh.positions.size%3!=0 ||
                    mesh.parts.sumOf {it.indices.size.toLong()}>500_000L ||
                    mesh.weights.size!=mesh.positions.size/3*4 || mesh.indices.size!=mesh.weights.size ||
                    mesh.parts.none {it.indices.isNotEmpty()} ||
                    mesh.parts.any {it.indices.isNotEmpty() && it.material.isBlank()})return@mapNotNull null
                var seen=0
                for(part in mesh.parts)for(vertex in part.indices){
                    if(vertex !in 0 until mesh.positions.size/3)return@mapNotNull null
                    for(i in vertex*4 until vertex*4+4){
                        val w=mesh.weights[i]
                        if(!w.isFinite() || w<0f)return@mapNotNull null
                        if(w<=.05f)continue
                        val index=mesh.indices[i]
                        if(index !in mesh.bones.indices)return@mapNotNull null
                        seen=seen or regions[mesh.bones[index]]
                    }
                }
                // Some costumes split the head, torso and arms across skins. Require
                // actual anatomical weights so a machine or a prop never supplies the body.
                val name=node.name.lowercase()
                // Face_Outline can carry the entire face and its eye shadow.
                val face=mesh.parts.any {it.material.endsWith("_face")}
                val piece=node.parent==0 && !name.startsWith("fx_") && (face || "outline" !in name &&
                    name.split('_').any {it.startsWith("body") || it.startsWith("hair") || it=="face"})
                if(seen==0 || seen!=31 && !piece)return@mapNotNull null
                mesh to seen
            }
            val ordinary=parts.any {(mesh,mask)->mask==31 && "cutin" !in actor.nodes[mesh.node].name.lowercase()}
            val selected=if(donor || !ordinary)parts else parts.filterNot {(mesh,mask)->
                mask==31 && "cutin" in actor.nodes[mesh.node].name.lowercase()
            }
            require(selected.fold(0){bits,part->bits or part.second}==31){"角色身体蒙皮缺少头、躯干或四肢 · ${actor.key}"}
            return selected.map {(mesh,mask)->
                regionMasks?.add(mask) // same order as paths; determined by actual bound vertex weights
                val path=paths[mesh.node]
                require(path.isNotBlank() && paths.count {it==path}==1 && actor.meshes.count {it.node==mesh.node}==1){
                    "角色身体网格路径不唯一 · ${actor.key}"}
                path
            }.toTypedArray()
        }
    }
}
