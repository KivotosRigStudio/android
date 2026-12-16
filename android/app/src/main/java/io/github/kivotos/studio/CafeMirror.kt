package io.github.kivotos.studio

import android.opengl.GLES30.*
import android.opengl.Matrix
import kotlin.math.abs
import kotlin.math.sqrt

/** The 210366 mirror faces local +X in Unity. */
internal class CafeMirror {
    private val texture=IntArray(1)
    private val depth=IntArray(1)
    private val target=IntArray(1)

    init {
        glGenTextures(1,texture,0)
        glBindTexture(GL_TEXTURE_2D,texture[0])
        glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,512,512)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        glGenRenderbuffers(1,depth,0)
        glBindRenderbuffer(GL_RENDERBUFFER,depth[0])
        glRenderbufferStorage(GL_RENDERBUFFER,GL_DEPTH_COMPONENT24,512,512)
        glGenFramebuffers(1,target,0)
        glBindFramebuffer(GL_FRAMEBUFFER,target[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture[0],0)
        glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_RENDERBUFFER,depth[0])
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE){"镜面帧缓冲不可用"}
        glBindFramebuffer(GL_FRAMEBUFFER,0)
    }

    fun draw(plane:FloatArray,vp:FloatArray,width:Int,height:Int,program:Int,
             render:(FloatArray,FloatArray)->Unit,quad:()->Unit){
        val inverse=FloatArray(16)
        if(!Matrix.invertM(inverse,0,plane,0))return
        val norm=sqrt(inverse[0]*inverse[0]+inverse[4]*inverse[4]+inverse[8]*inverse[8])
        val clip=FloatArray(4){inverse[4*it]/norm}
        val screen=matrixProduct(vp,plane)
        // The camera centre in mirror coordinates projects to (0, 0, -1, 0).
        if(!Matrix.invertM(inverse,0,screen,0) || inverse[8]>=0f)return
        val flip=FloatArray(16)
        Matrix.setIdentityM(flip,0)
        for(i in 0..3)for(j in 0..2)flip[4*i+j]-=2f*clip[i]*clip[j]
        val nearest=screen[15]-abs(screen[11])*.29828f-abs(screen[7])*.39251f
        if(nearest<=0f)return
        val cx=screen[12]/screen[15];val cy=screen[13]/screen[15]
        val w=(abs(screen[8]-cx*screen[11])*.29828f+abs(screen[4]-cx*screen[7])*.39251f)/nearest
        val h=(abs(screen[9]-cy*screen[11])*.29828f+abs(screen[5]-cy*screen[7])*.39251f)/nearest
        if(w*width<1f || h*height<1f)return
        val crop=FloatArray(16)
        Matrix.setIdentityM(crop,0)
        Matrix.scaleM(crop,0,1/w,1/h,1f)
        Matrix.translateM(crop,0,-cx,-cy,0f)
        glUseProgram(program)
        glBindFramebuffer(GL_FRAMEBUFFER,target[0])
        glViewport(0,0,512,512)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        clip[3]-=.002f
        try {
            render(matrixProduct(matrixProduct(crop,vp),flip),clip)
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER,0)
            glViewport(0,0,width,height)
            glUniform4f(glGetUniformLocation(program,"mirrorClip"),0f,0f,0f,0f)
        }
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D,texture[0])
        glUniform4f(glGetUniformLocation(program,"mirrorRect"),cx,cy,w,h)
        glUniformMatrix4fv(glGetUniformLocation(program,"camera"),1,false,screen,0)
        glEnable(GL_POLYGON_OFFSET_FILL)
        glPolygonOffset(0f,-1f)
        quad()
        glDisable(GL_POLYGON_OFFSET_FILL)
        glBindTexture(GL_TEXTURE_2D,0)
    }

    fun close(){
        glDeleteFramebuffers(1,target,0)
        glDeleteRenderbuffers(1,depth,0)
        glDeleteTextures(1,texture,0)
    }
}
