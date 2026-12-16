package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class NativeRoomLightSpaceTest {
    private val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)

    @Test fun roomRequiresOriginalStudioCameraAndNeverSamplesOtherViews() {
        var calls=0
        fun at(scene:Boolean=true,mounted:Boolean=true,mirror:Boolean=false,lights:Boolean=true,
               sync:Boolean=true,equipment:Boolean=false)=mountedRoomLightTransform(lights,scene,mounted,mirror,sync,equipment){
            calls++
            identity
        }
        assertNull(at(scene=false)) // Includes manual view/chroma/transparent export.
        assertNull(at(mounted=false)) // Ordinary actor or an unmounted room.
        assertNull(at(mirror=true))
        assertNull(at(lights=false))
        assertNull(at(sync=false))
        assertNull(at(equipment=true))
        assertEquals(0,calls)
        assertSame(identity,at())
        assertEquals(1,calls)
    }
    @Test fun cameraChangesAreSampledAndInvalidOrMissingTransformsNeverReuseOldLightSpace() {
        var next:FloatArray?=identity.copyOf().also {it[12]=4f}
        fun active()=mountedRoomLightTransform(true,true,true,false,true,false){next}
        assertEquals(4f,requireNotNull(active())[12],0f)
        next=identity.copyOf().also {it[12]=-4f}
        assertEquals(-4f,requireNotNull(active())[12],0f)
        next=null
        assertNull(active())
        next=identity.copyOf().also {it[3]=.1f}
        assertNull(active())
        next=identity.copyOf().also {it[12]=Float.NaN}
        assertNull(active())
        assertNull(mountedRoomLightTransform(true,true,true,false,true,false){FloatArray(4)})
    }
}
