package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

/** Local class-74 ordinary motion, optionally loading the very same B with reordered meshes. */
class OrdinaryDeferredPropTest {
    private fun model(key:String,names:List<String>,origin:String="CHINA/73"):NativeActor {
        val nodes=(listOf("root")+names).mapIndexed { i,name->
            RigNode(name,if(i==0)-1 else 0,if(i==0)name else "root/$name",
                FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)
        }
        val meshes=names.mapIndexed {i,name->
            RigMesh(i+1,FloatArray(0),FloatArray(0),FloatArray(0),IntArray(0),
                IntArray(0),emptyList(),emptyList(),group=name)
        }
        return NativeActor(key,nodes,meshes,emptyMap(),origin)
    }

    private val a=model("performer",listOf("body","IceCream","Halo","SM01_weapon"))
    private val full=model("driver",listOf("supplied_prop","body","Halo","SM02_weapon"))
    private var reads=0
    private fun pending(origin:String=full.origin)=NativeActor(full.key,
        model(full.key,listOf("body","supplied_prop")).nodes,emptyList(),emptyMap(),origin).apply {
        loadModel={reads++;full}
    }

    private fun clip(b:NativeActor,name:String,mark:Boolean=true,node:String="body",duration:Float=.67f):UnityAnimation {
        val buf=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val asset=UnityAsset("cab-local-deferred-props",buf)
        val path=CRC32().apply {update(node.toByteArray())}.value.toInt()
        val bindings=listOf(mapOf("typeID" to 4,"path" to path,"attribute" to 1,"customType" to 0))
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to floatArrayOf(0f,0f,0f,1f,0f,0f),
                "m_CurveCount" to 3,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to FloatArray(0)))
        val obj=UnityObject(asset,1,74,ByteBuffer.allocate(4)){
            mapOf("m_Name" to name,"m_ClipBindingConstant" to mapOf("genericBindings" to bindings),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to duration,
                    "m_Clip" to mapOf("data" to data)))
        }
        return UnityAnimation(b,obj).also {if(mark)it.markOrdinaryTakes()}
    }

    private fun slot(b:NativeActor,motion:SampledAnimation,edits:RigEdits=RigEdits())=ActorSlot().apply {
        actor=a;driver=b;playback=RigPlayback(a,b,motion,edits)
    }
    private fun ActorSlot.members()=stageMembers(listOf(this),emptyList())

    @Test fun deferredOrdinaryIdleAndMoveHideOnlyUnrelatedAPropsBeforeAndAfterFullB(){
        val b=pending()
        for(take in listOf("Normal_Idle","Move_Ing","Cafe_Walk")){
            val motion=clip(b,take)
            val slot=slot(b,motion)
            assertEquals(setOf(1),slot.members().single().exclude)
            slot.weapon=Equipment("隐藏")
            assertEquals(setOf(1,3),slot.members().single().exclude)
            slot.weapon=Equipment()
            assertEquals(setOf(1),slot.members().single().exclude)
            slot.driver=full
            slot.playback=RigPlayback(a,full,motion)
            val loaded=slot.members()
            assertEquals(setOf(1),loaded.first().exclude)
            assertEquals(setOf(0),loaded.last().only)
            assertSame(full,loaded.last().playback.actor)
            assertEquals(setOf(2),loaded.last().playback.animation.animatedNodes)
            slot.hiddenProps["supplied_prop"]=true
            assertEquals(setOf(1),slot.members().single().exclude)
        }
        assertEquals(0,reads)
    }

    @Test fun ordinarySequenceUsesBWhenEnabledAndDisabledAndKeepsEditedAAndNonOrdinary(){
        val b=pending()
        val take=clip(b,"Move_Ing")
        val chain=ClipChain(listOf(take,clip(b,"Move_End")))
        for(enabled in listOf(false,true))
            assertEquals(setOf(1),slot(b,chain.copy(enabled=enabled)).members().single().exclude)
        val custom=RigEdits(secondary="chosen")
        val actorMix=RigEdits(mix=mapOf(BoneGroup.SECONDARY to BoneSource.A))
        for(other in listOf(slot(b,take,custom),slot(b,take,actorMix),
            slot(b,clip(b,"Move_Ing",mark=false)),slot(b,clip(b,"Exs_1")),
            slot(b,chain.copy(joint=true)),slot(a,clip(a,"Move_Ing")),
            slot(b,RecastTrack(listOf(RecastPart(take)),take.duration)))){
            assertTrue(other.members().single().exclude.isEmpty())
        }
        for(origin in listOf("GLB","CHINA/72","JAPAN/73")){
            val foreign=pending(origin)
            assertTrue(slot(foreign,clip(foreign,"Move_Ing")).members().single().exclude.isEmpty())
        }
        assertEquals(0,reads)
    }

    @Test fun reloadingRebindsCurvesAndInvalidatesOldFramesWithoutRewindingOrLosingTrim(){
        val b=pending()
        val first=clip(b,"Move_Ing")
        val chain=ClipChain(listOf(first,clip(b,"Move_End")))
        for(motion in listOf(first,chain,chain.copy(enabled=true))){
            val slot=slot(b,motion)
            fun key()=workbenchResetIdentity(strictWorkbenchMotionKey(4,false,listOf(slot)),null,listOf(slot))
            val before=key()
            val clock=WorkbenchTransportClock(before)
            val previousFrame=clock.frameEpoch
            clock.seconds.floatValue=.17f
            clock.trim.value=.1f.. .95f
            slot.driver=full
            slot.playback=RigPlayback(a,full,motion)
            val now=key()
            assertNotEquals(before,now)
            clock.applyCommit(now,now)
            assertEquals(.17f,clock.seconds.floatValue,0f)
            assertEquals(.1f.. .95f,clock.trim.value)
            assertFalse(clock.writeFrame(previousFrame,before,now,true,.54f,false) {})
            assertTrue(clock.writeFrame(clock.frameEpoch,now,now,true,.18f,false) {})
            slot.playback=RigPlayback(a,full,clip(full,"Move_Ing"))
            val another=key()
            clock.applyCommit(another,another)
            assertEquals(0f,clock.seconds.floatValue,0f)
            assertEquals(0f..1f,clock.trim.value)
        }
    }

    @Test fun borrowedDefaultsUseTheActorBeforeAHelperEvenWhenTheHelperHasValidCurves(){
        val recipient=model("a",listOf("Bip001 Pelvis","body"))
        val b=model("b",listOf("Bip001_Pelvis","vehicle","body"))
        fun check(helper:String,expected:String){
            val reads=mutableListOf<String>()
            val (selection,take)=b.defaultOrdinaryTake(helper,listOf(helper,"Other_Normal_Idle",expected),recipient){name->
                reads+=name
                clip(b,name,node=if(name==expected)"Bip001_Pelvis" else "vehicle")
            }
            assertEquals(expected,selection)
            assertEquals(setOf(1),take.animatedNodes)
            assertEquals(listOf(expected),reads)
        }
        check("Rabbit_Formation_Pickup","Cafe_Walk")
        check("SM008101_Normal_Idle","b_Cafe_Idle")
        check("SM008101_Normal_Idle","Normal_Idle")
    }

    @Test fun exactNameWithoutBodyCurvesCannotOutrankTheActorAndNeverChangesManualOrSelfPlayback(){
        val recipient=model("a",listOf("Bip001 Pelvis","body"))
        val b=model("b",listOf("Bip001 Pelvis","vehicle"))
        val helper="SM008101_Normal_Idle"
        val available=listOf(helper,"Normal_Idle","Cafe_Idle")
        val reads=mutableListOf<String>()
        fun open(name:String):SampledAnimation {
            reads+=name
            return clip(b,name,node=if(name=="Cafe_Idle")"Bip001 Pelvis" else "vehicle")
        }
        assertEquals("Cafe_Idle",b.defaultOrdinaryTake(helper,available,recipient,::open).first)
        assertEquals(listOf("Normal_Idle","Cafe_Idle"),reads)
        // The prop take remains selectable and sampleable by the picker.
        assertEquals(setOf(2),open(helper).also {it.requireUsableOrdinaryTake()}.animatedNodes)
        assertEquals(helper,b.defaultOrdinaryTake(helper,available,b,::open).first)
        assertEquals(helper,b.defaultOrdinaryTake(helper,available,model("a",listOf("Bip001 Pelvis"),"GLB"),::open).first)
        assertEquals(helper,b.defaultOrdinaryTake(helper,available.take(2),recipient,::open).first)
    }

    private fun ActorSlot.atClock()=workbenchResetIdentity(
        strictWorkbenchMotionKey(4,false,listOf(this)),null,listOf(this))

    private fun ActorSlot.take(performer:NativeActor,source:NativeActor,name:String="Move_Ing",duration:Float=.67f){
        actor=performer
        driver=source
        playback=RigPlayback(performer,source,clip(source,name,mark=performer!==source,duration=duration))
    }

    @Test fun realEndThenChangingAChangingBOrSwappingStartsTheNextMotion(){
        // Same 0.67 s borrowed Move_Ing → self-play transition as the non-looping preview.
        for((performer,source) in listOf(full to full,a to a,full to a)){
            val slot=slot(full,clip(full,"Move_Ing"))
            val old=slot.atClock()
            val clock=WorkbenchTransportClock(old)
            var playing=true
            assertTrue(clock.writeFrame(clock.frameEpoch,old,old,playing,.67f,true){clock.endedAt(slot);playing=false})
            assertFalse(playing)
            slot.take(performer,source)
            val next=slot.atClock()
            clock.applyCommit(next,next,slot){playing=true}
            assertEquals(0f,clock.seconds.floatValue,0f)
            assertTrue("actor changed but the fresh clock stayed paused",playing)
            assertTrue(clock.writeFrame(clock.frameEpoch,next,next,playing,.04f,false){fail()})
            assertEquals(.04f,clock.seconds.floatValue,0f)
        }
    }

    @Test fun firstFrameForNewOwnerCannotShowPreviousSecondsOrTrim(){
        val slot=slot(full,clip(full,"Move_Ing",duration=4f))
        val old=slot.atClock()
        val clock=WorkbenchTransportClock(old)
        clock.seconds.floatValue=3.31f
        clock.trim.value=.1f.. .85f
        val epoch=clock.frameEpoch
        slot.take(a,a,"Cafe_Walk",duration=1.73f)
        val next=slot.atClock()
        // AndroidView and timeline read the new selection before SideEffect commits the clock.
        val (displayTime,displayTrim)=clock.preview(next)
        assertEquals(0f,displayTime,0f)
        assertEquals(0f..1f,displayTrim)
        assertEquals(3.31f,clock.seconds.floatValue,0f)
        assertEquals(.1f.. .85f,clock.trim.value)
        assertEquals(epoch,clock.frameEpoch)
        clock.applyCommit(next,next)
        assertEquals(0f,clock.seconds.floatValue,0f)
        assertEquals(0f..1f,clock.trim.value)
    }

    @Test fun manualPauseOrSeekAtTheExactEndIsNotANaturalStop(){
        for(action in listOf("pause","seek","background","hidden","cancel","stale","reclick","new slot","different install","joint")){
            val slot=slot(full,clip(full,"Move_Ing"))
            val old=slot.atClock()
            val clock=WorkbenchTransportClock(old)
            if(action!="pause")assertTrue(clock.writeFrame(clock.frameEpoch,old,old,true,.67f,true){clock.endedAt(slot)})
            when(action) {
                "pause","seek" -> { clock.invalidateFrames(); clock.seconds.floatValue=.67f }
                "background" -> clock.forgetEnd()
                "cancel" -> {
                    clock.applyCommit(old,old,slot){fail(action)}
                    assertEquals(.67f,clock.seconds.floatValue,0f)
                    continue
                }
            }
            val nextSlot=if(action=="new slot")ActorSlot() else slot
            when(action) {
                "reclick"->slot.take(a,full)
                "different install"->model("jp",listOf("body"),"JAPAN/1").let {slot.take(it,it)}
                "joint"->{slot.take(full,full);slot.playback=RigPlayback(full,full,ClipChain(listOf(clip(full,"Move_Ing")),joint=true))}
                else->nextSlot.take(full,full)
            }
            val next=nextSlot.atClock()
            if(action=="stale"){
                clock.applyCommit(next,old,slot){fail(action)}
                assertEquals(.67f,clock.seconds.floatValue,0f)
            } else {
                clock.applyCommit(next,next,nextSlot.takeUnless {action=="hidden"}){fail(action)}
                assertEquals(0f,clock.seconds.floatValue,0f)
            }
        }
    }

    @Test fun lateDriverMeshPreservesNaturalEndAndNeverRestartsItself(){
        val b=pending()
        val motion=clip(b,"Move_Ing")
        val slot=slot(b,motion)
        val old=slot.atClock()
        val clock=WorkbenchTransportClock(old)
        clock.trim.value=.1f.. .9f
        assertTrue(clock.writeFrame(clock.frameEpoch,old,old,true,.603f,true){clock.endedAt(slot)})
        slot.driver=full
        slot.playback=RigPlayback(a,full,motion)
        val loaded=slot.atClock()
        assertNotEquals(old,loaded)
        val previous=clock.preview(old)
        assertEquals(.603f,previous.seconds,0f)
        assertEquals(.1f.. .9f,previous.trim)
        assertEquals(previous,clock.preview(loaded))
        clock.applyCommit(loaded,loaded,slot){fail("mesh rebind is not a cast switch")}
        assertEquals(previous,clock.preview(loaded))
        slot.take(full,full)
        val next=slot.atClock()
        var resumed=0
        clock.applyCommit(next,next,slot){resumed++}
        clock.applyCommit(next,next,slot){resumed++}
        assertEquals(1,resumed)
    }

    @Test fun fastAThenBOnlyShowsFinalOwnerAndCannotUndoSubsequentSeek(){
        val slot=slot(full,clip(full,"Move_Ing"))
        val old=slot.atClock()
        val clock=WorkbenchTransportClock(old)
        val epoch=clock.frameEpoch
        clock.seconds.floatValue=.61f
        clock.trim.value=.12f.. .95f
        val paused=clock.preview(old)
        slot.take(full,full)
        val middle=slot.atClock()
        slot.take(full,a,"Cafe_Walk")
        val last=slot.atClock()
        assertEquals(WorkbenchPreview(0f,0f..1f),clock.preview(middle))
        assertEquals(WorkbenchPreview(0f,0f..1f),clock.preview(last))
        clock.applyCommit(middle,last,slot){fail()}
        assertEquals(paused,clock.preview(old))
        assertEquals(epoch,clock.frameEpoch)
        assertFalse(clock.writeFrame(epoch,old,last,true,.67f,true){fail("stale writer")})
        clock.applyCommit(last,last,slot){fail("manual pause")}
        clock.invalidateFrames()
        clock.seconds.floatValue=.19f
        clock.trim.value=.15f.. .88f
        clock.applyCommit(middle,last,slot){fail()}
        clock.applyCommit(last,last,slot){fail()}
        assertEquals(WorkbenchPreview(.19f,.15f.. .88f),clock.preview(last))
    }
}
