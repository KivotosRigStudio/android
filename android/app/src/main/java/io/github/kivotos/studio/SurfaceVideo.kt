package io.github.kivotos.studio

import android.opengl.GLES30.*

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLExt
import java.io.File
import java.nio.ByteBuffer

internal fun writeMp4(file:File,grid:SampleGrid,progress:(Int)->Unit,frame:(Int)->StageFrame) {
    encodeMp4(file,grid,progress) {
        val renderer=ActorRenderer()
        renderer.onSurfaceCreated(null,null)
        renderer.onSurfaceChanged(null,grid.options.width,grid.options.height)
        val draw:(Int)->Unit={i->renderer.draw(frame(i))}
        draw
    }
}

/** Per-call diagnostics; no global observers, no work on individual frames. */
internal enum class Mp4Boundary { INPUT_EOS,OUTPUT_EOS,MUX_EOS,MUX_STOPPED }

internal fun writePixelMp4(file:File,grid:SampleGrid,progress:(Int)->Unit,capture:(Int)->IntArray)=
    writePixelMp4(file,grid,progress,capture,null)

internal fun writePixelMp4(file:File,grid:SampleGrid,progress:(Int)->Unit,capture:(Int)->IntArray,
                           observe:((Mp4Boundary)->Unit)?) {
    writePixelMp4Traced(file,grid,progress,capture,observe,null)
}

/** One export's progress marker. No callbacks in cleanup or device logs. */
internal class MediaPhase {
    @Volatile var phase="START"
    @Volatile var submitted=0
    @Volatile var encoded=0
}

internal fun writePixelMp4Traced(file:File,grid:SampleGrid,progress:(Int)->Unit,capture:(Int)->IntArray,
                                 observe:((Mp4Boundary)->Unit)?,trace:MediaPhase?) {
    val (w,h)=grid.options.let {it.width to it.height}
    val bitmap=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888)
    try {
        // GLES blits into the codec window require a single-sampled draw framebuffer.
        encodeMp4(file,grid,progress,observe,trace,multisample=false) {
            val texture=IntArray(1);val fbo=IntArray(1)
            glGenTextures(1,texture,0)
            glGenFramebuffers(1,fbo,0)
            val draw:(Int)->Unit={i->
                bitmap.setPixels(capture(i),0,w,0,0,w,h)
                glBindTexture(GL_TEXTURE_2D,texture[0])
                android.opengl.GLUtils.texImage2D(GL_TEXTURE_2D,0,bitmap,0)
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo[0])
                glFramebufferTexture2D(GL_READ_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture[0],0)
                check(glCheckFramebufferStatus(GL_READ_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE){"H.264 输入画布不完整"}
                glBlitFramebuffer(0,h,w,0,0,0,w,h,GL_COLOR_BUFFER_BIT,GL_NEAREST)
                check(glGetError()==GL_NO_ERROR){"无法复制 H.264 输入帧"}
            }
            draw
        }
    } finally {bitmap.recycle()}
}

private fun encodeMp4(file:File,grid:SampleGrid,progress:(Int)->Unit,
                      observe:((Mp4Boundary)->Unit)?=null,probe:MediaPhase?=null,multisample:Boolean=true,prepare:()->(Int)->Unit):Unit=videoService {
    val trace=probe ?: ExportStop.active.get()?.trace
    exportCheckpoint()
    val o=grid.options
    val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,o.width,o.height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE,maxOf(350000,(o.width.toLong()*o.height*o.fps*0.5).toInt()))
        setInteger(MediaFormat.KEY_FRAME_RATE,o.fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT601_NTSC)
        setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED)
    }
    trace?.phase="CODEC_CREATE"
    val codec=MediaCodec.createByCodecName(requireNotNull(o.videoEncoder()){"H.264 · ${o.width} × ${o.height} · ${o.fps} FPS"})
    try {
        trace?.phase="CONFIGURE"
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        trace?.phase="INPUT_SURFACE"
        val input=codec.createInputSurface()
        try {
            trace?.phase="CODEC_START"
            codec.start()
            trace?.phase="EGL_INIT"
            val egl=ExportEgl(recording=true,multisample=multisample){display,config->
                EGL14.eglCreateWindowSurface(display,config,input,intArrayOf(EGL14.EGL_NONE),0)
            }
            try {
                val display=egl.display
                val window=egl.surface
                trace?.phase="PREPARE"
                val draw=prepare()
                trace?.phase="MUX_CREATE"
                val mux=MediaMuxer(file.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    var track=-1
                    val info=MediaCodec.BufferInfo()
                    val samples=Mp4Samples(grid)
                    var encoded=0
                    fun drain(end:Boolean,submitted:Int=0) {
                        val wait=EncoderWait()
                        while(true) {
                            wait.poll()
                            trace?.phase=if(end)"DRAIN_EOS" else "DRAIN"
                            // Give a delayed consumer a bounded chance to release a queued surface
                            // before the next swap. Never insist on a fixed reorder depth.
                            val timeout=if(end || submitted>encoded)10_000L else 0L
                            val slot=codec.dequeueOutputBuffer(info,timeout)
                            if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                                trace?.phase="MUX_START"
                                track=mux.addTrack(codec.outputFormat);mux.start()
                            }else if(slot<0){
                                if(!end)return
                                continue
                            }else{
                                val flags=info.flags
                                try {
                                    if(info.size>0 && flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                                        check(track>=0){"H.264 尚未提供输出格式"}
                                        samples.record(info.presentationTimeUs)
                                        // The final payload can carry EOS. Only the empty marker below owns that flag.
                                        info.flags=flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                                        trace?.phase="MUX_WRITE"
                                        mux.writeSampleData(track,requireNotNull(codec.getOutputBuffer(slot)),info)
                                        encoded++
                                        trace?.encoded=encoded
                                        // Only real packets reset the deadline, not empty/config chatter.
                                        wait.progressed()
                                    }
                                }finally{
                                    trace?.phase="OUTPUT_RELEASE"
                                    codec.releaseOutputBuffer(slot,false)
                                }
                                if(flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)return
                            }
                        }
                    }
                    for(i in 0 until grid.count){
                        drain(false,i)
                        exportCheckpoint()
                        trace?.phase="DRAW"
                        draw(i)
                        exportCheckpoint()
                        trace?.phase="PRESENT"
                        check(EGLExt.eglPresentationTimeANDROID(display,window,grid.outputTime(i,1_000_000_000L)))
                        trace?.phase="SWAP"
                        check(EGL14.eglSwapBuffers(display,window))
                        exportCheckpoint()
                        trace?.submitted=i+1
                        progress(i+1)
                    }
                    exportCheckpoint()
                    trace?.phase="SIGNAL_EOS"
                    codec.signalEndOfInputStream()
                    observe?.invoke(Mp4Boundary.INPUT_EOS)
                    drain(true)
                    observe?.invoke(Mp4Boundary.OUTPUT_EOS)
                    exportCheckpoint()
                    val end=MediaCodec.BufferInfo().apply {
                        set(0,0,samples.eosTimeUs(),MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                    // A non-null direct backing address also works on older vendor JNI bridges.
                    // BufferInfo.size is zero: no extra compressed sample is written.
                    trace?.phase="MUX_EOS"
                    mux.writeSampleData(track,ByteBuffer.allocateDirect(1),end)
                    observe?.invoke(Mp4Boundary.MUX_EOS)
                    // Stop completes native finalization; a late interrupt must still veto publication.
                    trace?.phase="MUX_STOP"
                    mux.stop()
                    observe?.invoke(Mp4Boundary.MUX_STOPPED)
                    exportCheckpoint()
                } finally {trace?.phase="MUX_RELEASE";mux.release()}
            } finally {
                trace?.phase="EGL_RELEASE"
                egl.close()
            }
        } finally {trace?.phase="SURFACE_RELEASE";input.release()}
    } finally {trace?.phase="CODEC_RELEASE";codec.release()}
}
