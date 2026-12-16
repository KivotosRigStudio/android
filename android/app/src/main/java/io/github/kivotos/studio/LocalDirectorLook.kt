package io.github.kivotos.studio

import java.util.zip.CRC32
import kotlin.math.pow
import kotlin.math.cos
import kotlin.math.PI

private fun lookKey(name:String)=CRC32().apply {update(name.toByteArray())}.value.toInt()
private val clearRgb=IntArray(3){lookKey("m_BackGroundColor."+"rgb"[it])}
private val lampRgb=IntArray(3){lookKey("m_Color."+"rgb"[it])}
private val lampEnabled=lookKey("m_Enabled")
private val lampIntensity=lookKey("m_Intensity")
internal val localActivePropertyId=lookKey("m_IsActive")

internal fun Any?.directorFlag():Boolean?=when(this){
    is Boolean->this
    is Number->when(toDouble()){0.0->false;1.0->true;else->null}
    else->null
}

private fun includedByMask(mask:Int,layer:Int?)=mask==-1 || layer!=null && layer in 0..31 && mask and (1 shl layer)!=0
internal data class LocalDirectorSun(val direction:Point3,val linear:Point3,val intensity:Float,val cullingMask:Int=-1){
    fun includes(layer:Int?)=includedByMask(cullingMask,layer)
}
internal data class LocalDirectorSpot(val axis:Point3,val outer:Float,val inverseWidth:Float)
internal data class LocalPointLight(val position:Point3,val linear:Point3,val range:Float,val cullingMask:Int,
                                   val spot:LocalDirectorSpot?=null) {
    fun includes(layer:Int?)=includedByMask(cullingMask,layer)
}
internal class LocalDirectorLights(val sun:LocalDirectorSun?,val points:List<LocalPointLight>)
internal class LocalDirectorLook(private val owner:RigPlayback,val background:FloatArray?,private val lights:LocalDirectorLights?,
                                val depth:LocalDepthFrame?=null) {
    /** All vertices in this shader are still in the actor's Unity coordinates.
     * A camera's X reflection and the slot transform are applied later. Never
     * light unrelated slots, attachments, or stand-alone companion models. */
    fun forMember(member:StageMember):LocalDirectorLights? {
        if(lights==null || !member.sync || member.mirror)return null
        // Verified renderers from the original performer's EX keep the same
        // local light treatment, not the lights of arbitrary mounted gear.
        if(member.authoredPropOf===owner)return lights
        if(member.only!=null)return null
        val p=member.playback
        if(p===owner)return lights
        val room=p.animation as? LocalBackdropTrack
        if(room!=null)return lights.takeIf {room.owner===owner.animation.localDirector}
        if(p.actor!==owner.actor || p.driver!==owner.driver || p.edits!=owner.edits)return null
        return lights.takeIf {owner.animation.localDirector?.performers?.any {it===p.animation}==true}
    }
    fun sunFor(member:StageMember)=forMember(member)?.sun
}

private val lampRange=lookKey("m_Range")
private val lampInner=lookKey("m_InnerSpotAngle")
private val lampOuter=lookKey("m_SpotAngle")

/** The time of an independent light track is the director's time, not the
 * camera clip's trim, local animation offset, or time scale. */
internal class LocalDirectorLighting(
    private val nodes:List<RigNode>,private val animation:UnityAnimation,private val camera:Int,
    private val lens:Map<String,Any>,private val lamps:Map<Int,Map<String,Any>>,
    private val bad:Set<Triple<Int,Int,Int>>,private val included:Set<Int>,private val links:LocalLampLinks
) {
    private val env=links.environment(nodes,camera)
    fun bind(timeline:DirectorAsset,volumes:Map<Int,Pair<String,Long>> = emptyMap(),warn:(String)->Unit)=
        buildLampPlan(timeline,nodes,lamps,links,warn,env,volumes)

    private fun sample(node:Int,type:Int,key:Int,t:Float,base:Float?,direct:LocalLampSample?=null):Float? {
        if(Triple(node,type,key) in bad)return null
        val value=try {direct?.value(type,key) ?: animation.scalar(node,type,key,t) ?: base}
            catch(_:IndexOutOfBoundsException){null}
        return value?.takeIf {it.isFinite()}
    }
    private fun channels(node:Int,type:Int,keys:IntArray,t:Float,raw:Any?,direct:LocalLampSample?=null):FloatArray? {
        val color=raw as? Map<*,*> ?: return null
        val v=FloatArray(3)
        for(i in v.indices){
            val base=(color["rgb"[i].toString()] as? Number)?.toFloat()
            v[i]=sample(node,type,keys[i],t,base,direct)?.takeIf {it in 0f..1f} ?: return null
        }
        return v
    }
    fun background(t:Float):FloatArray? {
        if((lens["m_ClearFlags"] as? Number)?.toInt() !in 1..2)return null
        return channels(camera,20,clearRgb,t,lens["m_BackGroundColor"])
    }
    private fun active(node:Int,t:Float,seconds:Float,direct:Map<Int,LocalLampSample>,plan:LocalLampPlan?):Boolean {
        var n=node
        while(n>=0){
            if(n in plan?.unsupported.orEmpty())return false
            val base=if(plan?.defaultActive(n,nodes[n].activeSelf) ?: nodes[n].activeSelf)1f else 0f
            val enabled=plan?.active(n,seconds) ?: ((sample(n,1,localActivePropertyId,t,base,direct[n]) ?: return false)>.5f)
            if(!enabled)return false
            n=nodes[n].parent
        }
        return true
    }
    private fun linear(value:Float)=if(value<=.04045f)value/12.92f else ((value+.055f)/1.055f).pow(2.4f)

    private class Placement(val position:Point3,val direction:Point3)
    private fun placement(node:Int,direct:Map<Int,LocalLampSample>,pose:List<LocalPose>):Placement? {
        var r=identityRotation
        var position=Point3(0f,0f,0f)
        var n=node
        while(n>=0){
            val p=direct[n]?.pose ?: pose[n]
            val q=p.rotation
            if(q.size!=4 || q.any {!it.isFinite()} || q.sumOf {(it*it).toDouble()}<1e-8)return null
            val s=p.scale;val v=p.position
            position=rotate(qnorm(q),position.mul(Point3(s[0],s[1],s[2])))+Point3(v[0],v[1],v[2])
            r=qnorm(qmul(q,r))
            n=nodes[n].parent
        }
        val dir=rotate(r,Point3(0f,0f,-1f)).unit()
        if(!position.length().isFinite() || !dir.length().isFinite() || dir.length()<.99f)return null
        return Placement(position,dir)
    }

    fun lights(t:Float,seconds:Float,plan:LocalLampPlan?):LocalDirectorLights? {
        if(lamps.isEmpty())return null
        val pose=optionalLampInfo {animation.sample(nodes,t)} ?: return null
        val direct=mutableMapOf<Int,LocalLampSample>()
        for((node,lane) in plan?.lanes.orEmpty())optionalLampInfo {lane.sample(seconds,pose[node])}?.let {direct[node]=it}
        // CharacterLight publishes its own negative forward, without changing
        // the source colour, intensity or fixture transform of TimelineLight.
        val character=env?.character?.takeIf {active(it,t,seconds,direct,plan)}?.let {placement(it,direct,pose)?.direction}
        var sun:LocalDirectorSun?=null
        var mainOn=false
        val points=mutableListOf<LocalPointLight>()
        for((node,data) in lamps){
            val override=direct[node]
            if(if(env!=null)node !in env.fixtures else override==null && node !in included)continue
            val main=node==env?.main
            val type=data["m_Type"] as? Int ?: continue
            if(type !in 0..2 || data["m_Lightmapping"]==2)continue
            // OnPlayed activates the selected environment sun, unless a
            // recorded m_Enabled channel explicitly switches it off.
            val enabled=if(main)1f else data["m_Enabled"].directorFlag()?.let {if(it)1f else 0f}
            if((sample(node,108,lampEnabled,t,enabled,override) ?: continue)<=.5f ||
                !active(node,t,seconds,direct,plan))continue
            val intensity=sample(node,108,lampIntensity,t,(data["m_Intensity"] as? Number)?.toFloat(),override) ?: continue
            if(intensity<0f || !main && (intensity==0f || type==1 && (mainOn || intensity<=(sun?.intensity ?: 0f))))continue
            val c=channels(node,108,lampRgb,t,data["m_Color"],override) ?: continue
            val rgb=Point3(linear(c[0]),linear(c[1]),linear(c[2]))*intensity
            val placement=placement(node,direct,pose) ?: continue
            val mask=(data["m_CullingMask"] as? Map<*,*>)?.get("m_Bits") as? Int
                ?: if(type==1 && "m_CullingMask" !in data)-1 else continue
            if(mask==0)continue
            if(type==1){
                sun=LocalDirectorSun(character ?: placement.direction,rgb,intensity,mask)
                mainOn=main
            }else{
                fun value(id:Int,key:String)=sample(node,108,id,t,(data[key] as? Number)?.toFloat(),override)
                val range=value(lampRange,"m_Range")?.takeIf {it>0f} ?: continue
                val spot=if(type==0){
                    val outer=value(lampOuter,"m_SpotAngle")?.takeIf {it>0f && it<180f} ?: continue
                    val inner=value(lampInner,"m_InnerSpotAngle")?.takeIf {it in 0f..outer} ?: continue
                    val cutoff=cos(outer*PI/360).toFloat()
                    val width=cos(inner*PI/360).toFloat()-cutoff
                    LocalDirectorSpot(placement.direction,cutoff,1f/width.coerceAtLeast(.001f))
                }else null
                points+=LocalPointLight(placement.position,rgb,range,mask,spot)
            }
        }
        return if(sun==null && points.isEmpty())null else LocalDirectorLights(sun,points)
    }
}

internal fun localDirectorLighting(nodes:List<RigNode>,animation:UnityAnimation,camera:Int,lens:Map<String,Any>,
                                   lamps:Map<Int,Map<String,Any>>,paths:Map<Int,Int>,
                                   rows:List<Map<String,Any>>,links:LocalLampLinks=LocalLampLinks()):LocalDirectorLighting {
    val seen=hashSetOf<Triple<Int,Int,Int>>()
    val bad=hashSetOf<Triple<Int,Int,Int>>()
    for(row in rows){
        val node=paths[row.i("path")] ?: continue
        val type=row.i("typeID")
        if(type!=1 && type!=20 && type!=108)continue
        val key=Triple(node,type,row.i("attribute"))
        if(!seen.add(key) || row["isPPtrCurve"].directorFlag()==true ||
            (type!=1 && row["isIntCurve"].directorFlag()==true && key.third!=lampEnabled))bad+=key
    }
    val included=paths.values.toHashSet()
    return LocalDirectorLighting(nodes,animation,camera,lens,lamps,bad,included,links)
}

internal fun RigPlayback.localDirectorLook(seconds:Float,style:StageStyle,background:Int):LocalDirectorLook? {
    if(!edits.exCamera || !edits.exEffects || !seconds.isFinite() || seconds<0f)return null
    val cut=animation.localDirector ?: return null
    if(seconds>=cut.duration)return null
    val entry=cut.cameraEntryAt(seconds) ?: return null
    val env=entry.value.look ?: return null
    val time=entry.key.local(seconds)
    val stage=style.background=="工作室" && (background ushr 24)==255 &&
        (background==style.backgroundColor(false) || background==style.backgroundColor(true))
    val rgb=if(stage)env.background(time) else null
    val plan=cut.lampPlans[entry.value]
    val lights=if(style.shading=="柔光")env.lights(time,seconds,plan) else null
    val depth=if(stage && style.shading!="线框" && !edits.skeleton)entry.value.depth?.frame(cut,seconds,time,plan) else null
    return if(rgb==null && lights==null && depth==null)null else LocalDirectorLook(this,rgb,lights,depth)
}
