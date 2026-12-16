package io.github.kivotos.studio

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToLong

private fun uint(n:Long): ByteArray {
    val bits=64-java.lang.Long.numberOfLeadingZeros(n)
    return ByteArray(maxOf(1,(bits+7)/8)) { (n ushr (8*(maxOf(1,(bits+7)/8)-1-it))).toByte() }
}
private fun element(id:Int,vararg data:ByteArray):ByteArray {
    val size=data.sumOf { it.size }.toLong()
    var n=1
    while(size >= (1L shl (7*n))-1)n++
    val out=ByteArrayOutputStream()
    out.write(uint(id.toLong()));out.write(uint(size or (1L shl (7*n))))
    for(d in data)out.write(d)
    return out.toByteArray()
}
private fun number(id:Int,v:Long)=element(id,uint(v))

internal data class Vp8Packet(val data:ByteArray,val key:Boolean)

/** One cluster per packet. All block timestamps and durations are in 1ms ticks. */
internal class Vp8Movie(private val out:OutputStream,private val grid:SampleGrid) {
    private val o=grid.options
    private val alpha=o.background ushr 24==0
    private var previous=0L
    private var next=0
    init {
        out.write(element(0x1a45dfa3,number(0x4286,1),number(0x42f7,1),number(0x42f2,4),number(0x42f3,8),
            element(0x4282,"webm".toByteArray()),number(0x4287,4),number(0x4285,2)))
        out.write(byteArrayOf(0x18,0x53,0x80.toByte(),0x67,0xff.toByte()))
        val app="Kivotos Rig Studio".toByteArray()
        out.write(element(0x1549a966,number(0x2ad7b1,1000000),element(0x4489,ByteBuffer.allocate(8).putDouble((grid.duration*1_000_000).roundToLong()/1000.0).array()),
            element(0x4d80,app),element(0x5741,app)))
        val video=element(0xe0,number(0xb0,o.width.toLong()),number(0xba,o.height.toLong()),if(alpha)number(0x53c0,1) else ByteArray(0))
        out.write(element(0x1654ae6b,element(0xae,number(0xd7,1),number(0x73c5,1),number(0x83,1),element(0x86,"V_VP8".toByteArray()),
            number(0x23e383,(1_000_000_000.0/grid.fps).roundToLong()),if(alpha)number(0x55ee,1) else ByteArray(0),video)))
    }
    fun write(i:Int,color:Vp8Packet,mask:Vp8Packet?) {
        exportCheckpoint()
        require(i==next && i<grid.count && (mask!=null)==alpha)
        val time=grid.outputTime(i,1000)
        val key=color.key && mask?.key!=false
        check(key || i>0){"VP8 首帧不是关键帧"}
        val group=alpha || i==grid.count-1
        // SimpleBlock uses bit 7. A Block in a BlockGroup signals keyframes
        // instead by omitting ReferenceBlock.
        val prefix=byteArrayOf(0x81.toByte(),0,0,if(!group && key)0x80.toByte() else 0)
        val block=if(!group)element(0xa3,prefix,color.data) else {
            val length=if(i==grid.count-1)grid.lastFrameLength(1000) else grid.outputTime(i+1,1000)-time
            val additions=if(mask==null)ByteArray(0)
                else element(0x75a1,element(0xa6,number(0xee,1),element(0xa5,mask.data)))
            val reference=if(key)ByteArray(0)
                else element(0xfb,ByteBuffer.allocate(2).putShort((previous-time).toShort()).array())
            element(0xa0,element(0xa1,prefix,color.data),additions,number(0x9b,length),reference)
        }
        out.write(element(0x1f43b675,number(0xe7,time),block))
        previous=time
        next++
    }
}
