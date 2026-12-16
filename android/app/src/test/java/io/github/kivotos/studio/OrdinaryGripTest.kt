package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

/** One bent arm, an idle socket and a sampled donor. No game or rendering data. */
class OrdinaryGripTest {
    private val one=floatArrayOf(1f,1f,1f)
    private fun model(label:String,anchor:Boolean=true,ambiguous:Boolean=false):NativeActor {
        val nodes=mutableListOf<RigNode>()
        fun joint(name:String,parent:Int,x:Float) {
            val path=if(parent<0) name else nodes[parent].path+"/"+name
            nodes+=RigNode(name,parent,path,floatArrayOf(x,0f,0f),identityRotation,one,true)
        }
        joint("root",-1,0f)
        joint("Bip001 R UpperArm",0,.04f)
        joint("Bip001 R Forearm",1,.10f)
        joint("Bip001 R Hand",2,.08f)
        if(anchor)joint("Bip001 Weapon",0,.21f)
        if(ambiguous)joint("Bip001_Weapon",0,.21f)
        return NativeActor(label,nodes,emptyList(),emptyMap(),"CHINA/Fixture")
    }

    // Use the real Unity sampler including m_IsActive, not a substitute for transfer logic.
    private fun motion(b:NativeActor,x:Float?=.13f,visible:Boolean=true,y:Float=.07f,
                       name:String=b.key+"_Cafe_Reaction",toggle:Boolean=false,straight:Boolean=false):UnityAnimation {
        val table=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val asset=UnityAsset("cab-arm-fixture",table)
        val bindings=mutableListOf<Map<String,Int>>()
        val constants=mutableListOf<Float>()
        fun curve(node:Int,type:Int,attribute:Int,vararg values:Float) {
            bindings+=mapOf("typeID" to type,"path" to node,"attribute" to attribute,"customType" to 0)
            constants.addAll(values.asList())
        }
        val active=CRC32().apply{update("m_IsActive".toByteArray())}.value.toInt()
        val dense=if(toggle)floatArrayOf(1f,0f) else FloatArray(0)
        if(toggle)bindings+=mapOf("typeID" to 1,"path" to b.nodes.lastIndex,"attribute" to active,"customType" to 0)
        if(straight){
            curve(1,4,2,0f,0f,0f,1f)
            curve(2,4,2,0f,0f,0f,1f)
        }else{
            curve(1,4,2,0f,0f,.1736482f,.9848077f)
            curve(2,4,2,0f,0f,.8660254f,.5f)
        }
        if(x!=null)curve(b.nodes.lastIndex,4,1,x,y,0f)
        if(!visible)curve(b.nodes.lastIndex,1,active,0f)
        val packed=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to dense,"m_CurveCount" to if(toggle)1 else 0,
                "m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to constants.toFloatArray()))
        val clip=UnityObject(asset,1,74,ByteBuffer.allocate(4)) {
            mapOf("m_Name" to name,"m_ClipBindingConstant" to mapOf("genericBindings" to bindings),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 2f,"m_Clip" to mapOf("data" to packed)))
        }
        return UnityAnimation(b,clip,b.nodes.indices.associateWith{it})
    }

    private val a=model("A")
    private val b=model("B")
    private fun wrist(rig:NativeActor,pose:List<LocalPose>)=RigWorld(rig.nodes,pose).positions[3]
    private fun compareWithoutGrip(driver:NativeActor,animation:SampledAnimation) {
        val authored=RigPlayback(a,driver,animation,RigEdits(gripIK=false)).pose(.77f)
        val checked=RigPlayback(a,driver,animation).pose(.77f)
        assertArrayEquals(wrist(a,authored).array(),wrist(a,checked).array(),1e-5f)
        // Disabling an invalid contact must not silently move or delete a mesh.
        assertArrayEquals(authored[4].position,checked[4].position,0f)
        assertEquals(authored[4].visible,checked[4].visible)
    }

    @Test fun missingAnchorCannotPullFromIdle() {
        val other=model("other",anchor=false)
        compareWithoutGrip(other,motion(other,x=null))
    }
    @Test fun idleOnlyAnchorIsNotAnAuthoredContact()=compareWithoutGrip(b,motion(b,x=null))
    @Test fun invisibleAttachmentIsNotAContact()=compareWithoutGrip(b,motion(b,visible=false))
    @Test fun unreachableOffsetPreservesDonorArm()=compareWithoutGrip(b,motion(b,x=.35f))
    @Test fun duplicateAnchorCannotSupplyTheHold() {
        val duplicate=model("duplicate",ambiguous=true)
        compareWithoutGrip(duplicate,motion(duplicate))
    }
    @Test fun reachableAuthoredContactStillUsesIdleOffset() {
        val anim=motion(b)
        val hand=wrist(a,RigPlayback(a,b,anim).pose(.77f))
        val without=wrist(a,RigPlayback(a,b,anim,RigEdits(gripIK=false)).pose(.77f))
        assertTrue((hand-without).length()>.03f)
        assertArrayEquals(floatArrayOf(.14f,.07f,0f),hand.array(),1e-5f)
    }
    @Test fun straightArmCanReachAnInlineContact(){
        val play=RigPlayback(a,b,motion(b,y=0f,straight=true))
        assertArrayEquals(floatArrayOf(.14f,0f,0f),wrist(a,play.pose(0f)).array(),1e-5f)
    }
    @Test fun shoulderAndInnerDeadZoneCannotFoldTheWrist() {
        compareWithoutGrip(b,motion(b,x=.03f,y=0f))
        compareWithoutGrip(b,motion(b,x=.031f,y=0f))
    }
    @Test fun visibilityIsSampledOnSeekAndScrubBack() {
        val anim=motion(b,toggle=true)
        val play=RigPlayback(a,b,anim)
        val authored=RigPlayback(a,b,anim,RigEdits(gripIK=false))
        assertArrayEquals(floatArrayOf(.14f,.07f,0f),wrist(a,play.pose(0f)).array(),1e-5f)
        assertArrayEquals(wrist(a,authored.pose(1f)).array(),wrist(a,play.pose(1f)).array(),1e-5f)
        assertArrayEquals(floatArrayOf(.14f,.07f,0f),wrist(a,play.pose(0f)).array(),1e-5f)
    }
    @Test fun hiddenSocketsNeverPullAnOrdinaryWristRegardlessOfTakeName() {
        for(name in listOf("B_Exs","B_Normal_Idle","Other_Cafe_Reaction","B_Cafe_Idle_Alt")){
            compareWithoutGrip(b,motion(b,visible=false,name=name))
            compareWithoutGrip(b,motion(b,x=.35f,name=name))
            assertArrayEquals(floatArrayOf(.14f,.07f,0f),wrist(a,
                RigPlayback(a,b,motion(b,name=name)).pose(.77f)).array(),1e-5f)
        }
    }

    @Test fun switchAndSeekUseOnlyTheActiveSegmentsContact() {
        val hold=motion(b,name="B_Normal_Start")
        val release=motion(b,name="B_Normal_Ing",x=null)
        val hidden=motion(b,name="B_Normal_End",visible=false)
        for(parts in listOf(listOf(hold,release,hidden),listOf(release,hold,hidden))){
            val chain=ClipChain(parts,enabled=true)
            val play=RigPlayback(a,b,chain)
            for(index in listOf(0,1,2,1,0)){
                val expected=RigPlayback(a,b,parts[index],RigEdits(gripIK=parts[index]===hold)).pose(.77f)
                assertArrayEquals(wrist(a,expected).array(),wrist(a,play.pose(2f*index+.77f)).array(),1e-5f)
            }
        }
    }
    @Test fun sharedPreviewAndExportCannotUseTheOtherSegmentsGrip() {
        val hold=motion(b,name="B_Normal_Start")
        val release=motion(b,name="B_Normal_Ing",x=null)
        val play=RigPlayback(a,b,ClipChain(listOf(hold,release),enabled=true))
        val expected=listOf(wrist(a,RigPlayback(a,b,hold).pose(.77f)),
            wrist(a,RigPlayback(a,b,release,RigEdits(gripIK=false)).pose(.77f)))
        val start=java.util.concurrent.CountDownLatch(1)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val tasks=(0..1).map {side->pool.submit {
                start.await()
                repeat(1000){turn->
                    val part=(turn+side)%2
                    val pose=play.pose(2f*part+.77f)
                    assertArrayEquals(expected[part].array(),wrist(a,pose).array(),1e-5f)
                }
            }}
            start.countDown()
            tasks.forEach {it.get(20,java.util.concurrent.TimeUnit.SECONDS)}
        } finally {pool.shutdownNow()}
    }

    @Test fun knownUnprefixedAndOwnedCafeTakesShareTheFix() {
        for(name in listOf("Cafe_Walk","B_Cafe_Idle","b_Cafe_Reaction"))
            compareWithoutGrip(b,motion(b,visible=false,name=name))
    }
    @Test fun independentEditsDoNotChangeWhetherTheArmIsProtected() {
        val anim=motion(b,x=.35f)
        val face=RigEdits(overrides=mapOf("Eye" to JointEdit(muted=true)))
        val original=RigPlayback(a,b,anim,face.copy(gripIK=false)).pose(.77f)
        assertArrayEquals(wrist(a,original).array(),wrist(a,RigPlayback(a,b,anim,face).pose(.77f)).array(),1e-5f)
    }
    @Test fun directPlaybackIsStillTheDonorsPose() {
        val anim=motion(b,x=.35f)
        val pose=RigPlayback(b,b,anim).pose(.77f)
        assertArrayEquals(wrist(b,anim.sample(b.nodes,.77f)).array(),wrist(b,pose).array(),0f)
    }
    @Test fun explicitDriverGripStillTargetsTheSampledHand() {
        val anim=motion(b)
        val pose=RigPlayback(a,b,anim).pose(.77f,driverGrip=true)
        assertArrayEquals(wrist(b,anim.sample(b.nodes,.77f)).array(),wrist(a,pose).array(),1e-5f)
    }
}
