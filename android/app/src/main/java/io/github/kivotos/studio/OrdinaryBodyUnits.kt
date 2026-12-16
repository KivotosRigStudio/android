package io.github.kivotos.studio

import kotlin.math.abs

/** Move scale between corresponding body spaces, not between local FBX unit carriers. */
internal class OrdinaryBodyUnits private constructor(
    private val a:List<RigNode>,private val b:List<RigNode>,private val aChain:List<Int>,private val bChain:List<Int>,
    private val matching:IntArray,private val donorStandingBasis:DoubleArray,private val borrow:BooleanArray,
    private val bodyChildren:Map<Int,List<Int>>
) {
    // An exporter can rescale a joint and inversely rescale its child offsets.
    // We keep A's offsets, so remove only the part proven to cancel on B.
    private fun compensated(children:List<Int>,source:List<LocalPose>,unit:Double,inherit:Boolean=false):Boolean {
        var evidence=false
        for(k in children){
            val bind=b[k].position
            val now=source[k].position
            val span=maxOf(abs(bind[0]),abs(bind[1]),abs(bind[2]))
            // An unchanged zero-length helper passes on existing units but proves none.
            if(span==0f && now.all {it==0f})continue
            val tolerance=maxOf(1e-7,span*1e-4)
            if(span<=1e-7f || (0..2).all {abs(now[it]-bind[it])<=tolerance})return false
            for(axis in 0..2){
                val error=now[axis]*unit-bind[axis]
                if(!error.isFinite() || abs(error)>tolerance)return false
            }
            evidence=true
        }
        return evidence || inherit
    }

    fun transfer(reference:List<LocalPose>?,source:List<LocalPose>,poses:List<LocalPose>) {
        val sourceScale=DoubleArray(b.size)
        var units:DoubleArray?=null
        for(j in bChain){
            // A collapsed/anisotropic branch cannot supply a uniform ratio.
            // Invalidate only that subtree, not the other limbs or the hip.
            val rel=ratio(source[j].scale,b[j].scale) ?: Double.NaN
            val parent=b[j].parent
            val inherited=units?.getOrNull(parent) ?: 1.0
            val candidate=inherited*rel
            val children=bodyChildren[j]
            val unit=when {
                !candidate.isFinite() || abs(candidate-1.0)<1e-6 -> 1.0
                children==null -> inherited // terminal joint, unless it undid the unit above
                compensated(children,source,candidate) -> candidate
                inherited!=1.0 && compensated(children,source,inherited,inherit=true) -> inherited
                else -> 1.0
            }
            if(unit!=1.0){
                if(units==null)units=DoubleArray(b.size){1.0}
                units[j]=unit
            }
            val net=(sourceScale.getOrNull(parent) ?: 1.0)*(candidate/unit)
            sourceScale[j]=if(net.isFinite() && net>0)net else Double.NaN
        }

        val outputScale=DoubleArray(a.size)
        for(i in aChain){
            val inherited=outputScale.getOrNull(a[i].parent) ?: 1.0
            val j=matching[i]
            val net=if(j>=0)sourceScale[j]/donorStandingBasis[j] else inherited
            if(!net.isFinite() || !inherited.isFinite() || net<=0 || inherited<=0){
                outputScale[i]=Double.NaN
                continue
            }
            // Retained/edited segments own their local scale but still provide
            // the reference ratio for the following donor edge.
            outputScale[i]=net
            if(!borrow[i])continue
            val ref=reference?.get(i)?.scale ?: a[i].scale
            // Keep A's translation in its sampled fallback space.
            val scale=FloatArray(3){axis->(ref[axis]*net/inherited).toFloat()}
            if(scale.any {!it.isFinite() || it==0f}){
                outputScale[i]=Double.NaN
                continue
            }
            poses[i].scale=scale
        }
    }

    companion object {
        private fun ratio(now:FloatArray,bind:FloatArray):Double? {
            if(now.size!=3 || bind.size!=3 || now.any {!it.isFinite() || it==0f} || bind.any {!it.isFinite() || it==0f})return null
            val x=now[0].toDouble()/bind[0]
            // A positive uniform ratio commutes with rotation; stable authored reflection stays intact.
            return x.takeIf {x>0 && (1..2).all {i->abs((now[i].toDouble()/bind[i])/x-1.0)<=1e-4}}
        }

        private fun path(nodes:List<RigNode>,leaf:Int):List<Int>? {
            val chain=mutableListOf<Int>()
            var i=leaf
            while(i in nodes.indices){
                chain+=i
                val p=nodes[i].parent
                if(p==-1)return chain.asReversed()
                if(p !in 0 until i)return null
                i=p
            }
            return null
        }

        fun bind(a:NativeActor,b:NativeActor,pairs:List<Int?>,edits:RigEdits,
                 vehicle:OrdinaryVehicleCafeRoot?,groups:List<BoneGroup>):OrdinaryBodyUnits? {
            if(a.key.equals(b.key,true) || a.origin!=b.origin ||
                a.origin.substringBefore('/') !in setOf("CHINA","JAPAN") || a.origin.substringAfter('/',"").isBlank())return null
            val aNames=a.nodes.map {canonical(it.name)}
            val bNames=b.nodes.map {canonical(it.name)}
            fun unique(names:List<String>)=names.indices.groupBy {names[it]}.mapValues {it.value.singleOrNull()}
            val aIndex=unique(aNames)
            val bIndex=unique(bNames)
            val ah=aIndex["bip001"] ?: return null
            val bh=bIndex["bip001"] ?: return null
            if(pairs.getOrNull(ah)!=bh)return null
            if(vehicle?.receiverCarrier==true || vehicle==null &&
                (OrdinaryVehicleCafeRoot.seatedPath(a.nodes,ah) || OrdinaryVehicleCafeRoot.seatedPath(b.nodes,bh)))return null
            val matched=IntArray(a.nodes.size){-1}
            val borrow=BooleanArray(a.nodes.size){i->
                val edit=edits.overrides[a.nodes[i].name]
                (edits.mix[groups[i]] ?: BoneSource.B)==BoneSource.B && edit?.muted!=true && edit?.source==null
            }
            fun donorName(key:String)=if(!edits.mirror)key else mirrorBone(key)
            val aChain=sortedSetOf<Int>()
            val bChain=sortedSetOf<Int>()
            fun addPath(leaf:String):Boolean {
                val ai=aIndex[leaf] ?: return false
                val bi=bIndex[donorName(leaf)] ?: return false
                if(pairs.getOrNull(ai)!=bi)return false
                val ap=path(a.nodes,ai) ?: return false
                val bp=path(b.nodes,bi) ?: return false
                val hip=ap.indexOf(ah)
                if(hip<0 || bh !in bp)return false
                var lastB=-1
                for((iAt,i) in ap.withIndex()){
                    val j=pairs.getOrNull(i) ?: continue
                    if(iAt<hip && aNames[i]!="bone_root")continue
                    val jAt=bp.indexOf(j)
                    if(jAt<=lastB || donorName(aNames[i])!=bNames[j] ||
                        aIndex[aNames[i]]!=i || bIndex[bNames[j]]!=j)return false
                    lastB=jAt
                }
                // Commit only a complete, unambiguous path. An optional hand
                // may belong to a separate prop rig rather than to this hip.
                for((iAt,i) in ap.withIndex())if(iAt>=hip || aNames[i]=="bone_root")
                    matched[i]=pairs.getOrNull(i) ?: -1
                aChain.addAll(ap)
                bChain.addAll(bp)
                return true
            }
            val left=addPath("bip001_l_foot")
            val right=addPath("bip001_r_foot")
            if(!left && !right)return null
            if(vehicle==null){
                addPath("bip001_l_hand")
                addPath("bip001_r_hand")
                addPath("bip001_head")
            }else if(!left || !right)return null // carrier references certify both legs, not the upper body

            val standingBasis=DoubleArray(b.nodes.size){1.0}
            if(vehicle!=null){
                val bindScales=Array(b.nodes.size){Point3(1f,1f,1f)}
                for(j in bChain){
                    val s=b.nodes[j].scale
                    val up=bindScales.getOrNull(b.nodes[j].parent) ?: Point3(1f,1f,1f)
                    bindScales[j]=up.mul(Point3(s[0],s[1],s[2]))
                }
                // The existing verified on-foot frame is the carrier's unit reference.
                // Each matched bone can use a different compensating scale in that frame.
                for(j in matched.filter {it>=0}.distinct()){
                    val standing=vehicle.donorStandingScale(j) ?: return null
                    standingBasis[j]=ratio(standing.array(),bindScales[j].array()) ?: return null
                }
            }
            // Vehicle transfers already use their own per-bone standing scale.
            val children=if(vehicle!=null)emptyMap() else bChain.filter {b.nodes[it].parent>=bh}.groupBy {b.nodes[it].parent}
            return OrdinaryBodyUnits(a.nodes,b.nodes,aChain.toList(),bChain.toList(),matched,standingBasis,borrow,children)
        }
    }
}
