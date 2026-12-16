package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class OrdinaryCafeWeaponTest {
    private val unitScale=floatArrayOf(1f,1f,1f)
    private val triangle=floatArrayOf(-.015f,0f,0f,.015f,0f,0f,0f,.02f,0f)
    private val part=RigPart(intArrayOf(0,1,2),null,floatArrayOf(1f,1f,1f,1f),0f)

    private fun matrix(x:Float=0f,y:Float=0f,z:Float=0f)=
        floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,x,y,z,1f)

    private fun mesh(node:Int,name:String,vertices:FloatArray=triangle)=RigMesh(
        node,vertices,FloatArray(0),FloatArray(0),IntArray(0),IntArray(0),emptyList(),listOf(part),group=name)

    private fun model(key:String, duplicateArm:Boolean=false, skinned:Boolean=false, helper:Boolean=false, weaponRole:Boolean=true, otherWeapon:Boolean=false, hideWeapon:Boolean=false, sharedWeapon:Boolean=false, companionProp:Boolean=false, singleSkin:Boolean=false):NativeActor {
        val nodes=mutableListOf<RigNode>()
        fun add(name:String,parent:Int,x:Float,y:Float=0f) {
            val path=if(parent<0)name else nodes[parent].path+"/"+name
            nodes+=RigNode(name,parent,path,floatArrayOf(x,y,0f),identityRotation,unitScale,true)
        }
        add("root",-1,0f)                       // 0
        add("Bip001 L Forearm",0,-.10f)        // 1
        add("Bip001 L Hand",1,-.10f)           // 2
        add("Bip001 R Forearm",0,.10f)         // 3
        add("Bip001 R Hand",3,.10f)            // 4
        add("Bip001 Weapon",0,.20f)           // 5, right beside the hand in every test
        add("Bip001 Weapon Slide",5,0f)              // 6, its rigid or skinned geometry can be elsewhere
        add("FurtherSkinBone",5,0f)            // 7
        add("FoodProp",0,.05f)                 // 8
        add("SmallWeaponPart",4,0f)            // 9, a separate visible component still in the hand
        add("Bip001 Pelvis",0,0f,-.42f)     // 10
        add("Bip001 Spine",10,0f,.30f)      // 11
        add("Bip001 Head",11,0f,.30f)        // 12
        if(duplicateArm) {
            add("Bip001 L Forearm",0,-.28f)
            add("Bip001 L Hand",13,-.10f)
        }
        if(hideWeapon)nodes[6]=nodes[6].copy(visible=false,activeSelf=false)
        val extra=nodes.size
        if(sharedWeapon || companionProp)add("OtherRendererBranch",5,.05f)
        val rigid=mesh(6,if(weaponRole)"SM01_Weapon" else "SM01_Loudspeaker")
        val drawn=if(!skinned)rigid else rigid.copy(
            positions=triangle+floatArrayOf(-.8f,0f,0f), // deliberately not indexed by any drawn part
            bones=intArrayOf(6,7),indices=IntArray(16) {if(it==12)99 else it%2},
            weights=FloatArray(16) {if(singleSkin){if(it%4==0)1f else 0f}else when(it%4){0->.4f;1->.4f;else->0f}},
            inverseBind=listOf(matrix(x=.65f),matrix(x=.7f)))
        val meshes=mutableListOf(mesh(0,"body"),drawn,mesh(8,"FoodProp"))
        if(helper)meshes+=mesh(9,"SM02_WeaponSight")
        if(otherWeapon)meshes+=mesh(8,"SM03_Weapon")
        if(sharedWeapon)meshes+=mesh(extra,"SM04_Weapon")
        if(companionProp)meshes+=mesh(extra,"SM04_Megaphone")
        return NativeActor(key,nodes,meshes,emptyMap(),"CHINA/Test") // no Normal_Idle or authored grip to guess
    }

    private fun take(driver:NativeActor,label:String="Cafe_Reaction",drivesWeapon:Boolean=false,drivesDedicated:Boolean=false, collapsesSkin:Boolean=false):UnityAnimation {
        val header=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val path=CRC32().apply {update((if(drivesDedicated)"Bip001 Weapon/Bip001 Weapon Slide" else "Bip001 Weapon").toByteArray())}.value.toInt()
        val meshPath=CRC32().apply {update("Bip001 Weapon/Bip001 Weapon Slide".toByteArray())}.value.toInt()
        val generic=buildList {
            if(drivesWeapon)add(mapOf("typeID" to 4,"path" to path,"attribute" to 1,"customType" to 0))
            if(collapsesSkin)add(mapOf("typeID" to 4,"path" to meshPath,"attribute" to 3,"customType" to 0))
        }
        val encodedPosition=(if(drivesWeapon)floatArrayOf(.75f,0f,0f) else FloatArray(0))+
            (if(collapsesSkin)FloatArray(3) else FloatArray(0))
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to encodedPosition))
        val obj=UnityObject(UnityAsset("cab-weapon-envelopes-fixture",header),1,74,ByteBuffer.allocate(4)){
            mapOf("m_Name" to label,"m_ClipBindingConstant" to mapOf("genericBindings" to generic),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 10.2f,"m_Clip" to mapOf("data" to data)))
        }
        return UnityAnimation(driver,obj)
    }

    private fun gate(a:NativeActor,b:NativeActor,e:Equipment=Equipment(),label:String="Cafe_Reaction",drivesWeapon:Boolean=false)=
        OrdinaryCafeWeaponGate.from(RigPlayback(a,b,take(b,label,drivesWeapon)),e)
    private fun local(a:NativeActor)=a.nodes.map {LocalPose(it.position,it.rotation,it.scale)}
    private fun frame(a:NativeActor,local:List<LocalPose> = local(a)):Array<FloatArray> {
        val pose=RigWorld(a.nodes,local)
        return Array(a.nodes.size){i->
            val p=pose.positions[i]
            matrix(p.x,p.y,p.z)
        }
    }

    @Test fun rigidMeshChildOffTheHandIsRemovedEvenWhileItsSocketStaysAttachedAndThereIsNoUniqueIdleReference() {
        val a=model("A",duplicateArm=true)
        val g=checkNotNull(gate(a,model("B")))
        val w=frame(a)
        assertEquals(w[4][12],w[5][12],0f)
        assertTrue(g.detached(w,local(a)).isEmpty())
        w[6][12]=.95f
        assertEquals(setOf(1),g.detached(w,local(a)))
        assertEquals(w[4][12],w[5][12],0f)
    }

    @Test fun exactSkinGeometryUsesInverseBindsWeightsAndOnlySubmittedVertices() {
        val a=model("A",skinned=true)
        val g=checkNotNull(gate(a,model("B")))
        val w=frame(a)
        assertEquals(w[4][12],w[6][12],0f) // mesh and socket nodes themselves do not reveal the separation
        assertEquals(setOf(1),g.detached(w,local(a)))
        w[6][12]=-.39f;w[7][12]=-.44f // same weighted geometry is now by the right wrist
        assertTrue(g.detached(w,local(a)).isEmpty())
    }

    @Test fun aWeaponHeldByEitherHandRemainsEvenWhenItsParentSocketIsElsewhere() {
        val a=model("A")
        val g=checkNotNull(gate(a,model("B")))
        val w=frame(a)
        w[5][12]=.85f
        w[6][12]=w[2][12]+.006f
        assertTrue(g.detached(w,local(a)).isEmpty())
        w[6][12]=w[4][12]+.006f
        assertTrue(g.detached(w,local(a)).isEmpty())
    }

    @Test fun doNotBreakApartAWeaponGroupWithAnActuallyVisiblePartNearTheHand() {
        val a=model("A",helper=true)
        val g=checkNotNull(gate(a,model("B")))
        val l=local(a)
        val w=frame(a,l)
        w[6][12]=.9f
        assertTrue(g.detached(w,l).isEmpty())
        l[9].visible=false
        assertEquals(setOf(1,3),g.detached(w,l))
    }

    @Test fun offHandButActuallyOnTheWaistOrBackRemains() {
        val a=model("A")
        val g=checkNotNull(gate(a,model("B")))
        val w=frame(a)
        w[6][12]=.01f;w[6][13]=-.42f;w[6][14]=-.06f
        assertTrue(g.detached(w,local(a)).isEmpty())
        w[6][12]=.95f
        assertEquals(setOf(1),g.detached(w,local(a)))
    }

    @Test fun anActuallyVisibleAuthoredBWeaponCannotKeepAnOffBodyAWeapon() {
        val a=model("A")
        val b=model("B")
        val seconds=1.47f
        val w=frame(a)
        w[6][12]=.95f
        assertEquals(setOf(1),equipmentMeshes(a,"weapon"))
        assertEquals(setOf(1),equipmentMeshes(b,"weapon"))
        assertEquals(setOf(1),checkNotNull(gate(a,b)).detached(w,local(a),seconds))
        val raw=take(b,drivesWeapon=true)
        val p=RigPlayback(a,b,raw)
        assertEquals(setOf(5),raw.animatedNodes)
        assertEquals(5,p.pairs[5])
        assertTrue(raw.suppliesWeaponMesh(b.nodes,b.meshes[1].node,b.meshes[1].node,seconds))
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(p,Equipment())).detached(w,local(a),seconds))
    }

    @Test fun thatSameActualBDonorDoesNotHideAsHeldOrBackMountedWeapon() {
        val a=model("A")
        val b=model("B")
        val seconds=1.47f
        val raw=take(b,drivesWeapon=true)
        assertEquals(setOf(1),equipmentMeshes(b,"weapon"))
        assertTrue(raw.suppliesWeaponMesh(b.nodes,b.meshes[1].node,b.meshes[1].node,seconds))
        val g=checkNotNull(OrdinaryCafeWeaponGate.from(RigPlayback(a,b,raw),Equipment()))
        val w=frame(a)
        w[6][12]=w[4][12]+.006f
        assertTrue(g.detached(w,local(a),seconds).isEmpty())
        w[6][12]=.01f;w[6][13]=-.42f;w[6][14]=-.06f
        assertTrue((w[6][13]-w[2][13])*(w[6][13]-w[2][13])>.1f)
        assertTrue((w[6][13]-w[4][13])*(w[6][13]-w[4][13])>.1f)
        assertTrue(g.detached(w,local(a),seconds).isEmpty())
    }

    @Test fun aNonWeaponBPropCannotAuthorizeTheSameAnimatedAWeaponSocket() {
        val a=model("A")
        val b=model("B",weaponRole=false)
        val clip=take(b,drivesWeapon=true)
        assertEquals(setOf(5),clip.animatedNodes)
        assertEquals(emptySet<Int>(),equipmentMeshes(b,"weapon"))
        assertEquals(listOf(1),b.propGroups.getValue("SM01_Loudspeaker"))
        val w=frame(a);w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(RigPlayback(a,b,clip),Equipment())).detached(w,local(a)))
    }

    @Test fun anUnrelatedBWeaponBranchCannotAuthorizeTheAnimatedPropBranch() {
        val a=model("A")
        val b=model("B",weaponRole=false,otherWeapon=true)
        val clip=take(b,drivesWeapon=true)
        assertEquals(setOf(3),equipmentMeshes(b,"weapon"))
        val w=frame(a);w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(RigPlayback(a,b,clip),Equipment())).detached(w,local(a)))
    }

    @Test fun aRealMatchingBWeaponThatIsNotDrawnCannotAuthorizeAnOffBodyCopy() {
        val a=model("A")
        val b=model("B",hideWeapon=true)
        val clip=take(b,drivesWeapon=true)
        assertEquals(setOf(1),equipmentMeshes(b,"weapon"))
        assertFalse(b.nodes[b.meshes[1].node].visible)
        val w=frame(a);w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(RigPlayback(a,b,clip),Equipment())).detached(w,local(a)))
    }

    @Test fun aMotionOnlyDonorIsUnknownRatherThanProofThatAWeaponIsNotNeeded() {
        val a=model("A")
        val base=model("B")
        val b=NativeActor(base.key,base.nodes,emptyList(),base.clips,base.origin).apply {loadModel={error("must not read")}}
        val w=frame(a);w[6][12]=.95f
        assertTrue(checkNotNull(gate(a,b,drivesWeapon=true)).detached(w,local(a)).isEmpty())
    }

    @Test fun sharedBWeaponAndPropAncestorAloneCannotAuthorizeAnOffBodyCopy() {
        val a=model("A")
        val b=model("B",weaponRole=false,sharedWeapon=true)
        val clip=take(b,drivesWeapon=true)
        assertEquals(setOf(3),equipmentMeshes(b,"weapon"))
        val w=frame(a);w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(RigPlayback(a,b,clip),Equipment())).detached(w,local(a)))
    }

    @Test fun evenAnExclusiveAnimatedBWeaponLeafCannotKeepAnOffBodyCopy() {
        val a=model("A")
        val b=model("B",companionProp=true)
        val clip=take(b,drivesWeapon=true,drivesDedicated=true)
        val p=RigPlayback(a,b,clip)
        assertEquals(setOf(6),clip.animatedNodes)
        assertEquals(6,p.pairs[6])
        assertEquals(setOf(1),equipmentMeshes(b,"weapon"))
        assertEquals(listOf(3),b.propGroups["SM04_Megaphone"])
        assertTrue(clip.suppliesWeaponMesh(b.nodes,b.meshes[1].node,b.meshes[1].node,1.43f))
        val w=frame(a);w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(p,Equipment())).detached(w,local(a),1.43f))
    }

    @Test fun aSingleInfluenceEnabledBWeaponThatIsScaledToAPointCannotAuthorizeACopy() {
        val a=model("A")
        val b=model("B",skinned=true,singleSkin=true)
        val clip=take(b,drivesWeapon=true,collapsesSkin=true)
        val native=clip.sample(b.nodes,0f)
        assertTrue(b.nodes[6].rendererEnabled)
        assertEquals(setOf(5,6),clip.animatedNodes)
        assertArrayEquals(FloatArray(3),native[6].scale,0f)
        val w=frame(a);w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(OrdinaryCafeWeaponGate.from(RigPlayback(a,b,clip),Equipment())).detached(w,local(a)))
    }

    @Test fun ambiguousGeometryOrPoseDoesNotGrantHiding() {
        val a=model("A")
        val b=model("B")
        val g=checkNotNull(gate(a,b))
        val w=frame(a)
        w[6][12]=Float.NaN
        assertTrue(g.detached(w,local(a)).isEmpty())
        w[6][12]=.90f
        w[4][12]=Float.NaN
        assertTrue(g.detached(w,local(a)).isEmpty())
        val withMorph=NativeActor(a.key,a.nodes,a.meshes.mapIndexed { i,m->
            if(i==1)m.copy(morphs=listOf(RigMorph(triangle,null,null))) else m
        },a.clips,a.origin)
        assertTrue(checkNotNull(gate(withMorph,b)).detached(frame(a),local(a)).isEmpty())
    }

    @Test fun autoDoesNotSelectAExplicitEquipmentSelfPlayBPropsOrUnrelatedTakes() {
        val a=model("A")
        val b=model("B")
        for(e in listOf(Equipment(manualSource=true),Equipment("B"),Equipment("C"),Equipment("隐藏"),
            Equipment(hand=true),Equipment(place=Placement(x=.01f))))assertNull(gate(a,b,e))
        assertNull(gate(a,a))
        assertNull(gate(a,model("A")))
        for(name in listOf("NonWeapon_Keyboard","B_Exs","Other_Cafe_Reaction"))assertNull(gate(a,b,label=name))
        val w=frame(a)
        w[6][12]=.95f
        assertEquals(setOf(1),checkNotNull(gate(a,b)).detached(w,local(a)))
    }
}
