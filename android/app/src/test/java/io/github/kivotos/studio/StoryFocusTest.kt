package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class StoryFocusTest {
    private val intro=StoryEdit(4f,2f,1f,2f)
    private val exit=StoryEdit(11f,2f,5f,.5f)
    private val index by lazy {
        val root=File("src/main/assets")
        RecastIndex.read(File(root,"recast-lookup.tsv").bufferedReader(),File(root,"recast-scenes.tsv").bufferedReader())
    }

    @Test fun authoredTimingInvertsSourceOffsetsAndHoldsOnEitherSide(){
        val clock=StoryClock(listOf(intro,exit))
        assertEquals(4f,clock.source(0f),0f)
        assertEquals(5f,clock.source(3f),0f)
        assertEquals(11f,clock.source(5f),0f)
        assertEquals(12f,clock.source(5.5f),0f)
        assertEquals(Math.nextDown(13f),clock.source(90f),0f)
        assertEquals(5f,clock.source(3f),0f)
    }
    @Test fun repeatedTakesAndTrimmedGapsNeverSampleUnrelatedCuts(){
        val repeated=StoryClock(listOf(intro,intro.copy(start=42f)))
        assertEquals(5f,repeated.source(3f),0f)
        val trim=StoryClock(listOf(intro,exit.copy(offset=9f)))
        assertEquals(Math.nextDown(6f),trim.source(6f),0f)
        assertEquals(11f,trim.source(8f),0f)
        assertEquals(Math.nextDown(6f),trim.source(7f),0f)
    }
    @Test fun malformedEditsAndUnrelatedLanesAreRejected(){
        for(bad in listOf(0f,Float.NaN,-1f,Float.POSITIVE_INFINITY))
            assertThrows(IllegalArgumentException::class.java){intro.copy(speed=bad)}
        assertThrows(IllegalArgumentException::class.java){StoryClock(listOf(exit,intro))}
        assertNull(StoryClock.shared(emptyList()))
        assertNull(StoryClock.shared(listOf(listOf(intro),emptyList())))
        assertNull(StoryClock.shared(listOf(listOf(intro),listOf(intro.copy(speed=1f)))))
        assertNotNull(StoryClock.shared(listOf(listOf(intro),listOf(intro.copy(start=4.000001f)))))
    }
    @Test fun sameSourceIsRequiredEvenInReverseOrderOrBuiltInAliases(){
        val takes=index.byCategory.getValue("takes")
        val pair=takes.groupBy {it.source}.values.first {it.distinctBy {t->t.rig}.size>1}.distinctBy {it.rig}.take(2)
        assertEquals(pair.reversed(),index.sharedSet(pair.reversed())?.second)
        assertNull(index.sharedSet(listOf(pair.first(),pair.first())))
        assertNull(index.sharedSet(listOf(pair.first(),takes.first {it.source!=pair.first().source})))
        assertNull(index.sharedSet(listOf(index.byCategory.getValue("joint").first())))
        assertEquals(201,takes.count {index.sharedSet(listOf(it))!=null})
        assertEquals(39,index.byCategory.getValue("aliases").count {index.sharedSet(listOf(it))!=null})
    }
    @Test fun supplementalScenesUseThePairedTakesInSeatOrder(){
        val scenes=index.shows.filter {it.supplemental}
        assertEquals(9,scenes.size)
        for(scene in scenes){
            val pair=index.pairedTakes(scene)
            assertEquals(scene.seats.map {it.role},pair.map {it.rig})
            assertTrue(pair.all {it.source==scene.id && it.seconds==scene.seconds})
        }
    }

    @Test fun followTracksMirroredWorldXAndNeverAccumulatesAcrossSeeks(){
        assertEquals(2,followJoint(listOf("mesh","Bip001","Bip001 Pelvis","Hip_Weapon")))
        assertEquals(1,followJoint(listOf("root","Bone_Spine")))
        assertEquals(0,followJoint(listOf("mesh")))
        assertEquals(-1,followJoint(emptyList()))
        val base=RigCamera(panX=.5f,panY=-.1f,panZ=.2f)
        val mark=FollowMark("fixture",2,1f,1f,1f)
        val at=FloatArray(16).also {it[12]=3f;it[13]=2f;it[14]=.5f}
        val changed=base.tracked(mark,at)
        assertEquals(-1.5f,changed.panX,0f)
        assertEquals(.9f,changed.panY,.0001f)
        assertEquals(-.3f,changed.panZ,.0001f)
        assertEquals(changed,base.tracked(mark,at))
        at[12]=Float.NaN
        assertSame(base,base.tracked(mark,at))
    }
}
