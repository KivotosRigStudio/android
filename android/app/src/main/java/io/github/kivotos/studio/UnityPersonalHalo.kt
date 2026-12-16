package io.github.kivotos.studio

// A complete designated slot with only non-rendering nodes is a positive claim, not a failed mesh search.
internal enum class HaloState { VerifiedPresent, VerifiedAbsent, Unproven }

internal data class LinkedHaloSocket(val rigIndex:Int,val emptyBranchSize:Int?)
internal data class PersonalHaloLeaf(val path:String,val material:String,val vertices:Int)
internal data class PersonalHaloProof(
    val state:HaloState,val head:String="",val emptyBranchSize:Int=0,val direct:Boolean=false,
    val leaves:List<PersonalHaloLeaf> = emptyList(),
) {
    fun rendererPaths()=leaves.map {it.path}.toTypedArray()
    val legacyCompatible get()=leaves.firstOrNull()?.let {first->
        leaves.all {it.material==first.material && it.vertices==first.vertices}
    } ?: true

    /** V1 can represent several paths only if their complete descriptors agree. */
    fun wire(v2:Boolean)=buildMap<String,Any>{
        put("state",state.name);put("head",head);put("direct",direct);put("emptyBranchSize",emptyBranchSize)
        if(v2){
            put("version",2)
            put("leaves",leaves.map {mapOf("path" to it.path,"material" to it.material,"vertices" to it.vertices)})
        }else{
            requireLegacyPersonalHalos(this@PersonalHaloProof)
            put("material",leaves.firstOrNull()?.material.orEmpty())
            put("vertices",leaves.firstOrNull()?.vertices ?: 0)
        }
    }
}

internal fun requireLegacyPersonalHalos(vararg proofs:PersonalHaloProof){
    check(proofs.all(PersonalHaloProof::legacyCompatible)){
        "当前 Unity 播放器不支持不同网格的多片光环，请更新工作室后再换人"
    }
}

/** Inspect actual serialized components, including inactive descendants and unresolved links. No
 * component filtering or count of decoded drawables can prove absence. Limit this proof to the
 * dedicated, exact head follower and pure Transform descendants of the installed actor prefab. */
internal fun UnityLibrary.emptyPersonalHaloBranch(socket:UnityObject,owner:UnityObject,follower:UnityObject):Int? {
    val script=follower.fields()["m_Script"]?.let {resolve(follower.asset,it.fields())}
    if(script?.classId!=115 || script.name!="FxFollower")return null
    val follow=follower.fields()["FollowTarget"]?.let{resolve(follower.asset,it.fields())} ?: return null
    // Do not attest an empty primary socket when a second authored head follower could own visuals.
    val siblings=owner.fields()["m_Children"]?.rows()?.takeIf{it.size<=256} ?: return null
    if(siblings.count {resolve(owner.asset,it)===socket}!=1)return null
    for(ref in siblings){
        val branch=resolve(owner.asset,ref) ?: return null
        if(branch===socket)continue
        val go=branch.fields()["m_GameObject"]?.let{resolve(branch.asset,it.fields())} ?: return null
        for(row in go.fields()["m_Component"]?.rows() ?: return null){
            val c=row["component"]?.let{resolve(go.asset,it.fields())} ?: return null
            if(c.classId==114 && c.fields()["FollowTarget"]?.let{resolve(c.asset,it.fields())}===follow)
                return null
        }
    }
    val pending=java.util.ArrayDeque<Pair<UnityObject,UnityObject>>()
    val seen=HashSet<UnityObject>()
    pending.add(socket to owner)
    while(pending.isNotEmpty()){
        val (tr,parent)=pending.removeFirst()
        if(tr.classId!=4 || !seen.add(tr) || seen.size>128)return null
        val t=tr.fields()
        if(t["m_Father"]?.let {resolve(tr.asset,it.fields())}!==parent)return null
        val go=t["m_GameObject"]?.let{resolve(tr.asset,it.fields())}?.takeIf{it.classId==1} ?: return null
        val rows=go.fields()["m_Component"]?.rows() ?: return null
        if(rows.size!=(if(tr===socket)2 else 1))return null
        val components=rows.map {row -> row["component"]?.let {resolve(go.asset,it.fields())} ?: return null}
        if(components.toSet()!=(if(tr===socket)setOf(tr,follower) else setOf(tr)) ||
            components.any {component->component.fields()["m_GameObject"]?.let {resolve(component.asset,it.fields())}!==go})
            return null
        val children=t["m_Children"]?.rows()?.takeIf{it.size<=128} ?: return null
        if(seen.size+pending.size+children.size>128)return null
        for(ref in children) pending.add((resolve(tr.asset,ref) ?: return null) to tr)
    }
    return seen.size
}

/** Physical FollowTarget proof is independent of capture eligibility or the
 * body-submesh selection used to make a sticker. Keep the original bindings
 * intact when this model has no validated follower. */
internal class NativeFollowOffset(val head:String,val position:FloatArray,val rotation:FloatArray) {
    fun json()=org.json.JSONObject().put("head",head)
        .put("position",org.json.JSONArray(position.toList()))
        .put("rotation",org.json.JSONArray(rotation.toList()))
}

internal fun NativeActor.haloOffset():NativeFollowOffset? {
    val socket=linkedHaloSocket?.let {nodes.getOrNull(it.rigIndex)} ?: return null
    val head=nodes.getOrNull(socket.parent) ?: return null
    if(socket.name!="HaloRoot" || socket.path!=head.path+"/HaloRoot" ||
        !head.path.startsWith(nodes.first().path+"/") || nodes.count {it.path==head.path}!=1 ||
        socket.position.size!=3 || socket.rotation.size!=4 || !socket.position.all(Float::isFinite) ||
        !socket.rotation.all(Float::isFinite))return null
    return NativeFollowOffset(head.path.removePrefix(nodes.first().path+"/"),socket.position,socket.rotation)
}

internal fun NativeActor.withNestedHalo(bindings:String):String = optionalLampInfo {
    val offset=haloOffset() ?: return@optionalLampInfo null
    val root=if(bindings.isBlank())org.json.JSONObject().put("sets",org.json.JSONArray())
        else org.json.JSONObject(bindings)
    root.put("nestedHalo",offset.json()).toString()
} ?: bindings

internal fun NativeActor.personalHaloProof(live:Boolean=false):PersonalHaloProof {
    val unknown=PersonalHaloProof(HaloState.Unproven)
    val model=nodes.firstOrNull()?.takeIf {it.parent==-1 && it.name.isNotBlank() &&
        it.path==it.name && '/' !in it.name} ?: return unknown
    val prefix=model.path+"/"
    val pathCounts=nodes.groupingBy {it.path}.eachCount()
    fun descends(index:Int,ancestor:Int):Boolean{
        var child=index
        if(child<=ancestor || child !in nodes.indices || ancestor !in nodes.indices)return false
        while(child!=ancestor){
            val n=nodes[child]
            val p=n.parent
            if(p !in ancestor until child || n.name.isBlank() || n.name in setOf(".","..") || '/' in n.name ||
                pathCounts[n.path]!=1 || n.path!=nodes[p].path+"/"+n.name)return false
            child=p
        }
        return pathCounts[nodes[ancestor].path]==1
    }
    fun possibleHalo(part:RigPart)=part.material.endsWith("_halo") || part.shaderId==-3862970092140889420L
    fun leaf(mesh:RigMesh):PersonalHaloLeaf?{
        val node=nodes.getOrNull(mesh.node) ?: return null
        val material=mesh.parts.firstOrNull()?.material ?: return null
        val vertices=mesh.positions.size/3
        if(pathCounts[node.path]!=1 || !node.path.startsWith(prefix) || mesh.sourceSkin!=null ||
            mesh.bones.isNotEmpty() || !material.endsWith("_halo") || material.startsWith("fx_") ||
            vertices<3 || mesh.positions.size%3!=0 || mesh.parts.any {p->
                p.material!=material || p.nativeRenderer!=23 || p.jpMaterial.isBlank() || p.shaderId==0L ||
                    p.indices.isEmpty() || p.indices.any {it !in 0 until vertices}
            })return null
        return PersonalHaloLeaf(node.path.removePrefix(prefix),material,vertices)
    }
    val verified=linkedHaloSocket
    if(verified==null){
        if(!live || nodes.any {it.name.equals("HaloRoot",true)})return unknown
        val head=nodes.indices.singleOrNull {canonical(nodes[it].name)=="bip001_head"} ?: return unknown
        if(!descends(head,0))return unknown
        val headPath=nodes[head].path.removePrefix(prefix)
        val candidates=meshes.filter {m->m.parts.any(::possibleHalo)}
        if(candidates.isEmpty())return PersonalHaloProof(HaloState.VerifiedAbsent,headPath,direct=true)
        if(candidates.size>128 || candidates.any {m->!descends(m.node,head) ||
            meshes.count {it.node==m.node}!=1})return unknown
        val leaves=candidates.map {leaf(it) ?: return unknown}
        return PersonalHaloProof(HaloState.VerifiedPresent,headPath,direct=true,leaves=leaves)
    }
    val root=verified.rigIndex
    val socket=nodes.getOrNull(root) ?: return unknown
    val head=nodes.getOrNull(socket.parent) ?: return unknown
    if(socket.name!="HaloRoot" || canonical(head.name)!="bip001_head" && !(live && head.path.contains("/Bip001 Head/")) ||
        !descends(socket.parent,0) || !descends(root,socket.parent) ||
        nodes.count{it.name=="HaloRoot"}!=1 || socket.path!=head.path+"/HaloRoot")return unknown
    val owned=meshes.filter {nodes.getOrNull(it.node)?.path?.startsWith(socket.path+"/")==true || it.node==root}
    verified.emptyBranchSize?.let { size->
        val competingDrawable=meshes.any {m->m.parts.any(::possibleHalo)}
        return if(size in 1..128 && owned.isEmpty() && !competingDrawable)PersonalHaloProof(HaloState.VerifiedAbsent,
            head.path.removePrefix(prefix),emptyBranchSize=size) else unknown
    }
    val mesh=owned.singleOrNull() ?: return unknown
    // A different branch: one positively identified FxFollower with one rigid renderer.
    // No head-suffix match can bypass the serialized follower and its exact hierarchy.
    if(!descends(mesh.node,root) || nodes.any {it.parent==mesh.node})return unknown
    val ring=leaf(mesh) ?: return unknown
    return PersonalHaloProof(HaloState.VerifiedPresent,head.path.removePrefix(prefix),leaves=listOf(ring))
}
