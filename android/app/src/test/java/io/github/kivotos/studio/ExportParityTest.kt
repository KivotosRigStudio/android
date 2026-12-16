package io.github.kivotos.studio

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.io.Closeable
import org.w3c.dom.Node
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** Host tests only; no game data or Android encoder is required. */
class ExportParityTest {
    private val gif=ExportOptions(OutputKind.GIF,4,2,10,0f,.6f,1f,0)
    private val clip=ExportOptions(OutputKind.MP4,64,48,30,0f,.501f,1f,-1)
    private val red=0xffff0000.toInt()
    private val green=0xff00ff00.toInt()

    @Test fun keyframesIncludeEndpointsAndRoundTies(){
        assertArrayEquals(intArrayOf(0),gifKeyframes(1))
        assertArrayEquals(intArrayOf(0,1,2),gifKeyframes(3))
        assertArrayEquals(intArrayOf(0,1,3,4,5),gifKeyframes(6))
        assertArrayEquals(intArrayOf(0,8,15,23,30),gifKeyframes(31))
    }

    @Test fun visibleSamplingCannotMissSparseForegroundOrAverageTransparentRgb(){
        val grid=SampleGrid(gif.copy(width=500,height=400))
        val frame=IntArray(200000){0x7f00ffff}
        frame[198321]=red
        frame[198322]=0x8000ff00.toInt()
        val samples=balancedGifColors(grid){frame}
        assertEquals(10,samples.size)
        assertEquals(5,samples.count{it==red})
        assertEquals(5,samples.count{it ushr 24 ==128})
        assertTrue(fallbackGifColors(IntArray(250){0x00ffffff},gif.copy(cutoff=0).gifCutoff).isEmpty())
    }

    @Test fun eachKeyframeHasItsOwnBoundedSamplingPhase(){
        val grid=SampleGrid(gif.copy(width=500,height=1000,background=-1))
        val frame=IntArray(500000){it}
        val samples=balancedGifColors(grid){frame}
        assertEquals(250000,samples.size)
        assertEquals(5,(0..4).map{samples[it*50000]}.distinct().size)
        for(i in 0..4)assertTrue(samples[(i+1)*50000-1] in 499990..499999)
    }

    private fun file(block:(File)->Unit) {
        val f=File.createTempFile("export-parity-",".gif")
        try{block(f)}finally{f.delete()}
    }

    private fun decoded(f:File,grid:SampleGrid,verify:(Int,IntArray)->Unit){
        // AGP compiles local unit tests against the Android API surface, which
        // omits java.desktop. The host JDK still decodes every GIF independently.
        // Use public API owners (not com.sun.* implementations) and never skip.
        val io=Class.forName("javax.imageio.ImageIO")
        val api=Class.forName("javax.imageio.ImageReader")
        val metadata=Class.forName("javax.imageio.metadata.IIOMetadata")
        val image=Class.forName("java.awt.image.BufferedImage")
        val int=Integer.TYPE
        val readers=io.getMethod("getImageReadersByFormatName",String::class.java).invoke(null,"gif") as Iterator<*>
        val reader=readers.next()
        try{
            val input=io.getMethod("createImageInputStream",Any::class.java).invoke(null,f) as Closeable
            input.use {stream->
                api.getMethod("setInput",Any::class.java).invoke(reader,stream)
                assertEquals(grid.count,api.getMethod("getNumImages",Boolean::class.javaPrimitiveType).invoke(reader,true))
                for(i in 0 until grid.count){
                    val img=api.getMethod("read",int).invoke(reader,i)
                    val meta=api.getMethod("getImageMetadata",int).invoke(reader,i)
                    val tree=metadata.getMethod("getAsTree",String::class.java).invoke(meta,"javax_imageio_gif_image_1.0") as Node
                    val nodes=tree.childNodes
                    val gce=(0 until nodes.length).map {nodes.item(it)}.single {it.nodeName=="GraphicControlExtension"}
                    assertEquals(grid.delay(i).toString(),gce.attributes.getNamedItem("delayTime").nodeValue)
                    val width=image.getMethod("getWidth").invoke(img) as Int
                    val height=image.getMethod("getHeight").invoke(img) as Int
                    assertEquals(grid.options.width,width)
                    assertEquals(grid.options.height,height)
                    val pixels=image.getMethod("getRGB",int,int,int,int,IntArray::class.java,int,int)
                        .invoke(img,0,0,width,height,null,0,width) as IntArray
                    verify(i,pixels)
                }
            }
        }finally{api.getMethod("dispose").invoke(reader)}
    }

    @Test fun balancedGifUsesOneSharedPaletteAndPreservesAlphaAndCadence()=file {f->
        val grid=SampleGrid(gif.copy(end=.61f))
        val captures=mutableListOf<Int>()
        val progress=mutableListOf<Int>()
        writePixelFrames(f,grid,{progress+=it}){i->
            captures+=i
            IntArray(8){if(it==i)if(i%2==0)red else green else 0x7fffffff}
        }
        assertEquals(listOf(0,1,3,4,5,0,1,2,3,4,5),captures)
        assertEquals((1..6).toList(),progress)
        assertEquals(0xf7,f.readBytes()[10].toInt() and 255)
        decoded(f,grid){i,p->
            assertEquals(if(i%2==0)red else green,p[i])
            assertEquals(7,p.count{it ushr 24==0})
        }
        assertEquals(61,(0 until grid.count).sumOf {grid.delay(it)})
    }

    @Test fun balancedGifRetainsThirdFrameFlashBetweenWhiteKeyframes() = flash("均衡")
    @Test fun fastGifRetainsThirdFrameFlashAfterWhiteStart() = flash("快速")

    private fun flash(quality:String) = file {f->
        val grid=SampleGrid(gif.copy(quality=quality,background=-1))
        val captures=mutableListOf<Int>()
        writePixelFrames(f,grid){i->
            captures+=i
            IntArray(8){if(i==2)red else -1}
        }
        assertEquals(if(quality=="快速")6 else 11,captures.size)
        decoded(f,grid){i,p->assertArrayEquals("frame $i / $quality",IntArray(8){if(i==2)red else -1},p)}
    }

    @Test fun localGifPaletteKeepsOneNewPixelAndTheTransparentSlot()=file {f->
        val grid=SampleGrid(gif.copy(width=1000,height=501))
        writePixelFrames(f,grid){i->
            IntArray(501000){if(it==0)0 else if(i==2 && it==2)red else -1}
        }
        decoded(f,grid){i,p->
            assertEquals(0,p[0] ushr 24)
            assertEquals(if(i==2)red else -1,p[2])
            assertEquals(if(i==2)500998 else 500999,p.count{it==-1})
        }
    }

    @Test fun blankKeyframesDoNotMakeAForegroundOnlyBetweenThemDisappear()=file {f->
        val grid=SampleGrid(gif)
        writePixelFrames(f,grid){i->IntArray(8){if(i==2)red else 0}}
        decoded(f,grid){i,p->
            if(i==2)assertTrue(p.all{it==red}) else assertTrue(p.all{it ushr 24==0})
        }
    }

    @Test fun opaquePaletteKeepsBlackAndLzwSurvivesRepeatedDictionaryResets()=file {f->
        val grid=SampleGrid(gif.copy(width=384,height=192,end=.1f,background=-1,loop=false))
        val colors=intArrayOf(0xff000000.toInt(),-1,red,green,0xff0000ff.toInt(),0xffff00ff.toInt())
        val rng=Random(314159)
        val pixels=IntArray(grid.options.width*grid.options.height){colors[rng.nextInt(colors.size)]}
        writePixelFrames(f,grid){pixels}
        assertFalse(f.readBytes().toString(Charsets.ISO_8859_1).contains("NETSCAPE2.0"))
        decoded(f,grid){_,p->assertArrayEquals(pixels,p)}
    }

    @Test fun fastAndPerFrameModesDoNotTrainOnBlankFirstFrame()=file {f->
        for(quality in listOf("快速","精细")){
            val grid=SampleGrid(gif.copy(quality=quality,end=.3f))
            val frames=intArrayOf(0,green,red)
            var calls=0
            writePixelFrames(f,grid){i->calls++;IntArray(8){frames[i]}}
            assertEquals(3,calls)
            decoded(f,grid){i,p->assertTrue(p.all{it==frames[i]})}
        }
    }

    @Test fun cancellationIsObservedInsideCaptureAndAfterLastProgress()=file {f->
        for(stop in 0..2)try{
            val grid=SampleGrid(gif.copy(end=.1f))
            var calls=0
            assertThrows(InterruptedException::class.java){
                if(stop==0)Thread.currentThread().interrupt()
                writePixelFrames(f,grid,{if(stop==2)Thread.currentThread().interrupt()}){
                    calls++
                    if(stop==1)Thread.currentThread().interrupt()
                    IntArray(8){red}
                }
            }
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(stop,calls)
        }finally{Thread.interrupted()}
    }

    @Test fun customSolidColorIsNotRoundedTo565Bins()=file {f->
        val matte=0xffdce8f7.toInt()
        for(quality in listOf("快速","均衡","精细")){
            val grid=SampleGrid(gif.copy(quality=quality,background=matte,end=.2f))
            writePixelFrames(f,grid){IntArray(8){matte}}
            decoded(f,grid){_,p->assertTrue(p.all{it==matte})}
        }
    }

    @Test fun wrongSizedFramesAreNotEncoded()=file {f->
        assertThrows(IllegalStateException::class.java){writePixelFrames(f,SampleGrid(gif)){IntArray(7)}}
    }

    @Test fun watchdogTracksProgressAndBoundsAStalledEncoder(){
        var now=0L
        val wait=EncoderWait{now}
        now+=29_999_999_999L
        wait.poll()
        wait.progressed()
        now+=29_999_999_999L
        wait.poll()
        now++
        assertThrows(IllegalStateException::class.java){wait.poll()}
    }

    @Test fun mp4EndMarkerUsesActualPtsAndNeverAddsAPicture(){
        val grid=SampleGrid(clip)
        assertEquals(16,grid.count)
        val samples=Mp4Samples(grid)
        for(i in 0 until grid.count)samples.record(750_000L+grid.outputTime(i,1_000_000))
        assertEquals(1_251_000L,samples.eosTimeUs())
        assertEquals(1000L,grid.lastFrameLength(1_000_000))
        assertThrows(IllegalStateException::class.java){samples.record(1_283_333L)}
        val trimmed=SampleGrid(clip.copy(start=1.5f,end=2.5f,speed=2f))
        assertEquals(15,trimmed.count)
        assertEquals(0L,trimmed.outputTime(0,1_000_000))
        assertEquals(33333L,trimmed.lastFrameLength(1_000_000))
        val single=Mp4Samples(SampleGrid(clip.copy(end=.001f)))
        single.record(100L)
        assertEquals(1100L,single.eosTimeUs())
    }

    @Test fun mp4RejectsLostAndDuplicatePictures(){
        val samples=Mp4Samples(SampleGrid(clip))
        samples.record(0)
        assertThrows(IllegalStateException::class.java){samples.eosTimeUs()}
        assertThrows(IllegalStateException::class.java){samples.record(0)}
        assertThrows(IllegalStateException::class.java){samples.record(66667)}
    }

    private fun ByteArray.offset(vararg values:Int):Int =
        (0..size-values.size).firstOrNull{i->values.indices.all{this[i+it].toInt() and 255 == values[it]}} ?: -1

    @Test fun webmCarriesRealFinalBlockDurationAndOptionalAlpha(){
        for(alpha in listOf(true,false)){
            val grid=SampleGrid(clip.copy(kind=OutputKind.WEBM,background=if(alpha)0 else -1))
            val stream=ByteArrayOutputStream()
            val movie=Vp8Movie(stream,grid)
            val header=stream.toByteArray()
            val pos=header.offset(0x44,0x89,0x88)
            assertTrue(pos>=0)
            assertEquals(501.0,ByteBuffer.wrap(header,pos+3,8).double,.001)
            assertEquals(alpha,header.offset(0x53,0xc0,0x81,1)>=0)
            for(i in 0 until grid.count){
                stream.reset()
                val packet=Vp8Packet(byteArrayOf(3,4,5),i==0)
                movie.write(i,packet,if(alpha)packet else null)
                val data=stream.toByteArray()
                assertEquals(alpha,data.offset(0x75,0xa1)>=0)
                if(alpha || i==grid.count-1) {
                    val length=if(i==grid.count-1)1 else (grid.outputTime(i+1,1000)-grid.outputTime(i,1000)).toInt()
                    assertTrue(data.offset(0x9b,0x81,length)>=0)
                    assertTrue(data.offset(0xa1,0x87,0x81,0,0,0)>=0)
                    assertEquals(i>0,data.offset(0xfb,0x82)>=0)
                }else assertTrue(data.offset(0xa3,0x87,0x81,0,0,if(i==0)0x80 else 0)>=0)
            }
        }
    }

    @Test fun webmRejectsWrongOrderMissingMaskAndInterFrameStarts(){
        val movie=Vp8Movie(ByteArrayOutputStream(),SampleGrid(clip.copy(kind=OutputKind.WEBM,background=0)))
        val key=Vp8Packet(byteArrayOf(1),true)
        assertThrows(IllegalArgumentException::class.java){movie.write(1,key,key)}
        assertThrows(IllegalArgumentException::class.java){movie.write(0,key,null)}
        assertThrows(IllegalStateException::class.java){movie.write(0,key,key.copy(key=false))}
    }
}
