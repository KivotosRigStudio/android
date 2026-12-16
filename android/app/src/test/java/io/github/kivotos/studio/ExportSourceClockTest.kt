package io.github.kivotos.studio

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class ExportSourceClockTest {
    private fun grid(kind:OutputKind,start:Float,end:Float,fps:Int,speed:Float=1f)=
        SampleGrid(ExportOptions(kind,256,144,fps,start,end,speed,0))

    @Test fun unityUsesNearestSourceMicrosecondBeforeFloatRendering(){
        val g=grid(OutputKind.PNG,0f,12f,24)
        assertEquals(4_083_334,(g.seconds(98)*1_000_000).roundToInt())
        assertEquals(4_083_333,g.sourceMicros(98))
        assertEquals(2_133_333,grid(OutputKind.WEBM,0f,12f,60).sourceMicros(128))
        // Preserve the Float input used by the native renderer.
        assertEquals((98.0/24).toFloat(),g.seconds(98),0f)
    }

    @Test fun sourceIncludesTrimAndSpeedButEncodedClockStartsAtZero(){
        val trim=grid(OutputKind.MP4,4.9f,5.401f,24)
        assertEquals(4_900_000,trim.sourceMicros(0))
        assertEquals(4_983_333,trim.sourceMicros(2))
        assertEquals(0L,trim.outputTime(0,1_000_000))
        assertEquals(83_333L,trim.outputTime(2,1_000_000))
        val slow=grid(OutputKind.WEBM,0f,20f,30,.75f)
        assertEquals(8_125_000,slow.sourceMicros(325))
        val fast=grid(OutputKind.MP4,2.93f,14.233f,24,2f)
        assertEquals(4_430_000,fast.sourceMicros(18))
    }

    @Test fun gifKeepsItsOwnEvenlyDistributedSourceGridOnRepeatedSampling(){
        val g=grid(OutputKind.GIF,0f,.61f,24)
        assertEquals(15,g.count)
        assertEquals(listOf(0,40_667,81_333,122_000), (0..3).map(g::sourceMicros))
        val order=listOf(4,2,13,2,0,13)
        val times=order.map(g::sourceMicros)
        assertEquals(times[1],times[3])
        assertEquals(times[2],times[5])
        assertEquals(61,(0 until g.count).sumOf(g::delay))
    }

    @Test fun gifPreviewUsesSpeedTrimFpsCapAndTheActualFrameTimes(){
        val g=grid(OutputKind.GIF,1f,4f,60,2f)
        assertEquals(75,g.count)
        assertEquals(1.5,g.duration,0.0)
        assertEquals(1.04f,g.adjacent(1f,true),0f)
        assertEquals(1.04f,g.adjacent(1.06f,false),0f)
        assertEquals(1.08f,g.adjacent(1.06f,true),0f)
        assertEquals(1f,g.adjacent(1f,false),0f)
        assertEquals(g.seconds(74),g.adjacent(4f,true),0f)
        for(kind in OutputKind.entries){
            val trimmed=grid(kind,1.33f,1.997f,24,.75f)
            for(i in 1 until trimmed.count){
                assertEquals(trimmed.seconds(i),trimmed.adjacent(trimmed.seconds(i-1),true),0f)
                assertEquals(trimmed.seconds(i-1),trimmed.adjacent(trimmed.seconds(i),false),0f)
            }
        }
    }

    @Test fun defaultColoredMatteDoesNotRestoreDirectorScenery(){
        val camera=RigCamera(style=StageStyle(grid=true,shadow=true))
        for(dark in listOf(false,true)){
            val color=camera.style.backgroundColor(dark)
            assertSame(camera,camera.forExport("舞台",color))
            val matte=camera.forExport("纯色",color)
            assertFalse(canDrawLocalBackdrop(true,matte.style,color))
            assertFalse(matte.style.grid || matte.style.shadow)
            assertFalse(canDrawLocalBackdrop(true,camera.forExport("透明",color).style,color))
            assertTrue(canDrawLocalBackdrop(true,camera.forExport("舞台",color).style,color))
        }
    }

    @Test fun unsignedSourceWireOverflowDoesNotSilentlyClamp(){
        val g=grid(OutputKind.PNG,2148f,2149f,24)
        assertThrows(IllegalArgumentException::class.java){g.sourceMicros(0)}
    }
}
