package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class ActorPickerRequestTest {
    @Test fun busyTabSwitchIsLimitedToOrdinaryPicksInEitherDirection(){
        assertTrue(canSwitchActorTab(false,null,true))
        for(side in listOf(true,false)){
            assertTrue(canSwitchActorTab(true,side,false))
            assertFalse(canSwitchActorTab(true,side,true))
        }
        assertFalse(canSwitchActorTab(true,null,false))
        assertFalse(canSwitchActorTab(true,null,true))
    }

    @Test fun tapBeforeRecompositionGoesToTheNewTabOrIsRejected(){
        assertEquals("B",actorPickerTarget("A","B",true))
        assertEquals("A",actorPickerTarget("B","A",true))
        assertEquals("A",actorPickerTarget("A","A",false)) // explicit pick can preempt default preview
        assertNull(actorPickerTarget("A","B",false))
        assertNull(actorPickerTarget("C","A",true))
        assertNull(actorPickerTarget("A","C",true))
        assertNull(actorPickerTarget("B","EX",true))
    }

    @Test fun onlyTheCommittedCardAffectsItsOriginalHistory(){
        val original="recent/CHINA/角色"
        val other="recent/CHINA/本机"
        val prefs=mutableMapOf(original to listOf("old","one","two","three","four"))
        val a=ActorPickerRequest("A",original,"one")
        val b=ActorPickerRequest("B",other,"local")
        var callbacks=0
        fun committed(req:ActorPickerRequest)=req.deliver("B",{prefs[it].orEmpty()},{key,ids->prefs[key]=ids}){callbacks++}
        committed(a)
        assertEquals(0,callbacks)
        assertEquals(listOf("one","old","two","three","four"),prefs[original])
        assertFalse(other in prefs)
        committed(b)
        assertEquals(1,callbacks)
        assertEquals(listOf("local"),prefs[other])
        committed(ActorPickerRequest("B",original,"new"))
        assertEquals(listOf("new","one","old","two","three"),prefs[original])
    }

    @Test fun dismissedOldFailureDoesNotDismissASecondFailureWithTheSameText(){
        val old=StudioLoadFailure("A missing")
        val fresh=StudioLoadFailure(old.text)
        assertTrue(canChangeTabAfterFailure(null,old,true))
        assertTrue(canChangeTabAfterFailure(old,old,true))
        assertFalse(canChangeTabAfterFailure(old,old,false))
        assertFalse(canChangeTabAfterFailure(fresh,old,true))
        assertFalse(canChangeTabAfterFailure(fresh,null,false))
    }

    @Test fun documentImportsDoNotCreateRecents(){
        var borrowed=false
        ActorPickerRequest("C","recent/CHINA/角色",null).deliver("C",{error("import should not read")},{_,_->fail()}){borrowed=true}
        assertTrue(borrowed)
    }
}
