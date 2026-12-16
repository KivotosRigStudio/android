package io.github.kivotos.studio

/**
 * CH0058's authored seat is upstream of the common Bip001 root. The generic
 * height-scaled world relocation already contains that chain; adding the seat
 * transform to its result counts part of the original vehicle travel twice.
 * Instead place the receiving Bip001 once at the original world anchor, then
 * let the existing pose and IK logic keep the receiving actor's proportions.
 */
internal class NativeVehicleRoot private constructor(
    private val sourceNodes:List<RigNode>,private val sourceBip:Int,
    private val targetNodes:List<RigNode>,private val targetBip:Int,private val duration:Float
) {
    private fun matrix(pose:LocalPose):FloatArray? {
        if(pose.position.size!=3 || pose.scale.size!=3 || pose.rotation.size!=4 ||
            pose.rotation.any {!it.isFinite()} || pose.rotation.all {it==0f})return null
        return localMatrix(pose).takeIf {it.all(Float::isFinite)}
    }

    private fun worldAnchor(poses:List<LocalPose>):FloatArray? {
        var at=sourceBip
        var count=0
        var point=FloatArray(3)
        while(at>=0){
            if(at !in sourceNodes.indices || count++>=96)return null
            val m=matrix(poses.getOrNull(at) ?: return null) ?: return null
            point=FloatArray(3){i->m[i]*point[0]+m[4+i]*point[1]+m[8+i]*point[2]+m[12+i]}
            at=sourceNodes[at].parent
        }
        return point.takeIf {it.all(Float::isFinite)}
    }

    // Invert each real affine ancestor in reverse composition order. This
    // preserves signed scale and shear from rotated non-uniform parents.
    private fun targetLocal(goal:FloatArray,target:List<LocalPose>):FloatArray? {
        var at=targetNodes[targetBip].parent
        val chain=ArrayList<Int>()
        while(at>=0){
            if(at !in targetNodes.indices || chain.size>=96)return null
            chain+=at
            at=targetNodes[at].parent
        }
        var point=goal
        for(index in chain.asReversed()){
            val m=matrix(target.getOrNull(index) ?: return null)?.map(Float::toDouble) ?: return null
            val dx=point[0]-m[12];val dy=point[1]-m[13];val dz=point[2]-m[14]
            val cx=m[5]*m[10]-m[6]*m[9];val cy=m[6]*m[8]-m[4]*m[10];val cz=m[4]*m[9]-m[5]*m[8]
            val ux=m[9]*m[2]-m[10]*m[1];val uy=m[10]*m[0]-m[8]*m[2];val uz=m[8]*m[1]-m[9]*m[0]
            val vx=m[1]*m[6]-m[2]*m[5];val vy=m[2]*m[4]-m[0]*m[6];val vz=m[0]*m[5]-m[1]*m[4]
            val det=m[0]*cx+m[1]*cy+m[2]*cz
            if(!det.isFinite() || kotlin.math.abs(det)<1e-12)return null
            point=floatArrayOf(((dx*cx+dy*cy+dz*cz)/det).toFloat(),
                ((dx*ux+dy*uy+dz*uz)/det).toFloat(),((dx*vx+dy*vy+dz*vz)/det).toFloat())
            if(!point.all(Float::isFinite))return null
        }
        return point
    }

    fun align(time:Float,source:List<LocalPose>,target:List<LocalPose>,offset:List<Float>):Boolean {
        if(!time.isFinite() || time<0f || time>=duration || offset.size!=3 || offset.any {!it.isFinite()})return false
        val anchor=worldAnchor(source) ?: return false
        val joint=target.getOrNull(targetBip) ?: return false
        val position=targetLocal(FloatArray(3){anchor[it]+offset[it]},target) ?: return false
        if(!position.all(Float::isFinite))return false
        joint.position=position
        return true
    }

    companion object {
        internal val seatChain=listOf("tank_move","body_sp","bone_body","head_sp","bone_head","character_root")

        fun bind(shot:String,duration:Float,actor:NativeActor,driver:NativeActor,pairs:List<Int?>,edits:RigEdits):NativeVehicleRoot? {
            if(!shot.equals("EX_CH0058_EX1_CutIn",true) || !driver.key.equals("ch0058",true))return null
            return bindSeat(duration,actor,driver,pairs,edits)
        }

        fun bindSeat(duration:Float,actor:NativeActor,driver:NativeActor,pairs:List<Int?>,edits:RigEdits):NativeVehicleRoot? {
            if(actor===driver || actor.key.equals(driver.key,true) || actor.origin.isBlank() || actor.origin!=driver.origin ||
                !duration.isFinite() || duration<=0f || edits.lockedRoot || edits.mirror ||
                (edits.mix[BoneGroup.TORSO]?.let {it!=BoneSource.B}==true))return null
            fun RigNode.key()=canonical(name)
            val source=driver.nodes
            fun sourceSharedRoot(i:Int):Int? {
                var parent=source[i].parent
                for(name in seatChain.asReversed()){
                    val node=source.getOrNull(parent) ?: return null
                    if(node.key()!=name)return null
                    parent=node.parent
                }
                return parent.takeIf {source.getOrNull(it)?.key()=="bone_root"}
            }
            val authored=source.indices.mapNotNull {i->if(source[i].key()=="bip001")
                sourceSharedRoot(i)?.let {owner->i to owner} else null}.singleOrNull() ?: return null
            val target=actor.nodes
            val destination=target.indices.filter {i->target[i].key()=="bip001" &&
                target.getOrNull(target[i].parent)?.key()=="bone_root"}.singleOrNull() ?: return null
            val dstSharedRoot=target[destination].parent
            if(pairs.getOrNull(destination)!=authored.first || pairs.getOrNull(dstSharedRoot)!=authored.second)return null
            var top=dstSharedRoot
            var depth=0
            while(target[top].parent>=0){
                if(depth++>=96 || target[top].parent !in 0 until top)return null
                top=target[top].parent
            }
            if(target.count {it.parent<0}!=1 ||
                listOf(top,dstSharedRoot,destination).any {target[it].name in edits.overrides})return null
            return NativeVehicleRoot(source,authored.first,target,destination,duration)
        }
    }
}
