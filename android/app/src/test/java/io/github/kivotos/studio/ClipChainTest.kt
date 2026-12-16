package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class ClipChainTest {
    private fun clip(length:Float,id:Int)=object:SampledAnimation {
        override val duration=length
        override val animatedNodes=setOf(id)
        override fun mouthTile(seconds:Float)=id*100+(seconds*10).toInt()
        override fun sample(nodes:List<RigNode>,seconds:Float)=listOf(
            LocalPose(floatArrayOf(id.toFloat(),seconds,0f),floatArrayOf(0f,0f,0f,1f),floatArrayOf(1f,1f,1f)))
    }

    @Test fun clipLookupUsesTheExactActorAndRejectsAmbiguousSuffixes(){
        val clips=listOf("CH0258_01_Normal_Idle","CH0258_02_Normal_Idle","CH0258_01_Victory_Start_Interaction")
            .associateWith {name->RigClip(name){clip(1f,0)}}
        val actor=NativeActor("ch0258_02",emptyList(),emptyList(),clips)
        assertEquals("CH0258_02_Normal_Idle",actor.matchingClip("normal_idle"))
        assertNull(actor.matchingClip("idle"))
        assertEquals("CH0258_01_Victory_Start_Interaction",actor.matchingClip("01_Victory_Start_Interaction"))
    }

    @Test fun siblingsPreserveVariantAndLocalActorPrefix(){
        val names=listOf("01_Victory_Start_Interaction","01_Victory_End_Interaction","02_Victory_End_Interaction",
            "01_Victory_Ing_Interaction","Aru_Original_Fomation_Pickup","Aru_Original_Formation_Idle","Cafe_Walk")
        assertEquals(listOf(names[3],names[1]),followingClips(names[0],names,"Aru_Original"))
        assertEquals(listOf(names[5]),followingClips(names[4],names,"Aru_Original"))
        assertEquals(emptyList<String>(),followingClips("Cafe_Walk",names,"Aru_Original"))
    }

    @Test fun mixedNpcBankStartsWithTheActorsOwnIdle(){
        val clips=listOf("Helicopter_Normal_Idle","EN0002_Normal_Idle")
            .associateWith {name->RigClip(name){clip(1f,0)}}
        val actor=NativeActor("en0002",emptyList(),emptyList(),clips)
        assertEquals("EN0002_Normal_Idle",actor.initialClip()?.name)
    }

    @Test fun skillLinksKeepTheirNumberAndRejectDifferentNamedTails(){
        assertTrue(matchesExBattle("CH0187_Exs02","Exs_2"))
        assertTrue(matchesExBattle("CH0187_Exs02","CH0187_Exs02"))
        assertFalse(matchesExBattle("CH0187_Exs02","Exs01"))
        assertTrue(matchesExBattle("Airi_Original_Exs_Start","Exs_Start"))
        assertFalse(matchesExBattle("Airi_Original_Exs_Start","Exs_End"))
    }

    @Test fun onlyStandaloneCutInsLaunchUnity(){
        assertEquals(UnityExRoute.Mode.ORIGINAL,UnityExRoute.resolve(true,false,true,true))
        assertEquals(UnityExRoute.Mode.PLAYER_MISSING,UnityExRoute.resolve(true,false,false,true))
        assertEquals(UnityExRoute.Mode.ORIGIN_ENTRY_MISSING,UnityExRoute.resolve(true,false,true,false))
        assertEquals(UnityExRoute.Mode.WORKBENCH,UnityExRoute.resolve(true,true,true,true))
        assertEquals(UnityExRoute.Mode.WORKBENCH,UnityExRoute.resolve(true,true,false,false))
        assertEquals(UnityExRoute.Mode.WORKBENCH,UnityExRoute.resolve(false,true,true,false))
        assertEquals(UnityExRoute.Mode.EMPTY,UnityExRoute.resolve(false,false,true,true))
    }

    @Test fun directorUsesTheSelectedActorAndReturnsToTheStageOnTheFirstBattleFrame(){
        val rig=NativeActor("ch0187",emptyList(),emptyList(),emptyMap())
        val cut=object:SampledAnimation by clip(200f/30,0),ShotCamera {
            override fun camera(seconds:Float,aspect:Float)=floatArrayOf(seconds)
        }
        val chain=BattleSequence(cut,clip(166f/30,1))
        val first=StageMember(RigPlayback(rig,rig,clip(1f,2)))
        val second=StageMember(RigPlayback(rig,rig,chain,RigEdits(exEffects=false)))
        val gear=second.copy(only=setOf(0))
        val off=second.copy(playback=RigPlayback(rig,rig,chain,RigEdits(exCamera=false)))
        assertSame(second,listOf(first,gear,second).directorMember(first.playback))
        assertNull(listOf(first,gear,off).directorMember(off.playback))
        assertSame(second,listOf(gear.copy(only=null,playback=RigPlayback(rig,rig,cut)),second).directorMember(second.playback))
        assertEquals(12.2f,chain.duration,.00001f)
        assertNull(chain.camera(200f/30,16f/9))
        assertEquals(6.63f,chain.camera(6.63f,16f/9)!!.single(),0f)
    }

    @Test fun groupHoldsShortStartsAndChangesOnExactBoundary(){
        val chain=ClipChain(listOf(clip(1f,0),clip(2f,1)),joint=true,enabled=true,startWindow=3f)
        fun sample(sequence:ClipChain,seconds:Float)=sequence.sample(emptyList(),seconds).single().position.toList()
        assertEquals(5f,chain.duration,0f)
        assertEquals(listOf(0f,1f,0f),sample(chain,2.99f))
        assertEquals(listOf(1f,0f,0f),sample(chain,3f))
        assertEquals(10,chain.mouthTile(2.99f))
        assertEquals(100,chain.mouthTile(3f))
        assertEquals(listOf(1f,2f,0f),sample(chain,6f))
        val startOnly=chain.copy(enabled=false)
        assertEquals(1f,startOnly.duration,0f)
        assertEquals(setOf(0),startOnly.animatedNodes)
        assertEquals(listOf(0f,1f,0f),sample(startOnly,5f))
        val ordinary=ClipChain(listOf(clip(.5f,0),clip(2f,1),clip(.25f,2)),enabled=true)
        assertEquals(listOf(2f,0f,0f),sample(ordinary,2.5f))
    }
}
