package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class OrdinaryDefaultTest {
    private val units=floatArrayOf(1f,1f,1f)
    private val bones=listOf(RigNode("Root",-1,"Root",FloatArray(3),identityRotation,units,true),
        RigNode("Bip001",0,"Root/Bip001",FloatArray(3),identityRotation,units,true))
    private val take=object:SampledAnimation {
        override val duration=2f
        override val animatedNodes=setOf(1)
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.mapIndexed {i,n->
            LocalPose(floatArrayOf(0f,seconds*i,0f),n.rotation,n.scale)
        }
    }
    private fun emptyClip(actor:NativeActor):UnityAnimation {
        val header=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val asset=UnityAsset("cab-ordinary-uri-hostfixture",header)
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to FloatArray(0)))
        val obj=UnityObject(asset,1,74,ByteBuffer.allocate(4)){
            mapOf("m_Name" to "Empty","m_ClipBindingConstant" to mapOf("genericBindings" to emptyList<Any>()),"m_Events" to emptyList<Any>(),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to data)))
        }
        return UnityAnimation(actor,obj)
    }

    private val model=NativeActor("fixture",bones,emptyList(),emptyMap(),"CHINA/73")

    @Test fun onlyImplicitDefaultsCanSkipEmptyOrCameraTakesAndCutins(){
        val reads=mutableListOf<String>()
        val (name,motion)=model.defaultOrdinaryTake("Normal_Idle",listOf("Normal_Idle","Exs_Cutin","Cafe_Walk")){id->
            reads+=id
            if(id=="Cafe_Walk")take else emptyClip(model)
        }
        assertEquals(listOf("Normal_Idle","Cafe_Walk"),reads)
        assertEquals("Cafe_Walk",name)
        assertSame(take,motion)
        assertThrows(IllegalArgumentException::class.java){emptyClip(model).requireUsableOrdinaryTake()}
    }

    @Test fun noOrdinaryCandidateReportsFailureAndDoesNotSwallowDecoderErrors(){
        assertThrows(IllegalArgumentException::class.java){
            model.defaultOrdinaryTake("first",listOf("second")){emptyClip(model)}
        }
        val failure=assertThrows(IllegalStateException::class.java){
            model.defaultOrdinaryTake("first",listOf("second")){if(it=="first")error("bad data") else take}
        }
        assertEquals("bad data",failure.message)
    }
}
