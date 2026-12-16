package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

/** Synthetic CH0058 topology with staged transforms; no game assets. */
class NativeVehicleRootTest {
    private val stage="EX_CH0058_EX1_CutIn"
    private val one=floatArrayOf(1f,1f,1f)
    private val id=floatArrayOf(0f,0f,0f,1f)
    private val donorNames=listOf("CH0058_Mesh","bone_root","Tank_Move","Body_sp","Bone_Body",
        "Head_sp","Bone_Head","character_root","Bip001","Bip001 Pelvis")
    private val targetNames=listOf("Aru_Original_Mesh","bone_root","Bip001","Bip001 Pelvis")
    private val pairs=listOf(null,1,8,9)
    private fun actor(key:String,names:List<String>,origin:String="CHINA/Test"):NativeActor {
        val nodes=names.mapIndexed {i,name->RigNode(name,i-1,names.take(i+1).joinToString("/"),
            when {
                name=="Bip001" && key!="ch0058" -> floatArrayOf(0f,.4f,0f)
                name=="character_root" -> floatArrayOf(0f,1.2f,0f)
                name=="Bip001 Pelvis" -> floatArrayOf(0f,if(key=="ch0058").25f else .31f,0f)
                else->FloatArray(3)
            },id.copyOf(),one.copyOf(),true)}
        return NativeActor(key,nodes,emptyList(),emptyMap(),origin)
    }
    private fun pose(actor:NativeActor)=actor.nodes.map {LocalPose(it.position.copyOf(),it.rotation.copyOf(),it.scale.copyOf())}
    private val dummy=object:SampledAnimation {
        override val duration=5f
        override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose> = error("test supplies sampled pose")
    }

    /** Applies the destination's actual matrices, not RigWorld's TRS approximation. */
    private fun point(actor:NativeActor,pose:List<LocalPose>,at:Int):FloatArray {
        var node=at
        var value=FloatArray(3)
        while(node>=0){
            val m=localMatrix(pose[node])
            val (x,y,z)=value
            value=floatArrayOf(m[0]*x+m[4]*y+m[8]*z+m[12],m[1]*x+m[5]*y+m[9]*z+m[13],
                m[2]*x+m[6]*y+m[10]*z+m[14])
            node=actor.nodes[node].parent
        }
        return value
    }

    @Test fun exactSeatReplacesTheGenericWorldRootRatherThanAddingItAgain() {
        val a=actor("aru_original",targetNames)
        val b=actor("ch0058",donorNames)
        val edits=RigEdits(offset=listOf(.25f,-.12f,.15f))
        val playback=RigPlayback(a,b,dummy,edits)
        val constraint=RigConstraints(a,b)
        val route=requireNotNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,edits))
        fun frame(t:Float,seat:Boolean,vehicle:Float):FloatArray {
            val from=pose(b)
            from[0].position=floatArrayOf(.5f,0f,1.1f) // Source actor world motion.
            from[1].position=floatArrayOf(.08f,0f,.5f)
            from[2].position=floatArrayOf(0f,.4f,vehicle)
            from[7].position=floatArrayOf(0f,1.25f,.3f)
            from[8].position=floatArrayOf(.01f,.1f,.1f)
            val to=pose(a)
            to[0].position=floatArrayOf(.25f,-.12f,.15f) // Applied earlier, just as in RigPlayback.
            val baseRoot=to[0].position.copyOf()
            val basePelvis=to[3].position.copyOf()
            constraint.apply(playback,to,from,false,if(seat)route else null,t){null}
            assertArrayEquals(baseRoot,to[0].position,0f)
            assertArrayEquals(basePelvis,to[3].position,0f) // Do not copy donor anatomical length.
            assertArrayEquals(id,to[2].rotation,0f) // Do not rotate twice.
            return point(a,to,2)
        }
        val first=frame(1.055f,true,-1.5f)
        assertArrayEquals(floatArrayOf(.84f,1.63f,.65f),first,1e-5f)
        val travel=frame(3.925f,true,6.3f)
        assertArrayEquals(floatArrayOf(.84f,1.63f,8.45f),travel,1e-5f)
        assertNotEquals(travel[2],frame(3.925f,false,6.3f)[2],1e-4f)
        assertArrayEquals(frame(5f,false,6.3f),frame(5f,true,6.3f),0f) // battle boundary unchanged.
        assertArrayEquals(first,frame(1.055f,true,-1.5f),0f) // exact scrub back.
    }

    @Test fun worldSeatStaysCorrectThroughRotatedSignedAndNonuniformTargetParents() {
        val a=actor("aru_original",targetNames);val b=actor("ch0058",donorNames)
        val route=requireNotNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,RigEdits()))
        val from=pose(b)
        val q=sqrt(.5f)
        from[1].rotation=floatArrayOf(0f,q,0f,q)
        from[1].position=floatArrayOf(3f,0f,0f)
        from[1].scale=floatArrayOf(2f,1f,1f)
        from[2].position=floatArrayOf(1f,0f,0f)
        val to=pose(a)
        to[0].position=floatArrayOf(-.25f,.37f,.9f)
        to[0].rotation=floatArrayOf(0f,q,0f,q)
        to[0].scale=floatArrayOf(-1.4f,1.2f,.8f)
        to[1].rotation=floatArrayOf(q,0f,0f,q)
        to[1].scale=floatArrayOf(1.9f,.7f,1.33f)
        to[2].rotation=floatArrayOf(0f,0f,q,q)
        val rot=to[2].rotation.copyOf()
        assertTrue(route.align(4.91f,from,to,listOf(.125f,0f,0f)))
        assertArrayEquals(floatArrayOf(3.125f,1.2f,-2f),point(a,to,2),1e-5f)
        assertArrayEquals(rot,to[2].rotation,0f)
        assertArrayEquals(floatArrayOf(-.25f,.37f,.9f),to[0].position,0f)
    }

    @Test fun unknownTopologyOrArtistOverridesNeverBorrowVehicleWorldMovement() {
        val a=actor("aru_original",targetNames);val b=actor("ch0058",donorNames)
        assertNull(NativeVehicleRoot.bind("OtherCut",5f,a,b,pairs,RigEdits()))
        assertNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,RigEdits(lockedRoot=true)))
        assertNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,RigEdits(mirror=true)))
        assertNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,RigEdits(mix=mapOf(BoneGroup.TORSO to BoneSource.A))))
        assertNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,RigEdits(overrides=mapOf("bone_root" to JointEdit(muted=true)))))
        assertNull(NativeVehicleRoot.bind(stage,5f,a,b,listOf(null,1,9,8),RigEdits()))
        val different=actor("ch0058",donorNames.map {if(it=="Bone_Head")"Other" else it})
        assertNull(NativeVehicleRoot.bind(stage,5f,a,different,pairs,RigEdits()))
        val wrongRegion=actor("aru_original",targetNames,"JAPAN/Test")
        assertNull(NativeVehicleRoot.bind(stage,5f,wrongRegion,b,pairs,RigEdits()))
        assertNull(NativeVehicleRoot.bind(stage,5f,b,b,pairs,RigEdits()))
    }

    @Test fun guardRejectsNonfiniteAndSingularFramesWithoutPartialWrites() {
        val a=actor("aru_original",targetNames);val b=actor("ch0058",donorNames)
        val route=requireNotNull(NativeVehicleRoot.bind(stage,5f,a,b,pairs,RigEdits()))
        val from=pose(b);val to=pose(a);val offset=listOf(0f,0f,0f)
        val before=to[2].position.copyOf()
        assertFalse(route.align(Float.NaN,from,to,offset))
        assertFalse(route.align(5f,from,to,offset))
        assertFalse(route.align(1.281f,from,to,listOf(Float.NaN,0f,0f)))
        from[2].position[0]=Float.NaN
        assertFalse(route.align(1.281f,from,to,offset))
        from[2].position[0]=0f
        to[1].scale[0]=0f
        assertFalse(route.align(1.281f,from,to,offset))
        assertArrayEquals(before,to[2].position,0f)
    }
}
