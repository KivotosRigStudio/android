package io.github.kivotos.studio

import android.opengl.GLES30.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal data class BloomSpec(val programs:JSONArray,val settings:JSONObject,val depthPrograms:JSONObject,val cameraPrograms:JSONObject)
internal fun linearChannel(v:Float)=when {
    v<=.04045f->v/12.92f
    v<1f->((v+.055f)/1.055f).pow(2.4f)
    else->v.pow(2.2f)
}

internal class ExBloom(private val spec:BloomSpec) {
    private class Target(val width:Int,val height:Int,val texture:Int,val fbo:Int,val depth:Int,val color1:Int)
    private val targets=mutableListOf<Target>()
    private val cameraTargets=mutableMapOf<String,Target>()
    private val cameraPrograms=mutableMapOf<String,Int>()
    private var resource:ExPostTracks?=null
    private val postTextures=mutableMapOf<String,Int>()
    private var x=0
    private var y=0
    private var levels=0
    private var scale=0f
    private val programs=IntArray(5)
    private fun shader(kind:Int,source:String):Int {
        val id=glCreateShader(kind)
        glShaderSource(id,"#version 300 es\n"+source);glCompileShader(id)
        val ok=IntArray(1);glGetShaderiv(id,GL_COMPILE_STATUS,ok,0)
        check(ok[0]!=0){glGetShaderInfoLog(id)}
        return id
    }
    init {
        val vs=shader(GL_VERTEX_SHADER,"precision highp float;out highp vec4 v1;void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);v1=p.xyxy;gl_Position=vec4(p*2.-1.,0.,1.);}")
        for(i in 1..4){
            var source=spec.programs.getString(i)
            if(i==4)source=source.replace("void main()","void compositeLinear()")+"\nvoid main(){compositeLinear();highp vec3 c=max(o0.rgb,vec3(0));o0.rgb=mix(c*12.92,1.055*pow(c,vec3(1./2.4))-.055,step(vec3(.0031308),c));}"
            val fs=shader(GL_FRAGMENT_SHADER,source)
            val p=glCreateProgram();glAttachShader(p,vs);glAttachShader(p,fs);glLinkProgram(p)
            val ok=IntArray(1);glGetProgramiv(p,GL_LINK_STATUS,ok,0);check(ok[0]!=0){glGetProgramInfoLog(p)}
            glDeleteShader(fs);programs[i]=p
        }
        glDeleteShader(vs)
    }
    private val half=glGetString(GL_EXTENSIONS).orEmpty().let {"GL_EXT_color_buffer_half_float" in it || "GL_EXT_color_buffer_float" in it}
    private fun target(w:Int,h:Int,depth:Boolean,secondColor:Boolean=false):Target {
        val id=IntArray(1)
        glGenTextures(1,id,0);val tex=id[0];glBindTexture(GL_TEXTURE_2D,tex)
        glTexStorage2D(GL_TEXTURE_2D,1,if(half)GL_RGBA16F else GL_RGBA8,w,h)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        glGenFramebuffers(1,id,0);val fbo=id[0];glBindFramebuffer(GL_FRAMEBUFFER,fbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,tex,0)
        var z=0
        if(depth){
            glGenTextures(1,id,0);z=id[0];glBindTexture(GL_TEXTURE_2D,z)
            glTexStorage2D(GL_TEXTURE_2D,1,GL_DEPTH_COMPONENT24,w,h)
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_TEXTURE_2D,z,0)
        }
        var color1=0
        if(secondColor){
            glGenTextures(1,id,0);color1=id[0];glBindTexture(GL_TEXTURE_2D,color1)
            glTexStorage2D(GL_TEXTURE_2D,1,if(half)GL_RGBA16F else GL_RGBA8,w,h)
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT1,GL_TEXTURE_2D,color1,0)
            glDrawBuffers(2,intArrayOf(GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1),0)
        }
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE){"EX 后处理帧缓冲不可用"}
        return Target(w,h,tex,fbo,z,color1)
    }
    fun begin(left:Int,top:Int,w:Int,h:Int){
        x=left;y=top
        if(targets.firstOrNull()?.let {it.width==w && it.height==h}!=true){
            clearTargets();targets+=target(w,h,true)
            val ratio=spec.settings.getDouble("anamorphicRatio").coerceIn(-1.0,1.0)
            var sw=max(1,(w/(2-max(0.0,-ratio))).toInt());var sh=max(1,(h/(2-max(0.0,ratio))).toInt())
            val spread=log2(max(sw,sh).toDouble())+min(10.0,spec.settings.getDouble("diffusion"))-10
            levels=floor(spread).toInt().coerceIn(1,16);scale=(.5+spread-floor(spread)).toFloat()
            repeat(levels){targets+=target(sw,sh,false);sw=max(1,sw/2);sh=max(1,sh/2)}
            for(i in levels-1 downTo 1){val t=targets[i];targets+=target(t.width,t.height,false)}
        }
        glBindFramebuffer(GL_FRAMEBUFFER,targets[0].fbo);glViewport(0,0,w,h)
    }
    val width get()=targets.first().width
    val height get()=targets.first().height
    fun copyScene(grab:Boolean):Pair<Int,Int>{
        val scene=targets.first()
        val copy=cameraTargets.getOrPut(if(grab)"grab" else "opaque"){
            if(grab)target(max(1,width/2),max(1,height/2),false) else target(width,height,true)
        }
        glBindFramebuffer(GL_READ_FRAMEBUFFER,scene.fbo)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER,copy.fbo)
        glBlitFramebuffer(0,0,width,height,0,0,copy.width,copy.height,
            if(grab)GL_COLOR_BUFFER_BIT else GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT,
            if(grab)GL_LINEAR else GL_NEAREST)
        glBindFramebuffer(GL_FRAMEBUFFER,scene.fbo)
        return copy.texture to copy.depth
    }
    fun finish(post:Map<String,Map<String,Float>>,projection:FloatArray?,lens:FloatArray?,vp:FloatArray,previous:FloatArray?,assets:ExPostTracks?,time:Float){
        if(resource!==assets){clearPostTextures();resource=assets}
        val settings=spec.settings
        glDisable(GL_DEPTH_TEST);glDepthMask(false);glDisable(GL_BLEND);glDisable(GL_CULL_FACE)
        val src=cameraPasses(targets[0],post,projection,lens,vp,previous,time)
        fun draw(pass:Int,out:Target?,main:Target,bloom:Target?=null){
            val p=programs[pass];glUseProgram(p)
            glBindFramebuffer(GL_FRAMEBUFFER,out?.fbo ?: 0)
            if(out!=null)glViewport(0,0,out.width,out.height) else glViewport(x,y,src.width,src.height)
            fun uniform(name:String,a:Float,b:Float=0f,c:Float=0f,d:Float=0f){glUniform4f(glGetUniformLocation(p,name),a,b,c,d)}
            fun texture(t:Target,name:String,unit:Int){
                glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,t.texture)
                glUniform1i(glGetUniformLocation(p,name),unit)
                uniform(name+"_TexelSize",1f/t.width,1f/t.height,t.width.toFloat(),t.height.toFloat())
            }
            texture(main,"_MainTex",0);if(bloom!=null)texture(bloom,"_BloomTex",1)
            val threshold=linearChannel(settings.getDouble("threshold").toFloat())
            val knee=threshold*settings.getDouble("softKnee").toFloat()+1e-5f
            uniform("_GlobalMipBias",0f,1f);uniform("_Threshold",threshold,threshold-knee,2*knee,.25f/knee)
            uniform("_Params",linearChannel(settings.getDouble("clamp").toFloat()))
            uniform("_SampleScale",scale);uniform("_Bloom_Settings",scale,if(settings.getBoolean("enabled"))2f.pow(settings.getDouble("intensity").toFloat()/10)-1 else 0f)
            val color=settings.getJSONArray("color")
            uniform("_Bloom_Color",linearChannel(color.getDouble(0).toFloat()),linearChannel(color.getDouble(1).toFloat()),linearChannel(color.getDouble(2).toFloat()),1f)
            glDrawArrays(GL_TRIANGLES,0,3)
        }
        var prev=src
        for(i in 1..levels){val t=targets[i];draw(if(i==1)1 else 2,t,prev);prev=t}
        for(i in levels-1 downTo 1){val t=targets[2*levels-i];draw(3,t,prev,targets[i]);prev=t}
        draw(4,null,src,prev)
        glActiveTexture(GL_TEXTURE0);glEnable(GL_DEPTH_TEST);glDepthMask(true);glEnable(GL_BLEND)
    }
    private fun cameraProgram(name:String):Int = cameraPrograms.getOrPut(name) {
        val motion=name.startsWith("Camera Motion Blur")
        val mx=name.startsWith("mx/")
        val varying=when{mx->"studioUV";name=="Panini"->"uv";name=="Camera composite"->"coord";else->"v1"}
        val type=if(motion)"vec4" else "vec2"
        val value=if(motion)"vec4(p.x,1.-p.y,p)" else "p"
        val vertex=shader(GL_VERTEX_SHADER,"precision highp float;out highp $type $varying;void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);$varying=$value;gl_Position=vec4(p*2.-1.,0.,1.);}")
        val fragment=when{mx->requireNotNull(resource).shaders.getValue(name.substringAfter('/'));spec.cameraPrograms.has(name)->spec.cameraPrograms.getString(name);else->spec.depthPrograms.getString(name)}
        val pixel=shader(GL_FRAGMENT_SHADER,fragment)
        val program=glCreateProgram()
        glAttachShader(program,vertex);glAttachShader(program,pixel);glLinkProgram(program)
        glDeleteShader(vertex);glDeleteShader(pixel)
        val ok=IntArray(1)
        glGetProgramiv(program,GL_LINK_STATUS,ok,0)
        check(ok[0]!=0){name+" · "+glGetProgramInfoLog(program)}
        program
    }

    private fun postTexture(key:String,wrapS:Int=GL_CLAMP_TO_EDGE,wrapT:Int=wrapS,fill:()->Unit):Int=postTextures.getOrPut(key){
        val ids=IntArray(1);glGenTextures(1,ids,0);glBindTexture(GL_TEXTURE_2D,ids[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,wrapS);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,wrapT)
        fill();ids[0]
    }
    private fun imageFile(file:java.io.File){
        val image=android.graphics.BitmapFactory.decodeFile(file.path,android.graphics.BitmapFactory.Options().apply {inPremultiplied=false})
        try {android.opengl.GLUtils.texImage2D(GL_TEXTURE_2D,0,image,0)} finally {image.recycle()}
    }
    private fun clearPostTextures(){
        if(postTextures.isNotEmpty())glDeleteTextures(postTextures.size,postTextures.values.toIntArray(),0)
        postTextures.clear()
    }
    private fun cameraPasses(source:Target,post:Map<String,Map<String,Float>>,projection:FloatArray?,lens:FloatArray?,vp:FloatArray,previous:FloatArray?,seconds:Float):Target {
        val dof=post["dof"].orEmpty()
        val mode=dof["mode"]?.toInt()
        val chromatic=post["chromatic"].orEmpty()
        if(post.isEmpty())return source
        val w=source.width
        val h=source.height
        val halfW=max(1,w/2)
        val halfH=max(1,h/2)
        fun buffer(name:String,small:Boolean=false,mrt:Boolean=false)=cameraTargets.getOrPut(name){
            target(if(small)halfW else w,if(small)halfH else h,false,mrt)
        }
        var color=source
        val parameters=FloatArray(4)
        var kernel:FloatArray?=null
        val samplers=mutableMapOf<String,Int>()
        val vectors=mutableMapOf<String,FloatArray>()
        val scalars=mutableMapOf<String,Float>()
        fun draw(name:String,input:Int,output:Target,iw:Int=w,ih:Int=h){
            val program=cameraProgram(name)
            glUseProgram(program);glBindFramebuffer(GL_FRAMEBUFFER,output.fbo)
            glViewport(0,0,output.width,output.height)
            fun four(key:String,a:Float,b:Float,c:Float=0f,d:Float=0f){
                glUniform4f(glGetUniformLocation(program,key),a,b,c,d)
            }
            samplers["_BlitTexture"]=input
            var unit=0
            for((key,id) in samplers){
                val loc=glGetUniformLocation(program,key)
                if(loc<0)continue
                glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,id)
                glUniform1i(loc,unit++)
            }
            four("_SourceSize",w.toFloat(),h.toFloat(),1f/w,1f/h)
            four("_BlitTexture_TexelSize",1f/iw,1f/ih,iw.toFloat(),ih.toFloat())
            four("_GlobalMipBias",0f,1f);four("_DownSampleScaleFactor",.5f,.5f,2f,2f)
            four("_RTHandleScale",1f,1f,1f,1f);four("_BokehConstants",2f/h,4f/h)
            four("_CameraDepthTexture_TexelSize",1f/w,1f/h,w.toFloat(),h.toFloat())
            glUniform2f(glGetUniformLocation(program,"texel"),1f/w,1f/h)
            glUniform2f(glGetUniformLocation(program,"pixels"),w.toFloat(),h.toFloat())
            if(name.startsWith("Camera Motion Blur") && previous!=null){
                val inverse=FloatArray(16)
                android.opengl.Matrix.invertM(inverse,0,vp,0)
                val clip=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,2f,0f,0f,0f,-1f,1f)
                for((key,m) in listOf("unity_MatrixInvVP" to matrixProduct(inverse,clip),"_ViewProjM" to vp,"_PrevViewProjM" to previous))
                    glUniformMatrix4fv(glGetUniformLocation(program,key),1,false,m,0)
            }
            if(projection!=null){
                val near=projection[1];val far=projection[2]
                four("_ZBufferParams",1f-far/near,far/near,1f/far-1f/near,1f/near)
            }
            glUniform4fv(glGetUniformLocation(program,"_CoCParams"),1,parameters,0)
            kernel?.let { glUniform4fv(glGetUniformLocation(program,"_BokehKernel"),42,it,0) }
            for((key,v) in vectors)glUniform4fv(glGetUniformLocation(program,key),1,v,0)
            for((key,v) in scalars)glUniform1f(glGetUniformLocation(program,key),v)
            glDrawArrays(GL_TRIANGLES,0,3)
        }
        val resources=resource
        if(resources!=null && post.keys.any {it.startsWith("mx")}){
            var passIndex=0
            fun mx(family:String,keys:List<String>){
                samplers["stageImage"]=color.texture
                val output=buffer("mx"+(passIndex++%2))
                draw("mx/"+resources.shader(family,keys),color.texture,output)
                color=output
            }
            vectors["stageCrop"]=floatArrayOf(0f,0f,1f,1f)
            vectors["_Time"]=floatArrayOf(seconds/20,seconds,2*seconds,3*seconds)
            vectors["_ScreenParams"]=floatArrayOf(w.toFloat(),h.toFloat(),1f+1f/w,1f+1f/h)
            val glitch=post["mxGlitch"].orEmpty()
            val displacement=glitch["displacement"] ?: 0f
            val glitchMode=glitch["mode"] ?: 0f
            val amount=glitch["amount"] ?: 0f
            if(displacement>0 && (glitchMode==0f || amount>0)){
                vectors["_GlitchParamsA"]=floatArrayOf(displacement,(glitch["threshold"] ?: 0f).coerceIn(0f,1f),amount,glitch["noiseSpeed"] ?: 1f)
                vectors["_GlitchParamsB"]=floatArrayOf(glitch["shakePower"] ?: 0f,(glitch["activeRatio"] ?: 1f).coerceIn(0f,1f),0f,0f)
                mx("MXGlitch",when{glitchMode!=0f->listOf("_MX_POST_GLITCH_CHROMATIC_ABERRATION");glitch["horizontalMode"]==1f->emptyList();else->listOf("_MX_POST_GLITCH_VERTICAL")})
            }
            val blur=post["mxBlur"].orEmpty()
            val power=blur["blurPower"] ?: 0f
            if(power>0){
                val keys=mutableListOf<String>()
                if((blur["mode"] ?: 0f)!=0f){
                    val shake=blur["shakePower"] ?: 0f
                    val jitter=blur["jitterPower"] ?: .1f
                    vectors["_BlurParams"]=floatArrayOf(blur["center.x"] ?: .5f,blur["center.y"] ?: .5f,blur["startline"] ?: 0f,power)
                    vectors["_BlurShakePower"]=floatArrayOf(shake,0f,0f,0f)
                    vectors["_BlurJitterParams"]=floatArrayOf(blur["jitterScale"] ?: 100f,blur["jitterSharpness"] ?: 5f,blur["jitterIntensity"] ?: 3f,jitter)
                    if(blur["useShakeAnimation"]==1f && shake>0)keys+="_MX_POST_BLUR_DISTORION_ANIM"
                    if(blur["useJitter"]==1f && jitter>0)keys+="_MX_POST_BLUR_RADIAL_HQ"
                    mx("RadialFrag",keys)
                }else{
                    vectors["_BlurParams"]=floatArrayOf(0f,0f,0f,power)
                    val mask=blur["maskTexture"]?.let {resources.masks[it.toInt()]}
                    if(mask!=null){
                        fun wrap(n:Int)=when(n){0->GL_REPEAT;2->GL_MIRRORED_REPEAT;else->GL_CLAMP_TO_EDGE}
                        samplers["maskImage"]=postTexture(mask.second.path,wrap(mask.first.optInt("wrapU",1)),wrap(mask.first.optInt("wrapV",1))){imageFile(mask.second)}
                        keys+="_MX_POST_BLUR_USE_MASKTEX"
                    }
                    if((blur["quality"] ?: 0f)>0){mx("GaussianFragH",keys);mx("GaussianFragV",keys)}else mx("KawaseFrag",keys)
                }
            }
            val threshold=post["mxThreshold"].orEmpty()
            val vi=post["mxVignette"].orEmpty()
            val ca=post["mxChromatic"].orEmpty()
            val inverse=post["mxInverse"]?.get("use")==1f
            val ti=threshold["intensity"] ?: 0f;val ci=ca["intensity"] ?: 0f;val v=vi["intensity"] ?: 0f
            if(ti>0 || ci>0 || v>0 || inverse){
                val keys=mutableListOf<String>()
                if(inverse)keys+="_USE_INVERSE"
                if(ti>0)keys+="_USE_THRESHOLD"
                if(ci>0){keys+="_USE_CHROMATIC_ABERRATION";if((ca["mode"] ?: 0f)!=0f)keys+="_CHROMATIC_ABERRATION_DIR"}
                if(v>0 && vi["blend"]==1f)keys+="_VIGNETTE_ADDTIVE"
                if(v>0 && vi["blend"]==2f)keys+="_VIGNETTE_ALPHABLEND"
                val angle=Math.toRadians((ca["direction"] ?: 0f).toDouble())
                vectors["_ChromaticAberrationParams"]=floatArrayOf(cos(angle).toFloat(),sin(angle).toFloat(),ci,0f)
                vectors["_ThresholdParams"]=floatArrayOf(threshold["blend.x"] ?: threshold["min"] ?: 0f,threshold["blend.y"] ?: threshold["max"] ?: 1f,ti,0f)
                vectors["_ThresholColorA"]=FloatArray(4){threshold["colorA."+"rgba"[it]] ?: 1f}
                vectors["_ThresholColorB"]=FloatArray(4){threshold["colorB."+"rgba"[it]] ?: if(it==3)1f else 0f}
                vectors["_VignetteColor"]=FloatArray(4){vi["color."+"rgba"[it]] ?: if(it==3)1f else 0f}
                vectors["_VignetteParamsA"]=floatArrayOf(vi["center.x"] ?: .5f,vi["center.y"] ?: .5f,v*3,(vi["smoothness"] ?: .2f)*5)
                vectors["_VignetteParamsB"]=floatArrayOf(if(vi["rounded"]==1f)w.toFloat()/h else 1f,0f,0f,0f)
                mx("MXUberPost",keys)
            }
        }
        if((mode==1 || mode==2) && projection!=null){
            val coc=buffer("coc")
            val ping=buffer("ping",true)
            val pong=buffer("pong",true)
            val composite=buffer("focus")
            samplers["_CameraDepthTexture"]=source.depth
            samplers["_FullCoCTexture"]=coc.texture
            if(mode==2){
                val radius=min(.05f,14f/max(720,h))
                val aspect=halfH.toFloat()/halfW
                val focus=dof["focusDistance"] ?: 10f
                val focal=dof["focalLength"] ?: 50f
                val metres=focal/1000f
                parameters[0]=focus;parameters[1]=focal/(dof["aperture"] ?: 5.6f)*metres/(focus-metres)
                parameters[2]=radius;parameters[3]=aspect
                val blades=dof["bladeCount"] ?: 5f
                val curvature=dof["bladeCurvature"] ?: 1f
                val angle=Math.toRadians((dof["bladeRotation"] ?: 0f).toDouble())
                val sector=2*PI/blades
                val taps=FloatArray(42*4)
                var i=0
                for(ring in 1..3)for(j in 0 until 7*ring){
                    val phi=j*2*PI/(7*ring)
                    val local=phi-sector*floor(phi/sector+.5)
                    val r=(ring+1.0/7)/(3+1.0/7)*(cos(sector/2)/cos(local)).pow(1.0-curvature)*radius
                    val x=(r*cos(phi-angle)).toFloat()
                    taps[i++]=x;taps[i++]=(-r*sin(phi-angle)).toFloat();taps[i++]=r.toFloat();taps[i++]=x*aspect
                }
                kernel=taps
                draw("Bokeh Depth Of Field CoC",color.texture,coc)
                draw("Bokeh Depth Of Field Prefilter",color.texture,ping)
                draw("Bokeh Depth Of Field Blur",ping.texture,pong,halfW,halfH)
                draw("Bokeh Depth Of Field Post Blur",pong.texture,ping,halfW,halfH)
                samplers["_DofTexture"]=ping.texture
                draw("Bokeh Depth Of Field Composite",color.texture,composite)
            }else{
                val start=dof["gaussianStart"] ?: 10f
                parameters[0]=start;parameters[1]=max(start,dof["gaussianEnd"] ?: 30f)
                parameters[2]=min(2f,(dof["gaussianMaxRadius"] ?: 1f)*halfW/1080)
                val prefilter=buffer("gaussian",true,true)
                val suffix=if(dof["highQualitySampling"]==1f)" HQ" else ""
                draw("Gaussian Depth Of Field CoC",color.texture,coc)
                draw("Gaussian Depth Of Field Prefilter"+suffix,color.texture,prefilter)
                samplers["_HalfCoCTexture"]=prefilter.texture
                draw("Gaussian Depth Of Field Blur Horizontal",prefilter.color1,pong,halfW,halfH)
                draw("Gaussian Depth Of Field Blur Vertical",pong.texture,ping,halfW,halfH)
                samplers["_ColorTexture"]=ping.texture
                draw("Gaussian Depth Of Field Composite"+suffix,color.texture,composite)
            }
            color=composite
        }
        val motion=post["motion"].orEmpty()
        if((motion["intensity"] ?: 0f)>0 && previous!=null){
            val pass=listOf("Low","Medium","High")[(motion["quality"] ?: 0f).roundToInt().coerceIn(0,2)]
            val output=buffer("motion")
            samplers["_CameraDepthTexture"]=source.depth
            vectors["motionSettings"]=floatArrayOf(motion.getValue("intensity"),motion["clamp"] ?: .05f,0f,0f)
            draw("Camera Motion Blur - "+pass+" Quality",color.texture,output)
            color=output
        }
        val panini=post["panini"].orEmpty()
        val distance=panini["distance"] ?: 0f
        if(distance>0 && lens!=null){
            val output=buffer("panini")
            val y=1f/lens[5];val x=y*w/h
            val fit=(1+distance)/(1+distance*sqrt(1+x*x))
            vectors["params"]=floatArrayOf(x,y,distance,1+(fit-1)*(panini["cropToFit"] ?: 1f))
            vectors["cameraRect"]=floatArrayOf(0f,0f,1f,1f)
            samplers["image"]=color.texture
            draw("Panini",color.texture,output)
            color=output
        }
        val bloom=post["bloom"].orEmpty()
        val intensity=bloom["intensity"] ?: 0f
        if(intensity>0){
            val threshold=linearChannel(bloom["threshold"] ?: .9f)
            vectors["_Params"]=floatArrayOf(.05f+.9f*(bloom["scatter"] ?: .7f),bloom["clamp"] ?: 65472f,threshold,threshold*.5f)
            val scale=maxOf(1f,720f/h)
            val maximum=IntArray(1)
            glGetIntegerv(GL_MAX_TEXTURE_SIZE,maximum,0)
            var bw=(w*scale/2).toInt().coerceIn(1,maximum[0]);var bh=(h*scale/2).toInt().coerceIn(1,maximum[0])
            val levels=(floor(log2(max(bw,bh).toDouble())).toInt()-1).coerceIn(1,6)
            fun mip(name:String)=cameraTargets.getOrPut(name){target(bw,bh,false)}
            val down=ArrayList<Target>(levels)
            var prior=mip("bloomDown0")
            down+=prior
            draw("Bloom Prefilter",color.texture,prior)
            for(level in 1 until levels){
                bw=maxOf(1,bw/2);bh=maxOf(1,bh/2)
                val horizontal=mip("bloomUp"+level);val vertical=mip("bloomDown"+level)
                draw("Bloom Blur Horizontal",prior.texture,horizontal,prior.width,prior.height)
                draw("Bloom Blur Vertical",horizontal.texture,vertical,bw,bh)
                prior=vertical;down+=prior
            }
            for(level in levels-2 downTo 0){
                val high=down[level];bw=high.width;bh=high.height
                val up=mip("bloomUp"+level)
                samplers["_SourceTexLowMip"]=prior.texture
                draw("Bloom Upsample",high.texture,up,bw,bh)
                prior=up
            }
            samplers["sceneBloom"]=prior.texture
            val tint=FloatArray(3){linearChannel(bloom["tint."+"rgb"[it]] ?: 1f)}
            val luma=tint[0]*.2126729f+tint[1]*.7151522f+tint[2]*.072175f
            vectors["bloomTint"]=FloatArray(4){i->if(i==3)intensity else if(luma>0)tint[i]/luma else 1f}
        }
        if(intensity>0 || listOf("color","chromatic","distortion","vignette","split","ranges","mixer","curves","grain").any(post::containsKey)){
            val distortion=post["distortion"].orEmpty()
            val v=post["vignette"].orEmpty()
            val amt=distortion["intensity"] ?: 0f
            val theta=Math.toRadians(minOf(160.0,1.6*maxOf(1.0,100.0*abs(amt)))).toFloat()
            val angle=Math.toRadians((chromatic["direction"] ?: 0f).toDouble())
            vectors["crop"]=floatArrayOf(0f,0f,1f,1f)
            vectors["lens"]=floatArrayOf(amt,distortion["scale"] ?: 1f,theta,2*tan(theta/2))
            vectors["axes"]=floatArrayOf(maxOf(.0001f,distortion["xMultiplier"] ?: 1f),maxOf(.0001f,distortion["yMultiplier"] ?: 1f),distortion["center.x"] ?: .5f,distortion["center.y"] ?: .5f)
            vectors["chroma"]=floatArrayOf(chromatic["intensity"] ?: 0f,chromatic["mode"] ?: 0f,cos(angle).toFloat(),sin(angle).toFloat())
            vectors["vignette"]=floatArrayOf(v["center.x"] ?: .5f,v["center.y"] ?: .5f,3*(v["intensity"] ?: 0f),5*(v["smoothness"] ?: .2f))
            vectors["vignetteColor"]=floatArrayOf(v["color.r"] ?: 0f,v["color.g"] ?: 0f,v["color.b"] ?: 0f,if(v["rounded"]==1f)w.toFloat()/h else 1f)
            if(intensity<=0)vectors["bloomTint"]=FloatArray(4)
            scalars["exposure"]=post["color"]?.get("postExposure") ?: 0f
            val grain=post["grain"].orEmpty()
            val grainFile=resources?.grain?.get((grain["type"] ?: 0f).toInt())
            if(grainFile!=null && resources.offsets.size>=2){
                val i=2*(floor(seconds.coerceAtLeast(0f)*60.0+1e-6).toInt()%(resources.offsets.size/2))
                samplers["grainImage"]=postTexture(grainFile.path,GL_REPEAT){imageFile(grainFile)}
                vectors["grain"]=floatArrayOf(4*(grain["intensity"] ?: 0f),grain["response"] ?: .8f,resources.offsets[i],resources.offsets[i+1])
            }else vectors["grain"]=FloatArray(4)
            if(listOf("color","split","curves","ranges","mixer").any(post::containsKey)){
                val size=32
                val lut=cameraTargets.getOrPut("lut"){target(size*size,size,false)}
                val colorSettings=post["color"].orEmpty()
                val split=post["split"].orEmpty()
                val ranges=post["ranges"].orEmpty()
                val mixer=post["mixer"].orEmpty()
                vectors["_Lut_Params"]=floatArrayOf(size.toFloat(),.5f/(size*size),.5f/size,size.toFloat()/(size-1))
                vectors["_ColorBalance"]=floatArrayOf(1f,.9999993f,1.000003f,0f)
                vectors["_ColorFilter"]=FloatArray(4){if(it==3)0f else linearChannel(colorSettings["colorFilter."+"rgb"[it]] ?: 1f)}
                vectors["_HueSatCon"]=floatArrayOf((colorSettings["hueShift"] ?: 0f)/360,1+(colorSettings["saturation"] ?: 0f)/100,1+(colorSettings["contrast"] ?: 0f)/100,0f)
                vectors["_SplitShadows"]=FloatArray(4){if(it==3)(split["balance"] ?: 0f)/100 else split["shadows."+"rgb"[it]] ?: .5f}
                vectors["_SplitHighlights"]=FloatArray(4){if(it==3)0f else split["highlights."+"rgb"[it]] ?: .5f}
                vectors["_Lift"]=FloatArray(4)
                for(field in listOf("_Gain","_Gamma"))vectors[field]=floatArrayOf(1f,1f,1f,0f)
                for(field in listOf("shadows","midtones","highlights")){
                    val gain=ranges[field+".w"] ?: 0f
                    val offset=gain*if(gain<0)1 else 4
                    vectors["_"+field.replaceFirstChar {it.uppercaseChar()}]=FloatArray(4){if(it==3)0f else maxOf(0f,linearChannel(ranges[field+"."+"xyz"[it]] ?: 1f)+offset)}
                }
                vectors["_ShaHiLimits"]=floatArrayOf(ranges["shadowsStart"] ?: 0f,ranges["shadowsEnd"] ?: .3f,ranges["highlightsStart"] ?: .55f,ranges["highlightsEnd"] ?: 1f)
                val channels=listOf("Red","Green","Blue")
                for(channel in channels)vectors["_ChannelMixer"+channel]=FloatArray(4){i->
                    if(i==3)0f else (mixer[channel.lowercase()+"Out"+channels[i]+"In"] ?: if(channels[i]==channel)100f else 0f)/100
                }
                for(key in listOf("Master","Red","Green","Blue","HueVsHue","HueVsSat","LumVsSat","SatVsSat")){
                    val index=post["curves"]?.get(key.replaceFirstChar {it.lowercaseChar()})?.toInt()
                    val curve=index?.let {resources?.curves?.get(it)}
                    val ramp=key=="Master" || key in channels
                    val textureKey=if(curve!=null)"curve"+index else if(ramp)"ramp" else "flat"
                    samplers["_Curve"+key]=postTexture(textureKey){
                        val values=curve ?: FloatArray(128){if(ramp)it/128f else .5f}
                        val data=java.nio.ByteBuffer.allocateDirect(values.size*4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
                        data.put(values);data.rewind()
                        glTexImage2D(GL_TEXTURE_2D,0,GL_R16F,128,1,0,GL_RED,GL_FLOAT,data)
                    }
                }
                draw("Color LUT",color.texture,lut)
                samplers["gradeTable"]=lut.texture;scalars["useGrade"]=1f;scalars["gradeSize"]=size.toFloat()
            }else scalars["useGrade"]=0f
            samplers["image"]=color.texture
            val output=buffer("cameraComposite")
            draw("Camera composite",color.texture,output)
            color=output
        }
        return color
    }
    private fun clearTargets(){
        for(t in targets+cameraTargets.values){
            glDeleteFramebuffers(1,intArrayOf(t.fbo),0)
            glDeleteTextures(3,intArrayOf(t.texture,t.depth,t.color1),0)
        }
        targets.clear();cameraTargets.clear()
    }
    fun close(){clearTargets();clearPostTextures();programs.filter {it!=0}.forEach(::glDeleteProgram);cameraPrograms.values.forEach(::glDeleteProgram)}
}
