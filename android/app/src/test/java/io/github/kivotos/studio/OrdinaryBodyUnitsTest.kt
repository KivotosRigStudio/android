package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class OrdinaryBodyUnitsTest {
    private val unit=floatArrayOf(1f,1f,1f)
    private fun model(key:String,bridge:Boolean=false,idleUnits:Boolean=false,underHip:Boolean=false,carrier:Boolean=false):NativeActor {
        val nodes=mutableListOf<RigNode>()
        fun add(name:String,parent:Int,x:Float,y:Float,z:Float=0f):Int {
            val p=if(parent<0)name else nodes[parent].path+"/"+name
            return nodes.size.also {nodes+=RigNode(name,parent,p,floatArrayOf(x,y,z),identityRotation,unit,true)}
        }
        val model=add(key,-1,0f,0f)
        val upstream=if(carrier)add("Unmatched_Rig_Units",model,0f,0f) else model
        val boneRoot=add("bone_root",upstream,0f,0f)
        val wrapper=when {
            carrier->{
                val mount=NativeVehicleRoot.seatChain.fold(boneRoot){p,name->
                    add(name,p,0f,if(name=="character_root")1.2f else 0f)
                }
                nodes[mount]=nodes[mount].copy(scale=FloatArray(3){.5f})
                mount
            }
            bridge->add("Independent_Units",boneRoot,0f,.36f)
            else->boneRoot
        }
        val hip=add("Bip001",wrapper,0f,if(bridge)0f else .36f)
        val legParent=if(underHip)add("Leg_Unit_Helper",hip,0f,0f) else hip
        for(side in listOf("L","R")){
            val thigh=add("Bip001 $side Thigh",legParent,if(side=="L")-.06f else .06f,-.07f)
            val calf=add("Bip001 $side Calf",thigh,0f,-.12f)
            add("Bip001 $side Foot",calf,0f,-.12f)
        }
        val face=add("Eye L",model,.03f,.55f)
        add("SM01_Prop",face,.02f,0f,.02f)
        add("Bip001 Weapon",model,.17f,.22f)
        val refs=if(idleUnits)mapOf("Normal_Idle" to RigClip("Normal_Idle",{2f}){a->
            val entries=buildList {
                add(Key(hip,3,FloatArray(3){.01f}))
                for(i in hip+1 until face)add(Key(i,1,FloatArray(3){axis->a.nodes[i].position[axis]*100f}))
            }
            take(a,"Normal_Idle",entries)
        }) else emptyMap()
        return NativeActor(key,nodes,emptyList(),refs,"CHINA/73")
    }

    private data class Key(val bone:Int,val attr:Int,val values:FloatArray)
    private fun i(rig:NativeActor,name:String)=rig.nodes.indexOfFirst {it.name==name}
    private fun scale(rig:NativeActor,name:String,value:Float)=Key(i(rig,name),3,FloatArray(3){value})
    private fun take(rig:NativeActor,name:String="Cafe_Reaction",keys:List<Key>,after:List<Key>?=null):UnityAnimation {
        val header=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val pairs=keys.map {k->
            val path=rig.nodes[k.bone].path.substringAfter('/')
            val id=CRC32().apply {update(path.toByteArray())}.value.toInt()
            mapOf("typeID" to 4,"path" to id,"attribute" to k.attr,"customType" to 0)
        }
        val values=keys.flatMap {it.values.toList()}.toFloatArray()
        // Real stepped class-74 curves: both halves of an authored unit switch
        // happen on the same key, including when seeking backwards.
        val stream=if(after==null)IntArray(0) else buildList {
            require(keys.map {it.bone to it.attr}==after.map {it.bone to it.attr})
            for((frame,row) in listOf(keys,after).withIndex()){
                add(frame.toFloat().toBits());add(values.size)
                row.flatMap {it.values.toList()}.forEachIndexed {c,v->
                    add(c);add(0);add(0);add(0);add(v.toBits())
                }
            }
        }.toIntArray()
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to (if(after==null)0 else values.size),"data" to stream),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to if(after==null)values else FloatArray(0)))
        val obj=UnityObject(UnityAsset("ordinary-body-units-fixture",header),1,74,ByteBuffer.allocate(4)){
            mapOf("m_Name" to name,"m_ClipBindingConstant" to mapOf("genericBindings" to pairs),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 2f,"m_Clip" to mapOf("data" to data)))
        }
        return UnityAnimation(rig,obj).also {it.markOrdinaryActorTake()}
    }
    private fun pose(a:NativeActor,b:NativeActor,t:UnityAnimation,e:RigEdits=RigEdits())=
        RigWorld(a.nodes,RigPlayback(a,b,t,e).pose(.27f))
    private fun height(w:RigWorld,a:NativeActor)=w.positions[i(a,"Bip001")].y
    private fun foot(w:RigWorld,a:NativeActor,side:String="L")=w.positions[i(a,"Bip001 $side Foot")].y

    @Test fun aFallbackPositionAndScaleCannotBeSeparatedEvenWhenBHasNoScaleTrack() {
        val a=model("recipient",idleUnits=true);val b=model("donor")
        val move=take(b,keys=listOf(Key(i(b,"Bip001"),1,floatArrayOf(0f,.36f,0f))))
        val authored=pose(a,a,a.clips.getValue("Normal_Idle").open(a) as UnityAnimation)
        assertEquals(.05f,foot(authored,a),1e-5f)
        val borrowed=pose(a,b,move)
        assertEquals(.31f,height(borrowed,a)-foot(borrowed,a),1e-5f)
        assertEquals(.05f,foot(borrowed,a,"R"),1e-5f)
    }

    @Test fun donorScaleUnitBridgeMustNotBeLostAtTheMatchedHip() {
        val a=model("recipient")
        for(extreme in listOf(100f,390f)){
            val b=model("donor",bridge=true)
            val move=take(b,keys=listOf(scale(b,"Independent_Units",1f/extreme),scale(b,"Bip001",extreme)))
            assertEquals(.05f,foot(pose(b,b,move),b),1e-5f)
            val borrowed=pose(a,b,move)
            assertEquals(.31f,height(borrowed,a)-foot(borrowed,a),1e-5f)
            assertEquals(.05f,foot(borrowed,a,"R"),1e-5f)
        }
    }

    @Test fun hiddenFootDoesNotDisableCompensationOfTheRestOfTheBody() {
        val a=model("recipient")
        val b=model("donor",bridge=true)
        val move=take(b,keys=listOf(scale(b,"Independent_Units",.01f),scale(b,"Bip001",100f),
            scale(b,"Bip001 L Foot",0f)))
        val world=pose(a,b,move)
        assertEquals(.31f,height(world,a)-foot(world,a,"R"),1e-5f)
        assertEquals(0f,world.pose[i(a,"Bip001 L Foot")].scale[0],0f)
    }

    private fun arms(rig:NativeActor,carrier:Boolean):NativeActor {
        val nodes=rig.nodes.toMutableList()
        fun add(name:String,parent:Int,x:Float):Int {
            nodes+=RigNode(name,parent,nodes[parent].path+"/"+name,floatArrayOf(x,0f,0f),
                identityRotation,unit,true)
            return nodes.lastIndex
        }
        val hip=i(rig,"Bip001")
        for(side in listOf("L","R")){
            val sign=if(side=="L")-1f else 1f
            val shoulder=add("Bip001 $side UpperArm",hip,sign*.08f)
            val parent=if(carrier)add("Elbow Units $side",shoulder,0f) else shoulder
            val elbow=add("Bip001 $side Forearm",parent,0f)
            add("Bip001 $side Hand",elbow,sign*.10f)
        }
        return NativeActor(rig.key,nodes,rig.meshes,rig.clips,rig.origin)
    }

    @Test fun aSeparateDonorArmCarrierCannotStretchTheWristOrInvalidateTheOppositeSide() {
        val a=arms(model("recipient"),false)
        val b=arms(model("donor"),true)
        for(n in listOf(100f,390f)){
            val clip=take(b,"Normal_Attack",listOf(scale(b,"Elbow Units R",1f/n),
                scale(b,"Bip001 R Forearm",n),Key(i(b,"Bip001 L Forearm"),3,floatArrayOf(.5f,1f,2f))))
            for(mirror in listOf(false,true)){
                val world=pose(a,b,clip,RigEdits(antiClip=false,gripIK=false,mirror=mirror))
                val full=if(mirror)"L" else "R"
                val other=if(mirror)"R" else "L"
                val joint=i(a,"Bip001 $full Forearm")
                val hand=i(a,"Bip001 $full Hand")
                assertEquals(.1f,(world.positions[hand]-world.positions[joint]).length(),1e-5f)
                assertArrayEquals(floatArrayOf(.5f,1f,2f),world.pose[i(a,"Bip001 $other Forearm")].scale,0f)
                assertEquals(.05f,foot(world,a),1e-5f)
            }
        }
    }

    @Test fun donorOnlyIntermediateCompensationDoesNotRewriteAsLegOffsets() {
        val a=model("recipient");val b=model("donor",underHip=true)
        val keys=buildList {
            add(scale(b,"Leg_Unit_Helper",.01f))
            for(side in listOf("L","R")){
                val n=i(b,"Bip001 $side Thigh")
                add(Key(n,3,FloatArray(3){100f}))
                add(Key(n,1,FloatArray(3){axis->b.nodes[n].position[axis]*100f}))
            }
        }
        val clip=take(b,keys=keys)
        assertEquals(.05f,foot(pose(b,b,clip),b),1e-5f)
        val cross=pose(a,b,clip)
        assertEquals(.05f,foot(cross,a),1e-5f)
        val thigh=i(a,"Bip001 L Thigh")
        assertArrayEquals(a.nodes[thigh].position,cross.pose[thigh].position,0f)
    }

    @Test fun verifiedCarrierStandingReferenceBelongsToEachActualDonorBone() {
        val a0=model("recipient");val rig=model("donor",carrier=true)
        val aStand=RigClip("Cafe_Idle",{2f}){self->
            val hip=i(self,"Bip001")
            take(self,"Cafe_Idle",listOf(Key(hip,1,self.nodes[hip].position)))
        }
        val a=NativeActor(a0.key,a0.nodes,a0.meshes,mapOf(aStand.name to aStand),a0.origin)
        val keys=buildList {
            val c=i(rig,"character_root")
            add(Key(c,1,FloatArray(3)))
            add(scale(rig,"Unmatched_Rig_Units",100f))
            add(scale(rig,"character_root",.01f))
            add(scale(rig,"Bip001",100f))
            for(side in listOf("L","R")){
                val n=i(rig,"Bip001 $side Thigh")
                add(Key(n,1,FloatArray(3){axis->rig.nodes[n].position[axis]*.01f}))
                add(Key(n,3,FloatArray(3){.01f}))
            }
        }
        val standing=RigClip("Cafe_Idle",{2f}){self->take(self,"Cafe_Idle",keys)}
        val b=NativeActor(rig.key,rig.nodes,rig.meshes,mapOf(standing.name to standing),rig.origin)
        val clip=take(b,keys=keys)
        val playback=RigPlayback(a,b,clip)
        assertNotNull("use actual carrier standing authority, not unknown-helper route",playback.ordinaryVehicleCafeRoot)
        assertEquals(.05f,foot(pose(b,b,clip),b),1e-5f)
        val cross=RigWorld(a.nodes,playback.pose(.27f))
        assertEquals(.05f,foot(cross,a),1e-5f)
        assertEquals(1f,cross.scales[i(a,"Bip001 L Foot")].y,1e-5f)
        assertEquals(1f,cross.scales[i(a,"Bip001 L Thigh")].y,1e-5f)
        assertEquals(1f,cross.scales[i(a,"bone_root")].y,1e-5f)
    }

    @Test fun genuineUniformBodyPulseAndJumpStillTransferAndDoNotRerouteFaceOrWeapon() {
        val a=model("recipient");val b=model("donor")
        val motion=take(b,keys=listOf(scale(b,"Bip001",1.25f),
            Key(i(b,"Bip001"),1,floatArrayOf(0f,.76f,0f)),scale(b,"Eye L",1.1f),scale(b,"Bip001 Weapon",.8f)))
        val self=pose(b,b,motion);val cross=pose(a,b,motion)
        assertEquals(.3725f,foot(self,b),1e-5f)
        assertEquals(.76f,height(cross,a),1e-5f)
        assertEquals(foot(self,b),foot(cross,a),1e-5f)
        assertEquals(1.1f,cross.pose[i(a,"Eye L")].scale[0],1e-5f)
        assertEquals(.8f,cross.pose[i(a,"Bip001 Weapon")].scale[0],1e-5f)
    }

    @Test fun ordinaryLabelFaceOptionsAndLockDoNotChangeBodyUnits() {
        for(n in listOf(100f,390f)){
            val a=model("recipient")
            val b=model("donor",bridge=true)
            val keys=listOf(scale(b,"Independent_Units",1f/n),scale(b,"Bip001",n))
            val clip=take(b,"Normal_Attack",keys)
            val cafe=take(b,"Cafe_Reaction",keys)
            for(e in listOf(RigEdits(),RigEdits(lockedRoot=true),RigEdits(expressions=false),
                RigEdits(mix=mapOf(BoneGroup.FACE to BoneSource.REST)),RigEdits(mirror=true),
                RigEdits(overrides=mapOf("Eye L" to JointEdit(muted=true))))){
                for(m in listOf(clip,cafe,ClipChain(listOf(cafe,clip),enabled=true))){
                    val play=RigPlayback(a,b,m,e)
                    for(t in listOf(.27f,2.27f,.27f)){
                        val w=RigWorld(a.nodes,play.pose(t))
                        assertEquals(.31f,height(w,a)-foot(w,a),1e-5f)
                        assertEquals(.05f,foot(w,a,"R"),1e-5f)
                    }
                }
            }
        }
    }

    @Test fun restLegsDoNotDisableHipCompensationAndExternalEquipmentIsIndependent() {
        val a=model("recipient");val b=model("donor",bridge=true)
        val keys=listOf(scale(b,"Independent_Units",.01f),scale(b,"Bip001",100f))
        val manual=pose(a,b,take(b,keys=keys),RigEdits(mix=mapOf(BoneGroup.LEGS to BoneSource.REST)))
        val ordinaryOther=pose(a,b,take(b,"Normal_Attack",keys))
        assertEquals(1f,manual.pose[i(a,"Bip001")].scale[0],1e-5f)
        assertEquals(1f,manual.pose[i(a,"Bip001 L Thigh")].scale[0],1e-5f)
        assertEquals(1f,ordinaryOther.pose[i(a,"Bip001")].scale[0],1e-5f)
        val c0=model("borrowed_weapon")
        val m=RigMesh(i(c0,"Bip001 Weapon"),FloatArray(0),FloatArray(0),FloatArray(0),IntArray(0),IntArray(0),emptyList(),emptyList(),group="SM01_Weapon")
        val c=NativeActor(c0.key,c0.nodes,listOf(m),c0.clips,c0.origin)
        val main=RigPlayback(a,b,take(b,keys=keys))
        val explicit=checkNotNull(mountedEquipment(StageMember(main,Placement()),"weapon",Equipment("C",donor=c)))
        assertEquals(setOf(0),explicit.only)
        assertEquals(100f,explicit.playback.pose(.27f)[i(c,"Bip001")].scale[0],1e-5f)
    }

    @Test fun donorReciprocalOffsetsDoNotShortenRecipientsLegs() {
        val a=model("recipient");val b=model("donor",idleUnits=true)
        val clip=b.clips.getValue("Normal_Idle").open(b) as UnityAnimation
        val self=pose(b,b,clip)
        val cross=pose(a,b,clip)
        for(side in listOf("L","R")){
            assertEquals(.31f,height(self,b)-foot(self,b,side),1e-5f)
            assertEquals(.31f,height(cross,a)-foot(cross,a,side),1e-5f)
            assertEquals(1f,cross.scales[i(a,"Bip001 $side Foot")].x,1e-5f)
        }
    }

    @Test fun movingForearmUnitsKeepRecipientsOwnWristLengthAcrossSwitchAndSeek() {
        val base=arms(model("recipient"),false)
        val nodes=base.nodes.map {n->
            if(n.name.endsWith(" Hand"))n.copy(position=FloatArray(3){n.position[it]*1.7f}) else n
        }
        val a=NativeActor(base.key,nodes,base.meshes,base.clips,"JAPAN/98")
        val b=arms(model("donor"),false).apply {origin=a.origin}
        fun frame(unit:Float)=listOf(
            scale(b,"Bip001 L Forearm",unit),
            Key(i(b,"Bip001 L Hand"),1,floatArrayOf(-.10f/unit,0f,0f)))
        for(units in listOf(.01f,100f)){
            val clip=take(b,"Move_Ing",frame(units),frame(1f))
            val self=RigPlayback(b,b,clip)
            for(mirror in listOf(false,true)){
                val cross=RigPlayback(a,b,clip,RigEdits(mirror=mirror))
                val side=if(mirror)"R" else "L"
                for(time in listOf(0f,.98f,.999f,1f,1.01f,1.75f,.33f)){
                    fun wrist(p:RigPlayback,s:String):Float{
                        val w=RigWorld(p.actor.nodes,p.pose(time))
                        val hand=i(p.actor,"Bip001 $s Hand")
                        val arm=i(p.actor,"Bip001 $s Forearm")
                        return (w.positions[hand]-w.positions[arm]).length()
                    }
                    assertEquals(.10f,wrist(self,"L"),1e-5f)
                    assertEquals(.17f,wrist(cross,side),1e-5f)
                    assertEquals(.17f,wrist(cross,if(mirror)"L" else "R"),1e-5f)
                }
            }
        }
    }

    @Test fun localConversionUnderAnimatedParentPreservesPulseAndInverseChildScale() {
        val a=arms(model("recipient"),false);val b=arms(model("donor"),false)
        for(unit in listOf(.01f,100f)){
            val clip=take(b,"Move_Ing",listOf(scale(b,"Bip001",1.25f),
                scale(b,"Bip001 L Forearm",unit),scale(b,"Bip001 L Hand",1f/unit),
                Key(i(b,"Bip001 L Hand"),1,floatArrayOf(-.10f/unit,0f,0f))))
            for(rig in listOf(a,b)){
                val w=pose(rig,b,clip)
                val hand=i(rig,"Bip001 L Hand")
                assertEquals(.125f,(w.positions[hand]-w.positions[i(rig,"Bip001 L Forearm")]).length(),1e-5f)
                assertEquals(1.25f,w.scales[hand].x,1e-5f)
                assertEquals(.3875f,height(w,rig)-foot(w,rig),1e-5f)
            }
        }
    }

    @Test fun inheritedUnitsReachTheWristAcrossAZeroLengthElbow() {
        val a=arms(model("recipient"),false);val b=arms(model("donor"),false)
        val hip=i(b,"Bip001")
        for(unit in listOf(.01f,100f)){
            val clip=take(b,"Move_Ing",buildList {
                add(scale(b,"Bip001",unit))
                for((k,node) in b.nodes.withIndex())if(node.name.startsWith("Bip001 ") && node.parent>=hip){
                    add(Key(k,1,FloatArray(3){node.position[it]/unit}))
                }
            })
            for(rig in listOf(a,b)){
                val w=pose(rig,b,clip)
                assertEquals(.31f,height(w,rig)-foot(w,rig),1e-5f)
                val reach=w.positions[i(rig,"Bip001 L Hand")]-w.positions[i(rig,"Bip001 L Forearm")]
                assertEquals(.1f,reach.length(),1e-5f)
            }
        }
    }

    @Test fun unmatchedDivergingOrPureScaleIsNotUnitConversion() {
        val a=arms(model("recipient"),false);val b=arms(model("donor"),false)
        for(x in listOf(0f,.01f,.75f,1.00005f,1.25f,100f)){
            val bare=take(b,"Move_Ing",listOf(scale(b,"Bip001 L Forearm",x)))
            assertEquals(x,pose(a,b,bare).scales[i(a,"Bip001 L Forearm")].x,1e-5f)
        }
        val wrongDirection=take(b,"Move_Ing",listOf(scale(b,"Bip001 L Forearm",.01f),
            Key(i(b,"Bip001 L Hand"),1,floatArrayOf(0f,10f,0f))))
        assertEquals(.01f,pose(a,b,wrongDirection).scales[i(a,"Bip001 L Forearm")].x,1e-5f)
        // One child alone is insufficient evidence at a branch.
        val mixed=take(b,"Move_Ing",listOf(scale(b,"Bip001",.01f),
            Key(i(b,"Bip001 L Thigh"),1,floatArrayOf(-6f,-7f,0f))))
        assertEquals(.01f,pose(a,b,mixed).scales[i(a,"Bip001")].x,1e-5f)
    }
}
