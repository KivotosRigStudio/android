package io.github.kivotos.studio

import kotlin.math.*

/** Local timelines use the same emission schedule for preview, seek and export. */
internal sealed interface LocalParticleAnchor {
    data object Scene:LocalParticleAnchor
    data class Actor(val node:Int):LocalParticleAnchor
    data class Camera(val objectKey:Pair<String,Long>):LocalParticleAnchor
}

internal class LocalParticleSpace(val vp:FloatArray,val mount:FloatArray)
internal class LocalParticleImage(val age:Float,val count:Int,val sizeX:Float,val sizeY:Float,
                                 val rotation:Float,val rgba:FloatArray,val tile:FloatArray,
                                 val flight:ParticleFlight?,val elapsed:Float,val birth:Float)

private fun Any?.particleValue():Float=(this as Number).toFloat().also {require(it.isFinite())}
private fun Map<String,Any>.constant(name:String):Float {
    val raw=getValue(name)
    if(raw is Number)return raw.particleValue()
    val m=raw.fields()
    require(m.i("minMaxState")==0)
    return m["scalar"].particleValue()
}
private fun Map<String,Any>.enabled(name:String)=this[name]?.fields()?.get("enabled").directorFlag()==true
private class Scalar(private val coefficient:Float,private val curve:LocalDirectorCurve?) {
    fun sample(age:Float)=coefficient*(curve?.sample(age) ?: 1f)
    companion object {
        val unit=Scalar(1f,null)
        val zero=Scalar(0f,null)
        fun parse(raw:Any?):Scalar {
            val data=raw.fields()
            val mode=data.i("minMaxState")
            require(mode==0 || mode==1)
            val curve=if(mode==1)requireNotNull(LocalDirectorCurve.read(data["maxCurve"])) else null
            return Scalar(data["scalar"].particleValue(),curve)
        }
    }
}

private class ColorRamp(private val times:FloatArray,private val values:List<FloatArray>,private val step:Boolean) {
    fun value(age:Float,channel:Int):Float {
        var i=0
        while(i<times.lastIndex && times[i+1]<=age)i++
        if(step || age<=times[i] || i==times.lastIndex)return values[i][channel]
        val t=(age-times[i])/(times[i+1]-times[i])
        return values[i][channel]*(1-t)+values[i+1][channel]*t
    }
    companion object {
        fun read(data:Map<String,Any>,alpha:Boolean):ColorRamp {
            val n=data.i(if(alpha)"m_NumAlphaKeys" else "m_NumColorKeys")
            require(n in 1..8)
            val times=FloatArray(n){data.i((if(alpha)"atime" else "ctime")+it)/65535f}
            require(times.all {it in 0f..1f} && (1 until n).all {times[it]>times[it-1]})
            val values=List(n){data.vector("key"+it,"rgba")}
            require(values.all {v->v.all {it.isFinite() && it>=0f}})
            val mode=(data["m_Mode"] as? Number)?.toInt() ?: 0
            require(mode==0 || mode==1)
            return ColorRamp(times,values,mode==1)
        }
    }
}

private class ParticleSheet(val x:Int,val y:Int,val start:Float,val frame:Scalar,val cycles:Float) {
    fun tile(age:Float):FloatArray {
        val raw=(start+frame.sample(age)*cycles)*x*y
        require(raw.isFinite())
        val index=Math.floorMod(floor(raw).toInt(),x*y)
        return floatArrayOf(1f/x,1f/y,(index%x).toFloat()/x,(y-1-index/x).toFloat()/y)
    }
    companion object {
        fun read(ps:Map<String,Any>):ParticleSheet {
            if(!ps.enabled("UVModule"))return ParticleSheet(1,1,0f,Scalar.zero,1f)
            val sheet=ps["UVModule"].fields()
            require(sheet.i("mode")==0 && sheet.i("timeMode")==0 && sheet.i("animationType")==0)
            require(sheet.f("flipU")==0f && sheet.f("flipV")==0f)
            val x=sheet.i("tilesX");val y=sheet.i("tilesY")
            require(x in 1..256 && y in 1..256)
            val cycles=(sheet["cycles"] ?: sheet["cycleCount"] ?: 1f).particleValue()
            require(cycles>0f)
            return ParticleSheet(x,y,sheet.constant("startFrame"),Scalar.parse(sheet["frameOverTime"]),cycles)
        }
    }
}

internal class ParticleFlight(
    private val x:Float,private val y:Float,private val velocity:FloatArray,
    private val gravity:Float,private val limit:Float,private val dampen:Float,val stretch:Float
) {
    // Integrate from birth on every seek. The result is independent of playback speed and frame order.
    fun advance(world:FloatArray,center:FloatArray,elapsed:Float):FloatArray {
        val v=FloatArray(3){i->
            center[i]+=world[i]*x+world[i+4]*y
            world[i]*velocity[0]+world[i+4]*velocity[1]+world[i+8]*velocity[2]
        }
        var remaining=elapsed
        while(remaining>0f){
            val dt=min(remaining,1f/60f)
            v[1]-=gravity*dt
            val speed=sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2])
            if(speed>limit){
                val scale=(limit+(speed-limit)*(1f-dampen).pow(dt*60f))/speed
                for(i in 0..2)v[i]*=scale
            }
            for(i in 0..2)center[i]+=v[i]*dt
            remaining-=dt
        }
        return v
    }
}

private class Burst(val time:Float,val count:Int,val life:Float,val width:Float,val height:Float,
                    val rotation:Float,val initial:FloatArray,val flight:ParticleFlight?)
internal class LocalParticleEmitter private constructor(
    val control:DirectorClip,val anchor:LocalParticleAnchor,val layer:Int,val material:LocalParticleMaterial,
    val transform:FloatArray,val localScale:FloatArray,val scaleMode:Int,val alignLocal:Boolean,
    val pivot:FloatArray,val order:Double,private val speed:Float,private val delay:Float,
    private val duration:Float,private val life:Float,private val loop:Boolean,private val bursts:List<Burst>,
    private val sizeX:Scalar,private val sizeY:Scalar,private val spin:Float,
    private val rgb:ColorRamp?,private val alpha:ColorRamp?,private val sheet:ParticleSheet
) {
    fun images(seconds:Float,emit:(LocalParticleImage)->Unit) {
        if(!seconds.isFinite() || !control.activeAt(seconds))return
        val t=control.local(seconds)*speed-delay
        if(!t.isFinite() || t<0f)return
        val until=if(loop)floor(t/duration).toInt() else 0
        val first=if(loop)max(0,until-ceil(life/duration).toInt()) else 0
        if(until-first>64)return
        for(cycle in first..until)for(b in bursts){
            val at=cycle*duration+b.time
            val elapsed=t-at
            if(elapsed<0f || elapsed>=b.life)continue
            val age=elapsed/b.life
            val x=b.width*sizeX.sample(age);val y=b.height*sizeY.sample(age)
            if(!x.isFinite() || !y.isFinite() || x<=0f || y<=0f)continue
            val color=FloatArray(4){i->b.initial[i]*((if(i==3)alpha else rgb)?.value(age,i) ?: 1f)}
            if(color.any {!it.isFinite() || it<0f} || color[3]<=0f)continue
            val angle=-(b.rotation+spin*elapsed)
            if(!angle.isFinite())continue
            val birth=control.start+((at+delay)/speed-control.offset)/control.speed
            emit(LocalParticleImage(age,b.count,x,y,angle,color,sheet.tile(age),b.flight,elapsed,birth))
        }
    }

    companion object {
        private val flightModules=setOf("ShapeModule","ClampVelocityModule","CustomDataModule")
        private val supported=setOf("InitialModule","EmissionModule","UVModule","ColorModule","SizeModule","RotationModule")
        fun read(control:DirectorClip,anchor:LocalParticleAnchor,layer:Int,ps:Map<String,Any>,
                 renderer:UnityObject,r:Map<String,Any>,transform:FloatArray,localScale:FloatArray,
                 materials:LocalParticleMaterials,cafe:Boolean=false):LocalParticleEmitter? {
            if(r["m_Enabled"].directorFlag()!=true || !ps.enabled("EmissionModule"))return null
            if(r["m_RenderMode"]==5 || r["m_CastShadows"]==3)return null
            val slots=r["m_Materials"].rows()
            if(slots.isEmpty() || slots.all {it["m_FileID"]==0 && it["m_PathID"]==0L})return null
            require(control.length.isFinite() && control.length>0f && control.offset.isFinite() && control.offset>=0f &&
                control.speed.isFinite() && control.speed>0f)
            val shaped=cafe && ps.enabled("ShapeModule")
            val stretch=if(shaped && r.i("m_RenderMode")==1){
                require(r.f("m_VelocityScale")==0f && r.f("m_CameraVelocityScale")==0f)
                r.f("m_LengthScale")
            }else{require(r.i("m_RenderMode")==0);0f}
            require(r.i("m_RenderAlignment") in setOf(0,2))
            require((r["m_SortingLayerID"] as? Number)?.toInt()?.let {it==0}!=false)
            val prewarm=requireNotNull(ps["prewarm"].directorFlag())
            require(ps.keys.none {it.endsWith("Module") && it !in supported && !(shaped && it in flightModules) && ps.enabled(it)})
            val local=if("simulationSpace" in ps)ps.i("simulationSpace")==0 else ps["moveWithTransform"].directorFlag()==true
            if(shaped)require(!local) else if(anchor!=LocalParticleAnchor.Scene)require(local)
            val speed=ps["simulationSpeed"].particleValue()
            val delay=ps.constant("startDelay")
            val duration=ps["lengthInSec"].particleValue()
            val loop=requireNotNull(ps["looping"].directorFlag())
            require(speed>0f && delay>=0f && duration>0f)
            // A local looping system has already simulated one cycle on its first frame.
            if(prewarm)require(loop && local && delay==0f)
            val ini=ps["InitialModule"].fields()
            val random=if(shaped)kotlin.random.Random(ps.i("randomSeed")) else null
            fun Map<String,Any>.initialValue(key:String):Float {
                if(random==null || this[key] is Number)return constant(key)
                val v=getValue(key).fields()
                if(v.i("minMaxState")==0)return constant(key)
                require(v.i("minMaxState")==3)
                val low=v["minScalar"].particleValue()
                return low+random.nextFloat()*(v["scalar"].particleValue()-low)
            }
            val gravity=ini.constant("gravityModifier")*9.81f
            if(shaped)require(!loop) else require(ini.constant("startSpeed")==0f && gravity==0f)
            require(ini["rotation3D"].directorFlag()==false && ini["randomizeRotationDirection"].directorFlag()==false)
            val shape=if(shaped)ps["ShapeModule"].fields() else null
            val clamp=if(ps.enabled("ClampVelocityModule"))ps["ClampVelocityModule"].fields() else null
            if(clamp!=null)require(clamp["separateAxis"].directorFlag()==false && clamp.constant("drag")==0f)
            if(shape!=null){
                require(shape.i("type") in setOf(4,12) && shape["radius"].fields().i("mode")==0)
                require(shape.vector("m_Position","xyz").all {it==0f} && shape.vector("m_Rotation","xyz").all {it==0f})
                require(shape.f("randomDirectionAmount")==0f && shape.f("sphericalDirectionAmount")==0f &&
                    shape.f("randomPositionAmount")==0f)
            }
            fun flight():ParticleFlight? {
                if(shape==null || random==null)return null
                val phi=2f*PI.toFloat()*random.nextFloat()
                val inner=1f-shape.f("radiusThickness")
                val radial=sqrt(inner*inner+random.nextFloat()*(1f-inner*inner))
                val distance=shape["radius"].fields().f("value")*radial
                val scale=shape.vector("m_Scale","xyz")
                val angle=if(shape.i("type")==12)PI.toFloat()/2 else shape.f("angle")*PI.toFloat()/180f*radial
                val v=ini.initialValue("startSpeed")
                val velocity=floatArrayOf(cos(phi)*sin(angle)*v,sin(phi)*sin(angle)*v,cos(angle)*v)
                return ParticleFlight(cos(phi)*distance*scale[0],sin(phi)*distance*scale[1],velocity,gravity,
                    clamp?.initialValue("magnitude") ?: Float.POSITIVE_INFINITY,clamp?.f("dampen") ?: 0f,stretch)
            }
            val color=ini["startColor"].fields()
            val initial=color.vector("maxColor","rgba")
            val minimum=if(shaped && color.i("minMaxState")==2)color.vector("minColor","rgba")
                else{require(color.i("minMaxState")==0);null}
            require(initial.all {it.isFinite() && it>=0f})
            var rgb:ColorRamp?=null
            var alpha:ColorRamp?=null
            if(ps.enabled("ColorModule")){
                val g=ps["ColorModule"].fields()["gradient"].fields()
                when(g.i("minMaxState")){
                    0->{
                        val tint=g.vector("maxColor","rgba")
                        for(i in initial.indices){
                            initial[i]*=tint[i]
                            if(minimum!=null)minimum[i]*=tint[i]
                        }
                    }
                    1->{
                        val data=g["maxGradient"].fields()
                        rgb=ColorRamp.read(data,false);alpha=ColorRamp.read(data,true)
                    }
                    else->error("随机颜色")
                }
            }
            val bursts=mutableListOf<Burst>()
            fun addBurst(time:Float,n:Int){
                if(n==0)return
                val samples=if(shaped)n else 1
                particleBudget(bursts.size+samples<=256)
                repeat(samples){
                    val tint=if(minimum==null)initial else {
                        val t=requireNotNull(random).nextFloat()
                        FloatArray(4){minimum[it]+t*(initial[it]-minimum[it])}
                    }
                    val width=ini.initialValue("startSize")
                    val height=if(ini["size3D"].directorFlag()==true)ini.initialValue("startSizeY") else width
                    val life=ini.initialValue("startLifetime")
                    require(life>0f && width>0f && height>0f)
                    bursts+=Burst(time,n/samples,life,width,height,ini.initialValue("startRotation"),tint,flight())
                }
            }
            val e=ps["EmissionModule"].fields()
            require(e.constant("rateOverDistance")==0f)
            val rate=e.constant("rateOverTime")
            require(rate>=0f)
            val count=floor(rate*duration).toInt()
            particleBudget(count in 0..128)
            if(rate>0f)for(i in 1..count)addBurst(i/rate,1)
            for(row in e["m_Bursts"].rows()){
                val curve=row["countCurve"]
                val range=if(shaped && curve !is Number && curve.fields().i("minMaxState")==3)curve.fields() else null
                val n=range?.f("scalar") ?: row.constant("countCurve")
                val low=range?.f("minScalar") ?: n
                val cycles=row.i("cycleCount")
                val time=row["time"].particleValue()
                val repeat=if(cycles==1)0f else row["repeatInterval"].particleValue()
                require(row.f("probability")==1f && time>=0f && n.toInt().toFloat()==n && n>=0f)
                require(cycles>0 && (cycles==1 || repeat>0f))
                particleBudget(n<=64f && low in 0f..64f && cycles<=64 && bursts.size+cycles<=128)
                for(i in 0 until cycles){
                    val birth=time+i*repeat
                    if(birth<duration)addBurst(birth,if(low==n)n.toInt()
                        else requireNotNull(random).nextInt(min(n,low).toInt(),max(n,low).toInt()+1))
                }
            }
            if(bursts.isEmpty())return null
            val life=bursts.maxOf {it.life}
            val overlap=if(loop)1+ceil(life/duration).toInt() else 1
            particleBudget(overlap in 1..64 && bursts.sumOf {it.count}*overlap<=256)
            val capacity=(ini["maxNumParticles"] as? Number)?.toInt()
            if(capacity!=null){
                val schedule=bursts.sortedBy {it.time}
                // Never draw extra particles when Unity would recycle a full system.
                for(b in schedule){
                    var active=0
                    for(k in 0 until overlap)for(other in schedule){
                        val age=b.time-other.time+k*duration
                        if(age>=0f && age<other.life)active+=other.count
                    }
                    require(active<=capacity)
                }
            }
            val scaleMode=ps.i("scalingMode")
            require(scaleMode in 0..2)
            require(transform.size==16 && transform.all {it.isFinite()} && localScale.all {it.isFinite() && it>0f})
            val pivot=r.vector("m_Pivot","xyz")
            require(pivot.all {it.isFinite()})
            var sizeX=Scalar.unit;var sizeY=Scalar.unit
            if(ps.enabled("SizeModule")){
                val s=ps["SizeModule"].fields()
                sizeX=Scalar.parse(s["curve"])
                sizeY=if(s["separateAxes"].directorFlag()==true)Scalar.parse(s["y"]) else sizeX
            }
            val spin=if(ps.enabled("RotationModule")){
                val rot=ps["RotationModule"].fields()
                require(rot["separateAxes"].directorFlag()!=true)
                rot.constant("curve")
            }else 0f
            val tiles=ParticleSheet.read(ps)
            val material=materials.read(renderer,r) ?: return null
            val order=(material.queue-3000)*1000000.0+r.i("m_SortingOrder")*10000.0-r["m_SortingFudge"].particleValue()
            return LocalParticleEmitter(control,anchor,layer,material,transform,localScale,scaleMode,
                r.i("m_RenderAlignment")==2,pivot,order,speed,if(prewarm)-duration else delay,duration,life,loop,bursts.sortedBy {it.time},
                sizeX,sizeY,spin,rgb,alpha,tiles)
        }
    }
}
