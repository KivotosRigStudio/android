package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class OrdinaryCafeAccessoryOwnerTest {
    private val s=floatArrayOf(1f,1f,1f)
    private val still=object:SampledAnimation{
        override val duration=1f
        override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.map {LocalPose(it.position,it.rotation,it.scale)}
    }
    private fun model(key:String,names:List<String>,origin:String="CHINA/73"):NativeActor {
        val nodes=listOf(RigNode("root",-1,"root",FloatArray(3),identityRotation,s,true))+
            names.map {name->RigNode(name,0,"root/$name",FloatArray(3),identityRotation,s,true)}
        val meshes=names.mapIndexed {i,name->RigMesh(i+1,FloatArray(0),FloatArray(0),FloatArray(0),
            IntArray(0),IntArray(0),emptyList(),emptyList(),group=name)}
        return NativeActor(key,nodes,meshes,emptyMap(),origin)
    }
    private fun performer()=model("a_fixture",listOf("body","megaphone_prop","roadblock_prop","food_bike","tea_table","halo","SM01_weapon"))

    @Test fun missingMeshesOfLocalBorrowedCafeDriverDoNotResurrectRecipientIdleProps(){
        val a=performer()
        val b=model("b_fixture",emptyList())
        var reads=0
        b.loadModel={reads++;model("b_fixture",listOf("body","b_prop"))}
        val p=RigPlayback(a,b,still)
        val (hide,show)=ordinaryPropMeshPolicy(p,true,emptyMap())
        assertEquals(setOf(1,2,3,4),hide)
        assertEquals(emptySet<Int>(),show)
        assertEquals("does not force a B model read",0,reads)
    }

    @Test fun loadingTheSameDriverOnlyAddsItsPropsAndNeverReintroducesTheOldOnes(){
        val a=performer()
        val b=model("b_fixture",emptyList()).apply {loadModel={model("b_fixture",listOf("body","b_prop","halo","SM02_weapon"))}}
        val full=b.loadModel!!.invoke()
        val deferred=ordinaryPropMeshPolicy(RigPlayback(a,b,still),true,emptyMap())
        val now=ordinaryPropMeshPolicy(RigPlayback(a,full,still),true,emptyMap())
        assertEquals(deferred.first,now.first)
        assertEquals(setOf(1),now.second)
        assertEquals(emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,full,still),true,mapOf("b_prop" to true)).second)
    }

    @Test fun ownCafeIdleKeepsMinoriLikeMegaphoneAndHonorsExplicitHide(){
        val a=performer()
        val own=RigPlayback(a,a,still)
        assertEquals(emptySet<Int>() to emptySet<Int>(),ordinaryPropMeshPolicy(own,true,emptyMap()))
        assertEquals(setOf(1),ordinaryPropMeshPolicy(own,true,mapOf("megaphone_prop" to true)).first)
        val sameIdentity=performer()
        assertEquals(emptySet<Int>() to emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,sameIdentity,still),true,emptyMap()))
    }

    @Test fun nonCafeExternalOrInsufficientEvidenceKeepsPreviouslySupportedBehavior(){
        val a=performer()
        val deferred=model("b_fixture",emptyList()).apply {loadModel={error("not loaded")}}
        assertEquals(emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,deferred,still),false,emptyMap()).first)
        val outside=model("custom",emptyList(),"GLB").apply {loadModel={error("not loaded")}}
        assertEquals(emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,outside,still),true,emptyMap()).first)
        val otherRegion=model("other",emptyList(),"JAPAN/73").apply {loadModel={error("not loaded")}}
        assertEquals(emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,otherRegion,still),true,emptyMap()).first)
        assertEquals(emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,model("unknown",emptyList()),still),true,emptyMap()).first)
        val explicit=RigEdits(secondary="A custom idle",mix=mapOf(BoneGroup.SECONDARY to BoneSource.A))
        assertEquals(emptySet<Int>(),ordinaryPropMeshPolicy(RigPlayback(a,deferred,still,explicit),true,emptyMap()).first)
        val oldFull=model("old",listOf("body","b_prop"))
        assertEquals(setOf(1,2,3,4) to setOf(1),ordinaryPropMeshPolicy(RigPlayback(a,oldFull,still),false,emptyMap()))
    }

    private val crab="CH0178_BeachProp_02"

    @Test fun costumeCrabDefaultsOffOnlyForItsNativeBorrowedCafeGroup(){
        val a=model("eimi_original",listOf("body","halo"))
        val b=model("ch0178",listOf("body",crab,"CH0178_BeachProp_01","held_prop"))
        val p=RigPlayback(a,b,still)
        assertEquals(listOf(1),b.propGroups.getValue(crab))
        assertFalse(driverPropEnabled(p,true,crab,null))
        assertTrue(driverPropEnabled(p,true,"CH0178_BeachProp_01",null))
        assertEquals(emptySet<Int>() to setOf(2,3),ordinaryPropMeshPolicy(p,true,emptyMap()))
    }

    @Test fun explicitGroupSwitchRestoresOnlyTheCrabAndRespectsNativeVisibility(){
        val a=model("eimi_original",listOf("body","halo"))
        val b=model("ch0178",listOf("body",crab,"held_prop"))
        val clip=authoredVisibility(b)
        val p=RigPlayback(a,b,clip)
        assertTrue(driverPropEnabled(p,true,crab,false))
        assertEquals(setOf(1,2),ordinaryPropMeshPolicy(p,true,mapOf(crab to false)).second)
        assertFalse(driverPropEnabled(p,true,crab,true))
        assertEquals(setOf(2),ordinaryPropMeshPolicy(p,true,mapOf(crab to true)).second)
        val native=RigPlayback(b,b,clip)
        assertEquals(false,native.pose(0f)[2].visible)
        assertEquals(true,native.pose(1f)[2].visible)
    }

    @Test fun chiseSelfAndUnprovenOriginsOrNonCafeRoutesKeepExistingDefaults(){
        val a=model("eimi_original",listOf("body","halo"))
        val b=model("ch0178",listOf("body",crab))
        val own=RigPlayback(b,b,still)
        assertTrue(driverPropEnabled(own,false,crab,null))
        assertEquals(emptySet<Int>() to emptySet<Int>(),ordinaryPropMeshPolicy(own,false,emptyMap()))
        assertEquals(setOf(1),ordinaryPropMeshPolicy(RigPlayback(a,b,still),false,emptyMap()).second)
        for(other in listOf(model("other",listOf("body",crab)),
            model("ch0178",listOf("body",crab),"JAPAN/73"),
            model("ch0178",listOf("body",crab),"CHINA/74"))) {
            assertEquals(setOf(1),ordinaryPropMeshPolicy(RigPlayback(a,other,still),true,emptyMap()).second)
        }
    }

    @Test fun otherBorrowedInstrumentRemainsAvailable(){
        val a=model("azusa_swimsuit",listOf("body","halo"))
        val b=model("ch0220",listOf("body","CH0220_Guitar_Outline"))
        val p=RigPlayback(a,b,still)
        assertEquals(emptySet<Int>() to setOf(1),ordinaryPropMeshPolicy(p,true,emptyMap()))
    }

    private fun authoredVisibility(b:NativeActor):UnityAnimation {
        val h=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val asset=UnityAsset("cab-b-prop-visibility",h)
        val active=CRC32().apply {update("m_IsActive".toByteArray())}.value.toInt()
        val keys=listOf(mapOf("typeID" to 1,"path" to 2,"attribute" to active,"customType" to 0))
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to floatArrayOf(0f,1f),"m_CurveCount" to 1,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to FloatArray(0)))
        val clip=UnityObject(asset,1,74,ByteBuffer.allocate(4)){
            mapOf("m_Name" to "Cafe_Reaction","m_ClipBindingConstant" to mapOf("genericBindings" to keys),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 2f,"m_Clip" to mapOf("data" to data)))
        }
        return UnityAnimation(b,clip,b.nodes.indices.associateWith {it})
    }

    @Test fun eligibleBPropStillFollowsItsCurrentAuthoredVisibilityNotAIdle(){
        val a=performer();val b=model("b_fixture",listOf("body","b_prop"))
        val clip=authoredVisibility(b)
        assertEquals(setOf(1),ordinaryPropMeshPolicy(RigPlayback(a,b,clip),true,emptyMap()).second)
        // This is the same B→B playback that stageMembers feeds to the renderer.
        val playback=RigPlayback(b,b,clip)
        assertEquals(false,playback.pose(0f)[2].visible)
        assertEquals(true,playback.pose(1f)[2].visible)
        assertEquals(false,playback.pose(0f)[2].visible)
    }
}
