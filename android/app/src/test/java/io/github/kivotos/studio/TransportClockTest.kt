package io.github.kivotos.studio

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportClockTest {
    @Test fun durationSetsBothColumnsAndDoesNotShiftTheTrack() {
        assertEquals(" 0.00 / 12.00  ",transportClock(0,12000))
        assertEquals(" 4.92 / 12.00  ",transportClock(4920,12000))
        assertEquals("10.99 / 12.00  ",transportClock(10990,12000))
        val length=transportClock(12000,12000).length
        for(ms in 0..12000)assertEquals(length,transportClock(ms,12000).length)
    }
    @Test fun rolloverAndSceneSwitch() {
        assertEquals(" 9.99 / 10.00  ",transportClock(9994,9995))
        assertEquals("10.00 / 10.00  ",transportClock(9995,9995))
        assertEquals("  0.00 / 100.00  ",transportClock(0,99999))
        assertEquals("0.00 / 4.00  ",transportClock(0,4000))
        assertEquals("0.00 / 0.00  ",transportClock(-1,-1))
        assertEquals("4.00 / 4.00  ",transportClock(7000,4000))
        assertEquals("2147483.65 / 2147483.65  ",transportClock(Int.MAX_VALUE,Int.MAX_VALUE))
    }
}
