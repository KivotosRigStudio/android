package io.github.kivotos.studio

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CharacterLabelsTest {
    private fun read(name:String)=File("src/main/assets/$name.json").reader().use {JsonParser.parseReader(it)}

    @Test fun everySelectableStudentHasTheSameDisplayIdentityInTheLocalRosterAndHeader(){
        val labels=read("character-names").asJsonObject.entrySet().associate {
            it.key to it.value.asJsonArray
        }.toMutableMap()
        fillCharacterLabels(labels::get){key,row->labels[key]=row}
        val models=read("local-keys").asJsonObject["actors"].asJsonObject
        val students=read("jpEx").asJsonArray
        assertTrue(students.size()>0)
        for(entry in students){
            val student=entry.asJsonObject
            val key=models[student["id"].asString].asString
            val label=labels[key] ?: throw AssertionError("Missing local display label: $key")
            assertEquals(key,student["en"].asString,label[2].asString)
            for(column in listOf(0,1,2,4))assertTrue(key,label[column].asString.isNotBlank())
            // -1 is the documented generic avatar, not a missing actor label.
            assertTrue(key,label[3].asInt in -1 until 16*17)
        }
        assertEquals(62,labels.getValue("ch0058")[3].asInt)
        assertEquals(153,labels.getValue("ch0317")[3].asInt)
        assertEquals(156,labels.getValue("moe_original")[3].asInt)
        assertEquals("日富美（泳装）",labels.getValue("ch0058")[0].asString)
        assertEquals("美代",labels.getValue("ch0317")[0].asString)
        assertEquals("萌绘",labels.getValue("moe_original")[0].asString)
    }

    @Test fun directRecordsWinAndUnlistedIdsAreNotGuessed(){
        val labels=mutableMapOf("ch0058" to "direct","ex_ch0058" to "alias",
            "fx_ch0001" to "unrelated","moe" to "official")
        fillCharacterLabels(labels::get){key,value->labels[key]=value}
        assertEquals("direct",labels["ch0058"])
        assertEquals("official",labels["moe_original"])
        assertNull(labels["ch0317"])
        assertNull(labels["ch0001"])
    }
}
