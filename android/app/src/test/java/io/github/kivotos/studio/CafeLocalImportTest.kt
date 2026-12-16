package io.github.kivotos.studio

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** All archive and GLB fragments are synthetic and stay in memory. */
class CafeLocalImportTest {
    private val sample=byteArrayOf(1,2,3)
    private fun pack(vararg entries:Pair<String,ByteArray>):Map<String,ByteArray>{
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use {zip->
            for((name,data) in entries){zip.putNextEntry(ZipEntry(name));zip.write(data);zip.closeEntry()}
        }
        return mapOf("cafe.ZIP" to out.toByteArray())
    }
    private fun blocked(block:()->Unit){assertThrows(RuntimeException::class.java){block()}}
    @Test fun nestedRelativeAndFlattenedDocumentsKeepTheirOwnContents(){
        val docs=cafeDocuments(pack("set/pack.json" to sample,"set/models/桌.glb" to sample,
            "set/actor.glb" to sample,"__MACOSX/._actor.glb" to sample,"set/.info/a.glb" to sample,
            "license.txt" to sample))
        assertEquals(3,docs.size)
        assertEquals(CafePackModels("set/models/桌.glb","set/actor.glb"),cafePackModels(docs.keys,"./models\\桌.glb","actor.glb"))
        assertEquals(CafePackModels("桌.glb","a.glb"),cafePackModels(setOf("桌.glb","a.glb","pack.json"),"m/桌.glb","a.glb"))
        assertEquals(CafePackModels("prop.GLB",null),cafePackModels(setOf("prop.GLB"),"",""))
        assertEquals(CafePackModels("prop.glb","dance.glb"),cafePackModels(setOf("dance.glb","prop.glb"),"",""))
    }
    @Test fun namesDoNotPermitExternalSourcesOrAmbiguity(){
        for(path in listOf("","/x.glb","..\\x.glb","a/../x.glb","a//x.glb","a\u0000b.glb","C:\\x.glb","content:doc.glb","https:remote.glb")){
            blocked{cafePackPath(path)}
        }
        blocked{cafePackModels(setOf("set/x.glb","x.glb","set/pack.json"),"x.glb","")}
        blocked{cafePackModels(setOf("x.glb"),"x.glb","x.glb")}
        blocked{cafePackModels(setOf("x.glb"),"file:/x.glb","")}
        blocked{cafeDocuments(mapOf("a.zip" to sample,"a.glb" to sample))}
    }
    @Test fun duplicateSelectedDocumentsAreRejectedBeforeOpeningAnyStream(){
        var opened=0
        for(names in listOf(listOf("a.glb","A.GLB"),listOf("é.glb","e\u0301.glb"),listOf("x/a.glb"),listOf("x.glb","notes.txt"))){
            blocked{readCafeDocuments(names,{it},{opened++;sample.inputStream()})}
        }
        assertEquals(0,opened)
    }
    @Test fun grantedStreamsAreClosedEvenWhenManifestIsTooLarge(){
        var closed=0
        fun stream(bytes:ByteArray)=object:ByteArrayInputStream(bytes){override fun close(){closed++;super.close()}}
        val read=readCafeDocuments(listOf("A.glb","pack.json"),{it},{stream(sample)})
        assertArrayEquals(sample,read["A.glb"])
        blocked{readCafeDocuments(listOf("pack.json","b.glb"),{it},{stream(ByteArray(256*1024+1))})}
        assertEquals(3,closed)
    }
    @Test fun zipChecksNamesAndCountsBeforeKeepingBodies(){
        for(second in listOf("A.GLB","./a.glb","../other.txt")){
            blocked{cafeDocuments(pack("a.glb" to sample,second to sample))}
        }
        blocked{cafeDocuments(pack("a.glb" to sample,"a/pack.json" to sample,"b/pack.json" to sample))}
        blocked{cafeDocuments(pack("a.glb" to sample,"pack.json" to ByteArray(256*1024+1)))}
        blocked{cafeDocuments(pack("a.glb" to sample,*Array(128){"notes$it.txt" to byteArrayOf()}))}
        blocked{cafeDocuments(mapOf("not-a-pack.zip" to sample))}
    }
    @Test fun byteLimitsApplyEvenWhenDataIsDiscarded(){
        assertEquals(null to 3,readCafeBytes(sample.inputStream(),3,false))
        assertArrayEquals(sample,readCafeBytes(sample.inputStream(),3).first)
        for(keep in listOf(true,false))blocked{readCafeBytes(sample.inputStream(),2,keep)}
        assertEquals(null to 0,readCafeBytes(byteArrayOf().inputStream(),0,false))
    }
    @Test fun onlyFiniteNumericTransformsAreAccepted(){
        assertEquals(-2.5f,cafePackNumber(-2.5),0f)
        for(n in listOf("1.0",null,Double.NaN,Double.POSITIVE_INFINITY,1e300))blocked{cafePackNumber(n)}
    }
    @Test fun glbImagesAreStrictlyEmbedded(){
        for(type in listOf("image/png","IMAGE/JPEG","image/webp","application/octet-stream","")){
            assertArrayEquals(sample,glbImageBytes("data:$type;base64,AQ ID\n"))
        }
        for(uri in listOf("text.png","x/base64,AQID","content:image;base64,AQID","data:text/plain;base64,AQID","data:image/png;base64,","data:image/png;base64,***")){
            blocked{glbImageBytes(uri)}
        }
    }
    @Test fun glbByteSpansFitAvailableDataBeforeAllocation(){
        assertEquals(44,glbSpan(0,3,12,16,44))
        assertEquals(1,glbSpan(1,0,4,4,1))
        assertEquals(9,glbArraySize(3,3))
        blocked{glbSpan(0,3,12,16,43)}
        blocked{glbSpan(-1,1,1,1,2)}
        blocked{glbSpan(0,3,12,8,44)}
        blocked{glbSpan(1,Int.MAX_VALUE,1,Int.MAX_VALUE,Int.MAX_VALUE)}
        blocked{glbArraySize(Int.MAX_VALUE,16)}
    }
    @Test fun sameRoundedStartGetsUniquePrefix(){
        val take=CafeTakeLabel(2,"Loop",1.003)
        val labels=listOf(take,take.copy(start=1.004),take.copy(clip="Start")).cafeTakeLabels()
        assertEquals(listOf("#1 · ×2 · 1.00 s · Loop","#2 · ×2 · 1.00 s · Loop","×2 · Start"),labels)
    }
    @Test fun everyCatalogTakeIsDistinctEvenWhenRolesAndClipNamesRepeat(){
        val items=File("src/main/assets/cafe-r98-7213edc.json").reader().use {JsonParser.parseReader(it)}.asJsonObject["items"].asJsonArray
        var total=0; var groups=0;var ambiguous=0;var rows=0
        for(item in items){
            val obj=item.asJsonObject
            val id=obj["id"].asString
            val motions=obj["motions"].asJsonArray.map {it.asJsonObject}
            val windows=motions.map {m->CafeWindow(m["track"].asString,m["role"].asString,m["start"].asFloat,m["duration"].asFloat)}
            val takes=motions.mapIndexed {i,m->CafeTakeLabel(1+windows.party(windows[i]).size,m["clip"].asString,m["start"].asDouble)}
            val old=takes.groupingBy {it.count to it.clip}.eachCount().filterValues {it>1}
            val labels=takes.cafeTakeLabels()
            if(old.isNotEmpty())ambiguous++
            groups+=old.size;rows+=old.values.sum();total+=takes.size
            assertEquals(id,takes.size,labels.toSet().size)
            if(id=="10"){assertTrue(labels.any {"0.00 s" in it});assertTrue(labels.any {"12.47 s" in it})}
        }
        assertEquals(listOf(525,49,62,221),listOf(total,ambiguous,groups,rows))
    }
}

