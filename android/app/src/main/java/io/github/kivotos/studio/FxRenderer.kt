package io.github.kivotos.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import org.json.JSONObject
import java.io.File
import kotlin.math.*

internal class FxRenderer {
    private data class Uniform(val at:Int,val type:Int)
    private data class Material(val program:Int,val uniforms:Map<String,Uniform>)
    private data class Upload(val section:FxSection,val geometry:FxGeometry,val buffer:Int)
    private val uploads=mutableMapOf<NativeFx,Upload>()
    private val programs=mutableMapOf<JSONObject,Material>()
    private val textures=mutableMapOf<File,Int>()
    private val identity=FloatArray(16){if(it%5==0)1f else 0f}
    private var neutralDepth=0
    private var scene:ExBloom?=null
    private var opaque:Pair<Int,Int>?=null
    private var grab=0
    fun beginFrame(target:ExBloom?){
        scene=target
        opaque=null
        grab=0
    }
    private fun depthTexture():Int {
        if(neutralDepth!=0)return neutralDepth
        neutralDepth=IntArray(1).also {glGenTextures(1,it,0)}[0]
        glBindTexture(GL_TEXTURE_2D,neutralDepth)
        val far=java.nio.ByteBuffer.allocateDirect(4).putInt(-1).apply {rewind()}
        glTexImage2D(GL_TEXTURE_2D,0,GL_DEPTH_COMPONENT24,1,1,0,GL_DEPTH_COMPONENT,GL_UNSIGNED_INT,far)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_COMPARE_MODE,GL_COMPARE_REF_TO_TEXTURE)
        return neutralDepth
    }
    private var vao=0
    private val semantics=listOf("in_POSITION0","in_NORMAL0","in_TANGENT0","in_COLOR0","in_TEXCOORD0","in_TEXCOORD1","in_TEXCOORD2","in_TEXCOORD3")

    private fun material(def:JSONObject)=programs.getOrPut(def) {
        val source=def.getJSONObject("program")
        fun compile(kind:Int,key:String):Int {
            val id=glCreateShader(kind)
            glShaderSource(id,"#version 300 es\n"+source.getString(key))
            glCompileShader(id)
            val ok=IntArray(1);glGetShaderiv(id,GL_COMPILE_STATUS,ok,0)
            check(ok[0]!=0){"${def.optString("shader")} · ${glGetShaderInfoLog(id)}"}
            return id
        }
        val vs=compile(GL_VERTEX_SHADER,"vertex")
        val fs=compile(GL_FRAGMENT_SHADER,"fragment")
        val id=glCreateProgram()
        glAttachShader(id,vs);glAttachShader(id,fs)
        semantics.forEachIndexed {i,name->glBindAttribLocation(id,i,name)}
        glLinkProgram(id);glDeleteShader(vs);glDeleteShader(fs)
        val ok=IntArray(1);glGetProgramiv(id,GL_LINK_STATUS,ok,0)
        check(ok[0]!=0){"${def.optString("shader")} · ${glGetProgramInfoLog(id)}"}
        glGetProgramiv(id,GL_ACTIVE_UNIFORMS,ok,0)
        val uniforms=buildMap {
            for(i in 0 until ok[0]) {
                val type=IntArray(1)
                val name=glGetActiveUniform(id,i,IntArray(1),0,type,0)
                put(name.removeSuffix("[0]"),Uniform(glGetUniformLocation(id,name),type[0]))
            }
        }
        Material(id,uniforms)
    }

    fun bitmap(file:File,settings:JSONObject)=textures.getOrPut(file) {
        val options=BitmapFactory.Options().apply {inPremultiplied=false;inPreferredConfig=Bitmap.Config.ARGB_8888}
        val image=requireNotNull(BitmapFactory.decodeFile(file.path,options))
        val width=image.width;val height=image.height
        val size=image.rowBytes
        val pixels=java.nio.ByteBuffer.allocateDirect(image.byteCount)
        image.copyPixelsToBuffer(pixels);image.recycle()
        val top=ByteArray(size);val bottom=ByteArray(size)
        for(y in 0 until height/2){
            val t=y*size;val b=(height-1-y)*size
            pixels.position(t);pixels.get(top);pixels.position(b);pixels.get(bottom)
            pixels.position(t);pixels.put(bottom);pixels.position(b);pixels.put(top)
        }
        pixels.rewind()
        val ids=IntArray(1);glGenTextures(1,ids,0);glBindTexture(GL_TEXTURE_2D,ids[0])
        glPixelStorei(GL_UNPACK_ROW_LENGTH,size/4)
        glTexImage2D(GL_TEXTURE_2D,0,if(settings.optBoolean("srgb"))GL_SRGB8_ALPHA8 else GL_RGBA8,width,height,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
        glPixelStorei(GL_UNPACK_ROW_LENGTH,0)
        val filter=if(settings.optInt("filter",1)==0)GL_NEAREST else GL_LINEAR
        val minFilter=if(settings.optInt("mipCount",1)>1){
            glGenerateMipmap(GL_TEXTURE_2D)
            when(settings.optInt("filter",1)){0->GL_NEAREST_MIPMAP_NEAREST;1->GL_LINEAR_MIPMAP_NEAREST;else->GL_LINEAR_MIPMAP_LINEAR}
        }else filter
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,minFilter);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,filter)
        fun wrap(axis:String)=when(settings.optInt(axis)){1->GL_CLAMP_TO_EDGE;2->GL_MIRRORED_REPEAT;3->GL_CLAMP_TO_EDGE;else->GL_REPEAT}
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,wrap("wrapU"));glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,wrap("wrapV"))
        ids[0]
    }
    private fun blend(value:Int)=when(value){0->GL_ZERO;1->GL_ONE;2->GL_DST_COLOR;3->GL_SRC_COLOR;4->GL_ONE_MINUS_DST_COLOR;5->GL_SRC_ALPHA;6->GL_ONE_MINUS_SRC_COLOR;7->GL_DST_ALPHA;8->GL_ONE_MINUS_DST_ALPHA;9->GL_SRC_ALPHA_SATURATE;else->GL_ONE_MINUS_SRC_ALPHA}
    private fun equation(value:Int)=when(value){1->GL_FUNC_SUBTRACT;2->GL_FUNC_REVERSE_SUBTRACT;3->GL_MIN;4->GL_MAX;else->GL_FUNC_ADD}
    private fun state(d:JSONObject) {
        val z=d.optInt("depthTest",4)
        if(z==0)glDisable(GL_DEPTH_TEST) else {
            glEnable(GL_DEPTH_TEST)
            glDepthFunc(intArrayOf(GL_ALWAYS,GL_NEVER,GL_LESS,GL_EQUAL,GL_LEQUAL,GL_GREATER,GL_NOTEQUAL,GL_GEQUAL,GL_ALWAYS)[z])
        }
        glDepthMask(d.optBoolean("depthWrite"))
        when(d.optInt("cull")){1,2->{glEnable(GL_CULL_FACE);glFrontFace(GL_CCW);glCullFace(if(d.optInt("cull")==1)GL_FRONT else GL_BACK)};else->glDisable(GL_CULL_FACE)}
        glEnable(GL_BLEND)
        val src=d.optInt("sourceBlend",1);val dst=d.optInt("destBlend",0)
        glBlendFuncSeparate(blend(src),blend(dst),blend(d.optInt("sourceBlendAlpha",src)),blend(d.optInt("destBlendAlpha",dst)))
        glBlendEquationSeparate(equation(d.optInt("blendOp")),equation(d.optInt("blendOpAlpha")))
    }
    fun bind(pack:NativeFx,def:JSONObject,seconds:Float,vp:FloatArray,lights:Map<String,FloatArray>,diffuse:Int=0,
             face:FaceSample?=null,eyes:Int=0,mouth:Int=0) {
        val m=material(def)
        val targetScene=scene
        if(opaque==null && ("_CameraDepthTexture" in m.uniforms || "_CameraOpaqueTexture" in m.uniforms)){
            opaque=targetScene?.copyScene(false)
        }
        glUseProgram(m.program)
        if("exEyeOptions" in m.uniforms)bindEyeSource(m.program,face)
        val floats=def.optJSONObject("floats");val vectors=def.optJSONObject("vectors");val tex=def.optJSONObject("textures")
        var unit=0
        for((name,u) in m.uniforms){
            val at=u.at
            if(at<0)continue
            val light=if(name=="_MouthTileTex_ST" && face?.transform!=null)face.transform else lights[name]
            if(light!=null){
                when(u.type){
                    GL_FLOAT->glUniform1f(at,light[0])
                    GL_FLOAT_VEC2->glUniform2fv(at,1,light,0)
                    GL_FLOAT_VEC4->if(light.size<4)glUniform4fv(at,1,light.copyOf(4),0) else glUniform4fv(at,light.size/4,light,0)
                    GL_FLOAT_VEC3->glUniform3fv(at,1,light,0)
                }
                continue
            }
            when(name){
                "hlslcc_mtx4x4unity_MatrixVP"->{glUniform4fv(at,4,vp,0);continue}
                "hlslcc_mtx4x4unity_ObjectToWorld","hlslcc_mtx4x4unity_WorldToObject"->{glUniform4fv(at,4,identity,0);continue}
                "_Time"->{glUniform4f(at,seconds/20,seconds,seconds*2,seconds*3);continue}
                "_TimeParameters"->{glUniform4f(at,seconds,sin(seconds),cos(seconds),0f);continue}
                "_GlobalMipBias"->{glUniform2f(at,0f,1f);continue}
                "_RTHandleScale"->{glUniform4f(at,1f,1f,1f,1f);continue}
                "_ScaledScreenParams","_ScreenParams","_CameraDepthTexture_TexelSize","_CameraOpaqueTexture_TexelSize"->{
                    val w=targetScene?.width?.toFloat() ?: continue
                    val h=targetScene.height.toFloat()
                    if(name.endsWith("_TexelSize"))glUniform4f(at,1/w,1/h,w,h)
                    else glUniform4f(at,w,h,1+1/w,1+1/h)
                    continue
                }
            }
            when(u.type){
                GL_FLOAT->if(floats?.has(name)==true)glUniform1f(at,floats.getDouble(name).toFloat())
                GL_BOOL,GL_INT->if(floats?.has(name)==true)glUniform1i(at,floats.getDouble(name).toInt())
                GL_FLOAT_VEC2,GL_FLOAT_VEC3,GL_FLOAT_VEC4->{
                    val v=vectors?.optJSONArray(name) ?: continue
                    val a=FloatArray(4){v.optDouble(it,0.0).toFloat()}
                    when(u.type){GL_FLOAT_VEC2->glUniform2fv(at,1,a,0);GL_FLOAT_VEC3->glUniform3fv(at,1,a,0);else->glUniform4fv(at,1,a,0)}
                }
                GL_SAMPLER_2D,GL_SAMPLER_2D_SHADOW,GL_SAMPLER_CUBE->{
                    glActiveTexture(GL_TEXTURE0+unit)
                    val texture=pack.textures[tex?.optString(name)]
                    val target=if(u.type==GL_SAMPLER_CUBE)GL_TEXTURE_CUBE_MAP else GL_TEXTURE_2D
                    val image=when {
                        u.type==GL_SAMPLER_2D_SHADOW->depthTexture()
                        name=="_MainTex" && diffuse!=0->diffuse
                        name=="exDonorEyes"->eyes
                        name=="_MouthTileTex" && mouth!=0->mouth
                        name=="_GrabPassTexture"->grab
                        name=="_CameraDepthTexture"->opaque?.second ?: 0
                        name=="_CameraOpaqueTexture"->opaque?.first ?: 0
                        texture!=null && target==GL_TEXTURE_2D->bitmap(texture.second,texture.first)
                        else->0
                    }
                    glBindTexture(target,image)
                    glUniform1i(at,unit++)
                }
            }
        }
        state(def)
    }
    private fun upload(pack:NativeFx,frame:Int):Upload {
        val section=pack.sections.firstOrNull {frame<it.end} ?: pack.sections.last()
        val previous=uploads[pack]
        if(previous?.section==section)return previous
        val geometry=FxGeometry(section.file)
        val buffer=previous?.buffer ?: IntArray(1).also {glGenBuffers(1,it,0)}[0]
        glBindBuffer(GL_ARRAY_BUFFER,buffer)
        glBufferData(GL_ARRAY_BUFFER,geometry.vertices.capacity(),geometry.vertices,GL_STATIC_DRAW)
        return Upload(section,geometry,buffer).also {uploads[pack]=it}
    }
    fun draw(packs:List<NativeFx>,seconds:Float,vp:FloatArray,foreground:Boolean,original:Boolean,lights:Map<String,FloatArray>):Boolean {
        var primaryVisible=false
        if(vao==0)vao=IntArray(1).also {glGenVertexArrays(1,it,0)}[0]
        glBindVertexArray(vao)
        try {
            data class Command(val pack:NativeFx,val upload:Upload,val material:JSONObject,val draw:org.json.JSONArray,val order:Double,val grabOnly:Boolean)
            val commands=ArrayList<Command>()
            for(pack in packs){
                val frame=(seconds*pack.fps).roundToInt()
                val up=upload(pack,frame)
                val draws=up.geometry.frames.getJSONArray((frame-up.section.start).coerceIn(0,up.geometry.frames.length()-1))
                for(i in 0 until draws.length()) {
                    val draw=draws.getJSONArray(i);val track=pack.tracks.getJSONObject(draw.getInt(0))
                    val mask=pack.cameraMask
                    if(track.optInt("shadowCasting")==3)continue
                    if(mask!=null && track.has("layer") && (mask and (1 shl track.getInt("layer")))==0)continue
                    if(original && track.optString("cinematicActor")=="primary" && up.geometry.views[draw.getInt(1)][1]>0)primaryVisible=true
                    if(!original && (track.has("cinematicActor") || track.getString("name") in pack.original))continue
                    val def=pack.materials.getJSONObject(track.getString("material"))
                    val queue=def.optInt("renderQueue",3000)
                    val grabOnly=def.optString("shader")=="DSFX/FX_SHADER_GrabPassDistortion"
                    if(grabOnly && (!pack.grab || scene==null))continue
                    if((grabOnly || queue>2500)!=foreground)continue
                    var sort=track.optDouble("sort",0.0)
                    if(pack.layered && queue==3000 && abs(sort)>2500)sort=sign(sort)*(5000-6250000/abs(sort))
                    val order=(queue-3000)*1000000.0+track.optDouble("order",0.0)*10000-sort
                    commands+=Command(pack,up,def,draw,order,grabOnly)
                }
            }
            commands.sortWith(compareBy<Command> {it.grabOnly}.thenBy {it.order})
            if(foreground){
                opaque=null
                if(commands.any {val uniforms=material(it.material).uniforms
                    "_CameraDepthTexture" in uniforms || "_CameraOpaqueTexture" in uniforms})opaque=scene?.copyScene(false)
            }
            for(command in commands){
                val (pack,up,def,draw)=command
                if(command.grabOnly && grab==0)grab=requireNotNull(scene).copyScene(true).first
                bind(pack,def,seconds,vp,lights)
                if(command.grabOnly){glDisable(GL_DEPTH_TEST);glDepthMask(false)}
                glBindBuffer(GL_ARRAY_BUFFER,up.buffer);glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,up.buffer)
                val views=up.geometry.views
                val count=views[draw.getInt(3)][1]/12
                if(count<=0)continue
                val streams=IntArray(8){-1}
                for(j in 2 until draw.length() step 2)streams[draw.getInt(j)]=draw.getInt(j+1)
                for(j in 0..7){
                    if(j>4 && streams[j]<0)streams[j]=streams[j-1]
                    if(streams[j]>=0){
                        val v=views[streams[j]]
                        glEnableVertexAttribArray(j);glVertexAttribPointer(j,v[1]/(4*count),GL_FLOAT,false,0,v[0])
                    }else {
                        glDisableVertexAttribArray(j)
                        if(j==3)glVertexAttrib4f(j,1f,1f,1f,1f) else glVertexAttrib4f(j,0f,0f,0f,0f)
                    }
                }
                val index=views[draw.getInt(1)]
                glDrawElements(GL_TRIANGLES,index[1]/4,GL_UNSIGNED_INT,index[0])


            }
        } finally {
            glBindVertexArray(0);glActiveTexture(GL_TEXTURE0);glDisable(GL_CULL_FACE);glFrontFace(GL_CCW)
            glEnable(GL_DEPTH_TEST);glDepthFunc(GL_LEQUAL);glDepthMask(true)
            glBlendEquation(GL_FUNC_ADD);glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA)
        }
        return primaryVisible
    }
    fun release(){
        uploads.values.forEach {glDeleteBuffers(1,intArrayOf(it.buffer),0)}
        programs.values.forEach {glDeleteProgram(it.program)}
        textures.values.forEach {glDeleteTextures(1,intArrayOf(it),0)}
        if(neutralDepth!=0)glDeleteTextures(1,intArrayOf(neutralDepth),0)
        if(vao!=0)glDeleteVertexArrays(1,intArrayOf(vao),0)
    }
}
