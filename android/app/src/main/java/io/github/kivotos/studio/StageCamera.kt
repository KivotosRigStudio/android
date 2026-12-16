package io.github.kivotos.studio

import android.opengl.Matrix
import kotlin.math.*

internal class StagePose(private val seconds:Float,private val sample:(RigPlayback,Float)->List<LocalPose> = {p,t->p.pose(t)}) {
    private val locals=mutableMapOf<Pair<RigPlayback,Float>,List<LocalPose>>()
    fun local(member:StageMember):List<LocalPose> {
        val time=if(member.sync)seconds else 0f
        return locals.getOrPut(member.playback to time){
            if(member.driverGrip)member.playback.pose(time,true) else sample(member.playback,time)
        }
    }
    private val poses=mutableMapOf<Pair<RigPlayback,Float>,Array<FloatArray>>()
    fun world(member:StageMember):Array<FloatArray> {
        val p=member.playback
        val time=if(member.sync)seconds else 0f
        return poses.getOrPut(p to time) {
            val local=local(member)
            val output=Array(local.size){FloatArray(0)}
            for((i,n) in p.actor.nodes.withIndex()) {
                val m=localMatrix(local[i])
                output[i]=if(n.parent<0)m else matrixProduct(output[n.parent],m)
            }
            output
        }
    }
    fun model(member:StageMember):FloatArray=model(member,true)

    private fun model(member:StageMember,includePrimary:Boolean):FloatArray {
        val user=placementMatrix(member.place)
        val track=member.playback.animation as? LocalDirectorCopyTrack
        val time=if(member.sync)seconds else 0f
        val prefix=track?.placement(time,member.playback.actor) ?:
            (member.playback.animation as? LocalBackdropTrack)?.placement(time) ?:
            (member.playback.animation as? MountedNativeStageTrack)?.modelAt(time) ?:
            if(includePrimary)(member.playback.animation as? RecastCameraTrack)?.storyMount ?:
                member.playback.animation.localDirector?.primaryStagePlacement(member,time){local(member).first()}
            else null
        val local=if(prefix==null)user else matrixProduct(user,prefix)
        val anchor=member.anchor ?: return local
        val parent=matrixProduct(model(anchor.host),world(anchor.host)[anchor.node])
        val attached=matrixProduct(parent,local)
        anchor.pivot?.let {return matrixProduct(attached,it)}
        val node=anchor.source ?: return attached
        val inverse=FloatArray(16)
        return if(Matrix.invertM(inverse,0,world(member)[node],0))matrixProduct(attached,inverse) else attached
    }

    fun mountedView(member:StageMember,camera:FloatArray):FloatArray {
        if(member.anchor==null && member.place==Placement())return camera
        val inverse=FloatArray(16)
        // The cinematic mount is part of the shot, not an edit to the slot.
        check(Matrix.invertM(inverse,0,model(member,false),0)){"无法计算导演镜头的槽位变换"}
        return matrixProduct(camera,inverse)
    }
}

internal inline fun skinnedVertices(m:RigMesh,world:Array<FloatArray>,direction:Boolean=false,tangent:Boolean=false,morph:FloatArray?=null,vertex:(Float,Float,Float)->Unit) {
    val matrices=m.bones.mapIndexed {j,bone->matrixProduct(world[bone],m.inverseBind[j])}
    val values=if(tangent)m.tangents else if(direction)m.normals else m.positions
    val stride=if(tangent)4 else 3
    for(i in values.indices step stride) {
        var x=values[i];var y=values[i+1];var z=values[i+2]
        if(morph!=null){
            val offset=i/stride*3
            for(j in 0 until minOf(morph.size,m.morphs.size)){
                val weight=morph[j]
                if(weight==0f)continue
                val target=m.morphs[j]
                val delta=(if(tangent)target.tangent else if(direction)target.normal else target.position) ?: continue
                x+=delta[offset]*weight;y+=delta[offset+1]*weight;z+=delta[offset+2]*weight
            }
        }
        val start=i/stride*4
        var px=0f;var py=0f;var pz=0f
        for(j in 0 until (if(matrices.isEmpty())1 else 4)) {
            val w=if(matrices.isEmpty())1f else m.weights[start+j]
            if(w==0f)continue
            val mat=if(matrices.isEmpty())world[m.node] else matrices[m.indices[start+j]]
            px+=(mat[0]*x+mat[4]*y+mat[8]*z+(if(direction)0f else mat[12]))*w
            py+=(mat[1]*x+mat[5]*y+mat[9]*z+(if(direction)0f else mat[13]))*w
            pz+=(mat[2]*x+mat[6]*y+mat[10]*z+(if(direction)0f else mat[14]))*w
        }
        vertex(px,py,pz)
    }
}

internal fun stageView(preset:String)=when(preset) {
    "咖啡桌"->RigCamera(yaw=-53.13f,pitch=18.57f)
    "架子鼓"->RigCamera(yaw=73.30f,pitch=29.89f)
    "3/4"->RigCamera(yaw=33.02f,pitch=8.58f)
    "侧面"->RigCamera(yaw=90f,pitch=4.57f)
    "背面"->RigCamera(yaw=180f,pitch=5.14f)
    "俯视"->RigCamera(pitch=85f)
    "合照"->RigCamera(pitch=10.20f)
    "面部"->RigCamera(pitch=2.29f)
    else->RigCamera(pitch=5.14f)
}

// The tangent to the orbit stays perpendicular to the view even at either pole.
internal fun RigCamera.orbitUp():FloatArray {
    val y=yaw*PI/180;val p=pitch*PI/180
    return floatArrayOf((-sin(y)*sin(p)).toFloat(),cos(p).toFloat(),(-cos(y)*sin(p)).toFloat())
}

internal fun RigCamera.drag(dx:Float,dy:Float):RigCamera {
    val y=yaw*PI/180
    val up=orbitUp()
    return copy(panX=panX-dx*cos(y).toFloat()+dy*up[0],panY=panY+dy*up[1],
        panZ=panZ+dx*sin(y).toFloat()+dy*up[2])
}

internal fun fitStage(members:List<StageMember>,camera:RigCamera,aspect:Float,start:Float,end:Float,face:Boolean=false,frameHeight:Float=1f):RigCamera {
    if(members.isEmpty())return camera
    val direction=FloatArray(16)
    val yaw=camera.yaw*PI/180
    val pitch=camera.pitch*PI/180
    val up=camera.orbitUp()
    Matrix.setLookAtM(direction,0,(sin(yaw)*cos(pitch)).toFloat(),sin(pitch).toFloat(),(cos(yaw)*cos(pitch)).toFloat(),0f,0f,0f,up[0],up[1],up[2])
    direction[14]=0f
    val low=FloatArray(3){Float.POSITIVE_INFINITY}
    val high=FloatArray(3){Float.NEGATIVE_INFINITY}
    fun add(x:Float,y:Float,z:Float) {
        for(axis in 0..2) {
            val value=when(axis){0-> -x;1->y;else->z}
            if(value<low[axis])low[axis]=value
            if(value>high[axis])high[axis]=value
        }
    }
    val motions=members.filter {it.sync}.map {it.playback.animation}.distinct()
    val samples=framingSamples(start,end,face,motions.filterIsInstance<RecastTrack>()).toMutableList()
    if(!face && start<end)for(lane in motions.filterIsInstance<CafeTrack>()){
        lane.framingSample(start,end,samples)?.let {samples+=it}
    }
    for(sample in samples) {
        val pose=StagePose(sample)
        for(member in members) {
            if(!member.visibleInPerformance(sample))continue
            val p=member.playback
            val world=pose.world(member)
            val matrix=pose.model(member)
            val local=pose.local(member)
            val detached=member.detachedCafeWeapons?.invoke(world,local,sample).orEmpty()
            val props=if(face)p.actor.propGroups.values.flatten().toSet() else emptySet()
            for((i,m) in p.actor.meshes.withIndex()) {
                if(i in props || i in member.exclude || (member.only!=null && i !in member.only) || i in detached)continue
                val node=p.actor.nodes[m.node]
                val poseNode=local[m.node]
                if(!(poseNode.visible ?: (node.visible && node.rendererEnabled)) || node.name in p.edits.hidden)continue
                skinnedVertices(m,world,morph=poseNode.morphWeights ?: p.actor.nodes[m.node].morphWeights){x,y,z->
                    add(matrix[0]*x+matrix[4]*y+matrix[8]*z+matrix[12],
                        matrix[1]*x+matrix[5]*y+matrix[9]*z+matrix[13],
                        matrix[2]*x+matrix[6]*y+matrix[10]*z+matrix[14])
                }
            }
        }
    }
    if(!low[0].isFinite())return camera
    val center=FloatArray(3){(low[it]+high[it])*0.5f}
    val radius=FloatArray(3){(high[it]-low[it])*.5f}
    if(face){
        center[1]=low[1]+(high[1]-low[1])*.72f
        radius[0]*=.6f;radius[1]*=.49f;radius[2]*=.6f
    }
    // The safe crop occupies only part of the 30° lens. Fit the nearest corners as well as the center plane.
    val slope=tan(PI.toFloat()/12f)*frameHeight
    val margin=if(face)1f else 1.22f
    var half=.15f*slope
    for(corner in 0..7){
        val x=if(corner and 1==0)-radius[0] else radius[0]
        val y=if(corner and 2==0)-radius[1] else radius[1]
        val z=if(corner and 4==0)-radius[2] else radius[2]
        fun along(axis:Int)=direction[axis]*x+direction[axis+4]*y+direction[axis+8]*z
        half=max(half,along(2)*slope+margin*max(abs(along(0))/aspect,abs(along(1))))
    }
    return camera.copy(zoom=0.66f/(half*minOf(1f,aspect)),panX=center[0],panY=center[1]-0.5f,panZ=center[2])
}

internal fun editorViewProjection(c:RigCamera,width:Int,height:Int,crop:ExportCrop?=null):FloatArray {
    val projection = FloatArray(16)
    val sourceWidth=crop?.viewWidth ?: width
    val sourceHeight=crop?.viewHeight ?: height
    val aspect = sourceWidth.toFloat()/sourceHeight
    val half = 0.66f / (c.zoom * minOf(1f,aspect))
    val halfWidth=half*aspect*((crop?.width ?: sourceWidth.toDouble())/sourceWidth).toFloat()
    val halfHeight=half*((crop?.height ?: sourceHeight.toDouble())/sourceHeight).toFloat()
    // Match the web studio's 30° vertical lens and keep the same frame at the orbit target.
    val distance=half/tan(PI.toFloat()/12f)
    val near=.01f
    val x=halfWidth*near/distance
    val y=halfHeight*near/distance
    Matrix.frustumM(projection,0,-x,x,-y,y,near,maxOf(100f,2f*distance))
    val view = FloatArray(16)
    val yaw = c.yaw*PI/180
    val pitch = c.pitch*PI/180
    val cx = c.panX
    val cz = c.panZ
    val cy = 0.5f+c.panY
    val up=c.orbitUp()
    Matrix.setLookAtM(view,0,cx+(sin(yaw)*cos(pitch)*distance).toFloat(),cy+(sin(pitch)*distance).toFloat(),
        cz+(cos(yaw)*cos(pitch)*distance).toFloat(),cx,cy,cz,up[0],up[1],up[2])
    Matrix.scaleM(view,0,-1f,1f,1f)
    return matrixProduct(projection,view)
}
