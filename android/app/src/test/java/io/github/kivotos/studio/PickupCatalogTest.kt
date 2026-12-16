package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PickupCatalogTest {
    @Test fun localNameTablePairsEveryListedPickupWithItsOwnIdle(){
        // This exercises only the packaged lookup keys. Installed bundle coverage
        // and visual checks deliberately remain independent of a metadata pass.
        val assets=sequenceOf("src/main/assets","app/src/main/assets","android/app/src/main/assets")
            .map(::File).first {File(it,"recast-lookup.tsv").isFile}
        val table=RecastIndex.read(File(assets,"recast-lookup.tsv").bufferedReader(),
            File(assets,"recast-scenes.tsv").bufferedReader())
        val held=table.byCategory.getValue("formation")
        assertTrue("目录缺少已知提起动作",held.size>=277)
        val mixed=mutableSetOf<String>()
        for(clip in held) {
            val idle=requireNotNull(table.pairedIdle(clip)){"${clip.id} 缺少放下动作"}
            assertEquals(clip.actor,idle.actor)
            assertEquals(formationPairName(clip.name),formationName(idle.name))
            if(clip.rig!=idle.rig)mixed+=clip.actor
        }
        assertTrue(mixed.containsAll(listOf("ayane_original","ch0163","nodoka_original","shiroko_original")))
    }

    @Test fun shortcutRequiresOnePickupAndTheSameStudentsIdle(){
        fun find(other:String):String? {
            val rows="a\tformation\tStudent_Formation_Pickup\trig\tstudent\trig\t\t1.0\n"+other
            return RecastIndex.read(rows.reader().buffered(),"".reader().buffered()).pickupFor("Student")?.id
        }
        val idle="b\tidle\tStudent_Formation_Idle\trig\tstudent\trig\t\t1.0"
        assertEquals("a",find(idle))
        assertNull(find(""))
        assertNull(find(idle.replace("student","other")))
        assertNull(find(idle+"\nc\tformation\tStudent_Formation_Pickup_2\trig\tstudent\trig\t\t1.0"))
    }

    @Test fun preferMatchingRigInsteadOfFirstSimilarIdle(){
        val rows=listOf(
            "a\tformation\tStudent_01_Fomation_Pickup\trig1\tstudent\trig1\t\t1.0",
            "b\tidle\tStudent_02_Formation_Idle\trig1\tstudent\trig1\t\t1.0",
            "c\tidle\tStudent 01 Formation Idle\trig2\tstudent\trig2\t\t1.0",
            "d\tidle\tStudent_01_Formation_Idle\trig1\tstudent\trig1\t\t1.0",
        )
        fun pair(n:Int):String? {
            val table=RecastIndex.read(rows.take(n).joinToString("\n").reader().buffered(),"".reader().buffered())
            return table.pairedIdle(table.takes.first())?.id
        }
        assertNull(pair(2))
        assertEquals("c",pair(3))
        assertEquals("d",pair(4))
    }
}
