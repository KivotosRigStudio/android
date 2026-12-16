package io.github.kivotos.studio

import org.json.JSONObject
import kotlin.math.floor

internal val alternateExFaces=setOf(
    "CH0089_Face01_Outline",
    "CH0185_Face01_Outline",
    "CH0185_Face02_Outline",
    "CH0192_Body_Face01_Outline",
    "CH0198_Face01_Outline",
    "CH0238_Face02",
    "CH0280_Face01_Outline",
    "CH0280_Face02_Outline",
    "CH0286_Face01_Outline",
    "CH0288_Face01_Outline",
    "CH0288_Face02_Outline",
    "CH0291_Face_02",
    "CH0310_Face02_Mesh",
    "CH0326_Face02",
    "CH0336_Face02_Outline",
    "CH0348_Face02_Mesh",
    "CH0348_Face03_Mesh",
    "CH0355_02_Face02_Mesh",
    "Ibuki_Original_Face01_Outline",
    "Kaede_Original_Face01_Outline",
)

internal class ExVisibility(private val pack:JSONObject) {
    private val switches=with(pack.getJSONArray("tracks")){
        (0 until length()).map {getJSONArray(it)}.associate {track->
            (track.getInt(0) to track.getString(1)) to track.getJSONArray(2)
        }
    }
    private val shapes=pack.optJSONArray("morphs")?.let {list->
        (0 until list.length()).map {list.getJSONArray(it)}.groupBy {it.getInt(0)}
    }.orEmpty()

    fun matches(actor:NativeActor)=actor.origin=="网站日服/"+pack.optString("actor") &&
        actor.nodes.any {it.name==pack.getString("rig")}

    fun visible(actor:NativeActor,nodeIndex:Int,seconds:Float,shadow:Boolean):Boolean {
        val frame=floor(seconds.coerceAtLeast(0f)*60.0+1e-5).toInt()
        fun switched(i:Int,kind:String):Boolean? {
            val spans=switches[actor.nodes[i].sourceIndex to kind] ?: return null
            return (0 until spans.length()).any {k->
                val row=spans.getJSONArray(k)
                frame>=row.getInt(0) && frame<row.getInt(1)
            }
        }
        val node=actor.nodes[nodeIndex]
        var i=nodeIndex
        while(i>=0){
            val n=actor.nodes[i]
            val enabled=switched(i,"object") ?: (n.activeSelf && (n.name !in alternateExFaces || switched(i,"renderer")==true))
            if(!enabled)return false
            i=n.parent
        }
        if(shadow && switched(nodeIndex,"shadow")==false)return false
        return switched(nodeIndex,"renderer") ?: node.rendererEnabled
    }

    fun weights(node:RigNode,base:FloatArray?,seconds:Float):FloatArray? {
        val tracks=shapes[node.sourceIndex] ?: return base
        val result=base?.copyOf() ?: return null
        val frame=seconds.coerceAtLeast(0f)*60.0
        for(track in tracks){
            val index=node.shapeNames.indexOf(track.getString(1))
            if(index !in result.indices)continue
            val keys=track.getJSONArray(2)
            if(keys.length()==0)continue
            var lo=0;var hi=keys.length()
            while(lo<hi){val m=(lo+hi) ushr 1;if(keys.getJSONArray(m).getDouble(0)<=frame)lo=m+1 else hi=m}
            val a=keys.getJSONArray(maxOf(0,lo-1))
            val b=keys.getJSONArray(minOf(lo,keys.length()-1))
            val dt=b.getDouble(0)-a.getDouble(0)
            val t=if(dt>0)((frame-a.getDouble(0))/dt).coerceIn(0.0,1.0) else 0.0
            result[index]=(a.getDouble(1)+(b.getDouble(1)-a.getDouble(1))*t).toFloat()
        }
        return result
    }
}
