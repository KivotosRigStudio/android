package io.github.kivotos.studio

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface

/** A single worker owns the display from initialization through teardown, even
 * when allocation fails before the caller has a constructed stage to close. */
internal class ExportEgl(
    recording:Boolean, multisample:Boolean=true,share:EGLContext=EGL14.EGL_NO_CONTEXT,
    createSurface:(EGLDisplay,EGLConfig)->EGLSurface?
):AutoCloseable {
    val display=checkNotNull(EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY))
    private var initialized=false
    private var context=EGL14.EGL_NO_CONTEXT
    var shared=false
        private set
    var surface=EGL14.EGL_NO_SURFACE
        private set
    private var current=false
    private var closed=false

    init {
        try {
            check(display!=EGL14.EGL_NO_DISPLAY)
            val version=IntArray(2)
            check(EGL14.eglInitialize(display,version,0,version,1))
            initialized=true
            val config=stageExportConfig(display,recording,multisample)
            val attributes=intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,3,EGL14.EGL_NONE)
            if(share!=EGL14.EGL_NO_CONTEXT){
                context=EGL14.eglCreateContext(display,config,share,attributes,0)?:EGL14.EGL_NO_CONTEXT
                shared=context!=EGL14.EGL_NO_CONTEXT
                if(!shared)android.util.Log.w("KRS","EGL share unavailable: "+EGL14.eglGetError())
            }
            if(!shared)context=checkNotNull(EGL14.eglCreateContext(display,config,EGL14.EGL_NO_CONTEXT,attributes,0))
            check(context!=EGL14.EGL_NO_CONTEXT)
            surface=checkNotNull(createSurface(display,config))
            check(surface!=EGL14.EGL_NO_SURFACE)
            check(EGL14.eglMakeCurrent(display,surface,surface,context))
            current=true
        } catch(failure:Throwable) {
            close()
            throw failure
        }
    }

    override fun close() {
        if(closed)return
        closed=true
        if(current)EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
        if(surface!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,surface)
        if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,context)
        if(initialized)EGL14.eglTerminate(display)
        EGL14.eglReleaseThread()
    }
}
