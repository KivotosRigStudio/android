package io.github.kivotos.studio

import android.media.*
import java.io.*
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private val yuvFormats=listOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)

/** Some vendor components advertise a MIME but reject their own capability query. */
internal fun <T> firstExportEncoder(candidates:Array<T>,inspect:(T)->String?):String? {
    for(candidate in candidates) {
        val name=try{inspect(candidate)}
        catch(_:IllegalArgumentException){continue}
        catch(_:UnsupportedOperationException){continue}
        if(name!=null)return name
    }
    return null
}

internal val ExportOptions.pairedWebm get()=kind==OutputKind.WEBM && background ushr 24==0

/** This is an advertised bound, not a reservation. Both codec starts must still succeed. */
internal fun ExportOptions.acceptsDeclaredCodecCapacity(instances:()->Int):Boolean =
    !pairedWebm || instances()>=2

internal fun ExportOptions.videoEncoder():String? {
    val mime=if(kind==OutputKind.MP4)MediaFormat.MIMETYPE_VIDEO_AVC else MediaFormat.MIMETYPE_VIDEO_VP8
    val candidates=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
    candidates.sortByDescending {it.isHardwareAccelerated && !it.isSoftwareOnly}
    return firstExportEncoder(candidates){info->
        if(!info.isEncoder || mime !in info.supportedTypes)return@firstExportEncoder null
        val caps=info.getCapabilitiesForType(mime)
        val input=if(kind==OutputKind.MP4)MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats
            else yuvFormats.any {it in caps.colorFormats}
        if(input && caps.videoCapabilities?.areSizeAndRateSupported(width,height,fps.toDouble())==true &&
            acceptsDeclaredCodecCapacity {caps.maxSupportedInstances})info.name else null
    }
}

/** Querying optional video support must not prevent the GIF or PNG controls from opening. */
internal fun exportFormatAvailable(kind:OutputKind,lookup:()->String?):Boolean {
    if(kind==OutputKind.GIF || kind==OutputKind.PNG)return true
    return try{lookup()!=null}
    catch(_:RuntimeException){false}
    catch(_:LinkageError){false}
}

internal fun ExportOptions.canEncode()=exportFormatAvailable(kind){videoEncoder()}

private class VideoEncoder(mime: String, codecName:String, val o: ExportOptions, private val alpha:Boolean,
                           val formatReady:(MediaFormat)->Unit,val packet:(ByteBuffer,MediaCodec.BufferInfo)->Unit):AutoCloseable {
    private val codec = MediaCodec.createByCodecName(codecName)
    private var finished=false
    private val colorFormat:Int
    init {
        try {
            val format=MediaFormat.createVideoFormat(mime,o.width,o.height)
            val supported=codec.codecInfo.getCapabilitiesForType(mime).colorFormats
            colorFormat=yuvFormats.first { it in supported }
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,colorFormat)
            format.setInteger(MediaFormat.KEY_BIT_RATE,maxOf(350000,(o.width.toLong()*o.height*o.fps*0.5).toInt()))
            format.setInteger(MediaFormat.KEY_FRAME_RATE,o.fps)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            format.setInteger(MediaFormat.KEY_COLOR_RANGE,if(alpha) MediaFormat.COLOR_RANGE_FULL else MediaFormat.COLOR_RANGE_LIMITED)
            format.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT601_NTSC)
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch(failure:Throwable) {
            // A failed constructor has no owner to call close(), including missing vendor APIs.
            try{codec.release()}catch(cleanup:Throwable){
                if(cleanup!==failure)failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }
    private fun drain(wait:Boolean) {
        val info=MediaCodec.BufferInfo()
        val watchdog=EncoderWait()
        while(!finished) {
            watchdog.poll()
            val i=codec.dequeueOutputBuffer(info,if(wait) 10000 else 0)
            when {
                i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> formatReady(codec.outputFormat)
                i<0 -> if(wait)continue else return
                else -> try {
                    if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                        val data=requireNotNull(codec.getOutputBuffer(i))
                        data.position(info.offset);data.limit(info.offset+info.size)
                        packet(data,info)
                        // Configuration and empty buffers alone must not extend the deadline.
                        watchdog.progressed()
                    }
                    finished=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                }finally{codec.releaseOutputBuffer(i,false)}
            }
        }
    }
    fun put(pixels:IntArray?,index:Int) {
        var slot:Int
        val watchdog=EncoderWait()
        do {
            watchdog.poll()
            drain(false)
            slot=codec.dequeueInputBuffer(10000)
        } while(slot<0)
        var size=0
        if(pixels!=null) {
            val image=if(colorFormat==MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                requireNotNull(codec.getInputImage(slot)) { "设备编码器未提供 YUV 输入面" } else null
            try {
                val packed=if(image==null) requireNotNull(codec.getInputBuffer(slot)).apply { clear() } else null
                val chromaW=(o.width+1)/2;val chromaH=(o.height+1)/2
                val imageSize=o.width*o.height+2*chromaW*chromaH
                val semi=colorFormat==MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                val transparentColor=!alpha && o.background ushr 24==0
                for(k in 0..2) {
                    val plane=image?.planes?.get(k)
                    val buf=plane?.buffer ?: packed!!
                    val base=if(plane!=null)buf.position() else when(k){0->0;1->o.width*o.height;else->o.width*o.height+if(semi)1 else chromaW*chromaH}
                    val rowStride=plane?.rowStride ?: if(k==0)o.width else if(semi)chromaW*2 else chromaW
                    val pixelStride=plane?.pixelStride ?: if(k>0 && semi)2 else 1
                    val step=if(k==0) 1 else 2
                    for(y in 0 until o.height step step) {
                        if(y and 15==0)exportCheckpoint()
                        var at=base + (y/step)*rowStride
                        for(x in 0 until o.width step step) {
                            val c=pixels[y*o.width+x]
                            val v=when {
                                alpha -> if(k==0)c ushr 24 else 128
                                k==0 -> vp8ColorLuma(c,transparentColor)
                                transparentColor -> vp8TransparentChroma(pixels,o.width,o.height,x,y,k==1)
                                else -> {
                                    // Nontransparent video keeps the existing sampling convention.
                                    val r=c ushr 16 and 255;val g=c ushr 8 and 255;val b=c and 255
                                    if(k==1)((-38*r-74*g+112*b+128) shr 8)+128
                                    else ((112*r-94*g-18*b+128) shr 8)+128
                                }
                            }
                            buf.put(at,v.coerceIn(0,255).toByte());at+=pixelStride
                        }
                    }
                }
                size=imageSize
            }finally{image?.close()}
        }
        exportCheckpoint()
        codec.queueInputBuffer(slot,0,size,(index*1000000L+o.fps/2)/o.fps,if(pixels==null)MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
        drain(pixels==null)
    }
    override fun close() { codec.release() }
}

internal fun writeWebm(file:File,o:ExportOptions,grid:SampleGrid,progress:(Int)->Unit,capture:(Int)->IntArray):Unit=videoService {
    val trace=ExportStop.active.get()?.trace
    val alpha=o.pairedWebm
    val codecName=requireNotNull(o.videoEncoder()) {
        val name=if(alpha)"透明 WebM（需要两路 VP8）" else "VP8"
        "$name · ${o.width} × ${o.height} · ${o.fps} FPS"
    }
    file.outputStream().buffered().use { out ->
        val colors=mutableMapOf<Int,Vp8Packet>()
        val masks=mutableMapOf<Int,Vp8Packet>()
        val writer=Vp8Movie(out,grid)
        var next=0
        fun encoder(matte:Boolean)=VideoEncoder(MediaFormat.MIMETYPE_VIDEO_VP8,codecName,o,matte,{}, { data,info ->
            val i=(info.presentationTimeUs*grid.fps/1000000.0).roundToInt()
            val queue=if(matte)masks else colors
            check(i in next until grid.count && i !in queue){"VP8 帧时间无效 · $i / ${grid.count}"}
            check(queue.size<maxOf(64,grid.fps*4)){"VP8 颜色与透明通道未同步"}
            queue[i]=Vp8Packet(ByteArray(info.size).also {data.get(it)},info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0)
            while(colors.containsKey(next) && (!alpha || masks.containsKey(next))) {
                trace?.phase="MUX_WRITE"
                writer.write(next,colors.remove(next)!!,masks.remove(next));next++
                trace?.encoded=next
                trace?.phase="ENCODE"
            }
        })
        encoder(false).use { color ->
            (if(alpha)encoder(true) else null).use { matte ->
                for(i in 0 until grid.count) {
                    trace?.phase="DRAW"
                    val pixels=capture(i)
                    exportCheckpoint()
                    trace?.phase="ENCODE"
                    color.put(pixels,i);matte?.put(pixels,i)
                    exportCheckpoint()
                    progress(i+1)
                }
                color.put(null,grid.count);matte?.put(null,grid.count)
            }
        }
        trace?.phase="MUX_STOP"
        check(next==grid.count) { "VP8 实际帧数 $next / ${grid.count}" }
    }
}
