package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class OrdinaryVehicleCafeRootTest {
    private fun vec(x:Float=0f,y:Float=0f,z:Float=0f)=floatArrayOf(x,y,z)
    private fun units(s:Float=1f)=vec(s,s,s)
    private fun crc(s:String)=CRC32().apply {update(s.toByteArray())}.value.toInt()
    private val seated=listOf("tank_move","body_sp","bone_body","head_sp","bone_head","character_root")
    private data class Fixture(val actor:NativeActor,val hip:Int,val carrier:Int,val boot:Int,val other:Int)

    private fun author(asset:UnityAsset,actor:NativeActor,label:String,tracks:List<Pair<Int,Int>>,values:FloatArray,
                       moving:Boolean=false):RigClip {
        val name=actor.key+"_"+label
        val rows=tracks.map {(i,attribute)->mapOf(
            "typeID" to 4,"attribute" to attribute,"customType" to 0,
            "path" to crc(actor.nodes[i].path.removePrefix(actor.nodes[0].path).trimStart('/'))) }
        val motion=mapOf(
            "m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to if(moving)values else FloatArray(0),
                "m_CurveCount" to if(moving)tracks.size*3 else 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to if(moving)FloatArray(0) else values))
        val obj=UnityObject(asset,1L,74,ByteBuffer.allocate(0)){mapOf(
            "m_Name" to name,"m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 1f,
                "m_Clip" to mapOf("data" to motion)),
            "m_ClipBindingConstant" to mapOf("genericBindings" to rows))}
        return RigClip(name){rig->UnityAnimation(rig,obj)}
    }

    private fun fixture(key:String,vehicle:Boolean,ownStand:Boolean=true,tiltedScale:Boolean=false,
                        origin:String="CHINA/test",onFootReaction:Boolean=false,verifiedCarrier:Boolean=true):Fixture{
        val nodes=mutableListOf<RigNode>()
        fun node(name:String,parent:Int,t:FloatArray=vec(),s:FloatArray=units()):Int=nodes.size.also {
            val prefix=nodes.getOrNull(parent)?.path?.plus("/") ?: ""
            nodes+=RigNode(name,parent,prefix+name,t,identityRotation.copyOf(),s,true)
        }
        val top=node("mesh",-1)
        var parent=node("bone_root",top)
        var carrier=-1
        var vehicleJoint=-1
        if(vehicle)for(n in seated){
            val name=if(n=="tank_move" && !verifiedCarrier)"unknown_mount" else n
            parent=if(n=="character_root")node(name,parent,vec(y=1.2f),if(tiltedScale)vec(.5f,.4f,.55f) else units(.5f))
                else node(name,parent)
            if(n=="tank_move")vehicleJoint=parent
            if(n=="character_root")carrier=parent
        }
        val hip=node("Bip001",parent,vec(y=.65f))
        val foot=node("Bip001 L Foot",hip,vec(x=.1f,y=-.65f))
        node("Bip001 R Foot",hip,vec(x=-.1f,y=-.65f))
        val other=node("other_vehicle_mesh",if(vehicle)vehicleJoint else top,vec(z=1f))
        val ids=mutableMapOf<String,RigClip>()
        val actor=NativeActor(key,nodes,emptyList(),ids,origin=origin)
        val header=ByteBuffer.allocate(256).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val asset=UnityAsset("fixture",header)
        fun put(label:String,targets:List<Pair<Int,Int>>,keys:FloatArray,dense:Boolean=false) {
            val clip=author(asset,actor,label,targets,keys,dense)
            ids[clip.name]=clip
        }
        if(vehicle) {
            put("Tank_Normal_Idle",listOf(carrier to 1),vec(y=1.2f))
            if(ownStand)put("Cafe_Idle",listOf(carrier to 1,carrier to 3),vec()+units())
        }else if(ownStand)put("Cafe_Idle",listOf(hip to 1),vec(y=.65f))
        if(vehicle && onFootReaction){
            val frames=vec()+units()+vec(y=.65f)+vec()+units()+vec(x=.2f,y=.73f,z=.1f)
            put("Cafe_Reaction",listOf(carrier to 1,carrier to 3,hip to 1),frames,true)
            put("Cafe_Walk",listOf(other to 1),vec(z=1f)) // no selected body/root curve
        }else put("Cafe_Reaction",listOf(hip to 1),vec(y=.65f)+vec(x=.2f,y=.95f,z=.1f),true)
        put("Tank_Walk",listOf(hip to 1),vec(y=.65f)+vec(x=.2f,y=.95f,z=.1f),true)
        return Fixture(actor,hip,carrier,foot,other)
    }

    private fun play(a:Fixture,b:Fixture,take:String="Cafe_Reaction",e:RigEdits=RigEdits())=
        RigPlayback(a.actor,b.actor,b.actor.clips.getValue(b.actor.key+"_"+take).open(b.actor),e)
    private fun at(f:Fixture,p:RigPlayback,t:Float=0f)=RigWorld(f.actor.nodes,p.pose(t))
    private val eps=1e-5f

    @Test fun footGroundingRestoresAWithoutMovingVehicleParentsOrProps(){
        val a=fixture("rider",true);val b=fixture("walker",false)
        val p=play(a,b);assertNotNull(p.ordinaryVehicleCafeRoot)
        val actual=at(a,p)
        val own=at(a,play(a,a,"Cafe_Idle"))
        val legacyA=fixture("rider",true,false)
        val legacy=at(legacyA,play(legacyA,b))
        assertEquals(0f,own.positions[a.boot].y,eps)
        assertEquals(1.2f,legacy.positions[legacyA.boot].y,eps)
        assertEquals(0f,actual.positions[a.boot].y,eps)
        assertEquals(.65f,actual.positions[a.hip].y,eps)
        assertEquals(1f,actual.scales[a.hip].y,eps)
        assertEquals(legacy.positions[a.carrier],actual.positions[a.carrier])
        assertEquals(legacy.scales[a.carrier],actual.scales[a.carrier])
        assertEquals(legacy.positions[a.other],actual.positions[a.other])
    }

    @Test fun authoredHorizontalAndJumpDeltasSurviveAndOffsetIsAppliedExactlyOnce(){
        val a=fixture("rider",true);val b=fixture("walker",false)
        val p=play(a,b,e=RigEdits(offset=listOf(.13f,.09f,-.1f)))
        val start=at(a,p).positions[a.boot]
        val later=at(a,p,1f).positions[a.boot]
        assertArrayEquals(vec(.23f,.09f,-.1f),start.array(),eps)
        assertArrayEquals(vec(.2f,.3f,.1f),(later-start).array(),eps)
        assertArrayEquals(start.array(),at(a,p,0f).positions[a.boot].array(),0f)
    }

    @Test fun missingReferenceOrdinaryModelsAndRealVehicleActionsDoNotOpenNewRoute(){
        val a=fixture("rider",true);val b=fixture("walker",false)
        assertNull(play(fixture("rider",true,false),b).ordinaryVehicleCafeRoot)
        assertNull(play(a,fixture("walker",false,false)).ordinaryVehicleCafeRoot)
        assertNull(play(a,b,"Tank_Walk").ordinaryVehicleCafeRoot)
        assertNull(play(fixture("regular",false),b).ordinaryVehicleCafeRoot)
        assertNull(play(a,fixture("other_rider",true)).ordinaryVehicleCafeRoot)
        assertNull(play(a,fixture("new_region",false,origin="JAPAN/test")).ordinaryVehicleCafeRoot)
    }

    @Test fun carrierBDoesNotPullAnOrdinaryActorThroughTheStage(){
        val a=fixture("walker",false);val b=fixture("carrier",true,onFootReaction=true)
        val legacyA=fixture("walker",false,false)
        val old=at(legacyA,play(legacyA,b))
        val p=play(a,b);assertNotNull(p.ordinaryVehicleCafeRoot)
        val fixed=at(a,p)
        assertTrue(old.positions[legacyA.boot].y<-.20f)
        assertEquals(0f,fixed.positions[a.boot].y,eps)
        assertArrayEquals(old.scales[legacyA.hip].array(),fixed.scales[a.hip].array(),0f)
        assertArrayEquals(old.rotations[legacyA.hip],fixed.rotations[a.hip],0f)
    }

    @Test fun borrowedJumpAndUserOffsetSurviveWithoutChangingXzOrClampingFeet(){
        val a=fixture("walker",false);val b=fixture("carrier",true,onFootReaction=true)
        val legacyA=fixture("walker",false,false)
        val e=RigEdits(offset=listOf(.13f,.09f,-.1f))
        val p=play(a,b,e=e);val legacy=play(legacyA,b,e=e)
        val grounded=at(a,p).positions[a.boot]
        val jump=at(a,p,1f).positions[a.boot]
        val before=at(legacyA,legacy,1f).positions[legacyA.boot]
        assertEquals(.09f,grounded.y,eps)
        assertEquals(.08f,jump.y-grounded.y,eps)
        assertEquals(before.x,jump.x,eps)
        assertEquals(before.z,jump.z,eps)
        assertArrayEquals(grounded.array(),at(a,p,0f).positions[a.boot].array(),0f)
    }

    @Test fun donorCorrectionNeedsAnOwnedStandingTakeAndNeverChangesNormalDonors(){
        val a=fixture("walker",false)
        assertNull(play(a,fixture("carrier",true)).ordinaryVehicleCafeRoot) // selected take still rides high
        assertNull(play(a,fixture("carrier",true,onFootReaction=true,verifiedCarrier=false)).ordinaryVehicleCafeRoot)
        assertNull(play(a,fixture("carrier",true,false,onFootReaction=true)).ordinaryVehicleCafeRoot)
        val b=fixture("carrier",true,onFootReaction=true)
        assertNull(play(a,b,"Cafe_Walk").ordinaryVehicleCafeRoot) // selected curve is prop-only
        assertNull(play(a,b,"Tank_Walk").ordinaryVehicleCafeRoot)
        assertNull(play(a,b,e=RigEdits(lockedRoot=true)).ordinaryVehicleCafeRoot)
        val usual=play(a,fixture("regular",false))
        assertNull(usual.ordinaryVehicleCafeRoot)
        assertEquals(.30f,at(a,usual,1f).positions[a.boot].y-at(a,usual,0f).positions[a.boot].y,eps)
    }

    @Test fun explicitRigEditOrUnsupportedCarrierKeepsOldPoseRoute(){
        val a=fixture("rider",true);val b=fixture("walker",false)
        assertNull(play(a,b,e=RigEdits(lockedRoot=true)).ordinaryVehicleCafeRoot)
        assertNull(play(a,b,e=RigEdits(overrides=mapOf("Bip001" to JointEdit(muted=true)))).ordinaryVehicleCafeRoot)
        assertNull(play(a,b,e=RigEdits(mix=mapOf(BoneGroup.LEGS to BoneSource.REST))).ordinaryVehicleCafeRoot)
        val scaled=fixture("rider",true,tiltedScale=true)
        val old=fixture("rider",true,false,tiltedScale=true)
        val normal=play(scaled,b)
        assertNotNull(normal.ordinaryVehicleCafeRoot) // reference is uniform; inherited vehicle parent is not
        assertArrayEquals(at(old,play(old,b)).positions[old.boot].array(),at(scaled,normal).positions[scaled.boot].array(),eps)
    }
}
