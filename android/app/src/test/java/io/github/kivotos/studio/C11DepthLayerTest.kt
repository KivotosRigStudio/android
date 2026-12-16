package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Unity permits a valid installed Volume on its performer's layer even
 * when the camera prefab's original volume mask did not include that layer. */
class C11DepthLayerTest {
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



    private fun prepared(post:Boolean=true,recognized:Boolean=true,layer:Int=11,cameraType:Int=0,
                         includeForeign:Boolean=true,mask:Int=1,animatedPost:Boolean=false):Set<Int>? {
        val archive=archive("fixture-volume")
        val a=archive.assets.single()
        val library=UnityLibrary(listOf(archive))
        val builder=LocalDepthBuilder(library)
        val camera=a.add(1,115,"UniversalAdditionalCameraData","m_ClassName" to "UniversalAdditionalCameraData",
            "m_Namespace" to "UnityEngine.Rendering.Universal")
        a.add(2,115,"Volume","m_ClassName" to "Volume","m_Namespace" to "UnityEngine.Rendering")
        a.add(3,115,"DepthOfField","m_ClassName" to "DepthOfField","m_Namespace" to "UnityEngine.Rendering.Universal")
        a.add(4,115,"Volume","m_ClassName" to "Volume","m_Namespace" to "Unsupported.Nope")
        val additional=a.add(20,114,"URP Camera","m_Script" to ref(camera.id),"m_RenderPostProcessing" to post,
            "m_Enabled" to true,"m_CameraType" to cameraType,"m_VolumeLayerMask" to mapOf("m_Bits" to mask))
        val env=a.add(21,114,"Env A","TimelineLight" to ref(0),"TimelineCharLight" to ref(0))
        val other=a.add(22,114,"Env B","TimelineLight" to ref(0),"TimelineCharLight" to ref(0))
        val frosted=a.add(31,114,"Depth","m_Script" to ref(3),"active" to true,
            "mode" to mapOf("m_OverrideState" to true,"m_Value" to 1),
            "gaussianStart" to mapOf("m_OverrideState" to true,"m_Value" to 3f),
            "gaussianEnd" to mapOf("m_OverrideState" to true,"m_Value" to 14f))
        val profile=a.add(32,114,"Profile","components" to listOf(ref(frosted.id)))
        fun volume(id:Long,isNative:Boolean,priority:Float)=a.add(id,114,"Volume",
            "m_Script" to ref(if(isNative)2 else 4),"m_IsGlobal" to true,"m_Enabled" to true,"sharedProfile" to ref(profile.id),
            "weight" to 1f,"priority" to priority)
        val zero=FloatArray(3)
        val one=floatArrayOf(1f,1f,1f)
        fun node(name:String,parent:Int,path:String)=RigNode(name,parent,path,zero,identityRotation,one,true)
        val nodes=listOf(node("actor",-1,"actor"),node("environmentA",0,"actor/environmentA"),
            node("camera",1,"actor/environmentA/camera"),node("volume",1,"actor/environmentA/volume"),
            node("environmentB",0,"actor/environmentB"),node("volume",4,"actor/environmentB/volume"))
        builder.visit(1,0,env); builder.visit(2,0,additional);builder.visit(3,layer,volume(41,recognized,0f))
        if(includeForeign){
            builder.visit(4,0,other);builder.visit(5,0,volume(42,true,503f))
        }
        val postHash=java.util.zip.CRC32().apply {update("m_RenderPostProcessing".toByteArray())}.value.toInt()
        val rows=if(animatedPost)listOf(mapOf("typeID" to 114,"path" to 1,"attribute" to postHash,
            "customType" to 0,"script" to ref(camera.id))) else emptyList()
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to if(animatedPost)floatArrayOf(1f) else FloatArray(0)))
        val emptyClip=a.add(70,74,"Camera Motion","m_ClipBindingConstant" to mapOf("genericBindings" to rows),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to data)))
        val rig=NativeActor("actor",nodes,emptyList(),emptyMap())
        val keys=mapOf(0 to 1,1 to 2) // The volume is outside the actual camera's animated path set too.
        return builder.finish(nodes,UnityAnimation(rig,emptyClip,keys),2,
            mapOf("near clip plane" to .1f,"far clip plane" to 100f),emptyClip,keys,rows)?.volumeScripts?.keys
    }

    @Test fun enabledCameraUsesVerifiedSameEnvironmentVolumesEvenOutsideSerializedLayerMask(){
        assertEquals(setOf(3),prepared())
        assertEquals(setOf(3),prepared(layer=31,mask=0))
        assertEquals(setOf(3),prepared(layer=0,mask=1))
    }

    @Test fun maskCorrectionDoesNotEnablePostOrImpersonateAnotherVolumeScriptOrEnvironment(){
        assertNull(prepared(post=false))
        assertNull(prepared(cameraType=1))
        assertEquals(emptySet<Int>(),prepared(recognized=false))
        assertEquals(emptySet<Int>(),prepared(layer=32))
        // The native player does not OR the layer for a camera that doesn't
        // start with post on. A later curve can still use its authored mask.
        assertEquals(emptySet<Int>(),prepared(post=false,animatedPost=true))
        assertEquals(setOf(3),prepared(post=false,animatedPost=true,layer=0))
    }
}
