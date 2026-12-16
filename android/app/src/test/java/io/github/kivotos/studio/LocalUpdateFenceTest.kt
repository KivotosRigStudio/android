package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalUpdateFenceTest {
    @Test fun cancelledMetadataWriteRetriesEvenOnUnchangedRefresh(){
        val q=PendingIndexWrites()
        val both=GameRegion.entries.toSet()
        val cn=setOf(GameRegion.CHINA);val jp=setOf(GameRegion.JAPAN)
        both.forEach(q::mark)
        assertEquals(both,q.plan(both,both))
        // No acknowledgement: UI took priority while the disk write was in flight.
        assertEquals(both,q.plan(both,both))
        q.stored(cn)
        assertEquals(emptySet<GameRegion>(),q.plan(both,cn))
        assertEquals(jp,q.plan(both,both))
        q.stored(jp)
        assertTrue(q.plan(both,both).isEmpty())
    }
    @Test fun missingOrRevokedRegionCannotRetryStaleMetadata(){
        val q=PendingIndexWrites()
        val both=GameRegion.entries.toSet()
        both.forEach(q::mark)
        q.plan(setOf(GameRegion.JAPAN),emptySet())
        assertEquals(setOf(GameRegion.JAPAN),q.plan(both,both))
        q.clear()
        assertTrue(q.plan(both,both).isEmpty())
    }
    @Test fun pendingIndexCannotInvalidateCurrentTapOrAliasAnEqualCatalog(){
        val active=GameCatalog(GameRegion.CHINA,emptyList(),"73")
        val replacement=active.copy()
        val store=RosterWindows<GameCatalog,Any>()
        val a=store.select(active){Any()}
        val b=store.select(replacement){Any()}
        assertNotSame(a,b)
        assertSame(a,store.select(active){error("the current row must remain resolvable")})
        assertSame(b,store.select(replacement){error("the pending row must remain resolvable")})
    }
    @Test fun userOptOutAndProcessDisconnectAreSeparate(){
        val f=LocalUpdateFence(true)
        assertNull(f.claim())
        f.resume()
        val a=requireNotNull(f.claim())
        assertTrue(f.accepts(a))
        f.disconnect()
        f.pause();f.resume()
        assertNull(f.claim())
        assertTrue(f.enabled)
        f.manualConnect()
        assertNotNull(f.claim())
        f.enable(false)
        f.pause();f.resume()
        assertNull(f.claim())
        f.manualConnect()
        assertNull(f.claim())
        assertFalse(f.enabled)
        f.enable(true)
        assertNotNull(f.claim())
    }
    @Test fun preferJapanOnStartupAndKeepTheSelectedServerDuringRefresh(){
        val cn=GameRegion.CHINA; val jp=GameRegion.JAPAN
        assertEquals(jp,chooseRefreshRegion(null,setOf(cn,jp)))
        assertEquals(cn,chooseRefreshRegion(cn,setOf(cn,jp)))
        assertEquals(cn,chooseRefreshRegion(cn,setOf(jp)))
        assertEquals(jp,chooseRefreshRegion(null,setOf(jp)))
        assertEquals(cn,chooseRefreshRegion(null,setOf(cn)))
        assertNull(chooseRefreshRegion(null,emptySet()))
    }
    @Test fun noStalePublicationAfterPauseManualReplacementOrRevocation(){
        val f=LocalUpdateFence(true)
        f.resume()
        val a=requireNotNull(f.claim());f.pause()
        assertFalse(f.accepts(a))
        f.resume();val b=requireNotNull(f.claim());f.invalidate()
        assertFalse(f.accepts(b))
        val c=requireNotNull(f.claim());val d=requireNotNull(f.claim())
        assertFalse(f.accepts(c));assertTrue(f.accepts(d));f.enable(false)
        assertFalse(f.accepts(d));assertFalse(f.accepts(a))
    }
    @Test fun rosterAcceptsIdsButNoAssetNamesPathsOrFileProviderUris(){
        val known=setOf("ch0230","kirara_original")
        val ready=setOf("ch0367","ch10001_summer","np1000","new_actor","ch0230","kirara_original","bg_01",
            "_mxcommon","ex_ch0145","fx_smoke","ch0101_weapon","camera","ch0367_cutin","ch0101_mesh",
            "field_npc","../id","content:bad","one/two","ch1.txt","X".repeat(120))
        assertEquals(listOf("ch0367","ch10001_summer","field_npc","new_actor","np1000"),
            LocalRosterKeys.candidates(ready,known))
    }
    @Test fun initialBaselineIsNotAnUpgradeAndDeletedKeysCannotRemain(){
        val old=setOf("a","b","c")
        val current=setOf("b","c","d","fx_11","kick_cam","bad name")
        assertTrue(LocalRosterKeys.additions(old,null).isEmpty())
        assertEquals(setOf("d"),LocalRosterKeys.additions(current,old))
        assertEquals(setOf("b","d"),LocalRosterKeys.additions(current,old,setOf("b","a")))
        assertEquals(emptySet<String>(),LocalRosterKeys.additions(old,old))
    }
}
