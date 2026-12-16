package io.github.kivotos.studio

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Each active span is one distinct instance of the donor in the original Timeline. */
internal class ExPerformers(pack:JSONObject,bytes:ByteArray,driver:NativeActor,private val base:SampledAnimation){
    private val values=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private val fps=pack.getDouble("fps").toFloat()
    private val frames=pack.getInt("frames")
    private val role=pack.optString("role")
    private data class Lane(val node:Int,val channel:String,val offset:Int,val count:Int)
    private data class Span(val first:Int,val end:Int,val motion:SampledAnimation)
    private val spans=with(pack.getJSONArray("actors")){
        val names=driver.nodes.indices.associateBy {canonical(driver.nodes[it].name)}
        List(length()){i->
            val actor=getJSONObject(i)
            val first=actor.getInt("first");val end=actor.getInt("end")
            val tracks=actor.getJSONArray("tracks")
            val lanes=(0 until tracks.length()).mapNotNull {j->
                val row=tracks.getJSONArray(j)
                val path=row.getString(0)
                val node=names[canonical(path.substringBeforeLast('.'))] ?: return@mapNotNull null
                if(node !in base.animatedNodes && canonical(driver.nodes[node].name)!="bone_root")return@mapNotNull null
                val lane=Lane(node,path.substringAfterLast('.'),row.getInt(1),row.getInt(2))
                require(lane.count==1 || lane.count==end-first)
                require(lane.offset>=0 && lane.offset+lane.count*(if(lane.channel=="quaternion")4 else 3)<=values.limit())
                lane
            }
            Span(first,end,object:SampledAnimation by base{
                override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose>{
                    val poses=base.sample(nodes,seconds)
                    for(lane in lanes){
                        val rotation=lane.channel=="quaternion"
                        val width=if(rotation)4 else 3
                        val t=(seconds*fps-first).coerceIn(0f,(lane.count-1).toFloat())
                        val frame=t.toInt();val u=t-frame
                        val a=lane.offset+frame*width
                        val b=lane.offset+minOf(frame+1,lane.count-1)*width
                        val dot=if(rotation)(0 until 4).sumOf { (values[a+it]*values[b+it]).toDouble() }.coerceIn(-1.0,1.0) else 1.0
                        val angle=acos(abs(dot))
                        val v=FloatArray(width){k->
                            val l=values[a+k];val r=values[b+k]*(if(dot<0)-1 else 1)
                            if(rotation && angle>1e-5)((l*sin((1-u)*angle)+r*sin(u*angle))/sin(angle)).toFloat() else l+(r-l)*u
                        }
                        val pose=poses[lane.node]
                        when(lane.channel){
                            "position"->{v[0]= -v[0];pose.position=v}
                            "quaternion"->{v[1]= -v[1];v[2]= -v[2];pose.rotation=qnorm(v)}
                            "scale"->pose.scale=v
                        }
                    }
                    return poses
                }
            })
        }
    }
    fun active(seconds:Float):List<SampledAnimation>{
        val frame=floor(seconds*fps+1e-6).toInt().coerceIn(0,frames-1)
        val active=spans.filter {frame in it.first until it.end}.map {it.motion}
        return if(role=="copy" || (role.isNotEmpty() && active.isEmpty()))listOf(base)+active else active
    }
}
