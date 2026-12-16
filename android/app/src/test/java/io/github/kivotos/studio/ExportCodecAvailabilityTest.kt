package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class ExportCodecAvailabilityTest {
    @Test fun imageFormatsNeverContactCodecService(){
        for(kind in listOf(OutputKind.PNG,OutputKind.GIF))
            assertTrue(exportFormatAvailable(kind){error("must not query a video service")})
    }

    @Test fun failedVideoServiceOnlyDisablesThatButton(){
        for(kind in listOf(OutputKind.MP4,OutputKind.WEBM)){
            assertFalse(exportFormatAvailable(kind){throw SecurityException()})
            assertFalse(exportFormatAvailable(kind){throw IllegalStateException()})
            assertFalse(exportFormatAvailable(kind){throw UnsatisfiedLinkError()})
            assertFalse(exportFormatAvailable(kind){null})
            assertTrue(exportFormatAvailable(kind){"working-codec"})
        }
    }

    @Test fun malformedVendorEntryDoesNotHideAFollowingUsableEncoder(){
        val visited=mutableListOf<Int>()
        val result=firstExportEncoder(arrayOf(1,2,3,4,5)){i->
            visited+=i
            when(i){
                1->throw IllegalArgumentException()
                2->null
                3->throw UnsupportedOperationException()
                else->"codec-$i"
            }
        }
        assertEquals("codec-4",result)
        assertEquals(listOf(1,2,3,4),visited)
        assertNull(firstExportEncoder(arrayOf(1,2)){throw IllegalArgumentException()})
    }

    @Test fun transparentWebmSkipsSingleInvalidOrUnreadableCapacity(){
        val transparent=ExportOptions(OutputKind.WEBM,320,180,24,0f,1f,1f,0)
        val visited=mutableListOf<String>()
        val result=firstExportEncoder(arrayOf("single","unknown","broken","dual","unused")){name->
            visited+=name
            name.takeIf{
                transparent.acceptsDeclaredCodecCapacity {
                    when(name){
                        "single"->1
                        "unknown"->0
                        "broken"->throw UnsupportedOperationException()
                        else->2
                    }
                }
            }
        }
        assertEquals("dual",result)
        assertEquals(listOf("single","unknown","broken","dual"),visited)
        assertNull(firstExportEncoder(arrayOf(-1,0,1)){n->
            "codec-$n".takeIf{transparent.acceptsDeclaredCodecCapacity {n}}
        })
    }

    @Test fun opaqueWebmAndNonWebmNeverNeedDeclaredDualCapacity(){
        val opaque=ExportOptions(OutputKind.WEBM,320,180,24,0f,1f,1f,0xff000000.toInt())
        assertTrue(opaque.acceptsDeclaredCodecCapacity {error("Opaque VP8 uses only one codec")})
        for(kind in listOf(OutputKind.PNG,OutputKind.GIF,OutputKind.MP4)){
            assertTrue(opaque.copy(kind=kind,background=0).acceptsDeclaredCodecCapacity {
                error("The alpha WebM probe must not affect $kind")
            })
        }
    }

    @Test fun denialAbortsCatalogAndIsNeverFollowedByAnotherQuery(){
        var queries=0
        assertFalse(exportFormatAvailable(OutputKind.MP4){
            firstExportEncoder(arrayOf("denied","never")){name->
                queries++
                if(name=="denied")throw SecurityException()
                name
            }
        })
        assertEquals(1,queries)
    }
}
