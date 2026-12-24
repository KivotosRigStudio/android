package io.github.kivotos.studio

import android.graphics.BitmapFactory
import android.opengl.Matrix
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
private fun JSONArray.ints() = IntArray(length()) { getInt(it) }
private fun JSONObject.array(name:String) = optJSONArray(name) ?: JSONArray()
private fun JSONObject.vector(name:String,fallback:FloatArray):FloatArray = optJSONArray(name)?.let { a ->
    FloatArray(a.length()) { a.getDouble(it).toFloat() }
} ?: fallback

// Preserve exact, unique paths first. Different exported roots are common;
// a duplicate leaf needs its closest matching parent chain, never array order.
internal fun glbDestinations(source:List<RigNode>,target:List<RigNode>):IntArray {
    if(source===target)return IntArray(source.size){it}
    val names=source.map {canonical(it.name)}
    val keys=target.map {canonical(it.name)}
    val byName=target.indices.groupBy {keys[it]}
    val byPath=target.indices.groupBy {target[it].path}
    val sourceCount=names.groupingBy {it}.eachCount()
    val result=IntArray(source.size){i->
        val exact=byPath[source[i].path]
        if(exact!=null)return@IntArray exact.singleOrNull() ?: -1
        val candidates=byName[names[i]] ?: return@IntArray -1
        if(candidates.size==1 && sourceCount[names[i]]==1)return@IntArray candidates.single()
        var best=-1
        var depth=0
        for(candidate in candidates){
            var s=i
            var t=candidate
            var matched=0
            while(source[s].parent in 0 until s && target[t].parent in 0 until t){
                s=source[s].parent;t=target[t].parent
                if(names[s]!=keys[t])break
                matched++
            }
            if(matched>depth){depth=matched;best=candidate}
            else if(matched==depth)best=-1
        }
        best
    }
    // Two donor branches resolving to one node would overwrite it channel by channel.
    val mapped=result.asIterable().groupingBy {it}.eachCount()
    for(i in result.indices)if(mapped[result[i]]!=1)result[i]=-1
    return result
}

internal data class AddedGlbClips(val selected:String,val external:Map<String,RigClip>)

internal fun appendGlbClips(driver:NativeActor,prior:Map<String,RigClip>,model:NativeActor):AddedGlbClips {
    require(model.clips.isNotEmpty()){"GLB 动作与当前动作 B 的骨架不匹配（0 个有效节点）"}
    val existing=(driver.clips.keys+prior.keys).mapTo(mutableSetOf(),::cleanClip)
    // One shared suffix per document preserves Start/Ing/End grouping.
    val tag=model.key.take(36).ifBlank {"导入"}
    var suffix=""
    var n=1
    while(model.clips.keys.any {cleanClip(it+suffix) in existing}){
        suffix=if(n==1)" ［GLB · $tag］" else " ［GLB · $tag #$n］"
        n++
    }
    val added=model.clips.mapKeys {it.key+suffix}
    return AddedGlbClips(added.keys.first(),prior+added)
}

class GlbReader private constructor(input:ByteBuffer) {
    constructor(bytes:ByteArray):this(ByteBuffer.wrap(bytes))
    constructor(file:java.io.File):this(file.inputStream().channel.use {
        it.map(java.nio.channels.FileChannel.MapMode.READ_ONLY,0,it.size())
    })
    private val doc:JSONObject
    internal val hasMeshes get()=doc.optJSONArray("meshes")?.length()?.let { it>0 }==true
    private val binary:ByteBuffer
    init {
        input.order(ByteOrder.LITTLE_ENDIAN)
        require(input.remaining()>=20 && input.int==0x46546c67 && input.int==2 && input.int==input.limit()) { "请选择 glTF 2.0 二进制 GLB 文件" }
        val jsonSize=input.int
        require(input.int==0x4e4f534a && jsonSize in 1..minOf(input.remaining(),32*1024*1024)){"GLB 数据范围无效或过大"}
        doc=JSONObject(String(ByteArray(jsonSize).also { input.get(it) },Charsets.UTF_8))
        val buffers=doc.array("buffers")
        require(buffers.length()<=1 && buffers.optJSONObject(0)?.has("uri")!=true){"GLB 引用了外部缓冲区"}
        val images=doc.array("images")
        for(i in 0 until images.length()){
            val image=images.getJSONObject(i)
            if(image.has("uri")){
                require(!image.has("bufferView")){"GLB 仅支持内嵌贴图"}
                glbImageStart(image.getString("uri"))
            }
        }
        if(input.hasRemaining()) {
            require(input.remaining()>=8){"GLB 数据范围无效或过大"}
            val size=input.int
            require(input.int==0x004e4942 && size in 0..input.remaining()){"GLB 数据范围无效或过大"}
            binary=input.slice().order(ByteOrder.LITTLE_ENDIAN).apply { limit(size) }
        } else binary=ByteBuffer.allocate(0)
    }

    private fun view(i:Int):ByteBuffer {
        val v=doc.getJSONArray("bufferViews").getJSONObject(i)
        require(v.optInt("buffer")==0) { "GLB 引用了外部缓冲区" }
        val start=v.optInt("byteOffset");val end=glbSpan(start,v.getInt("byteLength"),1,1,binary.limit())
        return binary.duplicate().apply {position(start);limit(end)}.slice().order(ByteOrder.LITTLE_ENDIAN)
    }
    private fun accessor(i:Int):FloatArray {
        val a=doc.getJSONArray("accessors").getJSONObject(i)
        val type=a.getInt("componentType")
        val width=when(a.getString("type")) {"SCALAR"->1;"VEC2"->2;"VEC3"->3;"VEC4"->4;"MAT4"->16;else->error("不支持的 GLB 属性")}
        val component=when(type){5120,5121->1;5122,5123->2;5125,5126->4;else->error("未知 GLB 分量类型")}
        val normalized=a.optBoolean("normalized")
        fun value(buf:ByteBuffer,at:Int):Float = when(type) {
            5120 -> buf.get(at).toFloat()/(if(normalized)127 else 1)
            5121 -> (buf.get(at).toInt() and 255).toFloat()/(if(normalized)255 else 1)
            5122 -> buf.getShort(at).toFloat()/(if(normalized)32767 else 1)
            5123 -> (buf.getShort(at).toInt() and 65535).toFloat()/(if(normalized)65535 else 1)
            5125 -> (buf.getInt(at).toLong() and 0xffffffffL).toFloat()
            else -> buf.getFloat(at)
        }
        val count=a.getInt("count")
        val size=glbArraySize(count,width)
        val vi=if(a.has("bufferView"))a.getInt("bufferView") else null
        val buf=vi?.let(::view)
        val offset=a.optInt("byteOffset")
        val element=width*component
        val stride=if(vi==null)element else doc.getJSONArray("bufferViews").getJSONObject(vi).optInt("byteStride",element)
        if(buf!=null)glbSpan(offset,count,element,stride,buf.limit())
        val result=FloatArray(size)
        if(buf!=null)for(n in result.indices)result[n]=value(buf,offset+(n/width)*stride+(n%width)*component)
        a.optJSONObject("sparse")?.let { sparse ->
            val indices=sparse.getJSONObject("indices")
            val ib=view(indices.getInt("bufferView")).apply { position(indices.optInt("byteOffset")) }
            val values=sparse.getJSONObject("values");val vb=view(values.getInt("bufferView"))
            var pos=values.optInt("byteOffset")
            val samples=sparse.getInt("count")
            require(samples in 0..count){"GLB 数据范围无效或过大"}
            glbSpan(pos,samples,element,element,vb.limit())
            repeat(samples) {
                val vertex=when(indices.getInt("componentType")){5121->ib.get().toInt() and 255;5123->ib.short.toInt() and 65535;5125->ib.int;else->error("GLB sparse 索引无效")}
                require(vertex in 0 until count){"GLB 数据范围无效或过大"}
                repeat(width){ c->result[vertex*width+c]=value(vb,pos);pos+=component }
            }
        }
        return result
    }

    fun read(label:String,animationOnly:Boolean=false,skinRoots:JSONObject?=null,storyFace:((String)->ByteArray?)?=null):NativeActor =
        decode(label,animationOnly,skinRoots,storyFace,null)

    internal fun readForDriver(label:String,driver:NativeActor):NativeActor =
        decode(label,true,null,null,driver)

    private fun decode(label:String,animationOnly:Boolean,skinRoots:JSONObject?,storyFace:((String)->ByteArray?)?,
                       driver:NativeActor?):NativeActor {
        val definitions=doc.getJSONArray("nodes").objects()
        val parent=IntArray(definitions.size){-1}
        definitions.forEachIndexed { i,n -> for(c in n.array("children").ints())parent[c]=i }
        val remap=IntArray(parent.size){-1}
        val nodes=mutableListOf<RigNode>()
        val ordered=mutableListOf<Int>()
        fun visit(old:Int,p:Int) {
            require(remap[old]==-1) { "GLB 节点层级无效" }
            val n=definitions[old]
            val name=n.optString("name","node_$old")
            val pos=n.vector("translation",FloatArray(3))
            val q=n.vector("rotation",floatArrayOf(0f,0f,0f,1f))
            val scale=n.vector("scale",floatArrayOf(1f,1f,1f))
            n.optJSONArray("matrix")?.let { values ->
                val m=FloatArray(16){values.getDouble(it).toFloat()}
                for(i in 0..2){pos[i]=m[12+i];scale[i]=sqrt((0..2).sumOf { r->(m[4*i+r]*m[4*i+r]).toDouble() }).toFloat()}
                val det=m[0]*(m[5]*m[10]-m[6]*m[9])-m[4]*(m[1]*m[10]-m[2]*m[9])+m[8]*(m[1]*m[6]-m[2]*m[5])
                if(det<0)scale[0]= -scale[0]
                for(c in 0..2)for(r in 0..2)m[c*4+r]/=scale[c].takeUnless { it==0f } ?: 1f
                val axis=(0..2).maxBy { m[it*5] }
                val trace=m[0]+m[5]+m[10]
                if(trace>0) {
                    val s=sqrt(trace+1f)*2;q[3]=s/4;q[0]=(m[6]-m[9])/s;q[1]=(m[8]-m[2])/s;q[2]=(m[1]-m[4])/s
                } else {
                    val j=(axis+1)%3;val k=(axis+2)%3
                    val s=sqrt(1+m[axis*5]-m[j*5]-m[k*5])*2
                    q[axis]=s/4;q[3]=(m[j*4+k]-m[k*4+j])/s;q[j]=(m[axis*4+j]+m[j*4+axis])/s;q[k]=(m[axis*4+k]+m[k*4+axis])/s
                }
            }
            pos[0]= -pos[0];q[1]= -q[1];q[2]= -q[2]
            val i=nodes.size;remap[old]=i;ordered+=old
            val meshDef=if(n.has("mesh"))doc.getJSONArray("meshes").getJSONObject(n.getInt("mesh")) else null
            val targets=meshDef?.getJSONArray("primitives")?.optJSONObject(0)?.optJSONArray("targets")?.length() ?: 0
            val weights=if(targets==0)null else n.vector("weights",meshDef!!.vector("weights",FloatArray(targets)))
            val shapeNames=meshDef?.optJSONObject("extras")?.optJSONArray("targetNames")
            val activeSelf=n.optJSONObject("extras")?.optBoolean("jpActiveSelf",true)!=false
            val rendererEnabled=n.optJSONObject("extras")?.optBoolean("jpRendererEnabled",true)!=false && name!="CH0079_Hair02"
            nodes+=RigNode(name,p,if(p<0)name else nodes[p].path+"/"+name,pos,q,scale,
                activeSelf && (p<0 || nodes[p].visible) && (skinRoots==null || name !in alternateExFaces),weights,
                old,activeSelf,rendererEnabled,if(shapeNames==null)emptyList() else List(shapeNames.length(),shapeNames::getString))
            for(c in n.array("children").ints())visit(c,i)
        }
        for(i in parent.indices)if(parent[i]<0)visit(i,-1)
        val root=doc.optJSONArray("scenes")?.optJSONObject(doc.optInt("scene",0))?.optJSONArray("nodes")?.optInt(0,-1) ?: -1
        val skinMapping=if(root>=0)skinRoots?.optJSONObject(definitions[root].optString("name")) else null
        val images=mutableMapOf<Int,RigTexture>()
        fun decoded(raw:ByteArray):RigTexture {
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(raw,0,raw.size,bounds)
            require(bounds.outWidth>0 && bounds.outHeight>0) { "无法解码 GLB 贴图" }
            return RigTexture(bounds.outWidth,bounds.outHeight,RigTexture.ENCODED,raw)
        }
        val faces=mutableMapOf<String,RigTexture?>()
        fun image(texture:Int):RigTexture {
            val img=doc.getJSONArray("textures").getJSONObject(texture).getInt("source")
            return images.getOrPut(img) {
                val def=doc.getJSONArray("images").getJSONObject(img)
                val raw=if(def.has("bufferView"))view(def.getInt("bufferView")).let { b->ByteArray(b.remaining()).also {b.get(it)} }
                    else glbImageBytes(def.getString("uri"))
                decoded(raw)
            }
        }
        val geometry=mutableMapOf<Int,FloatArray>()
        val elements=mutableMapOf<Int,IntArray>()
        val positionsById=mutableMapOf<Int,FloatArray>()
        fun floats(id:Int)=geometry.getOrPut(id){accessor(id)}
        fun ints(id:Int)=elements.getOrPut(id){val values=accessor(id);IntArray(values.size){ values[it].toInt() }}
        val meshes=mutableListOf<RigMesh>()
        if(!animationOnly) for((index,old) in ordered.withIndex()) {
            val n=definitions[old]
            if(!n.has("mesh") || skinRoots==null && !nodes[index].rendererEnabled)continue
            val skin=if(n.has("skin")) doc.getJSONArray("skins").getJSONObject(n.getInt("skin")) else null
            val bones=skin?.getJSONArray("joints")?.ints()?.map { remap[it] }?.toIntArray() ?: IntArray(0)
            val ibm=skin?.optInt("inverseBindMatrices",-1)?.takeIf { it>=0 }?.let(::accessor)
            val matrices=List(bones.size){ j -> FloatArray(16){ i ->
                val v=ibm?.get(j*16+i) ?: if(i%5==0)1f else 0f
                if((i%4==0) xor (i/4==0)) -v else v
            } }
            val mesh=doc.getJSONArray("meshes").getJSONObject(n.getInt("mesh"))
            for(prim in mesh.getJSONArray("primitives").objects()){
                require(prim.optInt("mode",4)==4) { "当前 GLB 仅支持三角网格" }
                val attr=prim.getJSONObject("attributes")
                val posId=attr.getInt("POSITION")
                val positions=positionsById.getOrPut(posId){accessor(posId).also { a->for(i in a.indices step 3)a[i]= -a[i] }}
                val count=positions.size/3
                fun delta(target:JSONObject,key:String)=target.optInt(key,-1).takeIf {it>=0}?.let {id->
                    floats(id).copyOf().also {v->for(k in v.indices step 3)v[k]= -v[k]}
                }
                val morphs=prim.array("targets").objects().map {RigMorph(delta(it,"POSITION"),delta(it,"NORMAL"),delta(it,"TANGENT"))}
                val uv=attr.optInt("TEXCOORD_0",-1).takeIf { it>=0 }?.let(::floats) ?: FloatArray(count*2)
                val joints=attr.optInt("JOINTS_0",-1).takeIf { it>=0 }?.let(::ints) ?: IntArray(count*4)
                val weights=attr.optInt("WEIGHTS_0",-1).takeIf { it>=0 }?.let(::floats) ?: FloatArray(count*4){if(it%4==0)1f else 0f}
                val indices=prim.optInt("indices",-1).takeIf { it>=0 }?.let(::ints) ?: IntArray(count){it}
                val mat=prim.optInt("material",-1).takeIf {it>=0}?.let {doc.getJSONArray("materials").getJSONObject(it)}
                val pbr=mat?.optJSONObject("pbrMetallicRoughness")
                val jp=mat?.optJSONObject("extras")?.optJSONArray("jpMaterial")
                val binding=if(jp?.length()==2)jp.getString(0)+":"+jp.getString(1) else ""
                val face=if(storyFace!=null && binding.isNotEmpty()){
                    faces.getOrPut(binding){storyFace(binding)?.let(::decoded)}
                }else null
                val tex=face ?: pbr?.optJSONObject("baseColorTexture")?.let {image(it.getInt("index"))}
                val white=floatArrayOf(1f,1f,1f,1f)
                val tint=pbr?.vector("baseColorFactor",white) ?: white
                val blend=mat?.optString("alphaMode")=="BLEND"
                val mask=!blend && (face!=null || mat?.optString("alphaMode")=="MASK")
                val cutoff=if(mask)mat?.optDouble("alphaCutoff",0.5)?.toFloat() ?: 0.5f else 0f
                val rgba=attr.optInt("COLOR_0",-1).takeIf {it>=0}?.let(::floats)
                val colors=if(rgba!=null && rgba.size==count*3)FloatArray(count*4){i->if(i%4==3)1f else rgba[(i/4)*3+i%4]} else rgba ?: FloatArray(0)
                val part=RigPart(indices,tex,tint,cutoff,opaque=!mask && !blend,material=mat?.optString("name").orEmpty().lowercase(),jpMaterial=binding.lowercase(),topDown=true)
                meshes+=RigMesh(index,positions,uv,weights,joints,bones,matrices,listOf(part),colors,attr.optInt("NORMAL",-1).takeIf {it>=0}?.let {id->floats(id).copyOf().also {v->for(k in v.indices step 3)v[k]= -v[k]}} ?: FloatArray(0),skinMapping?.optInt(old.toString(),-1)?.takeIf {it>=0}?.let {remap[it]} ?: index,attr.optInt("TANGENT",-1).takeIf {it>=0}?.let {id->floats(id).copyOf().also {v->for(k in v.indices step 4){v[k]= -v[k];v[k+3]= -v[k+3]}}} ?: FloatArray(0),mesh.optString("name",nodes[index].name),morphs)
            }
        }
        data class Track(val node:Int,val path:String,val times:FloatArray,val values:FloatArray,val interpolation:String)
        val clips=linkedMapOf<String,RigClip>()
        val bound=driver?.let {glbDestinations(nodes,it.nodes)}
        for((i,a) in doc.array("animations").objects().withIndex()){
            val name=a.optString("name").ifBlank {"Animation ${i+1}"}
            val channels=a.getJSONArray("channels").objects().filter {
                val target=it.getJSONObject("target")
                if(!target.has("node") || target.optString("path") !in listOf("translation","rotation","scale","weights"))
                    return@filter false
                val node=remap.getOrNull(target.getInt("node")) ?: -1
                node>=0 && (bound==null || bound[node]>=0)
            }
            if(channels.isEmpty())continue
            val key=uniqueClipKey(name,"GLB ${i+1}",clips.keys)
            clips[key]=RigClip(key,{
                channels.map {a.getJSONArray("samplers").getJSONObject(it.getInt("sampler")).getInt("input")}.distinct().maxOf {id->
                    doc.getJSONArray("accessors").getJSONObject(id).optJSONArray("max")?.getDouble(0)?.toFloat() ?: accessor(id).last()
                }
            }){rig->
            val access=mutableMapOf<Int,FloatArray>()
            fun values(id:Int)=access.getOrPut(id){accessor(id)}
            val tracks=channels.map { channel->
                val target=channel.getJSONObject("target")
                val path=target.getString("path")
                val s=a.getJSONArray("samplers").getJSONObject(channel.getInt("sampler"))
                Track(remap[target.getInt("node")],path,values(s.getInt("input")),values(s.getInt("output")),s.optString("interpolation","LINEAR"))
            }
            val sourceNodes=nodes
            object:SampledAnimation {
                private var lastTarget:List<RigNode>?=null
                private var destinations=IntArray(0)
                private fun destinationsFor(target:List<RigNode>):IntArray {
                    if(target!==lastTarget){
                        destinations=glbDestinations(sourceNodes,target)
                        lastTarget=target
                    }
                    return destinations
                }
                override val animatedNodes by lazy {
                    val mapped=if(sourceNodes===rig.nodes)null else destinationsFor(rig.nodes)
                    tracks.mapNotNullTo(mutableSetOf()){(mapped?.get(it.node) ?: it.node).takeIf {id->id>=0}}
                }
                override val duration=tracks.maxOf { it.times.last() }
                override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose>{
                    val poses=nodes.map {LocalPose(it.position,it.rotation,it.scale,it.morphWeights)}
                    val mapped=if(nodes===sourceNodes)null else destinationsFor(nodes)
                    for(t in tracks){
                        val dest=mapped?.get(t.node) ?: t.node
                        if(dest<0)continue
                        val upper=t.times.binarySearch(seconds).let { if(it<0) -it-1 else it+1 }
                        val a=(upper-1).coerceIn(t.times.indices);val b=upper.coerceIn(t.times.indices)
                        val dt=t.times[b]-t.times[a]
                        val u=if(dt<=0f || t.interpolation=="STEP")0f else ((seconds-t.times[a])/dt).coerceIn(0f,1f)
                        val cubic=t.interpolation=="CUBICSPLINE"
                        val width=t.values.size/(t.times.size*(if(cubic)3 else 1))
                        val ai=if(cubic)(a*3+1)*width else a*width
                        val bi=if(cubic)(b*3+1)*width else b*width
                        val dot=if(t.path=="rotation" && !cubic)(0..3).sumOf {(t.values[ai+it]*t.values[bi+it]).toDouble()}.coerceIn(-1.0,1.0) else 1.0
                        val angle=acos(abs(dot))
                        val v=FloatArray(width){c->
                            val v0=t.values[ai+c];val v1=t.values[bi+c]
                            if(cubic){val u2=u*u;val u3=u2*u
                                (2*u3-3*u2+1)*v0+(u3-2*u2+u)*dt*t.values[ai+width+c]+(-2*u3+3*u2)*v1+(u3-u2)*dt*t.values[bi-width+c]
                            }else if(t.path=="rotation" && angle>1e-5)((v0*sin((1-u)*angle)+v1*(if(dot<0)-1 else 1)*sin(u*angle))/sin(angle)).toFloat()
                            else v0+(v1*(if(dot<0)-1f else 1f)-v0)*u
                        }
                        when(t.path) {
                            "translation"->{v[0]= -v[0];poses[dest].position=v}
                            "scale"->poses[dest].scale=v
                            "weights"->poses[dest].morphWeights=v
                            "rotation"->{
                                v[1]= -v[1];v[2]= -v[2]
                                poses[dest].rotation=if(v.sumOf {(it*it).toDouble()}<1e-8)nodes[dest].rotation else qnorm(v)
                            }
                        }
                    }
                    return poses
                }
            } }
        }
        if(driver!=null)require(clips.isNotEmpty()){"GLB 动作与当前动作 B 的骨架不匹配（0 个有效节点）"}
        require(if(animationOnly)clips.isNotEmpty() else meshes.isNotEmpty()) { if(animationOnly)"GLB 未包含可用的骨骼动作" else "GLB 未包含角色网格" }
        return NativeActor(label,nodes,meshes,clips)
    }
}
