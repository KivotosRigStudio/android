package io.github.kivotos.studio

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class OrbitContinuityTest {
    @Test fun upStaysPerpendicularAndContinuousThroughBothPoles(){
        for(yaw in listOf(0f,37f,180f))for(pole in listOf(-90f,90f,270f)){
            val center=RigCamera(yaw,pole)
            val u=center.orbitUp()
            for(dt in listOf(-.1f,0f,.1f)){
                val cam=center.copy(pitch=pole+dt)
                val p=cam.pitch*PI/180
                val y=yaw*PI/180
                val v=cam.orbitUp()
                assertEquals(0.0,v[0]*sin(y)*cos(p)+v[1]*sin(p)+v[2]*cos(y)*cos(p),1e-6)
                assertTrue(v.indices.sumOf { (v[it]*u[it]).toDouble() }>.99999)
            }
        }
    }
    @Test fun invertedPanAndUprightPreset(){
        assertEquals(-1f,RigCamera(pitch=180f).drag(0f,1f).panY,1e-6f)
        assertEquals(1f,RigCamera(yaw=90f).drag(1f,0f).panZ,1e-6f)
        assertTrue(stageView("正面").orbitUp()[1]>.99f)
    }
}
