package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

/** Minimal local serialized objects. No Android, external assets, or network required. */
class CafeTimelineTest {
    private val asset=UnityAsset("cab-cafe",ByteBuffer.allocate(96).apply {
        putInt(8,22);putLong(24,96L);put(53,1)
    })
    private val library=UnityLibrary(emptyList<UnityArchive>())
    private fun ref(id:Int)=mapOf("m_FileID" to 0,"m_PathID" to id.toLong())
    private fun add(id:Int,type:Int,label:String="",vararg value:Pair<String,Any>):UnityObject {
        val name=label.toByteArray()
        val bytes=ByteBuffer.allocate(name.size+4).apply {putInt(name.size);put(name);rewind()}
        val fields=mapOf("m_Name" to label,*value)
        return UnityObject(asset,id.toLong(),type,bytes){fields}.also {asset.objects[it.id]=it}
    }
    private fun binding(track:Int,target:Int)=mapOf("key" to ref(track),"value" to ref(target))
    private fun part(owner:Int,start:Float=0f,length:Float=4f)=mapOf(
        "m_Start" to start,"m_Duration" to length,"m_TimeScale" to 1f,"m_ClipIn" to 0f,
        "m_Asset" to ref(owner),"m_DisplayName" to "external")
    private fun hash(name:String)=CRC32().apply {update(name.toByteArray())}.value.toInt()
    private fun clip(id:Int){
        fun bind(type:Int,property:Int)=mapOf("typeID" to type,"attribute" to property,"path" to 0,"customType" to 0)
        val bindings=listOf(bind(4,1),bind(1,hash("m_IsActive")),bind(137,hash("m_Enabled")),bind(137,42))
        val data=mapOf("m_StreamedClip" to mapOf("data" to IntArray(0),"curveCount" to 0),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 30f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to floatArrayOf(1f,2f,3f,1f,1f,70f)))
        add(id,74,"Door Open","m_ClipBindingConstant" to mapOf("genericBindings" to bindings),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to data)))
    }
    private val nodes=listOf(
        RigNode("base",-1,"base",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true),
        RigNode("panel",0,"base/panel",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),false,
            floatArrayOf(.3f),activeSelf=false,rendererEnabled=false,shapeIds=intArrayOf(42)),
        RigNode("panel",0,"base/panel",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true))
    private val rig=NativeActor("fixture",nodes,emptyList(),emptyMap())
    private val group="RequiredTrack_10016"
    private fun fixture():UnityObject {
        val root=add(1,1,"base","m_Component" to listOf(2,3).map {mapOf("component" to ref(it))})
        add(2,4,"","m_Children" to listOf(ref(4),ref(5)))
        add(3,320,"","m_PlayableAsset" to ref(10),"m_SceneBindings" to listOf(binding(13,8),binding(14,7)))
        add(4,4,"","m_GameObject" to ref(6),"m_Children" to emptyList<Any>())
        add(5,4,"","m_GameObject" to ref(7),"m_Children" to emptyList<Any>())
        add(6,1,"panel")
        add(7,1,"panel")
        add(8,95,"","m_GameObject" to ref(6))
        add(10,114,"timeline","m_Tracks" to listOf(ref(11)))
        add(11,114,group,"m_Children" to (12..16).map {ref(it)})
        add(12,114,"10016","m_Muted" to true,"m_Clips" to listOf(part(20)))
        add(13,114,"FurnitureControl_0","m_TrackOffset" to 0,"m_Clips" to listOf(
            part(21,0f,.1f)+mapOf("m_PostExtrapolationMode" to 1,"m_PostExtrapolationTime" to 4f)))
        add(14,114,"Activation Track","m_PostPlaybackState" to 0,"m_Clips" to listOf(part(22,1f,1f)))
        add(15,114,"Control Track","m_Clips" to listOf(part(23)))
        add(16,114,"FurnitureControl_1","m_Muted" to true,"m_TrackOffset" to 0,"m_Clips" to listOf(part(999)))
        add(20,114,"","m_Clip" to ref(30))
        add(21,114,"","m_Clip" to ref(31))
        add(23,114,"","prefabGameObject" to ref(999))
        add(30,74,"Seat")
        clip(31)
        return root
    }

    @Test fun equalNamedPanelsUseTheCorrectAnimatorAndReconstructVisibilityAndShape(){
        val timeline=library.cafeTimeline(fixture(),rig,group)
        assertEquals(2,timeline.cues.size)
        assertEquals(1,timeline.cues.single {it.role=="FurnitureControl_0"}.anchor)
        val main=timeline.cues.single {it.role=="10016"}
        val animation=requireNotNull(furnitureTrack(rig,timeline,main))
        val pose=animation.sample(nodes,1.5f)
        assertArrayEquals(floatArrayOf(1f,2f,3f),pose[1].position,0f)
        assertArrayEquals(floatArrayOf(.7f),pose[1].morphWeights,1e-6f)
        assertEquals(true,pose[1].visible)
        assertEquals(true,pose[2].visible)
        assertArrayEquals(FloatArray(3),pose[2].position,0f)
        assertEquals(false,animation.sample(nodes,.5f)[2].visible)
        assertEquals(false,animation.sample(nodes,3f)[2].visible)
        assertEquals(listOf("未播放外部预制体 · external"),timeline.warnings(main.window))
    }

    @Test fun foreignGroupsDoNotLeakEvenWhenTheSameControlAssetsAreAvailable(){
        val timeline=library.cafeTimeline(fixture(),rig,"OnlyTrack_10016")
        assertTrue(timeline.cues.isEmpty())
        assertTrue(timeline.controls.isEmpty())
    }
}
