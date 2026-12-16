package io.github.kivotos.studio

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.max

/** Contract checks against the APK's own metadata. This test does not claim device asset availability. */
class CafeCatalogTest {
    private fun asset(name:String)=File("src/main/assets/$name.json").reader().use {JsonParser.parseReader(it)}
    private val items=asset("cafe-r98-7213edc").asJsonObject["items"].asJsonArray.map {it.asJsonObject}

    @Test fun allBundledCuesHaveLocalMappingsAndFinitePlaybackWindows(){
        val keys=asset("local-keys").asJsonObject
        val actors=keys["actors"].asJsonObject
        val props=keys["cafe"].asJsonObject
        val students=asset("jpEx").asJsonArray.associate {it.asJsonObject["id"].asString to it.asJsonObject["studio"].asString}
        val ids=mutableSetOf<String>()
        val donors=mutableSetOf<String>()
        var cues=0
        var timed=0
        var trimmed=0
        for(row in items){
            val id=row["id"].asString
            assertTrue(id,ids.add(id))
            assertTrue(id,props[id].asString.isNotBlank())
            for(lang in listOf("zh","ja","en","ko"))assertTrue(id,row["names"].asJsonObject[lang].asString.isNotBlank())
            for(raw in row["motions"].asJsonArray){
                val cue=raw.asJsonObject
                val donor=cue["student"].asString
                donors+=donor
                assertEquals(id,donor,cue["role"].asString.substringBefore('_'))
                assertTrue(id,donor in students && actors[donor].asString.isNotBlank())
                assertTrue(id,cue["clip"].asString.isNotBlank() && cue["track"].asString.isNotBlank())
                for(field in listOf("start","duration","clipIn","yaw"))assertTrue(id,cue[field].asFloat.isFinite())
                assertTrue(id,cue["start"].asFloat>=0f && cue["duration"].asFloat>0f && cue["clipIn"].asFloat>=0f)
                val offset=cue["offset"].asJsonArray
                assertTrue(id,offset.size()==3 && offset.all {it.asFloat.isFinite()})
                if(cue["clipIn"].asFloat>0f)trimmed++
                if(cue.has("furnitureClip"))timed++
                cues++
            }
        }
        assertEquals(214,ids.size)
        assertEquals(234,donors.size)
        assertEquals(525,cues)
        assertEquals(475,timed)
        assertEquals(12,trimmed)
    }

    @Test fun allMultiSeatVariantsResolveEachPartnerOnceWithoutUncoveredIntervals(){
        val counts=mutableMapOf<String,Int>()
        val roster=(asset("wiki-models").asJsonArray+asset("story-models").asJsonArray)
            .map {it.asJsonObject["id"].asString}.toSet()
        val names=asset("jpEx").asJsonArray.associate {it.asJsonObject["id"].asString to it.asJsonObject["studio"].asString}
        for(row in items){
            val id=row["id"].asString
            val windows=row["motions"].asJsonArray.map {it.asJsonObject.run {
                CafeWindow(get("track").asString,get("role").asString,get("start").asFloat,get("duration").asFloat)
            }}
            for(lead in windows){
                val seats=windows.party(lead)
                if(seats.isEmpty())continue
                counts[id]=(counts[id] ?: 0)+1
                assertEquals(id,if(id=="210354")2 else 1,seats.size)
                for(parts in seats.values){
                    val donor=parts.first().student
                    assertNotEquals(id,lead.student,donor)
                    assertTrue(id,names[donor] in roster)
                    var cursor=lead.start
                    for(part in parts){
                        assertEquals(id,lead.track,part.track)
                        assertEquals(id,donor,part.student)
                        assertTrue(id,part.start<=cursor+.0001f)
                        cursor=max(cursor,part.end)
                    }
                    assertTrue(id,cursor+.0001f>=lead.end)
                }
            }
        }
        assertEquals(mapOf("2301" to 2,"7201" to 2,"10302" to 2,"12301" to 6,"15306" to 2,"20307" to 2,
            "207307" to 2,"207312" to 2,"210315" to 2,"210333" to 3,"210341" to 20,"210354" to 6,
            "210376" to 2,"210385" to 2,"211311" to 4,"211321" to 2),counts)
        assertEquals(61,counts.values.sum())
    }
}
