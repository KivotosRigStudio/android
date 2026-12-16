package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

internal class UnityVertices(data:Map<String,Any>,library:UnityLibrary) {
    private val vertex=data.getValue("m_VertexData").fields()
    val count=vertex.i("m_VertexCount")
    private val channels=vertex["m_Channels"].rows()
    private val widths=intArrayOf(4,2,1,1,2,2,1,1,2,2,4,4)
    private val stride=IntArray((channels.maxOfOrNull {it.i("stream")} ?: 0)+1)
    private val offset=IntArray(stride.size)
    private val buffer:ByteBuffer
    init {
        for(ch in channels){
            val dim=ch.i("dimension") and 15
            if(dim>0){
                val stream=ch.i("stream")
                stride[stream]=max(stride[stream],ch.i("offset")+dim*widths[ch.i("format")])
            }
        }
        for(i in 1 until offset.size)offset[i]=(offset[i-1]+count*stride[i-1]+15) and -16
        val stream=data["m_StreamData"]?.fields()
        val bytes=if(stream!=null && stream.i("size")>0)library.resource(stream.getValue("path") as String,(stream.getValue("offset") as Number).toLong(),stream.i("size"))
                  else vertex.getValue("m_DataSize") as ByteArray
        buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }
    fun get(channel:Int,width:Int):FloatArray? {
        val ch=channels.getOrNull(channel) ?: return null
        val dim=ch.i("dimension") and 15
        if(dim==0)return null
        val type=ch.i("format");val stream=ch.i("stream")
        val first=offset[stream]+ch.i("offset")
        val step=stride[stream]
        return FloatArray(count*width){i->
            val col=i%width
            if(col>=dim){if(channel==3 && col==3)1f else 0f}
            else {
                val at=first+(i/width)*step+col*widths[type]
                when(type){
                    0->buffer.getFloat(at)
                    1->java.lang.Float.intBitsToFloat(halfBits(buffer.getShort(at).toInt() and 65535))
                    2->(buffer.get(at).toInt() and 255)/255f
                    3->max(-1f,buffer.get(at)/127f)
                    4->(buffer.getShort(at).toInt() and 65535)/65535f
                    5->max(-1f,buffer.getShort(at)/32767f)
                    6->(buffer.get(at).toInt() and 255).toFloat()
                    7->buffer.get(at).toFloat()
                    8->(buffer.getShort(at).toInt() and 65535).toFloat()
                    9->buffer.getShort(at).toFloat()
                    10->(buffer.getInt(at).toLong() and 0xffffffffL).toFloat()
                    11->buffer.getInt(at).toFloat()
                    else->error("未知顶点分量 · $type")
                }
            }
        }
    }
    private fun halfBits(bits:Int):Int {
        val sign=(bits and 0x8000) shl 16
        val exp=(bits ushr 10) and 31
        val mant=bits and 1023
        if(exp==31)return sign or 0x7f800000 or (mant shl 13)
        if(exp!=0)return sign or ((exp+112) shl 23) or (mant shl 13)
        if(mant==0)return sign
        val shift=Integer.numberOfLeadingZeros(mant)-21
        return sign or ((113-shift) shl 23) or (((mant shl shift) and 1023) shl 13)
    }
}
