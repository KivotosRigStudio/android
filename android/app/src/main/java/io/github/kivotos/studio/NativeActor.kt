package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.roundToInt

data class RigNode(val name: String, val parent: Int, val path: String, val position: FloatArray,
                   val rotation: FloatArray, val scale: FloatArray, val visible: Boolean,val morphWeights:FloatArray?=null,
                   val sourceIndex:Int=-1,val activeSelf:Boolean=true,val rendererEnabled:Boolean=true,val shapeNames:List<String> = emptyList(),
                   val shapeIds:IntArray=IntArray(0))
data class RigMorph(val position:FloatArray?,val normal:FloatArray?,val tangent:FloatArray?)
class RigTexture(val width: Int, val height: Int, val format: Int, val pixels: ByteArray) {
    companion object { const val ENCODED = -1 }
    val astcBlock=when(format){48,54->4;49,55->5;50,56->6;51,57->8;52,58->10;53,59->12;else->0}
}
data class RigPart(val indices: IntArray, val texture: RigTexture?, val color: FloatArray, val cutoff: Float,val opaque:Boolean=false,val material:String="",val mouth:RigTexture?=null,val mouthST:FloatArray?=null,val jpMaterial:String="",val mouthGrid:IntArray?=null,val topDown:Boolean=texture?.format==RigTexture.ENCODED,val shaderId:Long=0L,
                   val vertexMask:Boolean=false,val transparent:Boolean=false,
                   val nativeRenderer:Int=0,val nativeColorProperty:String?=null){
    internal val passKey=if(jpMaterial.isEmpty())material else "$material|$jpMaterial"
    internal val eyeTextureAlpha=texture?.format==RigTexture.ENCODED && jpMaterial.isNotEmpty() && !opaque &&
        listOf("eye","brow","hitomi","pupil","iris").any {it in material}
}
data class RigMesh(val node: Int, val positions: FloatArray, val uv: FloatArray,
                   val weights: FloatArray, val indices: IntArray, val bones: IntArray,
                   val inverseBind: List<FloatArray>, val parts: List<RigPart>,val colors:FloatArray=FloatArray(0),val normals:FloatArray=FloatArray(0),val skinRoot:Int=node,val tangents:FloatArray=FloatArray(0),val group:String="",val morphs:List<RigMorph> = emptyList(),
                   internal val sourceSkin:Pair<String,Long>?=null)
class NativeActor(val key: String, val nodes: List<RigNode>, val meshes: List<RigMesh>, val clips: Map<String, RigClip>, var origin:String="") {
    internal val propGroups by lazy { discoverPropGroups(this) }
    internal var exDrawOrder:List<Int>?=null
    internal var exMaterials:NativeFx?=null
    internal val exFaces=mutableMapOf<String,ExFace>()
    internal var face:ExFace?=null
    internal var motionFace:ExFace?=null
    internal var localLayers:Map<Int,Int> = emptyMap()
    // Only an actual prefab FollowTarget link can grant this role. A similarly named FBX node cannot.
    internal var detachedHalo:Int?=null
    internal var linkedHaloSocket:LinkedHaloSocket?=null
    init { prepareFaces() }
    var loadModel:(()->NativeActor)?=null
    fun pathMap(root:Int):Map<Int,Int> {
        val prefix=nodes[root].path
        return nodes.indices.filter {nodes[it].path==prefix || nodes[it].path.startsWith("$prefix/")}.associateBy {
            val relative=nodes[it].path.removePrefix(prefix).removePrefix("/")
            CRC32().apply { update(relative.toByteArray(Charsets.UTF_8)) }.value.toInt()
        }
    }
    val pathMaps: List<Map<Int, Int>> by lazy {
        val roots = nodes.indices.filter { i -> i == 0 || nodes.any { it.parent == i && it.name.lowercase() in setOf("bone_root","bip001") } }
        roots.map(::pathMap)
    }
}

internal fun Map<String, Any>.vector(key: String, names: String): FloatArray {
    val fields = getValue(key).fields()
    return FloatArray(names.length) { fields.f(names[it].toString()) }
}
internal class Packed(private val fields: Map<String, Any>) {
    private val count = fields.i("m_NumItems")
    private val bits = fields.i("m_BitSize")
    private val data = fields["m_Data"] as ByteArray
    fun ints(): IntArray {
        var bit = 0
        return IntArray(count) {index->
            if(index and 4095==0)checkStudioDecode()
            var value = 0
            var copied = 0
            while (copied < bits) {
                val shift = bit and 7
                val take = minOf(8 - shift, bits - copied)
                value = value or (((data[bit ushr 3].toInt() ushr shift) and ((1 shl take) - 1)) shl copied)
                copied += take
                bit += take
            }
            value
        }
    }
    fun floats(): FloatArray {
        val raw = ints()
        val start = fields.f("m_Start")
        val step = if (bits == 0) 0.0 else fields.f("m_Range").toDouble() / ((1L shl bits) - 1)
        return FloatArray(raw.size) { (start + (raw[it].toLong() and 0xffffffffL) * step).toFloat() }
    }
}

internal data class UnityGeometry(val positions:FloatArray,val uv:FloatArray,val colors:FloatArray,
    val weights:FloatArray,val joints:IntArray,val faces:List<IntArray>,val raw:UnityVertices?)

internal fun unityGeometry(data:Map<String,Any>,library:UnityLibrary):UnityGeometry {
    val packed = data["m_CompressedMesh"].fields()
    fun vector(name: String) = Packed(packed.getValue(name).fields())
    val packedPositions=vector("m_Vertices").floats()
    val rawVertices=if(packedPositions.isEmpty())UnityVertices(data,library) else null
    val positions=rawVertices?.get(0,3) ?: packedPositions
    require(positions.isNotEmpty()){"缺少顶点位置 · ${data["m_Name"]}"}
    val vertices=positions.size/3
    val uv=rawVertices?.get(4,2) ?: vector("m_UV").floats().copyOf(vertices*2)
    val colors=rawVertices?.get(3,4) ?: vector("m_FloatColors").floats()
    val rawSkin=rawVertices?.get(12,4)
    val weights=rawSkin ?: FloatArray(vertices*4)
    val indexChannel=rawVertices?.get(13,4)
    val joints=if(indexChannel!=null)IntArray(indexChannel.size){indexChannel[it].toInt()} else IntArray(vertices*4)
    val rawWeights = vector("m_Weights").ints()
    val rawJoints = vector("m_BoneIndices").ints()
    var wi = 0
    var ji = 0
    if(rawSkin==null)for (v in 0 until vertices) {
        if (rawWeights.isEmpty()) {
            weights[v * 4] = 1f
            if (rawJoints.isNotEmpty()) joints[v * 4] = rawJoints[ji++]
        } else {
            var sum = 0
            for (lane in 0..3) {
                val weight = if (lane == 3) 31 - sum else rawWeights[wi++]
                joints[v * 4 + lane] = rawJoints[ji++]
                weights[v * 4 + lane] = weight / 31f
                sum += weight
                if (sum >= 31) break
            }
        }
    }
    val indexSize = if (data.i("m_IndexFormat") == 0) 2 else 4
    val raw = data["m_IndexBuffer"] as ByteArray
    val tris = if (raw.isEmpty()) vector("m_Triangles").ints() else {
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        IntArray(raw.size / indexSize) { if (indexSize == 2) buf.short.toInt() and 65535 else buf.int }
    }
    val faces = data["m_SubMeshes"].rows().map { sub ->
        val start = sub.i("firstByte") / indexSize
        val count = sub.i("indexCount")
        val base = sub.i("baseVertex")
        when(val topology=sub.i("topology")) {
            0 -> IntArray(count) { tris[start + it] + base }
            2 -> {
                // Unity quads and triangles can share a mesh, as on Ayane's halo.
                val corners=intArrayOf(0,1,2,0,2,3)
                IntArray(count/4*6) { tris[start + it/6*4 + corners[it%6]] + base }
            }
            else -> error("暂不支持此网格拓扑 · ${data["m_Name"]} · $topology")
        }
    }
    return UnityGeometry(positions,uv,colors,weights,joints,faces,rawVertices)
}

internal fun uniqueClipKey(name:String,sourceId:String,used:Set<String>):String {
    if(name !in used)return name
    var key="$name ［$sourceId］"
    var serial=2
    while(key in used)key="$name ［$sourceId #${serial++}］"
    return key
}

internal fun UnityLibrary.animationClips():Map<String,RigClip> =
    unityClipIndex(assets.values.flatMap {it.objects.values}.filter {it.classId==74})

// The picker already reads the clip length off the UI thread. Use that same
// decode for camera evidence; never open every animation or retain its curves.
internal class NativeClipTiming(obj:UnityObject):()->Float {
    // Optional picker hints must not turn a readable duration into a failed list.
    // Opening the take still performs the full validation and reports errors.
    private inline fun <T> hint(read:()->T):T?=try {read()}
        catch(e:java.util.concurrent.CancellationException){throw e}
        catch(_:RuntimeException){null}
    private val info by lazy {
        val t=obj.fields()
        val muscle=t["m_MuscleClip"].fields()
        val length=muscle.f("m_StopTime")-muscle.f("m_StartTime")
        length to hint {
            val rows=t["m_ClipBindingConstant"]?.fields()?.get("genericBindings")?.rows().orEmpty()
            val paths=if(t["m_Events"]?.rows().isNullOrEmpty())cameraCurvePaths(rows) else emptySet()
            if(paths.isEmpty())null else rows to paths
        }
    }
    override fun invoke()=info.first
    fun cameraOnlyFor(driver:NativeActor)=info.second?.let {(rows,paths)->
        hint {UnityAnimation.cameraOnlyFor(driver,rows,paths)}
    } ?: false
}

internal fun unityClipIndex(objects:List<UnityObject>):Map<String,RigClip> {
    val groups=objects.groupBy {it.name}
    fun clip(name:String,obj:UnityObject)=RigClip(name,NativeClipTiming(obj)){rig->UnityAnimation(rig,obj)}
    // Exact lookups and existing default selections retain the previous winner.
    val clips=groups.mapValuesTo(linkedMapOf()){(name,items)->clip(name,items.last())}
    for((name,items) in groups)for(i in 0 until items.lastIndex){
        val obj=items[i]
        val source=obj.asset.name.hashCode().toUInt().toString(16)
        val key=uniqueClipKey(name,"Unity $source:${obj.id}",clips.keys)
        clips[key]=clip(key,obj)
    }
    return clips
}

class ActorReader(private val library: UnityLibrary,private val cafe:Boolean=false) {
    private val textures = mutableMapOf<UnityObject, RigTexture>()
    internal fun texture(obj: UnityObject,decoded:Map<String,Any>?=null): RigTexture = textures.getOrPut(obj) {
        val field = decoded ?: obj.fields()
        val stream = field.getValue("m_StreamData").fields()
        val pixels = if (stream.i("size") > 0) library.resource(stream["path"] as String,
            (stream.getValue("offset") as Number).toLong(), stream.i("size")) else field["image data"] as ByteArray
        RigTexture(field.i("m_Width"), field.i("m_Height"), field.i("m_TextureFormat"), pixels)
    }

    fun load(key: String, skeletonOnly:Boolean=false, rootObject:UnityObject?=null, haloPrefab:UnityObject?=null,
             provenNullRenderers:Set<UnityObject> = emptySet(), personalHaloAuthority:Boolean=false, unityRig:Boolean=false): NativeActor {
        val transforms = mutableMapOf<UnityObject,Map<String,Any>>()
        fun transform(tr:UnityObject)=transforms.getOrPut(tr){tr.fields()}
        fun gameObject(tr: UnityObject) = requireNotNull(library.resolve(tr.asset, transform(tr).getValue("m_GameObject").fields()))
        fun rootTransform(go:UnityObject)=go.fields()["m_Component"].rows().firstNotNullOfOrNull {entry->
            library.resolve(go.asset,entry["component"].fields())?.takeIf {it.classId==4}
        } ?: error("当前服缺少模型根节点 · $key")
        val root = if(rootObject!=null) {
            rootTransform(rootObject)
        } else {
            val roots=library.assets.values.flatMap {it.objects.values}.filter {it.classId==4 && transform(it)["m_Father"].fields()["m_PathID"]==0L}
            roots.firstOrNull { gameObject(it).fields()["m_Name"].toString().equals(key + "_mesh", true) }
                ?: roots.singleOrNull { gameObject(it).fields()["m_Name"].toString().endsWith("_mesh", true) }
                ?: if(library.soleHalo(key,roots))throw LocalActorDiagnostic(key,LocalActorDiagnostic.HALO_ONLY)
                   else error("当前服缺少角色骨架 · $key")
        }
        val nodes = mutableListOf<RigNode>()
        val nodeIds = mutableMapOf<UnityObject, Int>()
        val layers=mutableMapOf<Int,Int>()
        val renderers = mutableListOf<Triple<Int, UnityObject, UnityObject?>>()
        fun visit(tr: UnityObject, parent: Int) {
            checkStudioDecode()
            val t = transform(tr)
            val go = gameObject(tr)
            val g = go.fields()
            val name = g.getValue("m_Name") as String
            // Particle and emote markers can contain a literal slash. They cannot
            // identify a bone in Unity's path-based pose, and remain on the native prefab.
            if(unityRig && parent>=0 && '/' in name)return
            val idx = nodes.size
            nodeIds[tr] = idx
            (g["m_Layer"] as? Int)?.takeIf {it in 0..31}?.let {layers[idx]=it}
            nodes += RigNode(name, parent, if (parent < 0) name else nodes[parent].path + "/" + name,
                t.vector("m_LocalPosition","xyz"), t.vector("m_LocalRotation","xyzw"), t.vector("m_LocalScale","xyz"),
                g["m_IsActive"] != false && name !in alternateExFaces && (parent < 0 || nodes[parent].visible),activeSelf=g["m_IsActive"]!=false)
            val components = g["m_Component"].rows().mapNotNull { library.resolve(go.asset, it["component"].fields()) }
            components.firstOrNull { it.classId == 137 || it.classId == 23 }?.let { renderer ->
                val owner = if (renderer.classId == 137) renderer else components.firstOrNull { it.classId == 33 }
                if (owner != null) {
                    val ref = owner.fields().getValue("m_Mesh").fields()
                    val quad=ref["m_PathID"]==10210L && owner.asset.externals.getOrNull(ref.i("m_FileID")-1)=="unity default resources"
                    val mesh=if(quad)null else library.resolve(owner.asset,ref)
                    if (mesh != null || quad) renderers += Triple(idx, renderer, mesh)
                    else if (ref["m_PathID"] != 0L) error("当前服缺少网格 · $name · ${ref["m_PathID"]}")
                }
            }
            for (ref in t["m_Children"].rows()) {
                val child=requireNotNull(library.resolve(tr.asset,ref))
                if(tr===root && haloPrefab!=null && haloPrefab===rootObject && gameObject(child).fields()["m_Name"]=="HaloRoot")continue
                visit(child,idx)
            }
        }
        visit(root, -1)
        val prefabRenderers=mutableMapOf<String,UnityObject>()
        val prefabLayers=mutableMapOf<String,Int>()
        var detachedHalo:Int?=null
        var linkedHaloSocket:LinkedHaloSocket?=null
        if(haloPrefab!=null){
            val prefabRoot=rootTransform(haloPrefab)
            val children=transform(prefabRoot)["m_Children"].rows().mapNotNull {library.resolve(prefabRoot.asset,it)}
            // The FBX includes all costumes. The prefab disables alternate meshes such as CH0187_B_Body.
            for(child in children){
                val go=gameObject(child)
                val g=go.fields()
                val renderer=g["m_Component"].rows().firstNotNullOfOrNull {entry->
                    library.resolve(go.asset,entry["component"].fields())?.takeIf {it.classId==137}
                } ?: continue
                prefabRenderers[g["m_Name"] as String]=renderer
                (g["m_Layer"] as? Int)?.takeIf {it in 0..31}?.let {prefabLayers[g["m_Name"] as String]=it}
            }
            val halo=children.firstOrNull {gameObject(it).fields()["m_Name"]=="HaloRoot"}
            if(halo!=null && nodes.none {it.name.equals("HaloRoot",true)}){
                val go=gameObject(halo)
                val followers=go.fields()["m_Component"].rows().mapNotNull {entry->
                    library.resolve(go.asset,entry["component"].fields())?.takeIf {it.classId==114}?.let { component->
                        val fields=component.fields()
                        (component to fields).takeIf {"FollowTarget" in fields && fields["m_Enabled"]!=false && fields["m_Enabled"]!=0}
                    }
                }
                val follower=followers.firstOrNull()?.second
                if(follower==null || follower["FollowTarget"].fields()["m_PathID"]==0L){
                    detachedHalo=nodes.size
                    visit(halo,0)
                }
                else {
                    var target=requireNotNull(library.resolve(go.asset,follower["FollowTarget"].fields()))
                    val head=target
                    val path=mutableListOf<String>()
                    while(target!==prefabRoot){
                        path+=gameObject(target).fields()["m_Name"] as String
                        target=requireNotNull(library.resolve(target.asset,transform(target)["m_Father"].fields()))
                    }
                    path+=nodes.first().name
                    val targetPath=path.asReversed().joinToString("/")
                    val parent=nodes.indexOfFirst {it.path==targetPath}
                    require(parent>=0){"当前服缺少光环跟随节点 · $key · $targetPath"}
                    val index=nodes.size
                    visit(halo,parent)
                    if(personalHaloAuthority && !skeletonOnly && followers.size==1 && head.classId==4 &&
                        (canonical(nodes[parent].name)=="bip001_head" || unityRig && targetPath.contains("/Bip001 Head/")) &&
                        (follower["m_Enabled"]==true || (follower["m_Enabled"] as? Number)?.toInt()==1) &&
                        children.count {gameObject(it).fields()["m_Name"]=="HaloRoot"}==1 &&
                        nodes.count {it.path==targetPath}==1 &&
                        follower["m_GameObject"]?.let {library.resolve(followers.single().first.asset,it.fields())}===go) {
                        // Optional validation must not make ordinary model loading fail on a damaged mesh,
                        // unavailable type-tree dependency or unsupported schema.
                        val empty=optionalLampInfo {library.emptyPersonalHaloBranch(halo,prefabRoot,followers.single().first)}
                        linkedHaloSocket=LinkedHaloSocket(index,empty)
                    }
                    nodes[index]=nodes[index].copy(position=follower.vector("TargetRelativePosition","xyz"),
                        rotation=follower.vector("TargetRelativeRotation","xyzw"))
                }
            }
        }
        val meshes = renderers.mapNotNull { (node, renderer, mesh) ->
            checkStudioDecode()
            val data = renderer.fields()
            if(renderer in provenNullRenderers){
                val slots=data["m_Materials"].rows()
                val replacement=if(nodes[node].parent==0)prefabRenderers[nodes[node].name] else null
                val authoredOverride=replacement?.takeUnless {it===renderer}?.fields()?.get("m_Materials")?.rows()
                val nil:(Map<String,Any>)->Boolean={it["m_FileID"]==0 && it["m_PathID"]==0L}
                if(slots.isNotEmpty() && slots.all(nil) &&
                    (authoredOverride==null || authoredOverride.size==slots.size && authoredOverride.all(nil)))
                    return@mapNotNull null
            }
            if(mesh==null){
                if(skeletonOnly || data["m_Enabled"]==false || data["m_Enabled"]==0)return@mapNotNull null
                val ref=data["m_Materials"].rows().first()
                val mat=requireNotNull(library.resolve(renderer.asset,ref)){"当前服缺少材质 · $key · ${ref["m_PathID"]}"}
                return@mapNotNull builtinQuad(node,mat,renderer.classId)
            }
            val geometry=mesh.fields()
            val channels=geometry["m_Shapes"]?.fields()?.get("channels")?.rows().orEmpty()
            val weights=data["m_BlendShapeWeights"] as? FloatArray
            val binding=if(nodes[node].parent==0)prefabRenderers[nodes[node].name] else null
            if(binding!=null)prefabLayers[nodes[node].name]?.let {layers[node]=it}
            val enabled=binding?.fields()?.get("m_Enabled")
            val disabled=enabled==false || enabled==0
            nodes[node]=nodes[node].copy(rendererEnabled=!disabled && data["m_Enabled"]!=false && data["m_Enabled"]!=0,
                morphWeights=if(channels.isEmpty())null else FloatArray(channels.size){(weights?.getOrNull(it) ?: 0f)/100f},
                shapeNames=channels.map {it.getValue("name") as String},shapeIds=IntArray(channels.size){channels[it].i("nameHash")})
            if(skeletonOnly)return@mapNotNull null
            val bones = (data["m_Bones"] as? List<*>)?.map { ref ->
                library.resolve(renderer.asset, ref.fields())?.let(nodeIds::get) ?: node
            }?.toIntArray() ?: IntArray(0)
            mesh(node, geometry, bones, renderer.classId, data["m_Materials"].rows().mapIndexed { index, ref ->
                // CH0306 assigns a material on the prefab but keeps an extra prop in the FBX.
                val material=if(ref["m_PathID"]==0L && binding!=null)
                    binding.fields()["m_Materials"].rows().getOrNull(index)?.let {library.resolve(binding.asset,it)}
                else library.resolve(renderer.asset,ref)
                requireNotNull(material) { "当前服缺少材质 · $key · ${ref["m_PathID"]}" }
            }).copy(sourceSkin=if(renderer.classId==137 && bones.isNotEmpty())mesh.asset.name.lowercase() to mesh.id else null)
        }
        if(skeletonOnly)return NativeActor(key,nodes,emptyList(),emptyMap()).also {it.localLayers=layers}
        require(meshes.isNotEmpty()) { "当前服缺少可渲染网格 · $key" }
        return NativeActor(key,nodes,meshes,library.animationClips()).also {
            it.localLayers=layers;it.linkedHaloSocket=linkedHaloSocket;it.detachedHalo=detachedHalo
        }
    }

    /** Decode exactly one proven scenery renderer. Never load adjacent actor,
     * camera or effect subtrees as a substitute for a missing set. */
    internal fun storyMesh(node:Int,renderer:UnityObject,filter:UnityObject):RigMesh? {
        require(renderer.classId==23 && filter.classId==33)
        val ref=filter.fields()["m_Mesh"].fields()
        if(ref["m_PathID"]==0L)return null
        val slots=renderer.fields()["m_Materials"].rows()
        if(slots.isEmpty() || slots.all {it["m_PathID"]==0L})return null
        val materials=slots.map {requireNotNull(library.resolve(renderer.asset,it)?.takeIf {obj->obj.classId==21})}
        if(ref["m_PathID"]==10210L && filter.asset.externals.getOrNull(ref.i("m_FileID")-1)=="unity default resources")
            return builtinQuad(node,materials.first(),renderer.classId,story=true)
        val geom=requireNotNull(library.resolve(filter.asset,ref)?.takeIf {it.classId==43})
        return mesh(node,geom.fields(),IntArray(0),renderer.classId,materials,story=true)
    }

    // Unity's built-in Quad.fbx is referenced by the arcade screen and ice pool, outside the game bundles.
    private fun builtinQuad(node:Int,material:UnityObject,rendererType:Int,story:Boolean=false):RigMesh {
        val props=material.fields()["m_SavedProperties"].fields()
        val maps=props["m_TexEnvs"].rows().associate {it["first"] to it["second"].fields()}
        val ref=(if(story)storyTextureSlots else listOf("_MainTex","_Texture","_Tex_Main")).firstNotNullOfOrNull {name->
            maps[name]?.get("m_Texture")?.fields()?.takeIf {it["m_PathID"]!=0L}
        }
        val image=ref?.let {texture(requireNotNull(library.resolve(material.asset,it)){"当前服缺少贴图 · ${material.name}"})}
        val color=props["m_Colors"].rows().find {it["first"]=="_Color"}?.vector("second","rgba") ?: floatArrayOf(1f,1f,1f,1f)
        val part=RigPart(intArrayOf(0,3,1,3,0,2),image,color,0f,material=material.name.lowercase(),transparent=true,
            shaderId=material.fields()["m_Shader"].fields()["m_PathID"] as Long,nativeRenderer=rendererType,
            nativeColorProperty=nativeColorProperty(props,"_Color"))
        return RigMesh(node,floatArrayOf(-.5f,-.5f,0f, .5f,-.5f,0f, -.5f,.5f,0f, .5f,.5f,0f),
            floatArrayOf(0f,0f,1f,0f,0f,1f,1f,1f),FloatArray(16),IntArray(16),IntArray(0),emptyList(),listOf(part))
    }

    private fun mesh(node: Int, data: Map<String, Any>, bones: IntArray, rendererType:Int, materials: List<UnityObject>, story:Boolean=false): RigMesh {
        val (positions,uv,colors,weights,joints,faces)=unityGeometry(data,library)
        val parts=faces.mapIndexed { i,indices ->
            // Match the winding of X-reflected glTF meshes for back-face outlines.
            for(j in indices.indices step 3){
                val b=indices[j+1]
                indices[j+1]=indices[j+2]
                indices[j+2]=b
            }
            val mat = materials[minOf(i, materials.lastIndex)]
            val mf = mat.fields()
            val props = mf["m_SavedProperties"].fields()
            val envs = props["m_TexEnvs"].rows().associate { it["first"] to it["second"].fields() }
            val ref = (if(story)storyTextureSlots else listOf("_MainTex","_mainTex","_BaseMap","_BaseColorMap")).firstNotNullOfOrNull { envs[it]?.get("m_Texture")?.fields()?.takeIf { p -> p["m_PathID"] != 0L } }
            val texture = ref?.let { texture(requireNotNull(library.resolve(mat.asset, it)) { "当前服缺少贴图 · ${mat.name}" }) }
            val shader=mf["m_Shader"].fields()["m_PathID"] as Long
            // Some furniture is embedded in an actor, including the band's drum set.
            val furniture=cafe || shader==-8678996592869746170L
            val color = floatArrayOf(1f,1f,1f,1f)
            if(furniture || story)props["m_Colors"].rows().find {it["first"]=="_Color"}?.vector("second","rgba")
                ?.forEachIndexed {index,value->color[index]=value.coerceIn(0f,1f)}
            val floats=props["m_Floats"].rows()
            // Furniture, character outlines and the halo shader use COLOR for masks. Airi's halo has zero vertex alpha.
            val vertexMask=furniture || shader==-3862970092140889420L || floats.any {it["first"]=="_OutlineZCorrection"}
            val transparent=if(story)storyAlphaBlend(mf["m_ValidKeywords"] as? List<*>,floats)
                else if(furniture)mf.i("m_CustomRenderQueue")>=3000 || color[3]<1f
                else floats.any {it["first"]=="_Surface" && it.f("second")==1f} &&
                    floats.any {it["first"]=="_ZWrite" && it.f("second")==0f}
            val alphaTest=if(furniture || story)(mf["m_ValidKeywords"] as? List<*>)?.contains("_ALPHATEST_ON")==true ||
                floats.any {it["first"]=="_AlphaClip" && it.f("second")>0f || it["first"]=="_Mode" && it.f("second")==1f}
                else listOf("alpha","eyebrow","eyemouth","eyemounth","halo").any { mat.name.contains(it,true) }
            val cutoff = if (alphaTest)
                (floats.find { it["first"] == "_Cutoff" }?.f("second") ?: 0.01f).coerceAtLeast(0.001f) else 0f
            val tile=if(story)null else envs["_MouthTileTex"]
            val mouth=tile?.get("m_Texture")?.fields()?.takeIf {it["m_PathID"]!=0L}?.let {
                texture(requireNotNull(library.resolve(mat.asset,it)){"当前服缺少嘴型图集 · ${mat.name}"})
            } ?: if(tile!=null && mat.name=="NP0269_EyeMouth"){
                // Kei's prototype declares the shared mouth UVs but its texture slot is empty.
                val shared=library.assets.values.firstNotNullOfOrNull {asset->
                    asset.objects.values.firstOrNull {it.classId==28 && it.name=="Character_Mouth"}
                }
                texture(requireNotNull(shared){"当前服缺少嘴型图集 · ${mat.name} · Character_Mouth"})
            }else null
            val transform=if(mouth!=null && tile!=null)tile.vector("m_Scale","xy")+tile.vector("m_Offset","xy") else null
            val grid=transform?.let {st->
                fun dimension(name:String,scale:Float)=floats.find {it["first"]==name}?.f("second")?.roundToInt()
                    ?: if(scale==0f)0 else (4f/abs(scale)).roundToInt()
                intArrayOf(dimension("_MouthTileCols",st[0]),dimension("_MouthTileRows",st[1]))
            }
            val facial=mouth!=null || mat.name.contains("eyebrow",true)
            val tint=if(!furniture && !story && (facial || transparent))props["m_Colors"].rows().find {it["first"]=="_Tint"}?.vector("second","rgba") ?: color else color
            RigPart(indices,texture,tint,if(facial || transparent)0f else cutoff,opaque=cutoff==0f && !facial && !transparent,material=mat.name.lowercase(),mouth=mouth,mouthST=transform,
                jpMaterial="${mat.asset.name}:${mat.id}".lowercase(),mouthGrid=grid,shaderId=shader,
                vertexMask=vertexMask,transparent=transparent,nativeRenderer=rendererType,
                nativeColorProperty=when {
                    furniture->nativeColorProperty(props,"_Color")
                    facial || transparent->nativeColorProperty(props,"_Tint")
                    else->null
                })
        }
        val matrices = data["m_BindPose"].rows().map { m -> FloatArray(16) { m.f("e${it % 4}${it / 4}") } }
        require(bones.isEmpty() || matrices.size == bones.size)
        val shapes=data["m_Shapes"]?.fields()
        val morphs=shapes?.get("channels")?.rows()?.map {channel->
            require(channel.i("frameCount")==1) {"不支持多帧形态 · ${data["m_Name"]} · ${channel["name"]}"}
            val frame=shapes["shapes"].rows()[channel.i("frameIndex")]
            val offsets=shapes["vertices"].rows()
            val delta=FloatArray(positions.size)
            for(k in frame.i("firstVertex") until frame.i("firstVertex")+frame.i("vertexCount")){
                val entry=offsets[k]
                entry.vector("vertex","xyz").copyInto(delta,entry.i("index")*3)
            }
            RigMorph(delta,null,null)
        }.orEmpty()
        return RigMesh(node,positions,uv,weights,joints,bones,matrices,parts,colors,group=data["m_Name"].toString(),morphs=morphs)
    }
}
