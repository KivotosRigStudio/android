package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ExPlaybackTest {
    private val flags=listOf(false,true)

    @Test fun standaloneAndCompositeRoutesAgreeWithTheProductionDispatcher(){
        for(cut in flags)for(battle in flags)for(player in flags)for(entry in flags){
            val mode=UnityExRoute.resolve(cut,battle,player,entry)
            val route=exPlayback(cut,battle,player,entry)
            when{
                battle->{
                    assertEquals(UnityExRoute.Mode.WORKBENCH,mode)
                    assertEquals(if(cut)ExPlayback.STAGE_SEQUENCE else ExPlayback.STAGE_BATTLE,route.requirePlayable())
                    assertEquals(route,stageExPlayback(cut,battle,false))
                    assertEquals(route.label,route.menuLabel(true))
                }
                !cut->assertEquals(ExPlayback.EMPTY,route)
                !player->assertEquals(ExPlayback.PLAYER_MISSING,route)
                !entry->assertEquals(ExPlayback.ENTRY_MISSING,route)
                else->{
                    assertEquals(UnityExRoute.Mode.ORIGINAL,mode)
                    assertEquals(ExPlayback.NATIVE_SINGLE,route.requirePlayable())
                    assertEquals(route.label,route.menuLabel(false))
                    assertNotEquals(route.label,route.menuLabel(true))
                }
            }
            assertEquals(battle || cut && player && entry,route.playable)
            if(!route.playable)assertEquals(route.label,assertThrows(IllegalStateException::class.java){route.requirePlayable()}.message)
        }
    }

    @Test fun verifiedMissingCameraIsOnlyAPreviewAndCannotBecomeASequence(){
        for(player in flags)for(entry in flags){
            assertEquals(ExPlayback.STAGE_PREVIEW,exPlayback(true,false,player,entry,true).requirePlayable())
            assertEquals(ExPlayback.PREVIEW_CONFLICT,exPlayback(true,true,player,entry,true))
            assertFalse(exPlayback(false,false,player,entry,true).playable)
            assertFalse(exPlayback(false,true,player,entry,true).playable)
        }
        assertEquals(ExPlayback.STAGE_DIRECTOR,stageExPlayback(true,false,false))
        assertEquals(ExPlayback.EMPTY,stageExPlayback(false,false,false))
    }

    @Test fun allRouteAndMenuLabelsHaveFourTranslations(){
        val rows=File("src/main/assets/native-labels.tsv").readLines().map{it.split('|')}.groupBy{it.first()}
        val keys=ExPlayback.entries.flatMap {listOf(it.label,it.menuLabel(true))}+
            listOf("技能特写（优先 Unity）","工作台连播 EX 特写与技能","可拖动和导出，暂不支持 Unity 原生连播","在工作台单独播放技能动作")
        for(key in keys.distinct()){
            val row=rows[key].orEmpty().singleOrNull()
            assertNotNull(key,row)
            assertEquals(key,4,row!!.size)
            assertTrue(key,row.all {it.isNotBlank()})
        }
    }
}
