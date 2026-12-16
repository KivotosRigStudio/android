package io.github.kivotos.studio

import java.lang.ref.WeakReference

/** Report the actual model-open failure, not a permanent property of a
 * character. In particular, a catalog hit alone doesn't prove a body rig. */
internal class LocalActorDiagnostic(val actorKey:String,val hint:String,val path:String=actorKey) :
    IllegalStateException("$hint · $path") {
    companion object {
        const val HALO_ONLY = "网格包只有光环，缺少角色模型"
    }
}

/** One selection only. Never prevent a retry, mark another region unavailable,
 * or retain the old resource index while the user browses a different one. */
internal class LocalActorNotice(source:GameCatalog,issue:LocalActorDiagnostic) {
    private val catalog=WeakReference(source)
    private val actorKey=issue.actorKey
    private val hint=issue.hint
    fun hintFor(current:GameCatalog?,key:String?):String? =
        hint.takeIf {current!=null && catalog.get()===current && key==actorKey}
}

/**
 * A normal full-model read also opens shared face textures and a prolog CAB.
 * Those packages can contribute unrelated roots. Prove their exact membership
 * using the selected catalog objects and the archive order from the one read.
 * No exclusions for an alias, unknown bundle, duplicate CAB or crossed index.
 * This metadata is used solely for the error text, never for renderer selection.
 */
internal class ActorDiagnosticSources private constructor(
    private val key:String, private val primary:Set<UnityAsset>, private val common:Set<UnityAsset>
) {
    fun actorRoots(requested:String,roots:List<UnityObject>):List<UnityObject> {
        if(requested!=key || roots.any {it.asset !in primary && it.asset !in common})return roots
        return roots.filter {it.asset in primary}
    }
    companion object {
        fun from(catalog:GameCatalog,key:String,bundles:List<GameBundle>,archives:List<UnityArchive>):ActorDiagnosticSources? {
            if(key=="_mxcommon" || meshBundle(key)!=key || archives.size!=bundles.size)return null
            val own=catalog.actors[key] ?: return null
            val support=catalog.actors["_mxcommon"] ?: return null
            val primary=mutableSetOf<UnityAsset>()
            val common=mutableSetOf<UnityAsset>()
            val seen=mutableSetOf<String>()
            for((i,bundle) in bundles.withIndex()) {
                if(bundle.region!=catalog.region || !bundle.available)return null
                val actor=own.any {it===bundle}
                val shared=support.any {it===bundle} && "-characters-" in bundle.name &&
                    ("-_mxprolog-" in bundle.name || "-textures-" in bundle.name)
                if(actor==shared)return null
                for(asset in archives[i].assets) {
                    if(!seen.add(asset.name.lowercase()))return null
                    (if(actor)primary else common).add(asset)
                }
            }
            return if(primary.isEmpty() || common.isEmpty())null else ActorDiagnosticSources(key,primary,common)
        }
    }
}

/** Do not infer this from an id, region/version, file size, or asset name
 * alone. The sole GO must own precisely a leaf transform and a rigid mesh;
 * an unresolved PPtr or any other object leaves the normal reader error. */
internal fun UnityLibrary.soleHalo(key:String,roots:List<UnityObject>):Boolean {
    val selected=actorDiagnosticSources?.actorRoots(key,roots) ?: roots
    val tr=selected.singleOrNull()?.takeIf {it.classId==4} ?: return false
    val asset=tr.asset
    if(asset.objects.size!=6 || asset.objects.values.map {it.classId}.toSet()!=setOf(1,4,23,33,43,142))return false
    fun link(raw:Any?):UnityObject? {
        val p=raw as? Map<*,*> ?: return null
        if(p["m_FileID"]!=0)return null
        return asset.objects[p["m_PathID"] as? Long ?: return null]
    }
    val t=tr.fields()
    val parent=t["m_Father"] as? Map<*,*> ?: return false
    if(parent["m_PathID"]!=0L || parent["m_FileID"]!=0 || (t["m_Children"] as? List<*>)?.isEmpty()!=true)return false
    val go=link(t["m_GameObject"])?.takeIf {it.classId==1} ?: return false
    val g=go.fields()
    if(!(g["m_Name"] as? String).equals(key+"_Halo",true))return false
    val components=g["m_Component"] as? List<*> ?: return false
    if(components.size!=3)return false
    val refs=components.map {link((it as? Map<*,*>)?.get("component")) ?: return false}
    if(refs.toSet().size!=3 || refs.map {it.classId}.toSet()!=setOf(4,23,33) || tr !in refs)return false
    if(refs.any {link(it.fields()["m_GameObject"])!==go})return false
    return link(refs.single {it.classId==33}.fields()["m_Mesh"])?.classId==43
}

/** A Field group package can exist even if this particular prefab address is
 * absent. Keep a missing row distinct from a row with missing dependencies. */
internal fun requirePrefabNames(region:GameRegion,address:String,index:Map<String,List<String>>):List<String> {
    val names=index[address]
    if(names==null && address.startsWith("/Field/Character/") && address.endsWith(".prefab")){
        val key=address.removePrefix("/Field/Character/").removeSuffix(".prefab")
        if(key.startsWith("field_") && '/' !in key)
            throw LocalActorDiagnostic(key,LocalModelStatus.PREFAB_NOT_INDEXED.hint,address)
    }
    return requireNotNull(names?.takeIf {it.isNotEmpty()}){"${region.label} Unity 依赖目录缺少资源 · $address"}
}
