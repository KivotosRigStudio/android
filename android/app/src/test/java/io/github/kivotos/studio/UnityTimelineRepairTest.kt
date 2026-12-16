package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class UnityTimelineRepairTest {
    private fun node(name:String,parent:Int)=RigNode(name,parent,name,FloatArray(3),identityRotation,
        floatArrayOf(1f,1f,1f),true)

    @Test fun fixedTimelineTailAndRewindUseActualSample() {
        val actor=NativeActor("unit",listOf(node("root",-1)),emptyList(),emptyMap())
        val pose=UnityLivePose(actor,2f)
        fun at(t:Float)=pose.withSample(t,floatArrayOf(t,0f,0f,0f,0f,0f,1f,1f,1f,1f),intArrayOf(0)){
            pose.sample(actor.nodes,t).single().position[0]
        }
        assertTrue(runCatching {at(2.5f)}.isFailure)
        pose.bindTimelineDuration(3f)
        for(t in listOf(2.5f,3f,.25f))assertEquals(t,at(t),0f)
        assertTrue(runCatching {at(3.1f)}.isFailure)
        assertTrue(runCatching {pose.bindTimelineDuration(Float.NaN)}.isFailure)
        pose.bindTimelineDuration(1.5f)
        assertTrue(runCatching {at(2f)}.isFailure)
    }

    @Test fun rendererOffDoesNotDeactivateSceneryChildren() {
        val parent=node("scenery",-1)
        val child=node("screen",0)
        val s=StorySwitches(2)
        fun draw(p:RigNode=parent,cue:Boolean?=null,finite:Boolean=true)=
            s.draw(0,p,cue,null,finite) to s.draw(1,child,null,null,true)
        s.enabled[0]=false
        assertEquals(false to true,draw())
        s.active[0]=false
        assertEquals(false to false,draw())
        s.active[0]=null
        assertEquals(false to true,draw(parent.copy(activeSelf=false),cue=true))
        assertEquals(false to false,draw(cue=false))
        assertEquals(false to false,draw(finite=false))
        s.enabled[0]=null
        assertEquals(false to true,draw(parent.copy(rendererEnabled=false)))
        assertEquals(true to true,draw())
    }

    @Test fun scrubCommitsOnlyLastPositionAndDiscardsCancelledTouches() {
        val seek=UnityScrub()
        seek.start(true)
        repeat(200){assertNull(seek.change(it*50))}
        assertNull(seek.change(12))
        assertEquals(12,seek.stop(true))
        assertNull(seek.stop(true))
        assertEquals(180,seek.change(180))
        seek.start(true);seek.change(11);seek.cancel()
        assertNull(seek.stop(true))
        seek.start(true);seek.change(42);assertNull(seek.stop(false))
        seek.start(true);assertNull(seek.stop(true))
        assertFalse(seek.dragging)
    }
}
