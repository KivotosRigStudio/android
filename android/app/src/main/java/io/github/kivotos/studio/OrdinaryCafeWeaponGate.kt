package io.github.kivotos.studio

internal fun ActorSlot.borrowedOrdinaryCafe(p:RigPlayback)=recast==null && usesDriverProps(p) &&
    (p.animation as? UnityAnimation)?.ordinaryCafe==true &&
    (p.actor.key!=p.driver.key || p.actor.origin!=p.driver.origin)

internal fun Equipment.isAutomaticAWeapon()=source=="A" && !manualSource && !adjusted

/** Bounds of the triangles actually submitted by the renderer, in actor space.
 * Cache them in the local spaces of the mesh's real skin influences, not in a
 * named weapon socket. A positively weighted vertex is its total weight times
 * a convex combination of those transformed points. */
private class WeaponBounds {
    private val lo=DoubleArray(3){Double.POSITIVE_INFINITY}
    private val hi=DoubleArray(3){Double.NEGATIVE_INFINITY}

    fun add(x:Double,y:Double,z:Double,inverse:FloatArray?) {
        for(a in 0..2){
            val px=(inverse?.get(a)?.toDouble() ?: if(a==0)1.0 else 0.0)*x
            val py=(inverse?.get(a+4)?.toDouble() ?: if(a==1)1.0 else 0.0)*y
            val pz=(inverse?.get(a+8)?.toDouble() ?: if(a==2)1.0 else 0.0)*z
            val at=inverse?.get(a+12)?.toDouble() ?: 0.0
            val v=px+py+pz+at
            val pad=(kotlin.math.abs(px)+kotlin.math.abs(py)+kotlin.math.abs(pz)+kotlin.math.abs(at))*1e-6
            lo[a]=minOf(lo[a],v-pad)
            hi[a]=maxOf(hi[a],v+pad)
        }
    }

    fun include(part:WeaponBounds,m:FloatArray) {
        for(a in 0..2){
            var low=m[12+a].toDouble()
            var high=low
            var scale=kotlin.math.abs(low)
            for(b in 0..2){
                val k=m[4*b+a].toDouble()
                val x=k*part.lo[b]
                val y=k*part.hi[b]
                low+=minOf(x,y)
                high+=maxOf(x,y)
                scale+=maxOf(kotlin.math.abs(x),kotlin.math.abs(y))
            }
            // Only round-off allowance; the actual distance margin is a real forearm.
            lo[a]=minOf(lo[a],low-scale*2e-6)
            hi[a]=maxOf(hi[a],high+scale*2e-6)
        }
    }

    fun distanceSquared(body:WeaponBounds,lowWeight:Double,highWeight:Double):Double {
        var distance=0.0
        for(a in 0..2){
            val low=lo[a]*(if(lo[a]<0)highWeight else lowWeight)
            val high=hi[a]*(if(hi[a]>0)highWeight else lowWeight)
            val gap=maxOf(0.0,low-body.hi[a],body.lo[a]-high)
            distance+=gap*gap
        }
        return distance
    }

    fun distanceSquared(hand:FloatArray,lowWeight:Double,highWeight:Double):Double {
        var distance=0.0
        for(a in 0..2){
            val low=lo[a]*(if(lo[a]<0)highWeight else lowWeight)
            val high=hi[a]*(if(hi[a]>0)highWeight else lowWeight)
            val w=hand[12+a].toDouble()
            val gap=maxOf(0.0,low-w,w-high)
            distance+=gap*gap
        }
        return distance
    }
}

private fun FloatArray.affineWeaponMatrix()=size==16 && all(Float::isFinite) &&
    this[3]==0f && this[7]==0f && this[11]==0f && this[15]==1f

private data class WeaponEnvelope(val bounds:Map<Int,WeaponBounds>,val minWeight:Double,val maxWeight:Double) {
    fun worldBounds(world:Array<FloatArray>):WeaponBounds? {
        val box=WeaponBounds()
        for((node,part) in bounds){
            val m=world.getOrNull(node)?.takeIf {it.affineWeaponMatrix()} ?: return null
            box.include(part,m)
        }
        return box
    }

    companion object {
        fun capture(mesh:RigMesh):WeaponEnvelope? {
            val count=mesh.positions.size/3
            if(count==0 || mesh.positions.size%3!=0 || mesh.morphs.any {it.position!=null})return null
            val skinned=mesh.bones.isNotEmpty()
            if(skinned && (mesh.weights.size!=count*4 || mesh.indices.size!=mesh.weights.size ||
                mesh.bones.size!=mesh.inverseBind.size))return null
            val seen=BooleanArray(count)
            val checkedBind=BooleanArray(mesh.bones.size)
            val boxes=linkedMapOf<Int,WeaponBounds>()
            var low=Double.POSITIVE_INFINITY
            var high=0.0
            for(part in mesh.parts)for(vertex in part.indices){
                if(vertex !in seen.indices)return null
                if(seen[vertex])continue
                seen[vertex]=true
                val at=vertex*3
                val x=mesh.positions[at].toDouble()
                val y=mesh.positions[at+1].toDouble()
                val z=mesh.positions[at+2].toDouble()
                if(!x.isFinite() || !y.isFinite() || !z.isFinite())return null
                var sum=0.0
                if(!skinned){
                    boxes.getOrPut(mesh.node){WeaponBounds()}.add(x,y,z,null)
                    sum=1.0
                }else for(k in vertex*4 until vertex*4+4){
                    val w=mesh.weights[k]
                    if(!w.isFinite() || w<0f)return null
                    if(w==0f)continue
                    val joint=mesh.indices[k]
                    val node=mesh.bones.getOrNull(joint) ?: return null
                    val bind=mesh.inverseBind[joint]
                    if(!checkedBind[joint]){
                        if(!bind.affineWeaponMatrix())return null
                        checkedBind[joint]=true
                    }
                    boxes.getOrPut(node){WeaponBounds()}.add(x,y,z,bind)
                    sum+=w
                }
                if(sum<=0.0)return null
                low=minOf(low,sum)
                high=maxOf(high,sum)
            }
            return if(boxes.isEmpty())null else WeaponEnvelope(boxes,low,high)
        }
    }
}

private val weaponBodyBone=Regex(
    """bip001_(?:(?:pelvis|spine(?:_?\d+)?|neck|head)|[lr]_(?:clavicle|upperarm|forearm|hand|thigh|calf|foot))""")
private fun bodyAttachPoint(name:String)=name=="bip001" || name=="bone_root" || weaponBodyBone.matches(name)

private fun weaponBranchNodes(rig:NativeActor,names:List<String>,starts:Collection<Int>):Set<Int>? {
    val result=linkedSetOf<Int>()
    for(start in starts){
        if(start !in rig.nodes.indices)return null
        var at=start
        while(!bodyAttachPoint(names[at])){
            val parent=rig.nodes[at].parent
            if(parent==-1)break
            if(parent !in 0 until at)return null
            result+=at
            at=parent
        }
    }
    return result
}

private fun authoredDonorBranches(p:RigPlayback,clip:UnityAnimation,names:List<String>,nodes:Set<Int>):Set<Int>? {
    val animated=clip.animatedNodes
    return weaponBranchNodes(p.actor,names,nodes)?.mapNotNull {p.pairs[it]}?.filterTo(linkedSetOf()){
        it in animated || clip.changesVisibility(setOf(it))
    }
}

private data class DonorWeaponBranch(val renderer:Int,val ownerNodes:Set<Int>,val soleInfluence:Int?)
private data class DrawableOwners(val roots:Set<Int>,val soleInfluence:Int?)

private fun drawableOwners(mesh:RigMesh):DrawableOwners? {
    if(mesh.bones.isEmpty())return DrawableOwners(setOf(mesh.node),mesh.node)
    val count=mesh.positions.size/3
    if(mesh.positions.size%3!=0 || mesh.weights.size!=count*4 || mesh.indices.size!=mesh.weights.size)return null
    val seen=BooleanArray(count)
    val influences=linkedSetOf<Int>()
    for(part in mesh.parts)for(vertex in part.indices){
        if(vertex !in seen.indices)return null
        if(seen[vertex])continue
        seen[vertex]=true
        var hasWeight=false
        for(k in vertex*4 until vertex*4+4){
            val w=mesh.weights[k]
            if(!w.isFinite() || w<0f)return null
            if(w>0f){
                influences+=mesh.bones.getOrNull(mesh.indices[k]) ?: return null
                hasWeight=true
            }
        }
        if(!hasWeight)return null
    }
    return DrawableOwners(influences+mesh.node,influences.singleOrNull())
}

// Only a complete local B model can rule out weapon ownership. A prop may
// share the canonical Weapon socket and have an authored track of its own.
private fun donorWeaponBranches(p:RigPlayback,queried:Set<Int>):List<DonorWeaponBranch>? {
    if(queried.isEmpty())return emptyList()
    val donor=p.driver
    val origin=donor.origin
    if(donor.meshes.isEmpty() || p.actor.origin!=origin || origin.substringBefore('/') !in setOf("CHINA","JAPAN") ||
        origin.substringAfter('/',"").isBlank())return null
    val names=donor.nodes.map {canonical(it.name)}
    fun branch(owners:DrawableOwners)=weaponBranchNodes(donor,names,owners.roots)
    val weapons=mutableListOf<DonorWeaponBranch>()
    for(index in equipmentMeshes(donor,"weapon")){
        val mesh=donor.meshes[index]
        if(mesh.parts.none {it.indices.isNotEmpty()})continue
        val owners=drawableOwners(mesh) ?: return null
        val nodes=branch(owners)?.intersect(queried) ?: return null
        if(nodes.isNotEmpty())weapons+=DonorWeaponBranch(mesh.node,nodes,owners.soleInfluence)
    }
    if(weapons.isEmpty())return weapons
    val shared=linkedSetOf<Int>()
    for((group,items) in donor.propGroups){
        if(group=="weapon")continue
        for(index in items){
            val mesh=donor.meshes[index]
            if(mesh.parts.none {it.indices.isNotEmpty()})continue
            val nodes=drawableOwners(mesh)?.let(::branch) ?: return null
            shared+=nodes.intersect(queried)
        }
    }
    // A common pivot is not an exclusive weapon author, even when both
    // renderers really exist. A dedicated animated child can still certify.
    return weapons.mapNotNull {w->(w.ownerNodes-shared).takeIf {it.isNotEmpty()}?.let {w.copy(ownerNodes=it)}}
}


internal class OrdinaryCafeWeaponGate private constructor(
    private val actor:NativeActor,
    private val hidden:Set<String>,
    private val weapons:Set<Int>,
    private val envelopes:Map<Int,WeaponEnvelope?>,
    private val wrists:List<Pair<Int,Int>>,
    private val bodyNodes:List<Int>,
    private val authored:Map<Int,Set<Int>?>,
    private val donorRosterKnown:Boolean
) {
    // Keep the same evaluation contract for preview, shadow and camera fit.
    @Suppress("UNUSED_PARAMETER")
    fun detached(world:Array<FloatArray>,local:List<LocalPose>,seconds:Float=0f):Set<Int> {
        val hands=wrists.map { (wrist,forearm)->
            val w=world.getOrNull(wrist)?.takeIf {it.affineWeaponMatrix()} ?: return emptySet()
            val f=world.getOrNull(forearm)?.takeIf {it.affineWeaponMatrix()} ?: return emptySet()
            val reach=(12..14).sumOf { val d=w[it].toDouble()-f[it];d*d }
            if(reach<1e-10 || !reach.isFinite())return emptySet()
            w to reach
        }
        val body=WeaponBounds()
        for(at in bodyNodes){
            val m=world.getOrNull(at)?.takeIf {it.affineWeaponMatrix()} ?: return emptySet()
            body.add(m[12].toDouble(),m[13].toDouble(),m[14].toDouble(),null)
        }
        val bodyClearance=hands.maxOf {it.second}
        var drewWeapon=false
        for((index,envelope) in envelopes){
            val node=actor.meshes[index].node
            val bind=actor.nodes[node]
            val visible=local.getOrNull(node) ?: return emptySet()
            if(bind.name in hidden || !(visible.visible ?: (bind.visible && bind.rendererEnabled)))continue
            drewWeapon=true

            val box=envelope?.worldBounds(world) ?: return emptySet()
            val bodyGap=box.distanceSquared(body,envelope.minWeight,envelope.maxWeight)
            // An automatic sling or holster may be far from both hands and still on the body.
            if(!bodyGap.isFinite() || bodyGap<=bodyClearance)return emptySet()
            // If any visible part is plausibly held, do not break up the weapon.
            if(hands.any { (w,reach)->
                val distance=box.distanceSquared(w,envelope.minWeight,envelope.maxWeight)
                !distance.isFinite() || distance<=reach
            })return emptySet()
            val branches=authored[index] ?: return emptySet() // unknown ancestry
            // B may correctly move its own weapon. That does not keep A's
            // weapon once A's submitted geometry is proven clear of A's body
            // and both hands. Still keep the old fallback for an unknown roster.
            if(branches.isNotEmpty() && !donorRosterKnown)return emptySet()
        }
        return if(drewWeapon)weapons else emptySet()
    }

    companion object {
        internal fun from(p:RigPlayback,e:Equipment):OrdinaryCafeWeaponGate? {
            val clip=(p.animation as? UnityAnimation)?.takeIf {it.ordinaryCafe} ?: return null
            if(!e.isAutomaticAWeapon() || (p.actor.key==p.driver.key && p.actor.origin==p.driver.origin))return null
            val actor=p.actor
            val weapons=equipmentMeshes(actor,"weapon")
            if(weapons.isEmpty())return null
            val names=actor.nodes.map {canonical(it.name)}
            if("bip001_pelvis" !in names || names.none {it.startsWith("bip001_spine")})return null
            val body=names.indices.filter {weaponBodyBone.matches(names[it])}
            val wrists=buildList {
                for(side in listOf("l","r")){
                    val same=names.indices.filter {names[it]=="bip001_"+side+"_hand"}
                    if(same.isEmpty())return null
                    for(wrist in same){
                        var bone=actor.nodes[wrist].parent
                        var child=wrist
                        while(bone in 0 until child && names[bone]!="bip001_"+side+"_forearm"){
                            child=bone
                            bone=actor.nodes[bone].parent
                        }
                        if(bone !in 0 until child)return null
                        add(wrist to bone)
                    }
                }
            }
            val envelopes=weapons.filter {index->actor.meshes[index].parts.any {it.indices.isNotEmpty()}}
                .associateWith {WeaponEnvelope.capture(actor.meshes[it])}
            val authored=envelopes.mapValues { (i,mesh)->
                mesh?.let {authoredDonorBranches(p,clip,names,it.bounds.keys+actor.meshes[i].node)}
            }
            return OrdinaryCafeWeaponGate(actor,p.edits.hidden,weapons,envelopes,wrists,body,
                authored,donorWeaponBranches(p,authored.values.filterNotNull().flatten().toSet())!=null)
        }
    }
}
