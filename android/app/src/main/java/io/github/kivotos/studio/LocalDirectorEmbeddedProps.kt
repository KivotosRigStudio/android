package io.github.kivotos.studio

import java.util.Locale

/** Exact renderer evidence from native original and borrowed cut-in frame pairs.
 * Not every extra mesh on B is an EX prop: its face, clothes, halo and weapon
 * remain under the actor, halo and weapon controls respectively. */
private data class EmbeddedCutProp(val shot:String,val path:String,val material:String,
                                  val accompanyingMaterial:String?=null,
                                  val furtherMaterials:Set<String> = emptySet(),
                                  val certifiedExactOrigin:String?=null)
// These newer entries were checked against the installed CN73 source. Keep
// their complete nonempty material set specific to that installation.
private fun cn73CutProp(shot:String,path:String,material:String,vararg other:String) =
    EmbeddedCutProp(shot,path,material,furtherMaterials=other.toSet(),certifiedExactOrigin="CHINA/73")

private val verifiedEmbeddedProps=mapOf(
    "ch0230" to EmbeddedCutProp("ch0230_ex1_cutin","ch0230_mesh/ch0230_skillprop","ch0230_skillprop"),
    "ch0220" to EmbeddedCutProp("ch0220_ex_cutin","ch0220_mesh/ch0220_guitar_outline","ch0220_instrument"),
    "reizyo_original" to EmbeddedCutProp("reizyo_original_new_ex1_cutin",
        "reizyo_original_mesh/reizyo_original_grenade_outline","reizyo_original_grenade"),
    "airi_original" to EmbeddedCutProp("airi_original_ex1_cutin",
        "airi_original_mesh/airi_original_icecream_01","airi_original_icecream"),
    "aru_newyear" to EmbeddedCutProp("aru_newyear_ex1_cutin",
        "aru_newyear_mesh/aru_newyear_hagoita","aru_newyear_hagoita"),
    "ako_original" to EmbeddedCutProp("ako_original_ex1_cutin",
        "ako_original_mesh/ako_original_paperboard_outline","ako_original_paperboard"),
)

// A later pair may prove multiple independent renderer objects in one cut.
// Each object is verified separately; one ambiguous mesh cannot hide another.
private val additionalEmbeddedProps:Map<String,List<EmbeddedCutProp>> = mapOf(
    // CH0058's photographed original workbench uses four root-child meshes.
    // Its seat-chain correction belongs to A's pose, not to these original B renderers.
    "ch0058" to listOf(
        EmbeddedCutProp("ex_ch0058_ex1_cutin","ch0058_mesh/ch0058_beachtank_01","ch0058_beachtank_01",
            accompanyingMaterial="ch0058_beachtank_02"),
        EmbeddedCutProp("ex_ch0058_ex1_cutin","ch0058_mesh/ch0058_beachtank_02","ch0058_beachtank_01",
            accompanyingMaterial="ch0058_beachtank_02"),
        EmbeddedCutProp("ex_ch0058_ex1_cutin","ch0058_mesh/ch0058_beachtube","ch0058_beachtube"),
        EmbeddedCutProp("ex_ch0058_ex1_cutin","ch0058_mesh/tank_crusader_01","ch0058_tank_01",
            accompanyingMaterial="tank_crusader_01_2"),
    ),
    "ch0070" to listOf(EmbeddedCutProp("ch0070_ex01_cutin","ch0070_mesh/ch0070_book_outline","ch0070_book")),
    // C17/CN73 q027–q029: preserve these exact separate B meshes, not
    // Common_HandGrenade, body, face, lighting, scenery, or equipment.
    "ch0087" to listOf(EmbeddedCutProp("ch0087_ex1_cutin","ch0087_mesh/ch0087_prop_outline","ch0087_flowerpot")),
    "ch0089" to listOf(EmbeddedCutProp("ch0089_cutin","ch0089_mesh/ch0089_drill_mesh","ch0089_drill")),
    // Original and recast viewport checks q031/q034/q036/q041, not costume or stage FX.
    "ch0095" to listOf(EmbeddedCutProp("ch0095_ex1_cutin","ch0095_mesh/ch0095_diary_outline","ch0095_diary")),
    "ch0100" to listOf(EmbeddedCutProp("ch0100_ex1_cutin","ch0100_mesh/ch0100_glass","ch0100_table_01",
        accompanyingMaterial="ch0100_table_02")),
    "ch0107" to listOf(
        EmbeddedCutProp("ch0107_ex01_cutin","ch0107_mesh/ch0107_skillprop_fan","ch0107_skillprop_fan"),
        EmbeddedCutProp("ch0107_ex01_cutin","ch0107_mesh/ch0107_skillprop","ch0107_skillprop_01",
            accompanyingMaterial="ch0107_skillprop_02"),
    ),
    "ch0123" to listOf(EmbeddedCutProp("ch0123_ex01_cutin","ch0123_mesh/ch0123_prop","ch0123_prop1",
        accompanyingMaterial="ch0123_prop2",furtherMaterials=setOf("ch0123_alpha","ch0123_alpha2"))),
    // CN73 checked original/borrowed frames, with authored B placement and visibility.
    "ch0124" to listOf(cn73CutProp("ch0124_ex01_cutin","ch0124_mesh/ch0124_outline","ch0124_prop")),
    "ch0137" to listOf(cn73CutProp("ch0137_ex1_cutin","ch0137_mesh/ch0137_stamp_outline","ch0137_stamp")),
    "ch0139" to listOf(
        cn73CutProp("ch0139_cutin","ch0139_mesh/ch139_cutin_chair","ch139_cutin_chair"),
        cn73CutProp("ch0139_cutin","ch0139_mesh/ch0139_prop_mahjong","ch0139_prop_mahjong"),
    ),
    // Two independently visible meshes share one material, so don't select by material alone.
    "ch0141" to listOf(
        EmbeddedCutProp("ch0141_ex1_cutin","ch0141_mesh/ch0141_doughnutbox","ch0141_doughnutbox"),
        EmbeddedCutProp("ch0141_ex1_cutin","ch0141_mesh/ch0141_doughnut","ch0141_doughnutbox"),
    ),
    "ch0156" to listOf(
        cn73CutProp("ch0156_ex1_cutin","ch0156_mesh/ch0156_tank","ch0156_tank_01","ch0164_tank_02"),
        cn73CutProp("ch0156_ex1_cutin","ch0156_mesh/ch0156_book_outline","ch0156_book"),
    ),
    "ch0158" to listOf(cn73CutProp("ch0158_ex1_cutin","ch0158_mesh/ch0158_skillprop","ch0158_skillprop")),
    "ch0160" to listOf(cn73CutProp("ch0160_ex1_cutin","ch0160_mesh/ch0160_pda","ch0160_pda")),
    "ch0161" to listOf(cn73CutProp("ch0161_cutin","ch0161_mesh/ch0161_prop","ch0161_prop")),
    "ch0163" to listOf(cn73CutProp("ch0163_ex1_cutin","ch0163_mesh/ch0163_hotspring","ch0163_hotspring")),
    "ch0164" to listOf(cn73CutProp("ch0164_ex1_cutin","ch0164_mesh/ch0164_tank_outline","ch0164_tank_01","ch0164_tank_02")),
    "ch0166" to listOf(
        cn73CutProp("ch0166_ex1_cutin","ch0166_mesh/ch0166_prop_outline","ch0166_prop"),
        cn73CutProp("ch0166_ex2_cutin","ch0166_mesh/ch0166_prop_outline","ch0166_prop"),
    ),
    "ch0167" to listOf(cn73CutProp("ch0167_cutin","ch0167_mesh/ch0167_letter_outline","ch0167_letter")),
    "ch0170" to listOf(cn73CutProp("ch0170_cutin","ch0170_mesh/ch0170_skillprop_outline","ch0170_skillprop")),
    "azusa_original" to listOf(EmbeddedCutProp("azusa_original_ex1_cutin",
        "azusa_original_mesh/azusa_original_bullet","azusa_original_bullet")),
    "azusa_swimsuit" to listOf(EmbeddedCutProp("azusa_swimsuit_ex1_cutin",
        "azusa_swimsuit_mesh/azusa_swimsuit_travelpack_01","azusa_swimsuit_travelpack_01",
        accompanyingMaterial="azusa_swimsuit_travelpack_02")),
)

/** Matching names are not enough across different shots or relabeled meshes.
 * Keep every material slot of the one verified renderer (there is no
 * separately identified pick renderer), but reject ambiguous matches. */
internal fun NativeActor.verifiedEmbeddedCutProps(shot:String):Set<Int> {
    val source=key.lowercase(Locale.ROOT)
    val rules=listOfNotNull(verifiedEmbeddedProps[source])+additionalEmbeddedProps[source].orEmpty()
    return rules.asSequence().filter {it.shot.equals(shot,true)}
        .flatMap {embeddedCutPropIndices(it).asSequence()}.toCollection(linkedSetOf())
}

private fun NativeActor.embeddedCutPropIndices(rule:EmbeddedCutProp):Set<Int> {
    if(rule.certifiedExactOrigin!=null && origin!=rule.certifiedExactOrigin)return emptySet()
    val found=meshes.indices.filter {i->
        val mesh=meshes[i]
        val exactMaterials=if(rule.certifiedExactOrigin==null)true else {
            val actual=mesh.parts.asSequence().filter {it.indices.isNotEmpty()}
                .map {it.material?.lowercase(Locale.ROOT)}.toSet()
            actual==(setOf(rule.material)+listOfNotNull(rule.accompanyingMaterial)+rule.furtherMaterials)
        }
        fun hasMaterial(name:String)=mesh.parts.any {it.indices.isNotEmpty() && it.material.equals(name,true)}
        exactMaterials && nodes.getOrNull(mesh.node)?.path?.equals(rule.path,true)==true && hasMaterial(rule.material) &&
            (rule.accompanyingMaterial?.let(::hasMaterial) ?: true) && rule.furtherMaterials.all(::hasMaterial)
    }
    return if(found.size==1)setOf(found.single()) else emptySet()
}

/** Only the reverse frame pairs proved this A renderer is out of place.
 * Holding one's own hat, clothes, halo or explicitly chosen weapon stays. */
internal fun NativeActor.replacementOnlyExcludedCutProps(shot:String):Set<Int> {
    if(!key.equals("airi_original",true))return emptySet()
    val rule=verifiedEmbeddedProps.getValue("airi_original")
    return if(rule.shot.equals(shot,true))emptySet() else embeddedCutPropIndices(rule)
}

internal fun isLocalEmbeddedPropsBorrow(actor:NativeActor,source:NativeActor):Boolean {
    if(actor===source || source.key.equals(actor.key,true) && source.origin==actor.origin)return false
    val origin=source.origin
    if(!(origin.startsWith("CHINA/") || origin.startsWith("JAPAN/")) ||
        origin.substringAfter('/').isBlank())return false
    return actor.origin==origin || actor.origin=="外部 GLB"
}

/** Inherit the native B renderer with its own unretargeted track. A keyframed
 * prop can leave the hand (Airi/Reijo) or stay in scene space (Hina's paper),
 * so re-parenting all extras to a replacement hand would change the EX. */
internal class LocalDirectorEmbeddedProps(private val source:RigPlayback,private val cut:DirectorMotion) {
    private val verifiedBorrow=source.driver===cut.sourceActor && cut.timeline.bodyPreview==null &&
        isLocalEmbeddedPropsBorrow(source.actor,source.driver)
    private val indices=if(verifiedBorrow)source.driver.verifiedEmbeddedCutProps(cut.timeline.name) else emptySet()
    private val excluded=if(verifiedBorrow && source.actor.origin==source.driver.origin)source.actor.replacementOnlyExcludedCutProps(cut.timeline.name) else emptySet()

    fun replacement(host:StageMember):StageMember =
        if(excluded.isEmpty() || host.only!=null || host.playback!==source)host
        else host.copy(exclude=host.exclude+excluded)
    private val motions=if(indices.isEmpty())emptyList() else
        (cut.performers.ifEmpty {listOf(cut)}).map {RigPlayback(source.driver, source.driver,it)}

    fun members(host:StageMember,actors:List<StageMember>,seconds:Float):List<StageMember> {
        if(motions.isEmpty() || host.only!=null || host.playback!==source ||
            !(seconds>=0f && seconds<cut.duration))return emptyList()
        // A source index on a mount would address B instead of A. Production
        // seat mounts have no such inverse, and pivot mounts already resolve it.
        val attachment=host.anchor
        if(attachment?.source!=null && attachment.pivot==null)return emptyList()
        val mounted=actors.asSequence().filter {
            it.only!=null && it.playback.actor===source.driver && it.anchor?.host?.playback===source
        }.flatMap {it.only.orEmpty().asSequence()}.toSet()
        val remaining=if(mounted.isEmpty())indices else indices-mounted
        if(remaining.isEmpty())return emptyList()
        return motions.mapNotNull {play->
            val authored=play.animation as DirectorMotion
            if(authored!==cut && !authored.onStage(seconds))null else
                StageMember(play,host.place,attachment,only=remaining,sync=host.sync,authoredPropOf=source)
        }
    }
}
