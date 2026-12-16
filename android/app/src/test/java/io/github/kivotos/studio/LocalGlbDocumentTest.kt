package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.util.Base64
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class LocalGlbDocumentTest {
    private val model=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0x46546c67);putInt(2);putInt(24);putInt(4);putInt(0x4e4f534a);put("{}  ".toByteArray())
    }.array()
    private fun copy(raw:ByteArray,joint:Boolean=false,limit:Int=256)=ByteArrayOutputStream().also {
        copyGlbDocument(raw.inputStream(),it,joint,limit)
    }.toByteArray()

    @Test fun rawAndBrotliUseOneByteCheckedPath(){
        val br=Base64.getDecoder().decode("iwuAZ2xURgIAAAAYAAAABAAAAEpTT057fSAgAw==")
        assertArrayEquals(model,copy(model,limit=24))
        assertArrayEquals(model,copy(model,true))
        assertArrayEquals(model,copy(br,true))
        assertThrows(IllegalArgumentException::class.java){copy(br,false)}
        assertThrows(IllegalArgumentException::class.java){copy(model,limit=23)}
    }
    @Test fun rejectsTruncatedSurplusAndAlteredHeaders(){
        for(i in model.indices)assertThrows(IllegalArgumentException::class.java){copy(model.copyOf(i))}
        for(i in listOf(0,4,8,12,16))assertThrows(IllegalArgumentException::class.java){
            copy(model.copyOf().apply {this[i]=100})
        }
        assertThrows(IllegalArgumentException::class.java){copy(model+byteArrayOf(1))}
        val over=model.copyOf().also {ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(8,Int.MAX_VALUE)}
        assertThrows(IllegalArgumentException::class.java){copy(over)}
    }
    @Test fun streamIsBoundedAndStagingAlwaysReleases(){
        val dir=Files.createTempDirectory("local-doc").toFile()
        try {
            assertThrows(IllegalArgumentException::class.java){openGlbDocument(dir){ "bad".byteInputStream() }}
            assertThrows(IOException::class.java){openGlbDocument(dir){throw IOException("provider declined")}}
            assertTrue(dir.listFiles()!!.isEmpty())
        }finally{assertTrue(dir.delete())}
        val stalled=object:InputStream(){
            override fun read():Int=0
            override fun read(b:ByteArray,off:Int,len:Int):Int=0
        }
        assertThrows(IllegalArgumentException::class.java){copyGlbDocument(stalled,ByteArrayOutputStream())}
        try{
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java){copy(model)}
        }finally{Thread.interrupted()}
    }
    @Test fun validateWholeJointBatchBeforeUpdating(){
        val v=jointDocuments(listOf("Aru.glb","Hina (Dress).JOINT.BR")){it}
        assertEquals(setOf("aru","hina-dress"),v.keys)
        for(bad in listOf("Aru.JOINT.BR","../Hina.glb","::::.glb","Hina.zip","...glb")){
            assertThrows(IllegalArgumentException::class.java){jointDocuments(listOf("Aru.glb",bad)){it}}
        }
        assertThrows(IllegalArgumentException::class.java){jointDocuments((1..65).toList()){it.toString()+".glb"}}
    }
}
