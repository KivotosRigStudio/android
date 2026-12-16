package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class OffscreenPngReuseTest {
    private fun rgba()=ByteBuffer.allocateDirect(3*2*4).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()

    @Test fun conversionFlipsRowsAndPreservesAlphaEndpointsRoundingAndClamping() {
        // Packed ABGR: GL's first three pixels are the bottom row.
        val src=rgba().apply {
            put(intArrayOf(0x40014020,0x03e70907,0xff0380c8.toInt(),
                0x00472809,0x02010001,0xfe000506.toInt()))
        }
        val target=IntArray(6){0xdeadbeef.toInt()}
        copyOffscreenArgb(src,3,2,target)
        assertArrayEquals(intArrayOf(0x00092847,0x02800080,0xfe060500.toInt(),
            0x4080ff04,0x03ffffff,0xffc88003.toInt()),target)
    }

    @Test fun secondCaptureFullyOverwritesTheSameTargetEvenAfterAnOpaqueFrame() {
        val src=rgba()
        val target=IntArray(6)
        for(i in 0..5)src.put(i,0xff000000.toInt() or (i+1))
        copyOffscreenArgb(src,3,2,target)
        val first=target.copyOf()
        for(i in 0..5)src.put(i,0x00000009+i)
        copyOffscreenArgb(src,3,2,target)
        assertArrayEquals(intArrayOf(0x000c0000,0x000d0000,0x000e0000,0x00090000,0x000a0000,0x000b0000),target)
        assertArrayEquals(intArrayOf(0xff040000.toInt(),0xff050000.toInt(),0xff060000.toInt(),
            0xff010000.toInt(),0xff020000.toInt(),0xff030000.toInt()),first)
    }

    @Test fun wrongSizedBuffersFailBeforeAnyPixelIsOverwritten() {
        val shortTarget=IntArray(5){-42}
        assertThrows(IllegalArgumentException::class.java){copyOffscreenArgb(rgba(),3,2,shortTarget)}
        assertArrayEquals(IntArray(5){-42},shortTarget)
        val target=IntArray(6){-42}
        assertThrows(IllegalArgumentException::class.java){copyOffscreenArgb(rgba().apply{limit(5)},3,2,target)}
        assertArrayEquals(IntArray(6){-42},target)
    }
}
