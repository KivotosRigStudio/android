package io.github.kivotos.studio

import java.util.zip.CRC32

private fun propertyHash(name:String)=CRC32().apply {update(name.toByteArray())}.value.toInt() and 0x0fffffff
private val colorIds=listOf("_Color","_Tint").associateBy(::propertyHash)

/** Only the exact color already feeding the native shader is eligible.
 * Unsaved defaults and hash collisions must not gain a material curve. */
internal fun nativeColorProperty(props:Map<String,Any>,name:String):String? {
    val id=propertyHash(name)
    val colors=props["m_Colors"]?.rows().orEmpty()
    if(colors.none {it["first"]==name})return null
    var hits=0
    for(group in listOf("m_Colors","m_Floats","m_Ints","m_TexEnvs")){
        for(entry in (props[group] as? List<*>).orEmpty()){
            val key=(entry as? Map<*,*>)?.get("first") as? String ?: continue
            if(propertyHash(key)==id && ++hits>1)return null
        }
    }
    return name
}

internal fun Map<String,Any>.isNumericCurve():Boolean {
    fun off(flag:Any?)=flag==false || (flag as? Number)?.toInt()==0
    return off(get("isPPtrCurve")) && off(get("isIntCurve") ?: false)
}

/** A renderer property (custom type 22) uses a low 28-bit property CRC and
 * selectors 4..7 for RGBA. Vector channels, switches and material slots are
 * separate encodings. No binding by display name or submesh index. */
internal class NativeColorCurves {
    private val curves=mutableMapOf<Triple<Int,Int,String>,IntArray>()
    internal val hasChannels get()=curves.values.any {set->set.any {it>=0}}
    fun add(node:Int,type:Int,attribute:Int,column:Int){
        val lane=(attribute ushr 28)-4
        if(lane !in 0..3)return
        val property=colorIds[attribute and 0x0fffffff] ?: return
        val channels=curves.getOrPut(Triple(node,type,property)){IntArray(4){-1}}
        channels[lane]=if(channels[lane]==-1)column else -2
    }
    fun columns(node:Int,part:RigPart):IntArray? {
        val property=part.nativeColorProperty ?: return null
        return curves[Triple(node,part.nativeRenderer,property)]
    }
}

/** Returns the final UNLIT color uniform, not a multiplier on top of baked
 * lighting. Face donors, borrowed rigs, external textures and explicit FX
 * shader passes keep the original value. Proven B-only renderer members retain
 * their original color track. Wire and shadow bypass this call. */
internal fun StageMember.localDirectorColor(mesh:RigMesh,part:RigPart,seconds:Float):FloatArray {
    val base=part.color
    val cut=playback.animation.localDirector ?: return base
    if(cut.colorLayers.isEmpty() || part.nativeColorProperty==null || part.shaderId==0L ||
        (only!=null && authoredPropOf==null) || playback.actor!==playback.driver || playback.actor.exMaterials!=null ||
        part.texture?.format==RigTexture.ENCODED || base.size!=4 || !(authoredPropOf ?: playback).edits.exEffects ||
        (part.nativeColorProperty=="_Tint" && playback.edits.faceDonor!=null))return base
    val time=if(sync)seconds else 0f
    if(time<0f || time>=cut.duration)return base
    var current=base
    for(layer in cut.colorLayers){
        var total=0f
        var delta:FloatArray?=null
        for((clip,animation) in layer){
            if(!clip.activeAt(time))continue
            val weight=clip.weight(time)
            if(weight<=0f)continue
            if(!weight.isFinite())return base
            total+=weight
            val columns=animation.localColors?.columns(mesh.node,part) ?: continue
            for(i in 0..(if(part.opaque)2 else 3)){
                val column=columns[i]
                if(column==-1)continue
                if(column<0)return base
                val value=try {animation.nativeColorSample(column,clip.local(time))}
                    catch(_:IndexOutOfBoundsException){return base}
                // HDR and invalid values require a different renderer.
                if(value !in 0f..1f)return base
                val diff=delta ?: FloatArray(4).also {delta=it}
                diff[i]+=(value-current[i])*weight
            }
        }
        val result=delta ?: continue
        for(i in result.indices)result[i]=current[i]+result[i]/maxOf(1f,total)
        current=result
    }
    return current
}
