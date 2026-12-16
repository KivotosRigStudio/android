package io.github.kivotos.studio

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class RecastParityTest {
    private fun clip(seconds:Float,code:Int)=object:SampledAnimation {
        override val duration=seconds
        override val animatedNodes=setOf(code)
        override fun mouthTile(seconds:Float)=code*100+(seconds*10f).toInt()
        override fun sample(nodes:List<RigNode>,seconds:Float)=listOf(
            LocalPose(floatArrayOf(code.toFloat(),seconds,0f),floatArrayOf(0f,0f,0f,1f),floatArrayOf(1f,1f,1f)))
    }
    private fun local(seconds:Float,track:RecastTrack)=track.sample(emptyList(),seconds).single().position[1]
    private fun reject(block:()->Unit)=assertThrows(IllegalArgumentException::class.java,block)

    @Test fun unmappedSourcesRequireAnExactTakeWithABoundBone(){
        val empty=GameCatalog(GameRegion.CHINA,emptyList())
        val raw=index.byCategory.getValue("gesture").first()
        assertNull(raw.skeletonFor(empty))
        assertEquals("arona",raw.copy(rig="arona").skeletonFor(empty))
        assertEquals("aru_original",raw.copy(actor="aru_original").skeletonFor(empty))
        assertEquals("ch0230",raw.copy(driver="ch0230",actor="aru_original").skeletonFor(empty))
        val family=listOf(-1,0,1)
        assertFalse(usableRecastNodes(setOf(-1,0,9),family,true))
        assertTrue(usableRecastNodes(setOf(1),family,true))
        assertTrue(usableRecastNodes(setOf(0),family,false))
        assertNull(exactRecastClip(listOf("Wait"),raw.name,raw.rig))
    }

    @Test fun shortEntrancesDoNotDisappearFromGroupFraming(){
        val lane=RecastTrack(listOf(RecastPart(clip(.1f,1),at=1f)),8f)
        val times=framingSamples(0f,8f,false,listOf(lane,lane))
        assertEquals(6,times.size)
        assertEquals(1.05f,times.last(),.0001f)
        assertEquals(listOf(0f),framingSamples(0f,8f,true,listOf(lane)))
        assertEquals(5,framingSamples(2f,8f,false,listOf(lane)).size)
        assertEquals(5,framingSamples(1f,8f,false,listOf(lane)).size)
    }

    @Test fun uniqueLookupKeepsOnlyIndexDataAndFourLanguages(){
        assertEquals(13829,index.takes.size)
        assertEquals(index.takes.size,index.byId.size)
        assertEquals(33,index.shows.count {it.story})
        assertEquals(3,index.shows.count {!it.story})
        assertEquals(22,index.shows.count {!it.story}+JsonParser.parseReader(
            File("src/main/assets/jointCombos.json").reader()).asJsonArray.size())
        assertEquals(39,index.byCategory.getValue("aliases").size)
        assertTrue(index.byCategory.getValue("aliases").all {index.byId[it.source]?.category=="takes"})
        assertTrue(index.shows.all {it.titles.all(String::isNotBlank)})
        assertTrue(index.shows.all {it.seats.size in 1..4})
        assertTrue(index.takes.all {it.category in recastSections.values.flatten()})
        val forbidden=Regex("""https?://|\.glb(?:\.gz)?($|\s)|\.bin($|\s)|\.unity3d($|\s)|data:image""",RegexOption.IGNORE_CASE)
        for(key in listOf("recast-lookup.tsv","recast-scenes.tsv","recast-labels.tsv")){
            val rows=File("src/main/assets/$key").readLines()
            assertFalse(rows.any {forbidden.containsMatchIn(it)})
            if(key=="recast-labels.tsv")assertTrue(rows.all {it.split('\t').size==4})
        }
    }

    @Test fun everySupplementalGroupResolvesExactPhasesRegardlessOfOrder(){
        val groups=index.shows.filterNot {it.story}
        for(show in groups){
            for(phase in 0..1){
                val rows=show.seats.map {index.groupPhases(it.role)[phase]}
                assertEquals(show,index.matchedGroup(rows.reversed()))
                assertNull(index.matchedGroup(rows+rows.first()))
                assertNull(index.matchedGroup(rows.drop(1)))
                assertTrue(rows.all {it.name.contains(if(phase==0)"_Start_" else "_End_")})
                assertTrue(rows.filter {it.rig in setOf("ch0325","ch0326")}.all {it.name.endsWith("_02")})
            }
        }
        assertEquals(.46f,recastPlacement("group/magical","ch0325",2,3).x,0f)
        assertEquals(-.045f,recastPlacement("group/magical","ch0326",0,3).z,0f)
        assertEquals(.475f,recastPlacement(null,"a",0,2).x,0f)
    }

    @Test fun storyTakesBindOnlyToAuthoredRoles(){
        val scenes=index.shows.filter {it.story}
        for(take in index.byCategory.getValue("takes")){
            val show=index.byShow.getValue(take.source)
            assertEquals(take,index.storyAction(show,take.name))
            assertTrue(show.seats.any {it.role==take.rig})
        }
        assertTrue(scenes.all {storyChapter(it.name)!=null})
        assertNull(index.storyAction(scenes.first(),"unrelated_Cutin"))
        assertNull(index.storyAction(scenes.first(),"NP0206_Cutin_A_01"))
    }

    @Test fun regionVersionAndTimelineMatchAreStrict(){
        val show=index.shows.first()
        fun bundle(name:String,region:GameRegion=GameRegion.CHINA,present:Boolean=true)=GameBundle(region,name,8L,available=present)
        val owner=bundle("assets-_mx-prodresources-sccutscene_13000_01-_mxload-timelines-3030")
        val camera=bundle("assets-_mx-prodresources-sccutscene_13000_01-_mxload-prefabs-111")
        val texture=bundle("assets-_mx-prodresources-sccutscene_13000_01-_mxload-textures-99")
        val other=bundle("assets-_mx-prodresources-sccutscene_13000_02-_mxload-prefabs-other")
        val wrong=bundle("assets-_mx-prodresources-sccutscene_13000_01-_mxload-timelines-777",GameRegion.JAPAN)
        val missing=bundle("assets-_mx-prodresources-sccutscene_13000_01-_mxload-timelines-gone",present=false)
        val cat=GameCatalog(GameRegion.CHINA,listOf(owner,camera,texture,other,wrong,missing),"73")
        val (immediate,lazy)=storySources(cat,show,emptyList())
        assertEquals(listOf(owner,camera),immediate)
        assertEquals(setOf(owner.name,camera.name,texture.name),lazy.toSet())
        reject {storySources(cat,show,listOf(wrong.name))}
        reject {storySources(cat,show,listOf(missing.name))}
        reject {storySources(cat,index.shows[10],emptyList())}
    }

    @Test fun namePreservationAndSwapDoNotConsumeOneActorTwice(){
        val seats=listOf(PriorRole("rain","A",.1f),PriorRole("sun","B",-2f),PriorRole("cloud","C",2f))
        assertEquals(listOf("C","A","B",null),carryRecast(seats,1,listOf("cloud","rain","unknown","extra")))
        assertEquals(listOf("B","A","C"),carryRecast(seats,2,listOf("x","y","z")))
        assertEquals(listOf("C"),carryRecast(seats,2,listOf("sun")))
        assertEquals(listOf("A"),carryRecast(seats,0,listOf("x")))
    }

    @Test fun lineupsHoldShorterTakesWithoutStretchingAndRejectInvalidSizes(){
        val lineup=lineupTracks(listOf(clip(1f,7),clip(3f,8)))
        assertTrue(lineup.all {it.duration==3f})
        assertEquals(1f,local(2.2f,lineup.first()),0f)
        assertEquals(2.2f,local(2.2f,lineup.last()),0f)
        assertEquals(710,lineup.first().mouthTile(3f))
        for(n in 1..4)assertEquals(n,RecastRequest(RECAST_LINEUP,lineup=List(n){"a"}).lineup.size)
        reject {RecastRequest(RECAST_LINEUP)}
        reject {RecastRequest(RECAST_LINEUP,lineup=List(5){"x"})}
        reject {RecastRequest("scene/foo",lineup=listOf("a"))}
        reject {lineupTracks(emptyList())}
        reject {lineupTracks(List(5){clip(1f,0)})}
    }

    @Test fun timingHonorsAuthoredClipInSpeedGapsLateSeekAndLastFrame(){
        val first=RecastPart(clip(3f,1),at=.5f,span=1f,offset=.5f,speed=2f)
        val second=RecastPart(clip(1f,2),at=2f,span=1f)
        val track=RecastTrack(listOf(first,second),3f)
        assertNull(track.partAt(0f))
        assertSame(first,track.partAt(.5f));assertEquals(.5f,local(.5f,track),0f)
        assertEquals(1.5f,local(1f,track),0f)
        assertNull(track.partAt(1.5f));assertNull(track.mouthTile(1.9f))
        assertSame(second,track.partAt(2f));assertEquals(0f,local(2f,track),0f)
        assertEquals(1f,local(3f,track),0f)
        assertEquals(210,track.mouthTile(3f))
        assertEquals(115,track.mouthTile(1f))
        assertEquals(2f,track.firstVisible(1.51f,3f))
        assertNull(track.firstVisible(1.5f,2f))
    }

    @Test fun overlappingCutsSelectNewestActiveClipAndNeverBlendAcrossGap(){
        val first=RecastPart(clip(3f,1))
        val second=RecastPart(clip(1f,2),at=1f)
        val track=RecastTrack(listOf(first,second),3f)
        assertSame(second,track.partAt(1f))
        assertSame(first,track.partAt(2f))
        assertSame(second,track.partAt(1.1f))
        assertEquals(setOf(1,2),track.animatedNodes)
        val freeze=RecastPart(clip(2f,3),.1f,1.8f,.4f,2f,true)
        assertEquals(.4f,freeze.local(1.8f),0f)
        reject {RecastTrack(listOf(second,first),3f)}
        reject {RecastPart(clip(1f,1),speed=Float.NaN)}
        reject {RecastPart(clip(1f,1),span=-1f)}
    }

    @Test fun sequentialPlaybackUsesActualDurationsAndExactGroupCuts(){
        val track=sequentialRecast(listOf(clip(3f,1),clip(.7f,2),clip(.5f,3)))
        assertEquals(4.2f,track.duration,.0001f)
        assertEquals(129,track.mouthTile(2.97f))
        assertEquals(200,track.mouthTile(3.03f))
        assertEquals(300,track.mouthTile(3.7f))
        assertEquals(0f,local(3f,track),0f)
        val chain=index.chain(index.groupPhases("ch0326").first())
        assertEquals(index.groupPhases("ch0326"),chain)
    }

    @Test fun exactTakeLookupDisallowsLegacyReplacementAndUnrelatedOwners(){
        assertNull(exactRecastClip(listOf("Reizyo_New_Ex1_CutIn"),"Reizyo_Ex1_CutIn","reizyo"))
        val names=listOf("Kirara_Original_Victory_Start_Interaction","Erika_Original_Victory_Start_Interaction")
        assertEquals(names[0],exactRecastClip(names,"Victory_Start_Interaction","kirara_original"))
        assertNull(exactRecastClip(names,"Victory_Start_Interaction","aru_original"))
        assertNull(exactRecastClip(names,"Victory_Start_Interaction","kirara_original","erika_original"))
        assertNull(exactRecastClip(listOf("Victory_Start"),"Victory_Start_Interaction","kirara_original"))
        assertEquals("Aru_Original_Fomation_Pickup",exactRecastClip(listOf("Aru_Original_Fomation_Pickup"),
            "Formation_Pickup","aru_original"))
        assertEquals("ch0230",normalizeRecast("ＣＨ 0_2-30"))
    }

    companion object {
        private val index by lazy { RecastIndex.read(File("src/main/assets/recast-lookup.tsv").bufferedReader(),
            File("src/main/assets/recast-scenes.tsv").bufferedReader()) }
    }
}
