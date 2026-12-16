package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Synthetic source graph, matching the installed control layout that was
 * rejected before the original nested tracks could be read. */
class NativeStageControlTest {
    private val effect="FX_CH0220_EX01_Cutin_Band_Dummy_01"
    private val cab="cab-band-fixture"
    private val one=floatArrayOf(1f,1f,1f)
    private fun archive():UnityArchive {
        val header=ByteBuffer.allocate(72).apply {
            put("UnityFS\u0000".toByteArray()).putInt(7).put(0).put(0)
            putLong(capacity().toLong()).putInt(24).putInt(24).putInt(0)
        }
        val data=ByteBuffer.allocate(96).apply {
            position(8);putInt(22)
            position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        return UnityArchive(cab,header.array()).apply {assets+=UnityAsset(cab,data)}
    }
    private fun ref(id:Long,file:Int=0)=mapOf("m_FileID" to file,"m_PathID" to id)
    private fun UnityAsset.item(id:Long,kind:Int,name:String,vararg fields:Pair<String,Any>):UnityObject {
        val bytes=name.toByteArray()
        val raw=ByteBuffer.allocate(4+bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(bytes.size);put(bytes);rewind()
        }
        return UnityObject(this,id,kind,raw){mapOf("m_Name" to name,*fields)}.also {objects[id]=it}
    }
    private fun UnityAsset.animation(id:Long,x:Float):UnityObject {
        val packed=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,
                "m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to floatArrayOf(x,0f,0f)))
        return item(id,74,"Recorded band fixture",
            "m_ClipBindingConstant" to mapOf("genericBindings" to
                listOf(mapOf("typeID" to 4,"path" to 0,"attribute" to 1,"customType" to 0))),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to packed)))
    }
    private data class Fixture(val lib:UnityLibrary,val motion:DirectorMotion,val ctl:DirectorClip,val driver:NativeActor)
    private fun origin(cameraHasMount:Boolean=true,bound:Long=30L,duplicate:Boolean=false,validPrefab:Boolean=true):Fixture {
        val archive=archive()
        val a=archive.assets.single()
        fun go(id:Long,name:String,father:Long,children:List<Long>,extras:List<Long> = emptyList()):UnityObject {
            a.item(id+1,4,"Transform","m_GameObject" to ref(id),"m_Father" to ref(father),
                "m_Children" to children.map {ref(it+1)})
            return a.item(id,1,name,"m_Component" to (listOf(id+1)+extras).map {mapOf("component" to ref(it))})
        }
        go(10,"ch0220",0,listOf(20))
        go(20,"EX_Root",11,listOf(30),listOf(22))
        go(30,"Original-stage-socket",21,emptyList())
        val prefab=go(40,effect,0,emptyList())
        val playable=a.item(50,114,"Original timeline")
        val binding=mapOf("first" to "exact-band-socket","second" to ref(bound))
        a.item(22,320,"Director","m_PlayableAsset" to ref(50),"m_ExposedReferences" to
            mapOf("m_References" to if(duplicate)listOf(binding,binding) else listOf(binding)))
        a.item(55,142,"Container","m_Container" to listOf(
            mapOf("first" to "/Characters/ch0220/ch0220.prefab","second" to mapOf("asset" to ref(10)))))
        val slot=a.item(60,114,"Control","prefabGameObject" to ref(if(validPrefab)40 else 30),
            "active" to true,"updateDirector" to true,"sourceGameObject" to
                mapOf("defaultValue" to ref(0),"exposedName" to "exact-band-socket"))
        val control=DirectorClip(effect,0f,2f,0f,1f,0f,0f,null,"$cab/40",effect,prefab,controlAsset=slot)
        val driver=NativeActor("ch0220",listOf(RigNode("root",-1,"root",FloatArray(3),identityRotation,one,true)),
            emptyList(),emptyMap(),"CHINA/Test")
        val nodes=listOf(RigNode("camera",-1,"camera",FloatArray(3),identityRotation,one,true),
            RigNode("Original-stage-socket",-1,"stage",FloatArray(3),identityRotation,one,true))
        val actorClip=a.animation(70,0f)
        val cameraClip=a.animation(71,2.5f)
        val presentation=DirectorClip("Body",0f,4f,0f,1f,0f,0f,actorClip,"$cab/70")
        val source=DirectorAsset("CH0220_EX_Cutin",listOf(
            DirectorTrack("Body","角色",listOf(presentation),emptyList()),
            DirectorTrack("Extra_Prefeb","特效",listOf(control),emptyList())),"/fixture",playable=playable)
        val camera=LocalCamera(nodes,0,null,UnityAnimation(driver,cameraClip,mapOf(0 to 1)),emptyMap(),null)
        if(cameraHasMount)camera.objects=mapOf((cab to 30L) to 1)
        return Fixture(UnityLibrary(listOf(archive)),DirectorMotion(source,driver,mapOf(presentation to camera)),control,driver)
    }

    @Test fun explicitBandStageMountKeepsSourceCameraTransformAcrossRecastButNotManualOrTransparent() {
        val f=origin()
        val mount=requireNotNull(f.lib.originalBandStageControl(f.motion,f.ctl))
        val raw=StageMember(RigPlayback(f.driver,f.driver,f.motion))
        val target=NativeActor("aru_fixture",f.driver.nodes,emptyList(),emptyMap(),"CHINA/Test")
        val borrowed=StageMember(RigPlayback(target,f.driver,f.motion))
        val staged=BoundCutActor(f.ctl,f.motion,f.driver,emptyList(),sceneControl=mount)
        val frame=requireNotNull(staged.member(raw,1.281f,true)).playback.animation as MountedNativeStageTrack
        assertEquals(2.5f,requireNotNull(frame.modelAt(1.281f))[12],0f)
        assertNotNull(staged.member(borrowed,1.281f,true))
        assertNull(staged.member(raw,1.281f)) // Export/other render modes have no authorized Studio owner.
        assertNull(staged.member(raw.copy(sync=false),1.281f,true))
        assertNull(staged.member(raw.copy(only=setOf(1)),1.281f,true))
        assertNull(staged.member(raw.copy(playback=RigPlayback(f.driver,f.driver,f.motion,RigEdits(exCamera=false))),1.281f,true))
        assertNull(staged.member(raw.copy(playback=RigPlayback(f.driver,f.driver,f.motion,RigEdits(exEffects=false))),1.281f,true))
        assertNull(staged.member(raw,2f,true)) // Preserve the authored outer control window.
        assertNull(staged.member(raw,Float.NaN,true))
    }

    @Test fun realUnparentedBindingIsDistinctFromMissingNonemptyMountAndWrongPrefab() {
        val unparented=origin(cameraHasMount=false,bound=0L)
        val model=requireNotNull(unparented.lib.originalBandStageControl(unparented.motion,unparented.ctl)?.modelAt(.9f))
        assertEquals(0f,model[12],0f)
        val missing=origin(cameraHasMount=false)
        assertNull(missing.lib.originalBandStageControl(missing.motion,missing.ctl)?.modelAt(.9f))
        val broken=origin(bound=90L)
        assertThrows(IllegalArgumentException::class.java){broken.lib.originalBandStageControl(broken.motion,broken.ctl)}
        val duplicate=origin(duplicate=true)
        assertThrows(IllegalArgumentException::class.java){duplicate.lib.originalBandStageControl(duplicate.motion,duplicate.ctl)}
        val wrong=origin(validPrefab=false)
        assertThrows(IllegalArgumentException::class.java){wrong.lib.originalBandStageControl(wrong.motion,wrong.ctl)}
        assertNull(wrong.lib.originalBandStageControl(wrong.motion,wrong.ctl.copy(prefabName="Same-looking band rig")))
    }

    @Test fun onlyTheExactTwoAuthoredNullSlotsInOriginalBandTreeAreNotDrawingMaterials() {
        fun case(first:Map<String,Any>,second:Map<String,Any>,branch:String,slots:Int=2):Boolean{
            val archive=archive()
            val a=archive.assets.single()
            fun go(id:Long,name:String,children:List<Long>,components:List<Long> = emptyList()):UnityObject{
                a.item(id+1,4,"Transform","m_GameObject" to ref(id),"m_Children" to children.map {ref(it+1)})
                return a.item(id,1,name,"m_Component" to (listOf(id+1)+components).map {mapOf("component" to ref(it))})
            }
            val root=go(1,effect,listOf(10))
            go(10,branch,listOf(20))
            go(20,"CH0155_Weapon",emptyList(),listOf(22))
            val render=a.item(22,137,"Original SkinnedMeshRenderer","m_Materials" to listOf(first,second).take(slots))
            return render in UnityLibrary(listOf(archive)).originalBandNullRenderers(root)
        }
        val parent="FX_CH0221_NonWeapon_CuyIn_Dummy_01"
        assertTrue(case(ref(0),ref(0),parent))
        assertFalse(case(ref(0),ref(99),parent))
        assertFalse(case(ref(0),ref(0,1),parent))
        assertFalse(case(ref(0),ref(0),"Different branch with same weapon"))
        assertFalse(case(ref(0),ref(0),parent,slots=0))
    }
    @Test fun onlyExactResolvedStarWithOneCanonicalNullIsOmittedIndependentlyOfWeapon() {
        val parent="FX_CH0221_NonWeapon_CuyIn_Dummy_01"
        fun prove(slots:List<Map<String,Any>>,branch:String=parent,renderer:Int=137,
                  meshId:Long=80,meshName:String="OL_CH0155_Star",meshClass:Int=43,
                  clone:Boolean=false):Pair<Boolean,Boolean> {
            val archive=archive()
            val a=archive.assets.single()
            fun go(id:Long,name:String,children:List<Long>,components:List<Long> = emptyList()):UnityObject {
                a.item(id+1,4,"Transform","m_GameObject" to ref(id),"m_Children" to children.map {ref(it+1)})
                return a.item(id,1,name,"m_Component" to (listOf(id+1)+components).map {mapOf("component" to ref(it))})
            }
            val root=go(1,effect,listOf(10,60))
            go(10,branch,if(clone)listOf(20,40) else listOf(20))
            go(20,"CH0155_Star",emptyList(),listOf(22))
            val star=a.item(22,renderer,"Renderer","m_Materials" to slots,"m_Mesh" to ref(meshId))
            if(clone){
                go(40,"CH0155_Star",emptyList(),listOf(42))
                a.item(42,137,"Renderer2","m_Materials" to listOf(ref(0)),"m_Mesh" to ref(80))
            }
            go(60,parent,listOf(70))
            go(70,"CH0155_Weapon",emptyList(),listOf(72))
            val weapon=a.item(72,137,"Renderer","m_Materials" to listOf(ref(0),ref(0)))
            a.item(80,meshClass,meshName);a.item(90,21,"Real material")
            val result=UnityLibrary(listOf(archive)).originalBandNullRenderers(root)
            return (star in result) to (weapon in result)
        }
        val nil=listOf(ref(0))
        assertEquals(true to true,prove(nil))
        for(case in listOf(
            prove(emptyList()),prove(listOf(ref(0),ref(0))),prove(listOf(ref(90))),
            prove(listOf(ref(0,1))),prove(nil,branch="Lookalike"),prove(nil,renderer=23),
            prove(nil,meshId=81),prove(nil,meshName="Different mesh"),prove(nil,meshClass=21),
            prove(nil,clone=true)))assertEquals(false to true,case)
    }

}
