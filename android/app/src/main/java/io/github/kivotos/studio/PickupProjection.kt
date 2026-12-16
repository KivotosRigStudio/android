package io.github.kivotos.studio

import android.opengl.Matrix
import kotlin.math.abs

private fun Point3.finite()=x.isFinite() && y.isFinite() && z.isFinite()

internal class PickupRay(val near:Point3,val direction:Point3,val length:Float) {
    // Two-sided Möller–Trumbore. No temporary objects per triangle on a UI-thread press.
    fun nearest(vertices:FloatArray,indices:IntArray,previous:Float=Float.POSITIVE_INFINITY):Float {
        var best=previous
        val count=vertices.size/3
        var i=0
        while(i+2<indices.size){
            val a=indices[i++];val b=indices[i++];val c=indices[i++]
            if(a !in 0 until count || b !in 0 until count || c !in 0 until count)continue
            val ax=vertices[3*a];val ay=vertices[3*a+1];val az=vertices[3*a+2]
            val bx=vertices[3*b]-ax;val by=vertices[3*b+1]-ay;val bz=vertices[3*b+2]-az
            val cx=vertices[3*c]-ax;val cy=vertices[3*c+1]-ay;val cz=vertices[3*c+2]-az
            val px=direction.y*cz-direction.z*cy
            val py=direction.z*cx-direction.x*cz
            val pz=direction.x*cy-direction.y*cx
            val det=bx*px+by*py+bz*pz
            if(abs(det)<1e-10f)continue
            val tx=near.x-ax;val ty=near.y-ay;val tz=near.z-az
            val u=(tx*px+ty*py+tz*pz)/det
            if(u<0f || u>1f)continue
            val qx=ty*bz-tz*by;val qy=tz*bx-tx*bz;val qz=tx*by-ty*bx
            val v=(direction.x*qx+direction.y*qy+direction.z*qz)/det
            if(v<0f || u+v>1f)continue
            val t=(cx*qx+cy*qy+cz*qz)/det
            if(t>=0f && t<=length && t<best)best=t
        }
        return best
    }
}

/** Work in the same mirrored world space as editorViewProjection, even in side/top views. */
internal class PickupProjection(private val inverse:FloatArray,private val width:Int,private val height:Int) {
    fun ray(x:Float,y:Float):PickupRay? {
        if(width<=0 || height<=0 || !x.isFinite() || !y.isFinite())return null
        val u=x*2f/width-1f
        val v=1f-y*2f/height
        fun unproject(z:Float):Point3? {
            fun component(i:Int)=inverse[i]*u+inverse[i+4]*v+inverse[i+8]*z+inverse[i+12]
            val w=component(3)
            if(abs(w)<1e-8f || !w.isFinite())return null
            return Point3(component(0)/w,component(1)/w,component(2)/w).takeIf {it.finite()}
        }
        val near=unproject(-1f) ?: return null
        val far=unproject(1f) ?: return null
        val delta=far-near
        val length=delta.length()
        if(!length.isFinite() || length<1e-6f)return null
        return PickupRay(near,delta*(1f/length),length)
    }

    fun plane(from:Point3,origin:Placement):PickupPlane? {
        val forward=ray(width*.5f,height*.5f)?.direction ?: return null
        val normal=if(abs(forward.y)<.98f)forward.copy(y=0f).unit() else forward
        return PickupPlane(this,normal,from,origin)
    }
}

internal class PickupPlane(private val projection:PickupProjection,private val normal:Point3,
                           private val from:Point3,private val origin:Placement) {
    fun at(x:Float,y:Float):Point3? {
        val ray=projection.ray(x,y) ?: return null
        val denominator=ray.direction.dot(normal)
        if(abs(denominator)<1e-6f)return null
        val distance=(from-ray.near).dot(normal)/denominator
        if(distance<0f)return null
        val delta=ray.near+ray.direction*distance-from
        return Point3(origin.x+delta.x,origin.y+delta.y,origin.z+delta.z).takeIf {it.finite()}
    }
}

// Hit the current deformed surface, never a loose bounding box or the student's halo.
internal fun pickupSurface(ray:PickupRay,member:StageMember,local:List<LocalPose>,
                           world:Array<FloatArray>,model:FloatArray):Point3? {
    val actor=member.playback.actor
    val halos=equipmentMeshes(actor,"halo")
    var best=Float.POSITIVE_INFINITY
    for((i,m) in actor.meshes.withIndex()){
        if(i in member.exclude || (member.only!=null && i !in member.only) || i in halos)continue
        val node=actor.nodes[m.node]
        val pose=local[m.node]
        val visible=pose.visible ?: (node.visible && node.rendererEnabled)
        if(!visible || node.name in member.playback.edits.hidden || node.name.contains("halo",true) ||
            node.name.contains("outline",true) || m.group.contains("outline",true))continue
        val vertices=FloatArray(m.positions.size)
        var at=0
        skinnedVertices(m,world,morph=pose.morphWeights ?: node.morphWeights){x,y,z->
            vertices[at++]=model[0]*x+model[4]*y+model[8]*z+model[12]
            vertices[at++]=model[1]*x+model[5]*y+model[9]*z+model[13]
            vertices[at++]=model[2]*x+model[6]*y+model[10]*z+model[14]
        }
        for(part in m.parts)best=ray.nearest(vertices,part.indices,best)
    }
    return if(best.isFinite())ray.near+ray.direction*best else null
}

internal fun pickupPlane(member:StageMember,camera:RigCamera,time:Float,width:Int,height:Int,
                         x:Float,y:Float):PickupPlane? {
    if(width<=0 || height<=0 || member.anchor!=null || member.only!=null)return null
    val inverse=FloatArray(16)
    if(!Matrix.invertM(inverse,0,editorViewProjection(camera,width,height),0))return null
    val projection=PickupProjection(inverse,width,height)
    val ray=projection.ray(x,y) ?: return null
    val pose=StagePose(time)
    val hit=pickupSurface(ray,member,pose.local(member),pose.world(member),pose.model(member)) ?: return null
    return projection.plane(hit,member.place)
}
