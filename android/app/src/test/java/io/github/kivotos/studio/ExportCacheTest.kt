package io.github.kivotos.studio

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ExportCacheTest {
    @Test fun storedEntriesReuseTheBufferWithoutLeakingPreviousBytes(){
        val out=ByteArrayOutputStream()
        val data=PngEntryBuffer()
        val frames=listOf(ByteArray(350000){it.toByte()},byteArrayOf(12,34),ByteArray(32){1})
        ZipOutputStream(out).use {zip->
            for((i,frame) in frames.withIndex()){
                data.write(frame)
                data.append(zip,i+1)
                assertEquals(0,data.size())
            }
        }
        ZipInputStream(out.toByteArray().inputStream()).use {zip->
            for((i,frame) in frames.withIndex()){
                val entry=zip.nextEntry
                assertEquals("frame_000"+(i+1)+".png",entry.name)
                assertEquals(ZipEntry.STORED,entry.method)
                assertArrayEquals(frame,zip.readBytes())
            }
            assertNull(zip.nextEntry)
        }
    }

    @Test fun startupRecoveryOnlyRemovesStaleExportCacheFiles(){
        val cache=Files.createTempDirectory("export-cache-test").toFile()
        val now=System.currentTimeMillis()
        val old=now-72L*60*60*1000
        fun fixture(name:String)=File(cache,name).apply {writeText("x");check(setLastModified(old))}
        val stale=listOf("studio-123.gif","studio-ex-456.zip","studio-9.mp4","studio-ex-123.webm").map(::fixture)
        val untouched=listOf(fixture("studio-notes.gif"),fixture("movie.mp4"),fixture("studio-42.txt"),
            fixture("studio-1.gif").apply {check(setLastModified(now))},
            File(cache,"studio-12345.gif").apply {check(mkdir());check(setLastModified(old))})
        try{
            pruneExportCache(cache,now)
            assertTrue(stale.none{it.exists()})
            assertTrue(untouched.all{it.exists()})
        }finally{
            (stale+untouched).forEach{it.delete()}
            cache.delete()
        }
    }
}
