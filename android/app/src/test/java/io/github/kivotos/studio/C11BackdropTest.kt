package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Small stand-ins for the independently observed native PPtr tree; no game
 * archive, Android renderer or Web data is involved here. */
class C11BackdropTest {
    private fun archive(name:String,vararg external:String):UnityArchive {
        val header=ByteBuffer.allocate(72).apply {
            put("UnityFS\u0000".toByteArray()).putInt(7).put(0).put(0)
            putLong(capacity().toLong()).putInt(24).putInt(24).putInt(0)
        }
        val data=ByteBuffer.allocate(256).apply {
            position(8);putInt(22)
            position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(external.size)
            for(path in external)put(ByteArray(21)).put(path.toByteArray()).put(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        return UnityArchive(name,header.array()).apply {assets+=UnityAsset(name,data)}
    }
    private fun UnityAsset.add(id:Long,type:Int,name:String="",vararg fields:Pair<String,Any>):UnityObject {
        val raw=name.toByteArray()
        val data=ByteBuffer.allocate(4+raw.size).order(ByteOrder.LITTLE_ENDIAN).apply {putInt(raw.size);put(raw);rewind()}
        val values=mapOf("m_Name" to name,*fields)
        return UnityObject(this,id,type,data){values}.also {objects[id]=it}
    }
    private fun ref(id:Long,file:Int=0)=mapOf("m_FileID" to file,"m_PathID" to id)
    private fun component(id:Long)=mapOf("component" to ref(id))
    private fun crc(name:String)=java.util.zip.CRC32().apply {update(name.toByteArray(Charsets.UTF_8))}.value.toInt()



    private val room="FX_FX_CH0230_EX1_Cam_BG_Sb"
    private val root="FX_CH0230_EX1_Cam_Piano_Ani"
    private data class Shot(val motion:DirectorMotion,val control:DirectorClip,val library:UnityLibrary,val source:NativeActor,
                            val alternate:DirectorClip)
    private fun shot(wrongBinding:Boolean=false,missingMaterial:Boolean=false,dynamic:Boolean=false,
                     dormantParticles:Boolean=false,visibleParticles:Boolean=false,subEmitter:Boolean=false,
                     particleMesh:Long=0L,controller:Long=0L,avatar:Long=0L,animateRenderer:Boolean=false,
                     fxBranch:String?=null,fxForeignClass:Int?=null,fxCollision:Boolean=false,
                     fxIncomplete:Boolean=false,fxBadOwner:Boolean=false,
                     roomRecording:Boolean=false,recordingClass:Int=4,recordingPath:Int=0,
                     recordingEvent:Boolean=false,wrongScript:Boolean=false,postMode:Int=1,particleCurve:Boolean=false,
                     recordingEuler:Boolean=false,loopMotion:Boolean=false,extraPaths:List<String> = emptyList()):Shot{
        val body=archive("cab-timeline","cab-prefab")
        val original=archive("cab-prefab","unity default resources","cab-materials")
        val external=archive("cab-materials")
        val b=body.assets.single()
        val a=original.assets.single()
        val m=external.assets.single()
        fun vec(x:Float=0f,y:Float=0f,z:Float=0f)=mapOf("x" to x,"y" to y,"z" to z)
        fun node(id:Long,name:String,parent:Long,children:List<Long>,components:List<Long> = emptyList(),
                 offset:Float=0f,on:Boolean=true,layer:Int=8){
            a.add(id,1,name,"m_Component" to (listOf(component(id+1))+components.map(::component)),
                "m_IsActive" to on,"m_Layer" to layer)
            a.add(id+1,4,name,"m_GameObject" to ref(id),"m_Father" to ref(parent),
                "m_Children" to children.map {ref(it+1)},"m_LocalPosition" to vec(offset),
                "m_LocalScale" to vec(1f,1f,1f),"m_LocalRotation" to (vec()+("w" to 1f)))
        }
        fun quad(i:Long,mat:Long){
            a.add(i,33,"Mesh","m_Mesh" to ref(10210,1))
            a.add(i+1,23,"Original Renderer","m_Materials" to listOf(ref(mat,2)),"m_Enabled" to true)
        }
        m.add(61,21,"RoomMaterial","m_Shader" to ref(92),"m_SavedProperties" to mapOf("m_Colors" to emptyList<Any>(),
            "m_TexEnvs" to listOf(mapOf("first" to "_MainTex","second" to mapOf("m_Texture" to ref(62))))))
        m.add(62,28,"RoomTex","m_Width" to 1,"m_Height" to 1,"m_TextureFormat" to 4,
            "m_StreamData" to mapOf("size" to 0),"image data" to byteArrayOf(110,42,91,-1))
        node(10,root,0,listOf(20,30,40),listOf(12),offset=7f)
        val extraIds=extraPaths.indices.map {110L+10L*it}
        node(20,room,11,listOf(50L,70L)+listOfNotNull(80L.takeIf {fxBranch!=null})+extraIds,
            if(dormantParticles)listOf(22,23,24) else if(roomRecording)listOf(24) else emptyList(),offset=-3f)
        for((i,name) in extraPaths.withIndex())node(extraIds[i],name,21,emptyList(),on=false)
        if(dormantParticles){
            a.add(22,198,"ParticleSystem","m_GameObject" to ref(20),
                "SubModule" to mapOf("enabled" to subEmitter),"CollisionModule" to mapOf("enabled" to false))
            a.add(23,199,"ParticleSystemRenderer","m_GameObject" to ref(20),"m_Enabled" to visibleParticles,
                "m_Mesh" to ref(particleMesh),"m_Materials" to listOf(ref(61,2)))
        }
        if(dormantParticles || roomRecording)a.add(24,95,"Animator","m_GameObject" to ref(20),"m_Enabled" to true,
            "m_Controller" to ref(controller),"m_Avatar" to ref(avatar),"m_ApplyRootMotion" to false)
        node(30,"Piano",11,emptyList(),listOf(32,33));quad(32,61)
        node(40,"PianoShadow",11,emptyList(),listOf(42,43));quad(42,61)
        node(50,"sb_CH0230_bg_window_01",21,emptyList(),listOf(52,53),offset=2f,on=false,layer=8)
        quad(52,if(missingMaterial)111 else 61)
        node(70,"Stage wall",21,emptyList(),listOf(72,73),layer=12);quad(72,61)
        if(fxBranch!=null){
            node(80,fxBranch,21,listOf(90),listOf(82,83))
            a.add(82,198,"ParticleSystem","m_GameObject" to ref(80))
            a.add(83,199,"Disabled renderer","m_GameObject" to ref(80),"m_Enabled" to false,
                "m_Mesh" to ref(0),"m_Materials" to listOf(ref(0)))
            node(90,"Spotlight Gra",81,emptyList(),
                listOf(92L)+listOfNotNull(93L.takeUnless {fxIncomplete},94L.takeIf {fxForeignClass!=null}))
            a.add(92,198,"Authored Spotlight","m_GameObject" to ref(if(fxBadOwner)80 else 90),
                "CollisionModule" to mapOf("enabled" to fxCollision),
                "SubModule" to mapOf("enabled" to false),"TriggerModule" to mapOf("enabled" to false))
            a.add(93,199,"Enabled additive renderer","m_GameObject" to ref(90),"m_Enabled" to true,
                "m_Mesh" to ref(0),"m_Materials" to listOf(ref(61,2)))
            if(fxForeignClass!=null)a.add(94,fxForeignClass,"Foreign","m_GameObject" to ref(90))
        }
        a.add(12,320,"ChildDirector","m_Enabled" to true,"m_PlayableAsset" to ref(15),
            "m_SceneBindings" to (listOf(mapOf("key" to ref(16),"value" to ref(if(animateRenderer)23 else 50)))+
                listOfNotNull(mapOf("key" to ref(18),"value" to ref(93)).takeIf {fxBranch!=null},
                    mapOf("key" to ref(25),"value" to ref(24)).takeIf {roomRecording})))
        a.add(15,114,"PianoSubTimeline","m_Tracks" to (listOf(ref(16))+
            listOfNotNull(ref(18).takeIf {fxBranch!=null},ref(25).takeIf {roomRecording})))
        val timing=mapOf("m_Asset" to ref(17),"m_DisplayName" to "Activate","m_Start" to 1f,"m_Duration" to 1f,
            "m_ClipIn" to 0f,"m_TimeScale" to 1f,"m_EaseInDuration" to 0f,"m_EaseOutDuration" to 0f)
        a.add(16,114,"Visible","m_Children" to emptyList<Any>(),"m_Clips" to listOf(timing),
            (if(dynamic || animateRenderer)"m_AnimationTrack" else "m_PostPlaybackState") to 0)
        a.add(17,114,"Activation")
        if(fxBranch!=null)a.add(18,114,"Separate particle output","m_Children" to emptyList<Any>(),
            "m_Clips" to listOf(timing),"m_AnimationTrack" to 0)
        if(roomRecording){
            a.add(25,114,"BG_Position","m_Script" to ref(26),"m_InfiniteClip" to ref(27),
                "m_Clips" to emptyList<Any>(),"m_Children" to emptyList<Any>(),
                "m_InfiniteClipTimeOffset" to 0f,"m_InfiniteClipPreExtrapolation" to 1,
                "m_InfiniteClipPostExtrapolation" to postMode,"m_TrackOffset" to 0)
            a.add(26,115,"AnimationTrack","m_ClassName" to if(wrongScript)"DifferentTrack" else "AnimationTrack")
            val binds=listOf(mapOf("typeID" to recordingClass,"path" to recordingPath,"attribute" to 1,"customType" to 0))+
                listOfNotNull(mapOf("typeID" to 198,"path" to crc("FX/Spotlight Gra"),
                    "attribute" to 654321,"customType" to 0).takeIf {particleCurve},
                    mapOf("typeID" to 4,"path" to recordingPath,"attribute" to 4,"customType" to 4).takeIf {recordingEuler})
            val value0=if(recordingClass==4)listOf(-3f,0f,0f) else listOf(-3f)
            val value1=if(recordingClass==4)listOf(11f,2f,-1f) else listOf(11f)
            val extra=if(particleCurve)listOf(99f) else emptyList()
            val euler0=if(recordingEuler)listOf(0f,0f,0f) else emptyList()
            val euler1=if(recordingEuler)listOf(20f,90f,10f) else emptyList()
            val recordedTable=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
                "m_DenseClip" to mapOf("m_SampleArray" to (value0+extra+euler0+value1+extra+euler1).toFloatArray(),
                    "m_CurveCount" to (value0.size+extra.size+euler0.size),"m_SampleRate" to 1f,"m_BeginTime" to 0f),
                "m_ConstantClip" to mapOf("data" to FloatArray(0)))
            a.add(27,74,"Recorded_2","m_ClipBindingConstant" to mapOf("genericBindings" to binds),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 1f,"m_LoopTime" to loopMotion,
                    "m_Clip" to mapOf("data" to recordedTable)),
                "m_Events" to (if(recordingEvent)listOf(mapOf("time" to .3f,"functionName" to "OriginalCallback"))
                    else emptyList<Any>()))
        }
        node(150,"ch0230",0,listOf(160))
        node(160,"Ex_Root",151,listOf(170),listOf(162))
        node(170,"FX_Local_DM",161,emptyList(),offset=9f)
        a.add(162,320,"NativeCutDirector","m_PlayableAsset" to ref(0),
            "m_ExposedReferences" to mapOf("m_References" to listOf(mapOf("first" to "native-anchor","second" to ref(170)))))
        a.add(180,142,"Container","m_Container" to listOf(
            mapOf("first" to "/Character/ch0230/ch0230.prefab","second" to mapOf("asset" to ref(150)))))
        val sources=mapOf("defaultValue" to ref(0),"exposedName" to 0)
        val slot=b.add(1,114,"LocalControl","prefabGameObject" to ref(if(wrongBinding)20 else 10,1),
            "active" to true,"updateDirector" to true,"sourceGameObject" to sources)
        val control=DirectorClip("Piano_Ani",1f,1.5f,.5f,2f,0f,0f,null,"cab-prefab/10",root,
            original.assets.single().objects.getValue(10L),controlAsset=slot)
        val alt=control.copy(start=2f,length=1.6f)
        val rows=listOf(mapOf("typeID" to 4,"path" to 0,"attribute" to 1,"customType" to 0))
        val table=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to floatArrayOf(0f,0f,0f)))
        val motionAsset=b.add(100,74,"Body","m_ClipBindingConstant" to mapOf("genericBindings" to rows),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to table)))
        val source=NativeActor("ch0230",listOf(RigNode("root",-1,"root",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)),
            emptyList(),emptyMap(),"JAPAN/Test").also {it.localLayers=mapOf(0 to 8)}
        val bodyClip=DirectorClip("Body",0f,4f,0f,1f,0f,0f,motionAsset,"cab-timeline/100")
        val controls=listOf(control,alt)
        val timeline=DirectorAsset("CH0230_EX1_Cutin",listOf(
            DirectorTrack("body","角色",listOf(bodyClip),emptyList()),
            DirectorTrack("FX","特效",controls,emptyList())),"/fixture",playable=b.add(101,114,"TrueTimeline"))
        val camera=LocalCamera(source.nodes,0,null,UnityAnimation(source,motionAsset),mapOf(
            "m_CullingMask" to mapOf("m_Bits" to 0),"m_Enabled" to true),null)
        val d=DirectorMotion(timeline,source,mapOf(bodyClip to camera))
        d.prop=DirectorProp(NativeActor("PianoOnly",source.nodes,emptyList(),emptyMap()),controls,bodyClip)
        val lib=UnityLibrary(listOf(body,original)){cab->if(cab=="cab-materials")external else null}
        return Shot(d,control,lib,source,alt)
    }

    @Test fun originalRoomUsesSiblingPPtrWithoutDuplicatingPianoAndFollowsCutClock() {
        val shot=shot();val motion=shot.motion
        motion.bindLocalControls(shot.library,"JAPAN/Test")
        assertTrue(motion.controlWarnings.toString(),motion.controlWarnings.isEmpty())
        assertEquals(2,motion.localControls.backdrops.size)
        assertTrue(motion.localControls.members.isEmpty())
        val host=StageMember(RigPlayback(shot.source,shot.source,motion))
        val room=motion.localBackdropMember(host,1.25f) ?: error("expected stage room")
        val model=room.playback.actor
        assertEquals(listOf("sb_CH0230_bg_window_01","Stage wall"),model.meshes.map {model.nodes[it.node].name})
        assertEquals(7f,model.nodes[0].position[0],0f);assertEquals(-3f,model.nodes[1].position[0],0f)
        val window=model.meshes.first().node
        assertEquals(2f,model.nodes[window].position[0],0f)
        assertEquals(1,room.exclude.size) // Camera keeps the true actor layer; unrelated stage layer stays masked.
        assertArrayEquals(byteArrayOf(110,42,91,-1),model.meshes.first().parts.single().texture!!.pixels)
        assertEquals(false,room.playback.pose(1.249f)[window].visible)
        assertEquals(true,room.playback.pose(1.25f)[window].visible)
        assertEquals(true,room.playback.pose(1.749f)[window].visible)
        assertEquals(false,room.playback.pose(1.75f)[window].visible)
        assertSame(motion.localControls.backdrops[1].playback,motion.localBackdropMember(host,2.25f)?.playback)
        val stage=LocalDirectorStage()
        assertEquals(listOf(room.playback,host.playback),stage.members(listOf(host),1.25f,host).take(2).map {it.playback})
        assertEquals(1,stage.members(listOf(host),1.25f,host).count {it.playback.actor.key=="PianoOnly"})
        assertNull(motion.localBackdropMember(host,3.7f))
        assertNull(motion.localBackdropMember(host,6f))
        assertFalse(stage.members(listOf(host),1.25f).any {it.playback.animation is LocalBackdropTrack})
    }

    @Test fun opaqueStudioAuthoredCameraAndEnabledEffectsAreRequiredAndUnexpectedRefsFailClosed() {
        val lit=StageStyle(shading="柔光")
        assertTrue(canDrawLocalBackdrop(true,lit,lit.backgroundColor(false)))
        assertTrue(canDrawLocalBackdrop(true,lit,lit.backgroundColor(true)))
        assertFalse(canDrawLocalBackdrop(false,lit,lit.backgroundColor(false)))
        assertFalse(canDrawLocalBackdrop(true,lit,0))
        assertFalse(canDrawLocalBackdrop(true,lit.copy(background="色键"),0xff00ff00.toInt()))
        assertFalse(localBackdropLayerVisible(0,false,(1 shl 8),8))
        assertTrue(localBackdropLayerVisible(0,true,(1 shl 8),8))
        assertFalse(localBackdropLayerVisible(null,true,-1,8))
        assertFalse(localBackdropLayerVisible(-1,true,-1,32))
        val good=shot();good.motion.bindLocalControls(good.library,"JAPAN/Test")
        for(edits in listOf(RigEdits(exCamera=false),RigEdits(exEffects=false))){
            val host=StageMember(RigPlayback(good.source,good.source,good.motion,edits))
            assertNull(good.motion.localBackdropMember(host,1.25f))
        }
        for(shot in listOf(shot(wrongBinding=true),shot(missingMaterial=true),shot(dynamic=true))){
            shot.motion.bindLocalControls(shot.library,"JAPAN/Test")
            assertNotNull(shot.motion.prop)
            assertTrue(shot.motion.localControls.backdrops.isEmpty())
            assertTrue(shot.motion.controlWarnings.any {"背景" in it})
        }
    }

    @Test fun nativeExRootAndDefaultBindingsKeepTheirActualCabAndNeverGuess() {
        val s=shot()
        val slot=requireNotNull(s.control.controlAsset)
        val lib=s.library
        val named=mapOf("exposedName" to "native-anchor","defaultValue" to ref(0))
        assertEquals(NativeBackdropMount("cab-prefab" to 170L,"Ex_Root/FX_Local_DM"),lib.nativeBackdropMount(s.motion,slot,named))
        assertEquals(NativeBackdropMount("cab-prefab" to 170L,"Ex_Root/FX_Local_DM"),
            lib.nativeBackdropMount(s.motion,slot,mapOf("exposedName" to "unused","defaultValue" to ref(170,1))))
        assertNull(lib.nativeBackdropMount(s.motion,slot,mapOf("exposedName" to "unused","defaultValue" to ref(0))))
        assertThrows(IllegalArgumentException::class.java){
            lib.nativeBackdropMount(s.motion,slot,mapOf("exposedName" to "unused","defaultValue" to ref(50,1)))
        }
        assertThrows(IllegalArgumentException::class.java){
            lib.nativeBackdropMount(s.motion,slot,mapOf("exposedName" to "unused","defaultValue" to ref(171,1)))
        }
    }

    @Test fun onlyTheVerifiedDormantRootPairDoesNotBlockActualRoomMeshes() {
        val exact=shot(dormantParticles=true)
        exact.motion.bindLocalControls(exact.library,"JAPAN/Test")
        assertEquals(2,exact.motion.localControls.backdrops.size)
        assertTrue(exact.motion.controlWarnings.isEmpty())
        val scene=exact.motion.localControls.backdrops.first().playback.actor
        assertEquals(listOf("sb_CH0230_bg_window_01","Stage wall"),scene.meshes.map {scene.nodes[it.node].name})
        val bad=listOf(
            shot(dormantParticles=true,visibleParticles=true) to "class198",
            shot(dormantParticles=true,subEmitter=true) to "class198",
            shot(dormantParticles=true,particleMesh=123L) to "class198",
            shot(dormantParticles=true,controller=123L) to "class95",
            shot(dormantParticles=true,avatar=147L) to "class95",
            shot(dormantParticles=true,animateRenderer=true) to "非刚体导演轨道"
        )
        for((fixture,reason) in bad){
            fixture.motion.bindLocalControls(fixture.library,"JAPAN/Test")
            assertTrue(fixture.motion.localControls.backdrops.isEmpty())
            assertTrue(fixture.motion.controlWarnings.toString(),fixture.motion.controlWarnings.any {reason in it})
        }
    }

    @Test fun theAuthoredIndependentParticleChildDoesNotBlockWindowOrFreezeItsParticleOutput() {
        val exact=shot(dormantParticles=true,fxBranch="FX")
        exact.motion.bindLocalControls(exact.library,"JAPAN/Test")
        val host=StageMember(RigPlayback(exact.source,exact.source,exact.motion))
        val stage=exact.motion.localBackdropMember(host,1.5f) ?: error(exact.motion.controlWarnings.toString())
        assertEquals(listOf("sb_CH0230_bg_window_01","Stage wall"),
            stage.playback.actor.let {it.meshes.map {mesh->it.nodes[mesh.node].name}})
        assertEquals(1,stage.exclude.size)
        val window=stage.playback.actor.meshes.first().node
        assertEquals(true,stage.playback.pose(1.5f)[window].visible)
        assertEquals(false,stage.playback.pose(1.75f)[window].visible)
        assertTrue(exact.motion.localControls.emitters.isEmpty()) // Fixture has no authored updateParticle option.
        assertTrue(exact.motion.controlWarnings.any {"独立粒子发射器 1" in it && "原包演出" in it})
    }

    @Test fun unknownCallbacksMeshesOrBrokenParticlePairsAreNotAssumedIndependent() {
        val unsupported=listOf(
            shot(fxBranch="Unrelated") to "class198",
            shot(fxBranch="FX",fxForeignClass=114) to "class 4,114,198,199",
            shot(fxBranch="FX",fxForeignClass=23) to "class 4,23,198,199",
            shot(fxBranch="FX",fxCollision=true) to "粒子分支并非独立",
            shot(fxBranch="FX",fxIncomplete=true) to "class 4,198",
            shot(fxBranch="FX",fxBadOwner=true) to "粒子分支并非独立",
            shot(fxBranch="FX",dynamic=true) to "非刚体导演轨道"
        )
        for((fixture,reason) in unsupported){
            fixture.motion.bindLocalControls(fixture.library,"JAPAN/Test")
            assertTrue(fixture.motion.localControls.backdrops.isEmpty())
            assertTrue(fixture.motion.controlWarnings.toString(),fixture.motion.controlWarnings.any {reason in it})
        }
    }

    @Test fun authoredRoomRecordingDrivesOriginalParentUsingBothOuterControlClocksAndFrameHold() {
        val exact=shot(dormantParticles=true,fxBranch="FX",roomRecording=true,particleCurve=true)
        exact.motion.bindLocalControls(exact.library,"JAPAN/Test")
        val host=StageMember(RigPlayback(exact.source,exact.source,exact.motion))
        fun at(t:Float):List<LocalPose> {
            val room=exact.motion.localBackdropMember(host,t) ?: error(exact.motion.controlWarnings.toString())
            return room.playback.pose(t)
        }
        assertEquals(2,exact.motion.localControls.backdrops.size)
        assertArrayEquals(floatArrayOf(4f,1f,-.5f),at(1f)[1].position,1e-6f)
        val first=at(1.25f)[1].position
        assertArrayEquals(floatArrayOf(11f,2f,-1f),first,1e-6f)
        assertArrayEquals(floatArrayOf(11f,2f,-1f),at(1.6f)[1].position,1e-6f)
        assertArrayEquals(floatArrayOf(7f,0f,0f),at(1.25f)[0].position,1e-6f)
        assertArrayEquals(floatArrayOf(6.8f,1.4f,-.7f),at(2.1f)[1].position,1e-5f)
        assertArrayEquals(first,at(1.25f)[1].position,0f)
        val (part,actor)=requireNotNull(exact.motion.localBackdropMember(host,1.25f)).playback
            .let {it.pose(1.25f) to it.actor}
        assertEquals(true,part[actor.meshes.first().node].visible)
        assertTrue(exact.motion.localControls.emitters.isEmpty())
    }

    @Test fun nonzeroOriginalChildPathAndEulerOrderDoNotReplaceItsRoomParentOrNeighbor() {
        val exact=shot(roomRecording=true,recordingPath=crc("Stage wall"),recordingEuler=true)
        exact.motion.bindLocalControls(exact.library,"JAPAN/Test")
        val host=StageMember(RigPlayback(exact.source,exact.source,exact.motion))
        val rig=requireNotNull(exact.motion.localBackdropMember(host,1.25f)).playback
        val poses=rig.pose(1.25f)
        val wall=rig.actor.nodes.indexOfFirst {it.name=="Stage wall"}
        val window=rig.actor.nodes.indexOfFirst {it.name=="sb_CH0230_bg_window_01"}
        assertArrayEquals(floatArrayOf(11f,2f,-1f),poses[wall].position,1e-6f)
        assertEquals(1f,poses[wall].rotation.sumOf {(it*it).toDouble()}.toFloat(),1e-6f)
        assertTrue(poses[wall].rotation[1]>.6f)
        assertArrayEquals(floatArrayOf(-3f,0f,0f),poses[1].position,0f)
        assertArrayEquals(floatArrayOf(2f,0f,0f),poses[window].position,0f)
    }

    @Test fun actualRoomRecordingDoesNotInterpretOtherPropertiesPathsEventsOrTrackTypesAsPose() {
        val unsupported=listOf(
            shot(roomRecording=true,recordingClass=108) to "尚未支持的属性",
            shot(roomRecording=true,recordingPath=345678) to "CRC32 未解析",
            shot(roomRecording=true,recordingEvent=true) to "含事件",
            shot(roomRecording=true,wrongScript=true) to "不是原生 AnimationTrack",
            shot(roomRecording=true,postMode=3) to "需原生外推",
            shot(roomRecording=true,loopMotion=true) to "需原生外推"
        )
        for((fixture,reason) in unsupported){
            fixture.motion.bindLocalControls(fixture.library,"JAPAN/Test")
            assertTrue(fixture.motion.localControls.backdrops.isEmpty())
            assertTrue(fixture.motion.controlWarnings.toString(),fixture.motion.controlWarnings.any {reason in it})
        }
    }

    @Test fun unanimatedDuplicatePathsDoNotBlockExactlyOneAuthoredTransformBehindThem() {
        val exact=shot(roomRecording=true,recordingEuler=true,recordingPath=crc("Stage wall"),
            extraPaths=listOf("InactiveDecoration","InactiveDecoration"))
        exact.motion.bindLocalControls(exact.library,"JAPAN/Test")
        val host=StageMember(RigPlayback(exact.source,exact.source,exact.motion))
        val room=exact.motion.localBackdropMember(host,1.25f) ?: error(exact.motion.controlWarnings.toString())
        val nodes=room.playback.actor.nodes
        assertEquals(2,nodes.count {it.name=="InactiveDecoration"})
        assertArrayEquals(floatArrayOf(11f,2f,-1f),room.playback.pose(1.25f)[nodes.indexOfFirst {it.name=="Stage wall"}].position,
            1e-6f)
        assertTrue(exact.motion.controlWarnings.isEmpty())
    }

    @Test fun aTrueAuthoredDuplicateOrDistinctCrcCollisionNeverPicksTheFirstObject() {
        val names=listOf("fixture_zuqh043c","fixture_4gwqfck5")
        assertNotEquals(names[0],names[1])
        assertEquals(crc(names[0]),crc(names[1]))
        val duplicated=shot(roomRecording=true,recordingPath=crc("Stage wall"),extraPaths=listOf("Stage wall"))
        val collided=shot(roomRecording=true,recordingPath=crc(names[0]),extraPaths=names)
        for(fixture in listOf(duplicated,collided)){
            fixture.motion.bindLocalControls(fixture.library,"JAPAN/Test")
            assertTrue(fixture.motion.localControls.backdrops.isEmpty())
            val warning=fixture.motion.controlWarnings.joinToString()
            assertTrue(warning,"本机房间录制路径不唯一 · CRC32" in warning)
            assertTrue(warning,"cab-prefab/110; cab-prefab/111" in warning)
            assertTrue(warning,if(fixture===duplicated)"cab-prefab/70; cab-prefab/71" in warning
                else names.all {it in warning} && "cab-prefab/120; cab-prefab/121" in warning)
        }
    }
}
