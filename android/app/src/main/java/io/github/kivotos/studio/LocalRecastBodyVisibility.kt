package io.github.kivotos.studio

/**
 * CH0088's opening recorded lane hides the body but not the halo. Retargeting
 * transforms does not pair either actor's renderer node. Borrow only the
 * known body renderer's hide state, not a whole actor/slot or any weapon.
 */
internal class LocalRecastBodyVisibility private constructor(
    private val sourceBody:Int,private val targetBody:Int,private val duration:Float,
    private val authored:List<DirectorClip>,
) {
    fun hiddenBody(time:Float,source:List<LocalPose>):Int? =
        targetBody.takeIf {
            time>=0f && time<duration && source.getOrNull(sourceBody)?.visible==false &&
                authored.any {clip->clip.activeAt(time) && clip.weight(time)>0f}
        }

    companion object {
        fun bind(cut:DirectorMotion,actor:NativeActor,driver:NativeActor):LocalRecastBodyVisibility? {
            if(!cut.timeline.name.equals("CH0088_EX1_Cutin",true) ||
                cut.timeline.bodyPreview!=null || cut.sourceActor!==driver ||
                !driver.key.equals("ch0088",true) || !actor.key.equals("momoi_original",true) ||
                actor.origin!=driver.origin ||
                !(actor.origin.startsWith("CHINA/") || actor.origin.startsWith("JAPAN/")) ||
                actor.origin.substringAfter('/').isBlank() || !cut.duration.isFinite() || cut.duration<=0f)return null

            val from=driver.provenBody("CH0088","ch0088_body") ?: return null
            val to=actor.provenBody("Momoi_Original","momoi_original_body") ?: return null
            val sourceNodes=setOf(from)
            // A sampled visibility false can also come from a prefab default
            // or a different renderer's curve. Require an actual body binding
            // in a contributing animation clip, not just any false value.
            val authored=cut.localBodyLayers.mapNotNull {(clip,anim)->
                clip.takeIf {anim.changesVisibility(sourceNodes)}
            }
            return if(authored.isEmpty())null else LocalRecastBodyVisibility(from,to,cut.duration,authored)
        }

        private fun NativeActor.provenBody(stem:String,material:String):Int? {
            val root=stem+"_Mesh"
            val expected="$root/"+stem+"_Body"
            val index=nodes.indices.singleOrNull {nodes[it].path.equals(expected,true)} ?: return null
            val parent=nodes.getOrNull(nodes[index].parent) ?: return null
            if(parent.parent>=0 || !parent.path.equals(root,true))return null
            val mesh=meshes.singleOrNull {it.node==index} ?: return null
            return index.takeIf {
                mesh.parts.any {p->p.nativeRenderer==137 && p.material.equals(material,true) && p.indices.isNotEmpty()}
            }
        }
    }
}
