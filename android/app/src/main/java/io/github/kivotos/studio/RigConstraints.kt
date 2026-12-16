package io.github.kivotos.studio

import kotlin.math.*

internal data class Point3(val x:Float,val y:Float,val z:Float) {
    operator fun plus(b:Point3)=Point3(x+b.x,y+b.y,z+b.z)
    operator fun minus(b:Point3)=Point3(x-b.x,y-b.y,z-b.z)
    operator fun times(n:Float)=Point3(x*n,y*n,z*n)
    fun dot(b:Point3)=x*b.x+y*b.y+z*b.z
    fun cross(b:Point3)=Point3(y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x)
    fun length()=sqrt(dot(this))
    fun unit()=this*(1f/length().coerceAtLeast(1e-8f))
    fun array()=floatArrayOf(x,y,z)
    fun mul(b:Point3)=Point3(x*b.x,y*b.y,z*b.z)
    fun div(b:Point3)=Point3(if(abs(b.x)>1e-6)x/b.x else 0f,if(abs(b.y)>1e-6)y/b.y else 0f,if(abs(b.z)>1e-6)z/b.z else 0f)
}
private fun FloatArray.point()=Point3(this[0],this[1],this[2])
internal fun rotate(q:FloatArray,v:Point3):Point3 {
    val axis=Point3(q[0],q[1],q[2]);val c=axis.cross(v)*2f
    return v+c*q[3]+axis.cross(c)
}
// The separate prefab root and the head share actor space. Follow translation only.
internal fun followDetachedHalo(nodes:List<RigNode>,pose:List<LocalPose>,head:Int,halo:Int){
    var rest=nodes[head].position.point()
    var live=pose[head].position.point()
    var parent=nodes[head].parent
    while(parent>0){
        val bind=nodes[parent]
        val sample=pose[parent]
        rest=bind.position.point()+rotate(bind.rotation,rest.mul(bind.scale.point()))
        live=sample.position.point()+rotate(sample.rotation,live.mul(sample.scale.point()))
        parent=bind.parent
    }
    pose[halo].position=(pose[halo].position.point()+(live-rest)).array()
}
private fun between(from:Point3,to:Point3):FloatArray {
    val a=from.unit();val b=to.unit()
    val cos=a.dot(b).coerceIn(-1f,1f)
    if(cos< -0.99999f){
        val pivot=a.cross(if(abs(a.x)<0.8f)Point3(1f,0f,0f) else Point3(0f,1f,0f)).unit()
        return floatArrayOf(pivot.x,pivot.y,pivot.z,0f)
    }
    val c=a.cross(b)
    return qnorm(floatArrayOf(c.x,c.y,c.z,1f+cos))
}
internal class RigWorld(val nodes:List<RigNode>,val pose:List<LocalPose>) {
    val positions=Array(nodes.size){Point3(0f,0f,0f)}
    val rotations=Array(nodes.size){identityRotation}
    val scales=Array(nodes.size){Point3(1f,1f,1f)}
    init {update()}
    fun update(start:Int=0,end:Int=nodes.size){
        for(i in start until end){
            val parent=nodes[i].parent;val local=pose[i]
            val t=local.position.point();val s=local.scale.point()
            if(parent<0){positions[i]=t;rotations[i]=local.rotation;scales[i]=s}
            else {
                positions[i]=positions[parent]+rotate(rotations[parent],scales[parent].mul(t))
                rotations[i]=qnorm(qmul(rotations[parent],local.rotation));scales[i]=scales[parent].mul(s)
            }
        }
    }
    fun local(node:Int,world:Point3)=rotate(qinv(rotations[node]),world-positions[node]).div(scales[node])
    fun point(node:Int,local:Point3)=positions[node]+rotate(rotations[node],scales[node].mul(local))
    fun aim(node:Int,child:Int,target:Point3,end:Int=nodes.size) {
        val from=positions[child]-positions[node];val to=target-positions[node]
        if(from.length()<1e-6f || to.length()<1e-6f)return
        val parent=nodes[node].parent
        pose[node].rotation=qnorm(qmul(qinv(rotations.getOrNull(parent) ?: identityRotation),qmul(between(from,to),rotations[node])))
        update(node,end)
    }
}

internal class RigConstraints(actor:NativeActor,driver:NativeActor) {
    private fun bind(rig:NativeActor)=RigWorld(rig.nodes,rig.nodes.map {LocalPose(it.position,it.rotation,it.scale)})
    private val a=bind(actor);private val b=bind(driver)
    private val names=a.nodes.map {canonical(it.name)}
    private val source=b.nodes.map {canonical(it.name)}
    private val root=names.indexOf("bip001")
    private val srcRoot=source.indexOf("bip001")
    private val spine=names.indexOf("bip001_spine")
    private data class Arm(val upper:Int,val lower:Int,val hand:Int,val weapon:Int,val sign:Float)
    private val arms=listOf("l","r").mapNotNull {side->
        val upper=names.indexOf("bip001_${side}_upperarm");val fore=names.indexOf("bip001_${side}_forearm");val hand=names.indexOf("bip001_${side}_hand")
        val weapon=listOf("bip001_weapon_$side","bip001_weapon").firstNotNullOfOrNull {names.indexOf(it).takeIf { i->i>=0 }} ?: -1
        if(upper<0 || fore<0 || hand<0)null else Arm(upper,fore,hand,weapon,if(a.positions[hand].x>=a.positions[upper].x)1f else -1f)
    }
    private val crossActor=actor.key!=driver.key || actor.origin!=driver.origin
    private data class Grip(val offset:Point3,val sourceHand:Int=-1,val sourceAnchor:Int=-1)
    private class GripTable(val segment:UnityAnimation?,val grips:Map<Int,Grip>)
    @Volatile private var gripTable:GripTable?=null
    private fun gripActive(pose:RigWorld,index:Int,rest:RigWorld=a):Boolean {
        if(index<0)return false
        val scale=pose.scales[index]
        val bind=rest.scales[index]
        return abs(scale.x)>abs(bind.x)*.05f && abs(scale.y)>abs(bind.y)*.05f && abs(scale.z)>abs(bind.z)*.05f
    }
    // A's idle pose describes an offset, not whether B is holding anything.
    // Cache only the structural evidence. Visibility and reach can change every frame.
    private fun bindGrip(p:RigPlayback,arm:Arm,idle:RigWorld,tracks:Set<Int>?):Grip? {
        val at=arm.weapon
        if(!gripActive(idle,at) || (idle.positions[arm.hand]-idle.positions[at]).length()>.5f)return null
        val offset=idle.local(at,idle.positions[arm.hand])
        if(tracks==null)return Grip(offset)
        val zone=if(names[arm.upper].contains("_l_"))BoneGroup.LEFT_ARM else BoneGroup.RIGHT_ARM
        val e=p.edits
        if(e.mix[zone]==BoneSource.A || e.mix[BoneGroup.WEAPON]==BoneSource.A || e.secondary.isNotBlank() ||
            p.jointEdit(arm.upper)!=null || p.jointEdit(arm.lower)!=null ||
            p.jointEdit(arm.hand)!=null || p.jointEdit(at)!=null)return null
        if(a.nodes[at].name in e.hidden)return null
        if(e.mix[BoneGroup.WEAPON]==BoneSource.REST)return null
        val hand=p.pairs[arm.hand] ?: return null
        val anchor=p.pairs[at] ?: return null
        // Don't let a second identically named skeleton or a dormant bind helper win.
        if(source.indexOf(source[hand])!=source.lastIndexOf(source[hand]) ||
           source.indexOf(source[anchor])!=source.lastIndexOf(source[anchor]))return null
        if(hand !in tracks && (p.pairs[arm.lower] ?: -1) !in tracks && (p.pairs[arm.upper] ?: -1) !in tracks)return null
        // A static socket may still be a rigid child of the actual driver hand.
        var node=anchor
        while(node>hand && b.nodes[node].parent in 0 until node)node=b.nodes[node].parent
        if(node!=hand && anchor !in tracks)return null
        return Grip(offset,hand,anchor)
    }
    private fun visible(world:RigWorld,i:Int):Boolean =
        world.pose[i].visible ?: (world.nodes[i].visible && world.nodes[i].rendererEnabled)

    private fun gripTarget(g:Grip,arm:Arm,world:RigWorld,motion:RigWorld):Point3? {
        val target=world.point(arm.weapon,g.offset)
        if(g.sourceAnchor<0)return target
        if(!visible(world,arm.weapon) || !visible(motion,g.sourceAnchor) || !visible(motion,g.sourceHand) ||
            !gripActive(motion,g.sourceAnchor,b) ||
            (motion.positions[g.sourceHand]-motion.positions[g.sourceAnchor]).length()>.5f)return null
        val shoulder=world.positions[arm.upper];val elbow=world.positions[arm.lower]
        val upper=(elbow-shoulder).length();val lower=(world.positions[arm.hand]-elbow).length()
        val reach=(target-shoulder).length()
        // Do not stretch or fold an authored arm towards a physically unreachable target.
        return target.takeIf {upper>=1e-5f && lower>=1e-5f && reach>=1e-5f &&
            reach+1e-5f>=abs(upper-lower) && reach<=upper+lower+1e-5f}
    }
    fun apply(p:RigPlayback,local:List<LocalPose>,sourcePose:List<LocalPose>,driverGrip:Boolean,
              vehicle:NativeVehicleRoot?=null,time:Float=0f,idle:()->List<LocalPose>?) {
        val e=p.edits
        // This is an alternative to the generic character-height-scaled root, not an extra translation.
        val seated=vehicle?.align(time,sourcePose,local,e.offset)==true
        val world=RigWorld(a.nodes,local)
        val motion=RigWorld(b.nodes,sourcePose)
        val cafeRoot=if(seated)null else p.ordinaryVehicleCafeRoot
        val planted=cafeRoot?.align(world,motion,e.offset)==true
        if(!seated && !planted && p.actor!==p.driver && root>=0 && srcRoot>=0 && e.mix[BoneGroup.TORSO] !in setOf(BoneSource.A,BoneSource.REST)){
            val hip=a.positions[root];val srcHip=b.positions[srcRoot]
            val ratio=if(abs(srcHip.y)>1e-5f)abs(hip.y/srcHip.y) else 1f
            val legacy=(if(e.lockedRoot)motion.positions[srcRoot] else hip+(motion.positions[srcRoot]-srcHip)*ratio)+Point3(e.offset[0],e.offset[1],e.offset[2])
            val goal=cafeRoot?.borrowedGoal(world,motion,legacy,e.offset[1]) ?: legacy
            val parent=a.nodes[root].parent
            local[root].position=(if(parent>=0)world.local(parent,goal) else goal).array();world.update(root)
        }
        // A chain's union of channels includes sockets released in subsequent takes.
        // Use the same timing and start-window selection as the pose sampler.
        val segment=if(!crossActor)null else when(val m=p.animation){
            is ClipChain -> m.ordinarySegment(time)
            is UnityAnimation -> m
            else -> null
        }
        // Export, preview and worker samples may share p. Publish the key and
        // immutable table together, then use the local snapshot for both hands.
        val cached=gripTable
        val restGrips=when {
            !e.gripIK || driverGrip || p.actor===p.driver -> null
            cached!=null && cached.segment===segment -> cached.grips
            else -> {
                val idlePose=idle()?.let {RigWorld(a.nodes,it)} ?: a
                val tracks=segment?.animatedNodes
                arms.mapNotNull {arm->
                    bindGrip(p,arm,idlePose,tracks)?.let {arm.hand to it}
                }.toMap().also {gripTable=GripTable(segment,it)}
            }
        }
        for(arm in arms) {
            val upper=arm.upper;val lower=arm.lower;val hand=arm.hand
            val group=if(names[upper].contains("_l_"))BoneGroup.LEFT_ARM else BoneGroup.RIGHT_ARM
            if(e.mix[group]==BoneSource.REST || p.jointEdit(upper)?.muted==true)continue
            val shoulder=world.positions[upper]
            if(e.armSpread>0f){
                val limb=world.positions[lower]-shoulder
                val mix=sin(e.armSpread*PI/180).toFloat()
                world.aim(upper,lower,shoulder+limb+Point3(arm.sign*limb.length()*mix,0f,0f))
            }
            if(p.actor===p.driver)continue
            val wrist=world.positions[hand]
            // A collapsed attachment is a visibility cue, not a target for either wrist.
            val held=e.gripIK && gripActive(world,arm.weapon)
            val grip=if(held && !driverGrip)restGrips?.get(hand)?.let {gripTarget(it,arm,world,motion)} else null
            val target=if(driverGrip && held){
                val point=motion.positions[p.pairs[hand] ?: continue]
                if(e.mirror)point.copy(x=-point.x) else point
            }else if(grip!=null)grip else if(e.antiClip && spine>=0){
                val torso=world.positions[spine];val near=wrist-torso
                val radius=(shoulder-torso).length()*0.78f
                if(near.length()>=radius)continue
                torso+(if(near.length()>1e-5f)near.unit() else Point3(arm.sign,0f,0f))*radius
            }else continue
            val elbow=world.positions[lower]
            val l1=(elbow-shoulder).length();val l2=(wrist-elbow).length()
            if(l1<1e-5f || l2<1e-5f)continue
            val axis=(target-shoulder).unit()
            val distance=(target-shoulder).length().coerceIn(abs(l1-l2)+1e-6f,l1+l2)
            val along=(l1*l1-l2*l2+distance*distance)/(2*distance)
            if(axis.length()<1e-6f)continue
            var bend=elbow-shoulder-axis*(elbow-shoulder).dot(axis)
            if(bend.length()<1e-6f){
                if(grip==null)continue
                val rest=a.positions[lower]-a.positions[upper]
                bend=rest-axis*rest.dot(axis)
                if(bend.length()<1e-6f){
                    val outward=if(abs(axis.x)<.9f)Point3(arm.sign,0f,0f) else Point3(0f,-1f,0f)
                    bend=outward-axis*outward.dot(axis)
                }
            }
            world.aim(upper,lower,shoulder+axis*along+bend.unit()*sqrt(max(0f,l1*l1-along*along)))
            world.aim(lower,hand,target)
        }
    }
}
