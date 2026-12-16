package io.github.kivotos.studio

import android.opengl.GLES30.*
import android.opengl.Matrix

/** Wipe the final cut frame over the skill. Only pre-sampled shots provide a separate FX layer. */
internal class ExReturnTransition {
    private val fx=FxRenderer()
    private val image=IntArray(1).also {glGenTextures(1,it,0)}[0]
    private val program=glCreateProgram()
    init {
        fun attach(type:Int,source:String){
            val shader=glCreateShader(type)
            glShaderSource(shader,"#version 300 es\n"+source);glCompileShader(shader)
            val ok=IntArray(1);glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0);check(ok[0]!=0){glGetShaderInfoLog(shader)}
            glAttachShader(program,shader);glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER,"void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0.,1.);}")
        attach(GL_FRAGMENT_SHADER,"""precision highp float;
            uniform sampler2D snapshot;uniform vec2 screen;uniform vec2 safe;uniform float time;out vec4 result;
            void main(){vec2 p=(gl_FragCoord.xy-0.5*(screen-safe))/safe;
            if(p.x<-.3577032+.2679492*p.y+2.8*time)discard;
            result=texture(snapshot,gl_FragCoord.xy/screen);}
        """)
        glLinkProgram(program)
        val ok=IntArray(1);glGetProgramiv(program,GL_LINK_STATUS,ok,0);check(ok[0]!=0){glGetProgramInfoLog(program)}
    }
    fun capture(width:Int,height:Int){
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,image)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glCopyTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,0,0,width,height,0)
    }
    fun draw(time:Float,entrance:Pair<String,List<NativeFx>>?,width:Int,height:Int,w:Int,h:Int){
        glViewport((width-w)/2,(height-h)/2,w,h)
        if(time<.5f){
            glDisable(GL_DEPTH_TEST);glDepthMask(false);glDisable(GL_BLEND)
            glUseProgram(program);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,image)
            glUniform1i(glGetUniformLocation(program,"snapshot"),0)
            glUniform1f(glGetUniformLocation(program,"time"),time)
            glUniform2f(glGetUniformLocation(program,"screen"),width.toFloat(),height.toFloat())
            glUniform2f(glGetUniformLocation(program,"safe"),w.toFloat(),h.toFloat())
            glDrawArrays(GL_TRIANGLES,0,3)
        }
        glEnable(GL_BLEND);glDepthMask(true)
        if(entrance==null){
            glEnable(GL_DEPTH_TEST);glViewport(0,0,width,height)
            return
        }
        glClear(GL_DEPTH_BUFFER_BIT)
        val half=(if(entrance.first=="support")5.74805546f else 6.69148874f)/2
        val vp=FloatArray(16)
        Matrix.orthoM(vp,0,-half*16/9,half*16/9,-half,half,.01f,100f)
        Matrix.translateM(vp,0,0f,0f,-10f)
        for(front in listOf(false,true))fx.draw(entrance.second,time,vp,front,true,emptyMap())
        glViewport(0,0,width,height)
    }
    fun close(){fx.release();glDeleteTextures(1,intArrayOf(image),0);glDeleteProgram(program)}
}
