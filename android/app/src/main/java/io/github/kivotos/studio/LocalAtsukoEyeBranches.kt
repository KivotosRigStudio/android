package io.github.kivotos.studio

/** Preserve the receiving eye's own rotation for only the complete, evidenced
 * donor mask state. Position, scale, skin weights and other face channels remain. */
internal class LocalAtsukoEyeBranches private constructor(private val duration:Float,
    private val sourceNodes:List<Int>,private val targetNodes:Set<Int>) {
    fun corrected(t:Float,pose:List<LocalPose>):Set<Int> {
        if(!(t>=0f && t<duration) || !sourceNodes.indices.all {i->
                sameRotation(pose.getOrNull(sourceNodes[i])?.rotation,masked[i])})return emptySet()
        return targetNodes
    }
    companion object {
        private const val head="/bone_root/Bip001/Bip001 Pelvis/Bip001 Spine/Bip001 Spine1/Bip001 Neck/Bip001 Head"
        private val paths=listOf("/Bip001 eye_L","/Bip001 bone_eye_D_L","/Bip001 bone_eye_D_L/Bip001 bone_eye_D_L_02")
        private val masked=listOf(
            floatArrayOf(-.7071067f,.00000170f,-.00000119f,.7071069f),
            floatArrayOf(0f,0f,-.00039883f,.99999994f),
            floatArrayOf(.70794f,-.7062726f,-.00000221f,.00000062f))
        private val binds=listOf(floatArrayOf(0f,-.00000194f,.7068248f,.7073887f),
            floatArrayOf(.7076583f,-.7065548f,-.00000267f,-.00000105f),
            floatArrayOf(0f,-.00000198f,0f,1f))
        private fun sameRotation(a:FloatArray?,b:FloatArray):Boolean {
            if(a==null || a.size!=4 || a.any {!it.isFinite()})return false
            val norm=a.sumOf {it.toDouble()*it}
            val other=b.sumOf {it.toDouble()*it}
            val dot=(0..3).sumOf {a[it].toDouble()*b[it]}
            return norm in .99..1.01 && dot*dot>=norm*other*.999999*.999999
        }
        fun bind(shot:String,duration:Float,a:NativeActor,b:NativeActor,pairs:List<Int?>,
                 edits:RigEdits):LocalAtsukoEyeBranches? {
            if(!shot.equals("Atsuko_Original_EX1_CutIn",true) || !(duration>0f && duration.isFinite()) ||
                a===b || a.key!="midori_original" || b.key!="atsuko_original" || a.origin!="CHINA/73" || a.origin!=b.origin ||
                edits.mirror || !edits.expressions || edits.faceDonor!=null ||
                edits.mix[BoneGroup.FACE]?.let {it!=BoneSource.B}==true)return null
            fun NativeActor.eyes(root:String):List<Int>? {
                val ancestor=nodes.indices.singleOrNull {nodes[it].path==root+head} ?: return null
                val i=paths.map {path->nodes.indices.singleOrNull {nodes[it].path==root+head+path} ?: return null}
                if(nodes[i[0]].parent!=ancestor || nodes[i[1]].parent!=ancestor || nodes[i[2]].parent!=i[1] ||
                    !i.indices.all {sameRotation(nodes[i[it]].rotation,binds[it])})return null
                return i
            }
            val src=b.eyes("Atsuko_Original_Mesh") ?: return null
            val dst=a.eyes("Midori_Original_Mesh") ?: return null
            if(!dst.indices.all {pairs.getOrNull(dst[it])==src[it] && a.nodes[dst[it]].name !in edits.overrides})return null
            return LocalAtsukoEyeBranches(duration,src,dst.toSet())
        }
    }
}
