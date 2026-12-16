package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class LocalRecastBodyVisibilityTest {
    private val cutName="CH0088_EX1_Cutin"
    private val end=5.9333334f
    private val body=1
    private val weapon=2
    private val halo=3
    private val offset=FloatArray(3)
    private val scale=floatArrayOf(1f,1f,1f)

    private fun rig(stem:String,origin:String="CHINA/73",key:String=stem.lowercase(),
                    bodyPath:String=stem+"_Body",bodyMat:String=stem.lowercase()+"_body",
                    renderType:Int=137,duplicate:Boolean=false,baseBody:Boolean=true,
                    supporting:Map<String,RigClip> = emptyMap()):NativeActor {
        val root=stem+"_Mesh"
        val nodes=listOf(
            RigNode(root,-1,root,offset,identityRotation,scale,true),
            RigNode(bodyPath,0,"$root/$bodyPath",offset,identityRotation,scale,true,rendererEnabled=baseBody),
            RigNode(stem+"_Weapon",0,"$root/"+stem+"_Weapon",offset,identityRotation,scale,true),
            RigNode(stem+"_Halo",0,"$root/"+stem+"_Halo",offset,identityRotation,scale,true),
        )
        fun mesh(i:Int,m:String,type:Int)=RigMesh(i,FloatArray(9),FloatArray(6),FloatArray(0),IntArray(0),IntArray(0),
            emptyList(),listOf(RigPart(intArrayOf(0,1,2),null,floatArrayOf(1f,1f,1f,1f),0f,material=m,nativeRenderer=type)))
        val meshes=listOf(mesh(body,bodyMat,renderType),mesh(weapon,stem.lowercase()+"_weapon",137),
            mesh(halo,stem.lowercase()+"_halo",137))
        return NativeActor(key,nodes+if(duplicate)listOf(nodes[body]) else emptyList(),meshes,supporting,origin)
    }

    private fun animatorAsset():UnityAsset {
        val data=ByteBuffer.allocate(256).apply {
            position(8);putInt(22)
            position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        return UnityAsset("c17-cn73-synthetic",data)
    }

    private fun crc(s:String)=CRC32().apply {update(s.toByteArray())}.value.toInt()
    private fun clip(asset:UnityAsset,id:Long,name:String,paths:List<String>,property:Int,type:Int,values:FloatArray,
                     length:Float):UnityObject {
        val raw=name.toByteArray()
        val bytes=ByteBuffer.allocate(4+raw.size).order(ByteOrder.LITTLE_ENDIAN).apply {putInt(raw.size);put(raw);rewind()}
        return UnityObject(asset,id,74,bytes){mapOf(
        "m_Name" to name,
        "m_ClipBindingConstant" to mapOf("genericBindings" to paths.map {p->
            mapOf("path" to crc(p),"typeID" to type,"attribute" to property,"customType" to 0)
        }),
        "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to length,
            "m_Clip" to mapOf("data" to mapOf(
                "m_StreamedClip" to mapOf("data" to IntArray(0),"curveCount" to 0),
                "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 30f,
                    "m_BeginTime" to 0f),
                "m_ConstantClip" to mapOf("data" to values)))),
        )}.also {asset.objects[id]=it}
    }

    private fun motion(donor:NativeActor,shot:String=cutName,bodyBinding:Boolean=true,
                       authoredBodyVisible:Boolean=false,gameObject:Boolean=false,
                       start:Float=0f,fade:Float=0f,baseStart:Float=0f):DirectorMotion {
        val asset=animatorAsset()
        val base=clip(asset,1,"CH0088_Exs_Cutin",listOf(""),1,4,floatArrayOf(1f,0f,0f),end)
        val hidden=clip(asset,2,"Recorded",
            if(bodyBinding) listOf("CH0088_Body","CH0088_Weapon") else listOf("CH0088_Weapon"),
            crc(if(gameObject)"m_IsActive" else "m_Enabled"),if(gameObject)1 else 137,
            if(bodyBinding)floatArrayOf(if(authoredBodyVisible)1f else 0f,0f) else floatArrayOf(0f),2.3333333f)
        fun lane(obj:UnityObject,start:Float,length:Float,fade:Float=0f)=DirectorTrack(obj.fields()["m_Name"].toString(),"角色",
            listOf(DirectorClip("test",start,length,0f,1f,fade,0f,obj,"c17-cn73-synthetic/${obj.id}")),emptyList())
        val root=DirectorAsset(shot,listOf(lane(base,baseStart,end-baseStart),lane(hidden,start,2.3333333f,fade)),"/test/$shot.playable")
        return DirectorMotion(root,donor,emptyMap(),donor.pathMap(0))
    }

    private fun RigPlayback.drawAt(t:Float)=pose(t).mapIndexed {i,p->
        p.visible ?: (actor.nodes[i].visible && actor.nodes[i].rendererEnabled)
    }

    @Test fun originalRecordedBodyHideTransfersToOnlyMomoiAndRestoresOnScrub() {
        val donor=rig("CH0088")
        for(active in listOf(false,true)){
            val motion=motion(donor,gameObject=active)
            val original=RigPlayback(donor,donor,motion)
            val recast=RigPlayback(rig("Momoi_Original"),donor,motion)
            assertEquals(listOf(true,false,false,true),original.drawAt(1.115f))
            assertEquals(listOf(true,false,true,true),recast.drawAt(1.115f))
            for(t in listOf(3.038f,5.132f)){
                assertEquals(List(4){true},original.drawAt(t))
                assertEquals(List(4){true},recast.drawAt(t))
            }
            assertEquals(listOf(true,false,true,true),recast.drawAt(1.115f))
            assertNull(recast.pose(3.038f)[body].visible)
            assertEquals(1f,original.pose(1.115f)[0].position[0],0f)
            assertEquals(0f,recast.pose(1.115f)[0].position[0],0f)
        }
    }

    @Test fun missingInactiveOrUnrelatedRendererChannelCannotHideANewBody() {
        val donor=rig("CH0088",baseBody=false)
        val target=rig("Momoi_Original")
        val unrelated=motion(donor,bodyBinding=false,baseStart=2f)
        assertEquals(false,unrelated.sample(donor.nodes,1.115f)[body].visible)
        assertTrue(RigPlayback(target,donor,unrelated).drawAt(1.115f)[body])
        val faded=motion(donor,start=1f,fade=1f)
        val recast=RigPlayback(target,donor,faded)
        assertTrue(recast.drawAt(.9f)[body])
        assertTrue(recast.drawAt(1f)[body])
        assertFalse(recast.drawAt(2f)[body])
        assertTrue(recast.drawAt(3.5f)[body])
    }

    @Test fun gateNeverForcesVisibleOrRunsPastTheOriginalCutIntoBattle() {
        val track=RigClip("target_Normal_Idle"){object:SampledAnimation {
            override val duration=1f
            override fun sample(nodes:List<RigNode>,seconds:Float)=nodes.mapIndexed {i,n->
                LocalPose(n.position,n.rotation,n.scale,visible=false.takeIf {i==body})
            }
        }}
        val donor=rig("CH0088")
        val recipient=rig("Momoi_Original",supporting=mapOf(track.name to track))
        val sourceVisible=motion(donor,authoredBodyVisible=true)
        assertEquals(true,sourceVisible.sample(donor.nodes,1.115f)[body].visible)
        assertFalse(RigPlayback(recipient,donor,sourceVisible).drawAt(1.115f)[body])
        val cut=motion(donor)
        val battle=BattleSequence(cut,track.open(donor))
        val combined=RigPlayback(rig("Momoi_Original"),donor,battle)
        assertFalse(combined.drawAt(1.115f)[body])
        assertTrue(combined.drawAt(end)[body])
        assertTrue(combined.drawAt(end+.5f)[body])
    }

    @Test fun rejectsOtherSourcesRolesShotsAndUnverifiedOrAmbiguousBodyOwnership() {
        val donor=rig("CH0088")
        val target=rig("Momoi_Original")
        val expected=motion(donor)
        for(wrong in listOf(
            rig("Momoi_Original",origin="JAPAN/479435"),
            rig("Momoi_Original",origin="CHINA/74"),
            rig("Momoi_Original",origin="外部 GLB"),
            rig("Momoi_Original",key="midori_original"),
            rig("Momoi_Original",bodyPath="Costume_Body"),
            rig("Momoi_Original",bodyMat="unrelated"),
            rig("Momoi_Original",renderType=23),
            rig("Momoi_Original",duplicate=true),
        ))assertTrue(RigPlayback(wrong,donor,expected).drawAt(1.115f)[body])
        assertTrue(RigPlayback(target,donor,motion(donor,shot=cutName+"_Alt")).drawAt(1.115f)[body])
        assertTrue(RigPlayback(target,rig("CH0088"),expected).drawAt(1.115f)[body])
        val duplicate=rig("CH0088",duplicate=true)
        assertTrue(RigPlayback(target,duplicate,motion(duplicate)).drawAt(1.115f)[body])
    }
}
