package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal class FxLighting(private val data:JSONObject,defaults:JSONObject,private val mouth:JSONArray?=null) {
    val post=ExPostTracks(data.optJSONArray("post"))
    private val fps=data.getDouble("fps").toFloat()
    private val ambient=buildMap<String,FloatArray>{
        val sh=defaults.getJSONArray("coefficients")
        fun v(c:Int,b:Int)=sh.getDouble(c*9+b).toFloat()
        for(c in 0..2){
            val channel="rgb"[c]
            put("unity_SHA$channel",floatArrayOf(-v(c,3),v(c,1),v(c,2),v(c,0)-v(c,6)))
            put("unity_SHB$channel",floatArrayOf(-v(c,4),v(c,5),3*v(c,6),-v(c,7)))
        }
        put("unity_SHC",floatArrayOf(v(0,8),v(1,8),v(2,8),1f))
        put("unity_LightData",floatArrayOf(0f,0f,1f,0f))
        put("unity_LightIndices",floatArrayOf(0f,1f,2f,3f,4f,5f,6f,7f))
    }
    private fun sample(keys:JSONArray,frame:Float):FloatArray{
        var lo=0;var hi=keys.length()
        while(lo<hi){
            val m=(lo+hi) ushr 1
            if(keys.getJSONArray(m).getDouble(0)<=frame)lo=m+1 else hi=m
        }
        val a=keys.getJSONArray((lo-1).coerceIn(0,keys.length()-1))
        val b=keys.getJSONArray(lo.coerceAtMost(keys.length()-1))
        val dt=b.getDouble(0)-a.getDouble(0)
        val mix=if(dt>0)((frame-a.getDouble(0))/dt).coerceIn(0.0,1.0) else 0.0
        return FloatArray(a.length()-1){i->((1-mix)*a.getDouble(i+1)+mix*b.getDouble(i+1)).toFloat()}
    }
    fun actorUniforms(material:String,renderer:String,seconds:Float,defaults:JSONObject):Map<String,FloatArray>{
        val tracks=data.optJSONArray("actorMaterials") ?: return emptyMap()
        val frame=seconds*fps
        return buildMap {
            for(i in 0 until tracks.length()){
                val track=tracks.getJSONObject(i)
                val target=track.getString("target")
                if(target!=material && (track.optBoolean("exact") || target.substringAfterLast('_')!=material.substringAfterLast('_')))continue
                if(track.has("renderer") && track.getString("renderer").substringAfterLast('/')!=renderer)continue
                val active=track.getJSONArray("active")
                if((0 until active.length()).none {k->val span=active.getJSONArray(k);frame>=span.getDouble(0)-1e-5 && frame<span.getDouble(1)-1e-5})continue
                val name=track.getString("property")
                val value=sample(track.getJSONArray("keys"),frame)
                if(track.has("channel")){
                    val vector=defaults.optJSONArray(name) ?: continue
                    val out=get(name) ?: FloatArray(4){vector.optDouble(it,0.0).toFloat()}
                    out[track.getInt("channel")]=value[0];put(name,out)
                }else put(name,value)
            }
        }
    }
    fun mouthTile(seconds:Float):Int?{
        val events=mouth ?: return null
        val event=(events.length()-1 downTo 0).firstOrNull {events.getJSONArray(it).getDouble(0)<=seconds+1e-6} ?: return null
        val row=events.getJSONArray(event)
        return if(row.isNull(1))null else row.getInt(1)
    }
    fun background(seconds:Float)=data.optJSONArray("background")?.takeIf {it.length()>0}?.let {sample(it,seconds*fps)}
    private fun linear(v:Float)=if(v<=.04045f)v/12.92f else ((v+.055f)/1.055f).pow(2.4f)
    fun uniforms(seconds:Float):Map<String,FloatArray> {
        val uniforms=ambient.toMutableMap()
        val tracks=data.getJSONArray("lights")
        val lights=List(tracks.length()){i->
            val track=tracks.getJSONObject(i)
            track to sample(track.getJSONArray("keys"),seconds*track.optDouble("fps",fps.toDouble()).toFloat())
        }
        val main=lights.firstOrNull {it.first.optBoolean("main") && it.second[9]>0f}
            ?: lights.filter {it.first.optInt("type")==1}.maxByOrNull {it.second[9]}
        val v=main?.second
        val rgb=if(v==null)floatArrayOf(1f,1f,1f) else FloatArray(3){linear(v[6+it])*v[9]}
        val max=rgb.max().coerceAtLeast(0.0001f);val min=rgb.min()
        val sat=(.88f*(max-min)/max).coerceIn(0f,1f)
        uniforms["_MxCharLightTone"]=FloatArray(3){.25f+.75f*rgb[it]/max}
        uniforms["_MxCharShadowTone"]=FloatArray(3){1-sat+.5f*sat*rgb[it]/max}
        uniforms["_MxCharLightData"]=floatArrayOf(.15f+.85f*max,.5f*(max+min),0f,0f)
        uniforms["_MainLightColor"]=rgb+1f
        val dir=if(v==null)floatArrayOf(0f,1f,0f) else floatArrayOf(v[3],-v[4],-v[5])
        uniforms["_MainLightPosition"]=dir+0f
        uniforms["_MxCharLightDir"]=dir
        val extra=lights.filter {it!==main && it.second[9]>0}.take(4)
        uniforms["_AdditionalLightsCount"]=floatArrayOf(extra.size.toFloat(),0f,0f,0f)
        uniforms["unity_LightData"]=floatArrayOf(0f,extra.size.toFloat(),1f,0f)
        if(extra.isNotEmpty()){
            val positions=FloatArray(32);val colors=FloatArray(32);val atten=FloatArray(32);val spot=FloatArray(32)
            for((i,light) in extra.withIndex()){
                val l=light.second;val k=i*4
                positions[k]= -l[0];positions[k+1]=l[1];positions[k+2]=l[2];positions[k+3]=1f
                if(light.first.getInt("type")==1){positions[k]=l[3];positions[k+1]= -l[4];positions[k+2]= -l[5];positions[k+3]=0f}
                for(c in 0..2)colors[k+c]=linear(l[6+c])*l[9]
                colors[k+3]=1f
                atten[k]=1f/maxOf(.0001f,l[10]*l[10]);atten[k+1]=1f/.36f;atten[k+3]=1f
                if(light.first.getInt("type")==0){
                    val outer=cos(l[11]*PI/360).toFloat();val inner=cos(l[12]*PI/360).toFloat()
                    val slope=1f/maxOf(.001f,inner-outer);atten[k+2]=slope;atten[k+3]= -outer*slope
                }
                spot[k]=l[3];spot[k+1]= -l[4];spot[k+2]= -l[5]
            }
            uniforms["_AdditionalLightsPosition"]=positions;uniforms["_AdditionalLightsColor"]=colors
            uniforms["_AdditionalLightsAttenuation"]=atten;uniforms["_AdditionalLightsSpotDir"]=spot
        }
        return uniforms
    }
}
