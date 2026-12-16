package io.github.kivotos.studio

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class LocalGamePathsTest {
    private val cn=GameRegion.CHINA
    private val jp=GameRegion.JAPAN
    private val root=cn.bundleDirectory
    private val catalog="$root/Catalog"

    @Test fun onlyKnownGamesAndPackingFilesForTheirOwnRegion() {
        for(server in GameRegion.entries){
            val own=if(server==cn)"BundlePackingInfo.json" else "BundlePackingInfo.bytes"
            val other=if(server==jp)"BundlePackingInfo.json" else "BundlePackingInfo.bytes"
            val id=server.packageId
            assertSame(server,LocalGamePaths.region(id,server.playerCatalogPath,false))
            assertSame(server,LocalGamePaths.region(id,"$catalog/$own",false))
            assertSame(server,LocalGamePaths.region(id,root,true))
            assertSame(server,LocalGamePaths.region(id,catalog,true))
            assertSame(server,LocalGamePaths.region(id,"$root/nested/entry.BUNDLE",false))
            assertSame(server,LocalGamePaths.region(id,"$root/nested",true))
            for(item in listOf("$catalog/$other","$catalog/other.bundle",root,catalog,"$root/nested","$root/key.dat",
                if(server==cn)jp.playerCatalogPath else cn.playerCatalogPath)){
                assertThrows(IllegalArgumentException::class.java){LocalGamePaths.region(id,item,false)}
            }
            for(pkg in listOf("",id+".backup","other","../$id")){
                assertThrows(IllegalArgumentException::class.java){LocalGamePaths.region(pkg,"$root/x.bundle",false)}
            }
        }
    }

    @Test fun onlyRealPackagePathsNotURLsOrSiblingStorage() {
        val pkg=cn.packageId
        for(raw in listOf("$root/../save.bundle", "$root/a/./b.bundle", "$root//c.bundle", "$root/a\\b.bundle",
            "$root/a:b.bundle","$root/\u0000foo.bundle", "$root/f\nx.bundle", "/$root/x.bundle",
            "https://example.invalid/a.bundle","$root-old/a.bundle", "$root/Catalog/private/entries.bundle",
            "account", "cache", "files", "saves")){
            for(listing in listOf(true,false))assertThrows(IllegalArgumentException::class.java){
                LocalGamePaths.region(pkg,raw,listing)
            }
        }
        assertFalse(LocalGamePaths.visible(cn,root,"prefs.json",false))
        assertTrue(LocalGamePaths.visible(cn,root,"cache.bundle",false))
        assertTrue(LocalGamePaths.visible(jp,catalog,"BundlePackingInfo.bytes",false))
        assertFalse(LocalGamePaths.visible(cn,catalog,"BundlePackingInfo.bytes",false))
        assertFalse(LocalGamePaths.visible(jp,catalog,"other",true))
    }

    @Test fun canonicalReadCannotEscapeThroughALink() {
        val base=Files.createTempDirectory("studio-local-path").toFile()
        try {
            val dir=File(base,root).apply {mkdirs()}
            val valid=File(dir,"ok.bundle").apply{writeText("fixture")}
            assertEquals(valid.canonicalFile,LocalGamePaths.file(base,cn.packageId,"$root/ok.bundle",false))
            val link=File(dir,"redirect.bundle")
            val outside=File(base,"unrelated").apply {writeText("outside")}
            try {Files.createSymbolicLink(link.toPath(),outside.toPath())}
            catch(e:UnsupportedOperationException){org.junit.Assume.assumeNoException(e);return}
            catch(e:java.nio.file.FileSystemException){org.junit.Assume.assumeNoException(e);return}
            assertThrows(IllegalArgumentException::class.java){
                LocalGamePaths.file(base,cn.packageId,"$root/redirect.bundle",false)
            }
            assertEquals("outside",outside.readText())
        } finally {base.deleteRecursively()}
    }
}
