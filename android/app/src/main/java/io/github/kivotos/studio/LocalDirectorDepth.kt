package io.github.kivotos.studio

import java.util.zip.CRC32
import kotlin.math.PI

private const val cameraNamespace="UnityEngine.Rendering.Universal"
private const val volumeNamespace="UnityEngine.Rendering"
private const val cameraScript="UniversalAdditionalCameraData"
private fun crc(name:String)=CRC32().apply {update(name.toByteArray())}.value.toInt()
private val postEnabled=crc("m_RenderPostProcessing")
private val componentEnabled=crc("m_Enabled")
private val volumeWeight=crc("weight")
private val gameObjectActive=crc("m_IsActive")
/** Structural classification only. The animated Volume script PPtr must
 * independently match the selected profile before any value is applied. */
internal fun isVolumeRecording(rows:List<Map<String,Any>>):Boolean=
    rows.any {it["typeID"]==114} && rows.all {it["path"]==0 && when(it["typeID"]){
        1->it["attribute"]==gameObjectActive
        114->it["attribute"]==volumeWeight || it["attribute"]==componentEnabled
        else->false
    }}
private val depthDefaults=mapOf(
    "mode" to 0f,"aperture" to 5.6f,"focusDistance" to 10f,"focalLength" to 50f,
    "gaussianStart" to 10f,"gaussianEnd" to 30f,"gaussianMaxRadius" to 1f,"highQualitySampling" to 0f,
    "bladeCount" to 5f,"bladeCurvature" to 1f,"bladeRotation" to 0f
)
private val depthKeys=depthDefaults.keys+"weight"

private fun UnityLibrary.identifies(owner:UnityObject,raw:Any?,name:String,namespace:String?=null):Boolean {
    if(raw==null)return false
    val script=resolve(owner.asset,raw.fields())?.takeIf {it.classId==115}?.fields() ?: return false
    return (script["m_ClassName"] ?: script["m_Name"])==name &&
        (namespace==null || script["m_Namespace"]==namespace)
}
private fun Any?.depthNumber():Float {
    val n=when(this){
        is Boolean->if(this)1f else 0f
        is Number->toFloat()
        else->error("非数值后处理参数")
    }
    require(n.isFinite())
    return n
}
private fun MutableMap<String,Float>.overrideDepth(key:String,raw:Float,weight:Float) {
    require(raw.isFinite())
    val base=get(key) ?: depthDefaults.getValue(key)
    val v=when(key){
        "mode","highQualitySampling"->raw
        "bladeCount"->(base+(raw-base)*weight).toInt().toFloat()
        else->base+(raw-base)*weight
    }
    require(v.isFinite())
    put(key,v)
}

internal class DepthParameter(val value:Float,val curve:LocalDirectorCurve?,val min:Float,val max:Float) {
    fun read(t:Float):Float=(curve?.sample(t)?.coerceIn(min,max) ?: value).also {require(it.isFinite())}
}
internal class DepthFade(private val duration:Float,private val curve:LocalDirectorCurve?,private val enter:Boolean) {
    fun sample(age:Float):Float {
        if(age>=duration || duration<=0f)return 1f
        val t=(age/duration).coerceIn(0f,1f)
        return (curve?.sample(if(enter)t else 1f-t) ?: t).coerceIn(0f,1f)
    }
}

/** Only a MonoScript-identified DepthOfFieldBehaviourPlayableAsset enters
 * this path. A 'mode' field on an unrelated behaviour is not a lens. */
class DirectorDepthClip internal constructor(
    private val params:Map<String,DepthParameter>,private val fadeIn:DepthFade,private val fadeOut:DepthFade
) {
    internal fun apply(clip:DirectorClip,t:Float,result:MutableMap<String,Float>) {
        if(!clip.activeAt(t))return
        val progress=clip.local(t)/clip.length
        require(progress.isFinite())
        val weight=params["weight"]
        var amount=weight?.read(progress)?.coerceIn(0f,1f) ?: 1f
        // An explicitly animated weight replaces the Timeline fades.
        if(weight?.curve==null)amount*=fadeIn.sample(t-clip.start)*fadeOut.sample(clip.start+clip.length-t)
        require(amount.isFinite())
        if(amount<=0f)return
        for((key,param) in params)if(key!="weight")result.overrideDepth(key,param.read(progress),amount)
    }
}

internal fun UnityLibrary.depthClip(slot:UnityObject,settings:Map<String,Any>,raw:Map<String,Any>):DirectorDepthClip? {
    if(slot.classId!=114 || "behaviour" !in settings)return null
    return optionalLampInfo {
        val fields=settings["behaviour"].fields()
        if(fields.keys.none {it in depthKeys && it!="weight" && it!="mode"} && "mode" !in fields)return@optionalLampInfo null
        if(!identifies(slot,settings["m_Script"],"DepthOfFieldBehaviourPlayableAsset"))return@optionalLampInfo null
        val params=linkedMapOf<String,DepthParameter>()
        for((key,value) in fields){
            if(key !in depthKeys || value !is Map<*,*> || value["overrideState"].directorFlag()!=true)continue
            val curve=if(value["curve"].directorFlag()==true)requireNotNull(LocalDirectorCurve.read(value["valueCurve"])) else null
            val lo=value["min"]?.depthNumber() ?: Float.NEGATIVE_INFINITY
            val hi=value["max"]?.depthNumber() ?: Float.POSITIVE_INFINITY
            require(lo<=hi)
            params[key]=DepthParameter(value["value"].depthNumber(),curve,lo,hi)
        }
        fun fade(side:String):DepthFade {
            val d=raw["m_Blend"+side+"Duration"]?.depthNumber()?.takeIf {it>=0f}
                ?: raw["m_Ease"+side+"Duration"]?.depthNumber() ?: 0f
            return DepthFade(d,if(d>0f)LocalDirectorCurve.read(raw["m_Mix"+side+"Curve"]) else null,side=="In")
        }
        if(params.isEmpty())null else DirectorDepthClip(params,fade("In"),fade("Out"))
    }
}

internal data class LocalDepthFrame(
    val near:Float,val far:Float,val mode:Int,val start:Float,val end:Float,val radius:Float,
    val focus:Float,val coefficient:Float,val blades:Int,val curvature:Float,val radians:Float,val quality:Boolean
)

internal fun localDepthFrame(values:Map<String,Float>,near:Float,far:Float):LocalDepthFrame? {
    if(!near.isFinite() || !far.isFinite() || near<=0f || far<=near || values.values.any {!it.isFinite()})return null
    fun param(key:String)=values[key] ?: depthDefaults.getValue(key)
    val mode=when(param("mode")){1f->1;2f->2;else->return null}
    val start=param("gaussianStart").coerceAtLeast(0f)
    val end=param("gaussianEnd").coerceAtLeast(start)
    val focus=param("focusDistance").coerceAtLeast(.1f)
    val focal=param("focalLength").coerceIn(1f,300f)
    val metres=focal/1000f
    if(mode==2 && focus<=metres)return null
    val c=if(mode==2)focal/param("aperture").coerceIn(1f,32f)*metres/(focus-metres) else 0f
    if(!c.isFinite())return null
    return LocalDepthFrame(near,far,mode,start,end,param("gaussianMaxRadius").coerceIn(.5f,1.5f),
        focus,c,param("bladeCount").toInt().coerceIn(3,9),param("bladeCurvature").coerceIn(0f,1f),
        (param("bladeRotation").coerceIn(-180f,180f)*PI/180).toFloat(),param("highQualitySampling")>.5f)
}

internal class LocalDepthVolume(val node:Int,val enabled:Boolean,val priority:Float,val weight:Float,
                               val values:Map<String,Float>,val script:Pair<String,Long>?=null)

/** Only references under the selected camera's environment, resolved once at
 * load time. No filesystem access or MonoBehaviour decoding on the GL thread. */
internal class LocalDirectorDepth(
    private val camera:Int,private val post:Boolean,private val volumes:List<LocalDepthVolume>,
    private val nodes:List<RigNode>,private val animation:UnityAnimation,private val near:Float,private val far:Float
) {
    val volumeScripts=volumes.mapNotNull {v->v.script?.let {v.node to it}}.toMap()
    fun frame(director:DirectorMotion,t:Float,local:Float,plan:LocalLampPlan?=null):LocalDepthFrame?=optionalLampInfo {
        if(volumes.isEmpty() && director.depthClips.isEmpty())return@optionalLampInfo null
        val overrides=mutableMapOf<Int,LocalLampSample>()
        for(v in volumes){
            val lane=plan?.lanes?.get(v.node) ?: continue
            val n=nodes[v.node]
            lane.sample(t,LocalPose(n.position,n.rotation,n.scale))?.let {overrides[v.node]=it}
        }
        fun channel(n:Int,type:Int,id:Int,default:Float)=(overrides[n]?.value(type,id) ?: animation.scalar(n,type,id,local) ?: default)
            .also {require(it.isFinite())}
        fun bit(v:Boolean)=if(v)1f else 0f
        if(channel(camera,114,postEnabled,bit(post))<=.5f)return@optionalLampInfo null
        fun active(node:Int):Boolean {
            var n=node
            while(n>=0){
                val base=plan?.defaultActive(n,nodes[n].activeSelf) ?: nodes[n].activeSelf
                val enabled=plan?.active(n,t) ?: (channel(n,1,gameObjectActive,bit(base))>.5f)
                if(!enabled)return false
                n=nodes[n].parent
            }
            return true
        }
        val result=mutableMapOf<String,Float>()
        var lastPriority:Float?=null
        for(v in volumes){
            if(v.node in plan?.unsupported.orEmpty() || !active(v.node) || channel(v.node,114,componentEnabled,bit(v.enabled))<=.5f)continue
            val w=channel(v.node,114,volumeWeight,v.weight).coerceIn(0f,1f)
            if(w<=0f)continue
            if(lastPriority==v.priority)return@optionalLampInfo null
            lastPriority=v.priority
            for((key,value) in v.values)result.overrideDepth(key,value,w)
        }
        for(c in director.depthClips)c.depth?.apply(c,t,result)
        localDepthFrame(result,near,far)
    }
}

/** Remember only camera / post components, not a list of arbitrary scripts.
 * Capture is temporary; finish() drops the references to the archive. */
internal class LocalDepthBuilder(private val library:UnityLibrary) {
    private class Entry(val node:Int,val layer:Int?,val item:UnityObject,val data:Map<String,Any>)
    private val cameraOptions=mutableListOf<Entry>()
    private val volumes=mutableListOf<Entry>()
    private val environments=mutableSetOf<Int>()
    fun visit(node:Int,layer:Int?,item:UnityObject) {
        if(item.classId!=114)return
        optionalLampInfo {
            val d=item.fields()
            when {
                "m_RenderPostProcessing" in d && "m_VolumeLayerMask" in d->cameraOptions+=Entry(node,layer,item,d)
                "m_IsGlobal" in d && "sharedProfile" in d && "weight" in d->volumes+=Entry(node,layer,item,d)
                "TimelineCharLight" in d && "TimelineLight" in d->environments+=node
            }
        }
    }

    fun finish(nodes:List<RigNode>,animation:UnityAnimation,camera:Int,lens:Map<String,Any>,
               clip:UnityObject,paths:Map<Int,Int>,rows:List<Map<String,Any>>):LocalDirectorDepth?=optionalLampInfo {
        val c=cameraOptions.singleOrNull {it.node==camera} ?: return@optionalLampInfo null
        require(library.identifies(c.item,c.data["m_Script"],cameraScript,cameraNamespace))
        if(c.data["m_Enabled"].directorFlag()==false || c.data["m_CameraType"]?.depthNumber()?.let {it!=0f}==true)
            return@optionalLampInfo null
        val post=requireNotNull(c.data["m_RenderPostProcessing"].directorFlag())
        val mask=c.data["m_VolumeLayerMask"].fields().i("m_Bits")
        fun environment(node:Int):Int? {
            var n=node
            while(n>=0){
                if(n in environments)return n
                n=nodes[n].parent
            }
            return null
        }
        val owner=environment(camera)
        val selected=mutableListOf<LocalDepthVolume>()
        for(entry in volumes) {
            if(if(owner!=null)environment(entry.node)!=owner else entry.node !in paths.values)continue
            val layer=entry.layer ?: continue
            if(layer !in 0..31)continue
            val d=entry.data
            if(d["m_IsGlobal"].directorFlag()!=true)continue
            if(!library.identifies(entry.item,d["m_Script"],"Volume",volumeNamespace))continue
            // CutInPlayer expands volumeLayerMask for the installed
            // performer's Volume layers before Timeline playback, but only
            // when that native camera already enables post-processing.
            // Broadening the mask never broadens the proven environment.
            if(!post && mask and (1 shl layer)==0)continue
            val script=library.resolve(entry.item.asset,d["m_Script"].fields()) ?: continue
            val profile=library.resolve(entry.item.asset,d["sharedProfile"].fields())?.takeIf {it.classId==114} ?: continue
            val chain=profile.fields()["components"].rows()
            require(chain.size<=256)
            for(link in chain){
                val comp=library.resolve(profile.asset,link)?.takeIf {it.classId==114} ?: continue
                val data=comp.fields()
                if(data["active"].directorFlag()!=true || "mode" !in data ||
                    !library.identifies(comp,data["m_Script"],"DepthOfField",cameraNamespace))continue
                val values=linkedMapOf<String,Float>()
                for((key,item) in data){
                    if(key !in depthDefaults || item !is Map<*,*> || item["m_OverrideState"].directorFlag()!=true)continue
                    values[key]=item["m_Value"].depthNumber()
                }
                if(values.isEmpty())continue
                require(selected.none {it.node==entry.node})
                selected+=LocalDepthVolume(entry.node,requireNotNull(d["m_Enabled"].directorFlag()),
                    d["priority"].depthNumber(),d["weight"].depthNumber(),values,script.asset.name.lowercase() to script.id)
            }
        }
        // A class 114 channel is not uniquely identified by the CRC alone.
        // An unrelated script's m_Enabled is not a Volume curve.
        val seen=mutableSetOf<Triple<Int,Int,Int>>()
        for(row in rows){
            val n=paths[row.i("path")] ?: continue
            val id=row.i("attribute")
            val type=row.i("typeID")
            when {
                n==camera && type==114 && id==postEnabled->
                    require(library.identifies(clip,row["script"],cameraScript,cameraNamespace))
                type==114 && (id==volumeWeight || id==componentEnabled) && selected.any {it.node==n}->
                    require(library.identifies(clip,row["script"],"Volume",volumeNamespace))
                type==1 && id==gameObjectActive->Unit
                else->continue
            }
            require(row["isPPtrCurve"].directorFlag()!=true && seen.add(Triple(n,type,id)))
        }
        if(!post && Triple(camera,114,postEnabled) !in seen)return@optionalLampInfo null
        LocalDirectorDepth(camera,post,selected.sortedBy {it.priority},nodes,animation,lens.f("near clip plane"),lens.f("far clip plane"))
    }
}
