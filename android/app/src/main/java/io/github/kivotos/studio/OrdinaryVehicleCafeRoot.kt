package io.github.kivotos.studio

import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.min

/** The vehicle hierarchy is still drawn as authored. For regular Café clips
 * only the child body root is expressed relative to an authored on-foot pose. */
internal class OrdinaryVehicleCafeRoot private constructor(
    private val target:Int,private val source:Int,private val targetStand:Stand,private val sourceStand:Stand,
    private val carrierIsSource:Boolean
) {
    private data class Stand(val p:Point3,val q:FloatArray,val s:Point3,val hipToFoot:Float,val bodyScales:Map<Int,Point3> = emptyMap())
    private val motionRatio=targetStand.hipToFoot/sourceStand.hipToFoot

    internal val receiverCarrier get()=!carrierIsSource
    internal fun donorStandingScale(node:Int)=sourceStand.bodyScales[node].takeIf {carrierIsSource}

    fun align(body:RigWorld,driver:RigWorld,offset:List<Float>):Boolean {
        if(carrierIsSource)return false
        val parent=body.nodes[target].parent
        // RigWorld is an exact parent space here only while ancestor scales
        // are uniform. Leave unknown/non-invertible spaces on the old route.
        if(!uniformParents(body,target) || !uniformParents(driver,source))return false
        val travel=driver.positions[source]-sourceStand.p
        val goal=targetStand.p+travel*motionRatio+Point3(offset[0],offset[1],offset[2])
        val alpha=qmul(driver.rotations[source],qinv(sourceStand.q))
        val facing=qnorm(qmul(alpha,targetStand.q))
        val size=targetStand.s.mul(driver.scales[source].div(sourceStand.s))
        val position=body.local(parent,goal)
        val rotation=qnorm(qmul(qinv(body.rotations[parent]),facing))
        val scale=size.div(body.scales[parent])
        if(!position.finite() || !scale.usableScale() || rotation.any {!it.isFinite()})return false
        body.pose[target].apply {this.position=position.array();this.rotation=rotation;this.scale=scale.array()}
        body.update(target)
        return true
    }

    // With a carrier in B, only the baseline for vertical travel is wrong.
    // Leave A's ordinary facing, scale and authored X/Z response untouched.
    fun borrowedGoal(body:RigWorld,driver:RigWorld,legacy:Point3,yOffset:Float):Point3 {
        if(!carrierIsSource || !uniformParents(body,target) || !uniformParents(driver,source))return legacy
        val y=targetStand.p.y+(driver.positions[source].y-sourceStand.p.y)*motionRatio+yOffset
        return if(y.isFinite())legacy.copy(y=y) else legacy
    }

    companion object {
        fun bind(a:NativeActor,b:NativeActor,motion:SampledAnimation,pairs:List<Int?>,e:RigEdits):OrdinaryVehicleCafeRoot? {
            val anim=motion as? UnityAnimation ?: return null
            if(!anim.ordinaryCafe || a.key.equals(b.key,true) ||
                a.origin!=b.origin || a.origin.substringBefore('/') !in setOf("CHINA","JAPAN") ||
                a.origin.substringAfter('/',"").isBlank() || e.lockedRoot || e.mirror || e.secondary.isNotBlank() ||
                listOf(BoneGroup.TORSO,BoneGroup.LEGS,BoneGroup.SECONDARY).any {(e.mix[it] ?: BoneSource.B)!=BoneSource.B})return null
            val ai=unique(a.nodes,"bip001") ?: return null
            val bi=unique(b.nodes,"bip001") ?: return null
            if(pairs.getOrNull(ai)!=bi)return null
            val carrierA=seatedPath(a.nodes,ai);val carrierB=seatedPath(b.nodes,bi)
            if(carrierA==carrierB)return null
            val lower=legs(a.nodes,ai) ?: return null
            val donorFeet=legs(b.nodes,bi) ?: return null
            if((ancestry(a.nodes,ai)+lower.flatMap {ancestry(a.nodes,it)}).any {a.nodes[it].name in e.overrides})return null
            val aStand=stand(a,ai,lower) ?: return null
            val bStand=stand(b,bi,donorFeet,retainBodyScales=carrierB) ?: return null
            if(carrierB && !authoredOnFoot(anim,b,bi,donorFeet))return null
            return OrdinaryVehicleCafeRoot(ai,bi,aStand,bStand,carrierB)
        }

        private fun unique(nodes:List<RigNode>,key:String)=nodes.indices.filter {canonical(nodes[it].name)==key}.singleOrNull()
        private fun ancestry(nodes:List<RigNode>,from:Int)=generateSequence(from){i->nodes[i].parent.takeIf {it in 0 until i}}
        private fun legs(nodes:List<RigNode>,hip:Int):List<Int>? =
            listOf("bip001_l_foot","bip001_r_foot").map {name->
                unique(nodes,name)?.takeIf {ancestry(nodes,it).drop(1).any {parent->parent==hip}} ?: return null
            }
        internal fun seatedPath(nodes:List<RigNode>,hip:Int):Boolean =
            ancestry(nodes,hip).drop(1).take(NativeVehicleRoot.seatChain.size+1).map {canonical(nodes[it].name)}.toList()==
                NativeVehicleRoot.seatChain.asReversed()+"bone_root"

        private fun stand(rig:NativeActor,root:Int,feet:List<Int>,retainBodyScales:Boolean=false):Stand? {
            val bodyPath=(ancestry(rig.nodes,root)+feet.asSequence().flatMap {ancestry(rig.nodes,it)}).toSet()
            for(take in listOf("Cafe_Idle","Cafe_Walk")){
                val tracks=rig.clips.values
                val clip=tracks.singleOrNull {it.name.equals(rig.key+"_"+take,true)}
                    ?: tracks.singleOrNull {it.name.equals(take,true)} ?: continue
                val anim=try {clip.open(rig) as? UnityAnimation}
                    catch(e:CancellationException){throw e} catch(_:Exception){null} ?: continue
                if(!anim.ordinaryCafe || !anim.duration.isFinite() || anim.duration<=0f ||
                    anim.animatedNodes.none {it in bodyPath})continue
                val standingPose=RigWorld(rig.nodes,anim.sample(rig.nodes,0f))
                supportedStand(standingPose,root,feet)?.let {standing->
                    if(!retainBodyScales)return standing
                    val chain=feet.asSequence().flatMap {ancestry(rig.nodes,it)}.distinct()
                    return standing.copy(bodyScales=chain.associateWith {standingPose.scales[it]})
                }
            }
            return null
        }

        // Check the selected take once, not the current playback frame. A
        // real jump may pass through the air; a camera/prop-only take must not
        // suddenly inherit a fabricated offset from B's reference stance.
        private fun authoredOnFoot(anim:UnityAnimation,rig:NativeActor,root:Int,feet:List<Int>):Boolean {
            val duration=anim.duration
            val tracks=anim.animatedNodes
            if(!duration.isFinite() || duration<=0f || ancestry(rig.nodes,root).none {it in tracks})return false
            return try {
                listOf(0f,min(.25f,duration),duration*.5f,duration).distinct().any {
                    supportedStand(RigWorld(rig.nodes,anim.sample(rig.nodes,it)),root,feet)!=null
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){false}
        }

        private fun supportedStand(pose:RigWorld,root:Int,feet:List<Int>):Stand? {
            if(!uniformParents(pose,root))return null
            val ankle=min(pose.positions[feet[0]].y,pose.positions[feet[1]].y)
            val height=pose.positions[root].y-ankle
            // Evidence for a reference stance only, never a clamp on playback.
            if(!height.isFinite() || height<=1e-4f || abs(ankle)>height*.35f ||
                !pose.scales[root].usableScale())return null
            return Stand(pose.positions[root],pose.rotations[root],pose.scales[root],height)
        }

        private fun uniformParents(world:RigWorld,root:Int):Boolean =
            ancestry(world.nodes,root).drop(1).all {
                val (x,y,z)=world.pose[it].scale
                x.isFinite() && x>1e-5f && abs(y-x)<=x*1e-4f && abs(z-x)<=x*1e-4f
            }
        private fun Point3.finite()=x.isFinite() && y.isFinite() && z.isFinite()
        private fun Point3.usableScale()=finite() && min(x,min(y,z))>1e-5f
    }
}
