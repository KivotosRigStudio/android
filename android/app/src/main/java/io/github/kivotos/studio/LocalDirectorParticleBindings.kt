package io.github.kivotos.studio

import java.util.concurrent.CancellationException
import kotlin.math.abs

private fun UnityObject.particleKey()=asset.name.lowercase() to id
private fun UnityObject.pointerKey(ref:Map<String,Any>):Pair<String,Long>? {
    val index=ref.i("m_FileID")
    val id=ref["m_PathID"] as Long
    if(id==0L)return null
    val cab=if(index==0)asset.name else asset.externals[index-1]
    return cab.lowercase() to id
}

/** Resolve the ExposedReference against the actual playable and performer,
 * keeping the CAB on both sides. A missing named or ambiguous reference does
 * not become a world-space effect and never picks a similarly named joint. */
private class ParticleSources(private val lib:UnityLibrary,motion:DirectorMotion) {
    private val driver=motion.sourceActor
    private val playable=motion.timeline.playable?.particleKey()
    private val refs=mutableMapOf<Any,MutableSet<UnityObject?>>()
    private val fallback=mutableMapOf<Any,MutableSet<UnityObject?>>()
    private val root:UnityObject?

    init {
        val key=driver.key
        root=lib.containers().filter {(path,obj)->obj.classId==1 && path.endsWith("/$key/$key.prefab",true)}
            .map {it.second}.distinct().singleOrNull()
        if(root!=null)for(item in root.asset.objects.values)if(item.classId==320){
            val data=item.fields()
            val link=data["m_PlayableAsset"]?.fields()?.let(item::pointerKey)
            val table=if(playable!=null && link==playable)refs else fallback
            val list=data["m_ExposedReferences"]?.fields()?.get("m_References")?.rows().orEmpty()
            for(pair in list){
                val name=pair["first"] ?: continue
                val target=lib.resolve(item.asset,pair["second"].fields())
                table.getOrPut(name){mutableSetOf()}.add(target)
            }
        }
    }

    fun lookup(slot:UnityObject,options:Map<String,Any>):LocalParticleAnchor {
        val source=options["sourceGameObject"].fields()
        val key=source["exposedName"]
        val declared=source["defaultValue"].fields()
        val candidates=if(key==null || key==0 || key==0L || key=="" || key=="0")null else refs[key] ?: fallback[key]
        val go=when {
            candidates!=null->requireNotNull(candidates.singleOrNull())
            declared["m_PathID"]!=0L->requireNotNull(lib.resolve(slot.asset,declared))
            key==null || key==0 || key==0L || key=="" || key=="0"->{
                require(declared["m_FileID"]==0)
                return LocalParticleAnchor.Scene
            }
            else->error("粒子挂点不存在")
        }
        require(go.classId==1 && root!=null)
        val names=mutableListOf<String>()
        val seen=mutableSetOf<UnityObject>()
        var cursor=go
        var camera=false
        while(cursor!==root){
            require(seen.add(cursor) && seen.size<=128)
            val data=cursor.fields()
            names+=data["m_Name"] as String
            val components=data["m_Component"].rows().mapNotNull {lib.resolve(cursor.asset,it["component"].fields())}
            if(components.any {it.classId==20})camera=true
            val tr=components.single {it.classId==4}
            val parent=requireNotNull(lib.resolve(tr.asset,tr.fields()["m_Father"].fields()))
            cursor=requireNotNull(lib.resolve(parent.asset,parent.fields()["m_GameObject"].fields()))
        }
        if(camera)return LocalParticleAnchor.Camera(go.particleKey())
        val relative=names.asReversed().joinToString("/")
        val hit=driver.nodes.indices.single {driver.nodes[it].path.substringAfter('/',"")==relative}
        return LocalParticleAnchor.Actor(hit)
    }
}

internal fun particleMatrix(a:FloatArray,b:FloatArray)=FloatArray(16){i->
    val row=i%4
    val col=i-row
    a[row]*b[col]+a[row+4]*b[col+1]+a[row+8]*b[col+2]+a[row+12]*b[col+3]
}

internal fun localParticleEmitters(lib:UnityLibrary,motion:DirectorMotion,warn:(String)->Unit):List<LocalParticleEmitter> {
    if(motion.timeline.bodyPreview!=null)return emptyList()
    val sources by lazy {ParticleSources(lib,motion)}
    val materials=LocalParticleMaterials(lib)
    val out=mutableListOf<LocalParticleEmitter>()
    var totalNodes=0
    var unsupported=0
    var overBudget=0
    fun optional(block:()->Unit){
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        try {block()}catch(e:Exception){
            when(e){
                is CancellationException,is InterruptedException->throw e
                is LocalParticleBudget->overBudget++
                else->unsupported++
            }
        }
    }
    for(control in motion.timeline.effects){
        val root=control.control ?: continue
        val slot=control.controlAsset ?: continue
        optional {
            val opts=slot.fields()
            if(opts["updateParticle"].directorFlag()!=true)return@optional
            val children=opts["searchHierarchy"].directorFlag()==true
            val anchor by lazy {sources.lookup(slot,opts)}
            val visited=mutableSetOf<UnityObject>()
            val found=mutableListOf<LocalParticleEmitter>()
            fun visit(go:UnityObject,parent:FloatArray?,dynamicParent:Boolean,depth:Int){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                particleBudget(++totalNodes<=8192 && visited.size<1024 && depth<96)
                require(visited.add(go) && go.classId==1)
                val data=go.fields()
                if(data["m_IsActive"].directorFlag()!=true && (go!==root || opts["active"].directorFlag()!=true))return
                val components=data["m_Component"].rows().mapNotNull {lib.resolve(go.asset,it["component"].fields())}
                val tr=components.single {it.classId==4}
                val fields=tr.fields()
                val scale=fields.vector("m_LocalScale","xyz")
                val pos=fields.vector("m_LocalPosition","xyz")
                val q=fields.vector("m_LocalRotation","xyzw")
                require(q.all {it.isFinite()} && abs(q.sumOf {(it*it).toDouble()}-1.0)<.005)
                val local=localMatrix(LocalPose(pos,qnorm(q),scale))
                val world=if(parent==null)local else particleMatrix(parent,local)
                // A separate Animator, constraint or nested director moving a
                // parent cannot be replaced by a frozen transform.
                val dynamic=dynamicParent || components.any {component->
                    val kind=component.classId
                    if(kind !in setOf(95,111,320,114,1183024399))return@any false
                    val d=component.fields()
                    d["m_Enabled"].directorFlag()!=false && when(kind){
                        95->d["m_Controller"]?.fields()?.get("m_PathID")?.let {it!=0L}==true
                        111->d["m_PlayAutomatically"].directorFlag()==true
                        320->d["m_PlayableAsset"]?.fields()?.get("m_PathID")?.let {it!=0L}==true
                        114->d["FollowTarget"]?.fields()?.get("m_PathID")?.let {it!=0L}==true
                        else->true
                    }
                }
                val ps=components.singleOrNull {it.classId==198}
                val renderer=components.singleOrNull {it.classId==199}
                if(ps!=null && renderer!=null)optional {
                    val state=renderer.fields()
                    val slots=state["m_Materials"].rows()
                    if(state["m_Enabled"].directorFlag()==true && slots.any {it["m_PathID"]!=0L}){
                        require(!dynamic)
                        particleBudget(ps.serializedBytes<=1_048_576 && out.size+found.size<128)
                        val layer=data.i("m_Layer")
                        require(layer in 0..31)
                        LocalParticleEmitter.read(control,anchor,layer,ps.fields(),renderer,state,world,scale,materials)?.let(found::add)
                    }
                }
                if(children)for(ref in fields["m_Children"].rows()){
                    val child=requireNotNull(lib.resolve(tr.asset,ref))
                    val childGo=requireNotNull(lib.resolve(child.asset,child.fields()["m_GameObject"].fields()))
                    visit(childGo,world,dynamic,depth+1)
                }
            }
            visit(root,null,false,0)
            // If the hierarchy was malformed, none of its partial mounts
            // should escape into a future render.
            out+=found
        }
    }
    if(unsupported>0)warn("粒子控制项 "+unsupported+" 个需原包演出")
    if(overBudget>0)warn("粒子控制项 "+overBudget+" 个超出工作台资源预算，已跳过")
    return out.sortedBy {it.order}
}
