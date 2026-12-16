package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Numeric and toggle volume overrides used by the captured camera passes. */
internal class ExPostTracks(clips: JSONArray?) {
    private val tracks = (0 until (clips?.length() ?: 0)).map { clips!!.getJSONObject(it) }
        .filter { it.getString("kind") in setOf("dof","chromatic","vignette","distortion","color","bloom","panini","motion","split","ranges","mixer","curves","grain","mxBlur","mxGlitch","mxInverse","mxThreshold","mxChromatic","mxVignette") }
    private val strings=tracks.flatMap {c->val p=c.getJSONObject("params");p.keys().asSequence().mapNotNull {p.getJSONObject(it).opt("v") as? String}.toList()}.distinct()
    val curves=mutableMapOf<Int,FloatArray>()
    val grain=mutableMapOf<Int,File>()
    var offsets=FloatArray(0)
        private set
    val masks=mutableMapOf<Int,Pair<JSONObject,File>>()
    val shaders=mutableMapOf<String,String>()
    private var programs:JSONObject?=null
    fun shader(family:String,keywords:List<String>)=requireNotNull(programs).getJSONObject(family).getString(keywords.sorted().joinToString(" "))
    fun loadFiles(index:JSONObject,fetch:(String)->File){
        programs=index
        val families=mutableSetOf<String>()
        for(track in tracks){
            val params=track.getJSONObject("params")
            when(track.getString("kind")){
                "grain"->{
                    val i=params.optJSONObject("type")?.optInt("v",0) ?: 0
                    val name=grainNames.getOrNull(i) ?: continue
                    grain.getOrPut(i){fetch("grain/$name.png")}
                }
                "curves"->for(k in params.keys()){
                    val encoded=params.getJSONObject(k).opt("v") as? String ?: continue
                    val data=JSONObject(encoded)
                    val keys=data.getJSONArray("keys")
                    curves[strings.indexOf(encoded)]=FloatArray(128){x->if(keys.length()>0)curve(keys,x/128.0).toFloat() else data.getDouble("zero").toFloat()}
                }
                "mxBlur" -> families+=listOf("KawaseFrag","GaussianFragH","GaussianFragV","RadialFrag")
                "mxGlitch" -> families+="MXGlitch"
                "mxThreshold","mxInverse","mxVignette","mxChromatic"->families+="MXUberPost"
            }
            val mask=params.optJSONObject("maskTexture") ?: continue
            val sampler=mask.optJSONObject("sampler") ?: continue
            if(sampler.has("file"))masks[strings.indexOf(mask.optString("v"))]=sampler to fetch(sampler.getString("file"))
        }
        if(grain.isNotEmpty()){
            val buf=ByteBuffer.wrap(fetch("grain/frames.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            offsets=FloatArray(buf.remaining()).also {buf.get(it)}
        }
        for(family in families){
            val variants=index.getJSONObject(family)
            for(key in variants.keys()){
                val id=variants.getString(key)
                shaders.getOrPut(id){fetch("post/$id.frag").readText()}
            }
        }
    }

    private fun lastKey(keys: JSONArray, time: Double): Int {
        var low = 0
        var high = keys.length()
        while (low < high) {
            val mid = (low + high) ushr 1
            if (keys.getJSONArray(mid).getDouble(0) <= time) low = mid + 1 else high = mid
        }
        return (low - 1).coerceAtLeast(0)
    }

    private fun bezier(a: Double, b: Double, c: Double, d: Double, t: Double): Double {
        val s = 1 - t
        return s*s*s*a + 3*s*s*t*b + 3*s*t*t*c + t*t*t*d
    }

    private fun curve(keys: JSONArray, time: Double): Double {
        val i = lastKey(keys, time)
        val a = keys.getJSONArray(i)
        val b = keys.optJSONArray(i + 1) ?: return a.getDouble(1)
        if (time <= a.getDouble(0) || a.isNull(3) || b.isNull(2)) return a.getDouble(1)
        val length = b.getDouble(0) - a.getDouble(0)
        val fraction = (time - a.getDouble(0)) / length
        val weightedOut = a.optInt(4) and 2 != 0
        val weightedIn = b.optInt(4) and 1 != 0
        val w1 = if (weightedOut) a.getDouble(6) else 1.0/3
        val w2 = if (weightedIn) b.getDouble(5) else 1.0/3
        var t = fraction
        if (weightedIn || weightedOut) {
            var lo = 0.0
            var hi = 1.0
            repeat(18) {
                if (bezier(0.0,w1,1-w2,1.0,t) < fraction) lo = t else hi = t
                t = (lo + hi) * .5
            }
        }
        return bezier(a.getDouble(1),a.getDouble(1)+length*w1*a.getDouble(3),
            b.getDouble(1)-length*w2*b.getDouble(2),b.getDouble(1),t)
    }

    private fun scalar(param: JSONObject, progress: Double): Double {
        val keys = param.getJSONArray("keys")
        if (keys.length() == 0) return when (val value = param.get("v")) {
            is Boolean -> if (value) 1.0 else 0.0
            else -> (value as Number).toDouble()
        }
        val limits = param.optJSONArray("limits")
        return curve(keys,progress).coerceIn(limits?.optDouble(0,Double.NEGATIVE_INFINITY) ?: Double.NEGATIVE_INFINITY,
            limits?.optDouble(1,Double.POSITIVE_INFINITY) ?: Double.POSITIVE_INFINITY)
    }

    fun sample(time: Float): Map<String,Map<String,Float>> {
        val result = mutableMapOf<String,MutableMap<String,Float>>()
        for (clip in tracks) {
            val start = clip.getDouble("start")
            val length = clip.getDouble("duration")
            if (time < start || time >= start + length) continue
            val progress = ((time-start)*clip.getDouble("rate")+clip.getDouble("in"))/length
            val params = clip.getJSONObject("params")
            val weightParam = params.optJSONObject("weight")
            var weight = weightParam?.let { scalar(it,progress) } ?: clip.optDouble("weight",1.0)
            clip.optJSONArray("weightKeys")?.takeIf { it.length()>0 }?.let { keys ->
                val i = lastKey(keys,time.toDouble())
                val a = keys.getJSONArray(i)
                val b = keys.optJSONArray(i+1)
                weight = a.getDouble(1)
                if (b!=null) weight += (b.getDouble(1)-weight)*((time-a.getDouble(0))/(b.getDouble(0)-a.getDouble(0))).coerceIn(0.0,1.0)
            }
            weight = weight.coerceIn(0.0,1.0)
            if (weightParam?.getJSONArray("keys")?.length() ?: 0 == 0) {
                for (enter in listOf(true,false)) {
                    val fade = clip.optJSONObject(if(enter) "fadeIn" else "fadeOut") ?: continue
                    val age = if(enter) time-start else start+length-time
                    if (age>=fade.getDouble("duration")) continue
                    val f = (age/fade.getDouble("duration")).coerceIn(0.0,1.0)
                    val keys = fade.getJSONArray("keys")
                    weight *= if(keys.length()>0) curve(keys,if(enter) f else 1-f) else f
                }
            }
            if (weight<=0) continue
            val values = result.getOrPut(clip.getString("kind")) { mutableMapOf() }
            for (key in params.keys()) {
                val param = params.getJSONObject(key)
                if (key=="weight")continue
                if(param.opt("v") is String){values[key]=strings.indexOf(param.getString("v")).toFloat();continue}
                val vector=param.optJSONObject("v")
                if(vector!=null){
                    for(c in vector.keys()){
                        val n=vector.opt(c) as? Number ?: continue
                        val channel=param.optJSONObject("channels")?.optJSONObject(c)
                        val keys=channel?.optJSONArray("keys")
                        val points=channel?.optJSONArray("points")
                        val v=when{
                            keys!=null && keys.length()>0 -> curve(keys,progress)
                            points!=null && points.length()>0 -> {
                                val i=lastKey(points,progress);val a=points.getJSONArray(i);val b=points.optJSONArray(i+1)
                                val t=if(b==null || channel.optBoolean("fixed"))0.0 else ((progress-a.getDouble(0))/(b.getDouble(0)-a.getDouble(0))).coerceIn(0.0,1.0)
                                a.getDouble(1)+t*((b?.getDouble(1) ?: a.getDouble(1))-a.getDouble(1))
                            }
                            else -> n.toDouble()
                        }
                        val default=when{
                            key in setOf("shadows","midtones","highlights")->if(c in listOf("x","y","z"))1.0 else if(c in listOf("r","g","b"))0.5 else 0.0
                            key=="center"->0.5
                            key=="blend"->if(c=="y")1.0 else 0.0
                            c=="a" || key in setOf("colorA","colorFilter","tint")->1.0
                            else -> 0.0
                        }
                        val field=key+"."+c
                        val initial=values[field]?.toDouble() ?: default
                        values[field]=(initial+(v-initial)*weight).toFloat()
                    }
                    continue
                }
                if(param.opt("v").let {it !is Number && it !is Boolean})continue
                val value = scalar(param,progress)
                val kind=clip.getString("kind")
                val initial = values[key]?.toDouble() ?: when{
                    key=="clamp" && kind=="bloom"->65472.0
                    key=="clamp" && kind=="motion"->.05
                    key=="threshold" && kind=="mxGlitch"->0.0
                    else->defaults[key] ?: 0.0
                }
                val mixed = if(key in discrete || param.opt("v") is Boolean) value else initial+(value-initial)*weight
                values[key] = if(key=="bladeCount") mixed.toInt().toFloat() else mixed.toFloat()
            }
        }
        return result
    }

    private companion object {
        val grainNames=listOf("Thin01","Thin02","Medium01","Medium02","Medium03","Medium04","Medium05","Medium06","Large01","Large02")
        val discrete=setOf("mode","type","quality","blend","rounded","use","useJitter","useShakeAnimation","horizontalMode")
        val defaults = mapOf("aperture" to 5.6,"focusDistance" to 10.0,"focalLength" to 50.0,
            "gaussianStart" to 10.0,"gaussianEnd" to 30.0,"gaussianMaxRadius" to 1.0,
            "bladeCount" to 5.0,"bladeCurvature" to 1.0,"scale" to 1.0,"smoothness" to .2,
            "xMultiplier" to 1.0,"yMultiplier" to 1.0,"scatter" to .7,"threshold" to .9,"response" to .8,
            "shadowsEnd" to .3,"highlightsStart" to .55,"highlightsEnd" to 1.0,
            "redOutRedIn" to 100.0,"greenOutGreenIn" to 100.0,"blueOutBlueIn" to 100.0)
    }
}
