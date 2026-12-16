package io.github.kivotos.studio

import org.junit.Assert.assertEquals
import org.junit.Test

class PlacementTest {
    @Test fun independentScalePreservesUniformValuesOnOtherAxes(){
        val original=Placement(scale=1.5f)
        val stretched=dragPlacement(original,StageTool.SCALE,0,.5f,true)
        assertEquals(listOf(2f,1.5f,1.5f),(0..2).map(stretched::axisScale))
        assertEquals(-.5f,stretched.withAxisScale(2,-.5f).axisScale(2),0f)
        assertEquals(.001f,stretched.withAxisScale(1,0f).axisScale(1),0f)
        val uniform=dragPlacement(original,StageTool.SCALE,2,.25f,false)
        assertEquals(listOf(1.75f,1.75f,1.75f),(0..2).map(uniform::axisScale))
    }
    @Test fun handleUpdatesOnlyTheSelectedLocalCoordinate(){
        val mount=Placement(y=1f,z=.3f,yaw=170f,flipX=true)
        assertEquals(mount.copy(x=.25f),dragPlacement(mount,StageTool.MOVE,0,.25f,true))
        assertEquals(mount.copy(yaw=-165f),dragPlacement(mount,StageTool.ROTATE,1,25f,true))
    }
}
