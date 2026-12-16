package io.github.kivotos.studio


/** A material is a resolved local PPtr with an understood color pass.
 * Neither a material name nor the existence of _MainTex alone proves that
 * the shader is unlit. Unknown distortion / grab / mesh passes stay in Unity. */
internal class LocalParticleMaterial(
    val image:RigTexture,val filter:Int,val wrapU:Int,val wrapV:Int,val srgb:Boolean,
    val color:FloatArray,val uv:FloatArray,val queue:Int,val source:Int,val destination:Int,
    val sourceAlpha:Int,val destinationAlpha:Int,val depthTest:Int,val premultiply:Boolean,
    val cutoff:Float,val gain:Float,val redMask:Boolean=false
)

private val simpleParticleKeywords=setOf("_SURFACE_TYPE_TRANSPARENT","_ALPHATEST_ON",
    "_ALPHAPREMULTIPLY_ON","_RECEIVE_SHADOWS_OFF","_SPECULARHIGHLIGHTS_OFF","_ENVIRONMENTREFLECTIONS_OFF")
private val legacyAlpha=setOf("Particles/Alpha Blended","Legacy Shaders/Particles/Alpha Blended")
private val legacyAdd=setOf("Particles/Additive","Legacy Shaders/Particles/Additive")
private const val dsfxAlpha="DSFX/FX_SHADER_AlphaBlend_0"
private const val urpUnlit="Universal Render Pipeline/Particles/Unlit"

internal class LocalParticleBudget:IllegalArgumentException("粒子已超出工作台单镜头预算")
internal fun particleBudget(fits:Boolean){if(!fits)throw LocalParticleBudget()}

private fun Any?.particleInt():Int {
    val raw=(this as Number).toFloat()
    require(raw.isFinite() && raw.toInt().toFloat()==raw)
    return raw.toInt()
}

private class ParticleShader(val name:String,val state:Map<String,Any>,val defaults:Map<String,Map<String,Any>>,
                             val queue:Int)
private class ParticleTexture(val image:RigTexture,val filter:Int,val wrapU:Int,val wrapV:Int,val srgb:Boolean)

internal class LocalParticleMaterials(private val lib:UnityLibrary) {
    private val reader=ActorReader(lib)
    private val images=mutableMapOf<UnityObject,ParticleTexture>()
    private val shaders=mutableMapOf<UnityObject,ParticleShader?>()
    private val definitions=mutableMapOf<UnityObject,LocalParticleMaterial?>()
    private var texels=0L

    private fun texture(obj:UnityObject):ParticleTexture=images.getOrPut(obj){
        require(obj.classId==28)
        particleBudget(obj.serializedBytes<=50_335_744 && images.size<48)
        val fields=obj.fields()
        val width=fields.i("m_Width")
        val height=fields.i("m_Height")
        val format=fields.i("m_TextureFormat")
        require(width>0 && height>0 && (format==4 || format in 48..59))
        particleBudget(width<=4096 && height<=4096)
        val next=texels+width.toLong()*height
        particleBudget(next<=12_582_912L)
        val settings=fields["m_TextureSettings"].fields()
        val u=settings.i("m_WrapU")
        val v=settings.i("m_WrapV")
        val filtering=settings.i("m_FilterMode")
        require(u in 0..2 && v in 0..2 && filtering in 0..2)
        val stream=fields["m_StreamData"].fields()
        val n=if(stream.i("size")>0)stream.i("size") else (fields["image data"] as ByteArray).size
        require(n>0)
        particleBudget(n<=50_331_648)
        val image=reader.texture(obj,fields)
        val block=image.astcBlock
        val required=if(block==0)width*height*4 else ((width+block-1)/block)*((height+block-1)/block)*16
        require(image.pixels.size>=required)
        texels=next
        ParticleTexture(image,filtering,u,v,fields.i("m_ColorSpace")==1)
    }

    private fun shader(obj:UnityObject):ParticleShader? {
        if(obj in shaders)return shaders[obj]
        if(obj.classId!=48)return null
        particleBudget(shaders.size<64 && obj.serializedBytes<=16_777_216)
        val result=optionalLampInfo {
            val parsed=obj.fields()["m_ParsedForm"].fields()
            val name=parsed["m_Name"] as String
            require(name==urpUnlit || name==dsfxAlpha || name in legacyAdd || name in legacyAlpha ||
                name=="Unlit/Transparent" || name=="Mobile/Particles/Additive")
            val sub=parsed["m_SubShaders"].rows().first()
            val states=sub["m_Passes"].rows().mapNotNull {it["m_State"]?.fields()}
            val state=states.firstOrNull {(it["m_Name"] as? String) in setOf("ForwardLit","Forward","Universal Forward","ParticlesUnlit","")}
                ?: states.singleOrNull() ?: return@optionalLampInfo null
            val defaults=parsed["m_PropInfo"].fields()["m_Props"].rows().associateBy {it["m_Name"] as String}
            val tags=sub["m_Tags"]?.fields()?.get("tags")?.rows().orEmpty()
            val tag=tags.firstOrNull {(it["first"] as? String)?.equals("queue",true)==true}?.get("second") as? String
            val queue=if(tag==null)3000 else {
                val match=Regex("""(Transparent|Overlay|Geometry|AlphaTest|Background)([+-]\d+)?""",
                    RegexOption.IGNORE_CASE).matchEntire(tag) ?: return@optionalLampInfo null
                val base=when(match.groupValues[1].lowercase()){
                    "transparent"->3000;"overlay"->4000;"geometry"->2000;"alphatest"->2450;else->1000
                }
                base+(match.groupValues[2].toIntOrNull() ?: 0)
            }
            ParticleShader(name,state,defaults,queue)
        }
        shaders[obj]=result
        return result
    }

    fun read(renderer:UnityObject,fields:Map<String,Any>):LocalParticleMaterial? {
        val slots=fields["m_Materials"].rows()
        // The original includes null-only anchor systems. Do not synthesize
        // a billboard in their place or silently pick one non-null subpass.
        if(slots.isEmpty() || slots.all {it["m_PathID"]==0L && it["m_FileID"]==0})return null
        // ParticleSystemRenderer reserves the second material for trails.
        require(slots.size==1 || slots.size==2 && slots[1]["m_PathID"]==0L && slots[1]["m_FileID"]==0)
        val obj=requireNotNull(lib.resolve(renderer.asset,slots.first()))
        require(obj.classId==21)
        if(obj in definitions)return requireNotNull(definitions[obj])
        particleBudget(definitions.size<128 && obj.serializedBytes<=524_288)
        definitions[obj]=null
        val material=obj.fields()
        val program=requireNotNull(lib.resolve(obj.asset,material["m_Shader"].fields())?.let(::shader))
        val urp=program.name==urpUnlit
        val dsfx=program.name==dsfxAlpha
        val legacy=program.name in legacyAdd || program.name in legacyAlpha
        val keywords=(material["m_ValidKeywords"] as? List<*>)?.map {it as String}
            ?: (material["m_ShaderKeywords"] as? String)?.split(' ')?.filter {it.isNotEmpty()}.orEmpty()
        require(keywords.all {it in simpleParticleKeywords})
        val props=material["m_SavedProperties"].fields()
        fun entries(name:String):Map<String,Any> {
            val list=props[name]?.rows().orEmpty()
            return list.associate {it["first"] as String to it.getValue("second")}.also {require(it.size==list.size)}
        }
        val floats=entries("m_Floats")+entries("m_Ints")
        fun property(name:String)=floats[name] ?: program.defaults[name]?.get("m_DefValue_0_")
        fun state(data:Map<String,Any>,key:String):Int {
            val field=data[key].fields()
            val dynamic=(field["name"] as? String)?.takeIf {it.isNotBlank() && it!="<noninit>"}
            return (if(dynamic==null)field["val"] else property(dynamic)).particleInt()
        }
        val pass=program.state
        val blend=pass["rtBlend0"].fields()
        val src=state(blend,"srcBlend")
        val dst=state(blend,"destBlend")
        val srcAlpha=state(blend,"srcBlendAlpha")
        val dstAlpha=state(blend,"destBlendAlpha")
        val depth=state(pass,"zTest")
        require(state(blend,"blendOp")==0 && state(blend,"blendOpAlpha")==0)
        require(state(pass,"zWrite")==0 && depth in setOf(0,2,4,8))
        require(src in setOf(1,5) && dst in setOf(1,10) && srcAlpha in setOf(0,1,5) && dstAlpha in setOf(0,1,10))
        val queue=material.i("m_CustomRenderQueue").takeIf {it>=0} ?: program.queue
        require(queue in 2501..5000)
        val premultiplied="_ALPHAPREMULTIPLY_ON" in keywords
        require((src==1)==premultiplied)
        if(urp){
            for(name in listOf("_ColorMode","_SoftParticlesEnabled","_CameraFadingEnabled","_DistortionEnabled",
                    "_FlipbookBlending","_AlphaToMask","_EmissionEnabled")){
                require((property(name) as? Number)?.toFloat()?.let {it==0f}!=false)
            }
            require((property("_Surface") as Number).toFloat()==1f)
        }
        if(dsfx)require(property("_Custom_Data_Offset_Use").particleInt()==0)
        val texKey=when{dsfx->"_Texture";urp->"_BaseMap";else->"_MainTex"}
        val textureProperties=entries("m_TexEnvs")
        val map=textureProperties[texKey].fields()
        val image=texture(requireNotNull(lib.resolve(obj.asset,map["m_Texture"].fields())))
        val uv=map.vector("m_Scale","xy")+map.vector("m_Offset","xy")
        require(uv.all {it.isFinite()})
        val colors=entries("m_Colors")
        val colorKey=when{dsfx->"_Color";legacy->"_TintColor";else->"_BaseColor"}
        val tint=if(!urp && !legacy && !dsfx)floatArrayOf(1f,1f,1f,1f) else {
            val value=colors[colorKey]
            if(value!=null)FloatArray(4){value.fields().f("rgba"[it].toString())}
            else FloatArray(4){program.defaults.getValue(colorKey).f("m_DefValue_"+it+"_")}
        }
        require(tint.all {it.isFinite() && it>=0f})
        val cutoff=if("_ALPHATEST_ON" in keywords)(property("_Cutoff") as Number).toFloat() else 0f
        require(cutoff in 0f..1f)
        val gain=when{
            dsfx->(property("_Multiply") as Number).toFloat()
            legacy || program.name=="Mobile/Particles/Additive"->2f
            else->1f
        }
        val result=LocalParticleMaterial(image.image,image.filter,image.wrapU,image.wrapV,image.srgb,tint,uv,
            queue,src,dst,srcAlpha,dstAlpha,depth,premultiplied,cutoff,gain,dsfx && property("_RGBRGBA").particleInt()==0)
        definitions[obj]=result
        return result
    }
}
