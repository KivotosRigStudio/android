package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class Vp8Transparency420Test {
    private fun uv(pixels:IntArray,w:Int=2,h:Int=2,x:Int=0,y:Int=0)=
        listOf(vp8TransparentChroma(pixels,w,h,x,y,true),vp8TransparentChroma(pixels,w,h,x,y,false))

    @Test fun movingOneOpaqueRedPixelWithinAChromaCellDoesNotTurnItGray(){
        val colors=intArrayOf(0x0000ff00,0x000000ff,0x00ffffff,0)
        for(i in colors.indices){
            val pixels=colors.copyOf()
            pixels[i]=0xffff0000.toInt()
            assertEquals(listOf(90,240),uv(pixels))
            for(p in pixels.indices)if(p!=i)assertEquals(16,vp8ColorLuma(pixels[p],true))
            assertEquals(82,vp8ColorLuma(pixels[i],true))
        }
    }

    @Test fun fullyTransparentGroupHasNeutralChromaRegardlessOfHiddenRgb(){
        val pixels=intArrayOf(0x00ff0000,0x0000ff00,0x000000ff,0x00ffffff)
        assertEquals(listOf(128,128),uv(pixels))
        assertEquals(listOf(16,16,16,16),pixels.map {vp8ColorLuma(it,true)})
        // A legacy opaque format still sees the RGB value even if its producer's A is zero.
        assertEquals(82,vp8ColorLuma(pixels[0],false))
        assertEquals(235,vp8ColorLuma(pixels[3],false))
    }

    @Test fun semitransparentColorsContributeByCoverageNotByLocation(){
        val pixels=intArrayOf(0x40ff0000,0x0000ff00,0xc00000ff.toInt(),0)
        assertEquals(listOf(202,142),uv(pixels))
        assertEquals(uv(pixels),uv(pixels.reversedArray()))
        assertEquals(82,vp8ColorLuma(pixels[0],true))
        assertEquals(41,vp8ColorLuma(pixels[2],true))
    }

    @Test fun oddDimensionsDoNotReadOrAverageAcrossRowsOrOutsideTheFrame(){
        val pixels=IntArray(3*3){0x0000ff00}
        pixels[2]=0xffff0000.toInt()
        pixels[6]=0xff0000ff.toInt()
        pixels[8]=0xff00ff00.toInt()
        assertEquals(listOf(128,128),uv(pixels,3,3,0,0))
        assertEquals(listOf(90,240),uv(pixels,3,3,2,0))
        assertEquals(listOf(240,110),uv(pixels,3,3,0,2))
        assertEquals(listOf(54,34),uv(pixels,3,3,2,2))
        assertEquals(listOf(90,240),uv(intArrayOf(0xffff0000.toInt()),1,1))
    }
}
