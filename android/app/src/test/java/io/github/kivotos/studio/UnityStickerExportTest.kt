package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

/** No renderer, files, network or Android framework. Unity must still validate live geometry. */
class UnityStickerExportTest {
    @Test fun authoredSceneAndCameraClearKeepTheirOldWireValuesAndAlpha() {
        for(kind in OutputKind.entries)for(verified in listOf(false,true)){
            val matte="1Ab3E9"
            for(index in 0..2){
                val mode=requireNotNull(UnityExportBackground.resolve(kind,index,false,verified))
                val clear=index==1 && kind!=OutputKind.MP4
                assertEquals(when {index==0->"stage";clear->"clear";else->matte},mode.wire(" $matte "))
                assertEquals(clear,mode.alpha)
            }
        }
        assertNull(UnityExportBackground.resolve(OutputKind.PNG,3,false,true))
        for(invalid in listOf("sticker","stage","clear","#000000","FFZZ00","1,2,3","12345678"))
            assertNull(UnityExportBackground.SOLID.wire(invalid))
    }

    @Test fun stickerNeverDowngradesToCameraClearOrVideo() {
        for(kind in OutputKind.entries)for(index in 0..2){
            assertNull(UnityExportBackground.resolve(kind,index,true,false))
            val mode=UnityExportBackground.resolve(kind,index,true,true)
            if(kind!=OutputKind.PNG)assertNull(mode)
            else {
                assertEquals("sticker",mode?.wire("not RGB"))
                assertTrue(requireNotNull(mode).alpha)
            }
        }
    }

    @Test fun noCandidateNoConfirmationOrLateConfirmationDoesNotAdvertise() {
        val playback=UnityPlaybackGate()
        for(candidate in listOf(false,true)){
            val gate=UnityStickerGate(playback,candidate)
            val value=gate.token
            assertEquals(candidate,value>0)
            gate.confirm(0)
            gate.confirm(-1)
            gate.confirm(value+1)
            gate.ready(3f)
            gate.confirm(value)
            gate.ready(3f)
            assertFalse(gate.available(playback))
            assertEquals(0,gate.token)
        }
    }

    @Test fun finiteReadyAndTheSameLiveSessionAreRequired() {
        val playback=UnityPlaybackGate()
        for(duration in floatArrayOf(Float.NaN,Float.NEGATIVE_INFINITY,Float.POSITIVE_INFINITY,0f,-1f,3000f)){
            val gate=UnityStickerGate(playback,true)
            gate.confirm(gate.token)
            gate.ready(duration)
            assertFalse(gate.available(playback))
        }
        val gate=UnityStickerGate(playback,true)
        val ticket=gate.token
        gate.confirm(ticket)
        assertFalse(gate.available(playback))
        gate.ready(12f)
        assertTrue(gate.available(playback))
        assertFalse(gate.available(null))
        val next=UnityPlaybackGate()
        assertFalse(gate.available(next))
        val latest=UnityStickerGate(next,true)
        latest.confirm(ticket);latest.ready(12f)
        assertFalse(latest.available(next))
        gate.revoke()
        gate.confirm(ticket);gate.ready(12f)
        assertEquals(0,gate.token)
        assertFalse(gate.available(playback))
        assertTrue(playback.accepts(playback)) // optional sticker failure does not retire ordinary playback
    }

    @Test fun failedPlaybackCannotPublishAQueuedStickerOrResurrectIt() {
        val playback=UnityPlaybackGate()
        val gate=UnityStickerGate(playback,true)
        val capture=UnityCaptureGate()
        val ticket=gate.token
        gate.confirm(ticket);gate.ready(1f)
        capture.foreground(false)
        val events=mutableListOf<Boolean>()
        capture.publish {events+=gate.available(playback)}
        playback.reject("late pose")
        gate.confirm(ticket);gate.ready(1f)
        capture.foreground(true);capture.flush()
        assertEquals(listOf(false),events)
        assertEquals(0,gate.token)
    }

    private fun native(ring:Boolean=true,duplicate:Boolean=false):NativeActor {
        val nodes=mutableListOf<RigNode>()
        fun node(name:String,parent:Int=0) {
            val path=if(parent<0)name else nodes[parent].path+"/"+name
            nodes+=RigNode(name,parent,path,FloatArray(3),floatArrayOf(0f,0f,0f,1f),FloatArray(3){1f},true)
        }
        node("root",-1);node("Bip001_Head");node("Bip001_Spine");node("Bip001_L_Thigh")
        node("Bip001_R_Thigh");node("Bip001_L_UpperArm");node("body");node("HaloRoot",1)
        if(ring)node("halo",7)
        val part=RigPart(IntArray(6){it},null,FloatArray(4),0f,material="skin")
        val body=RigMesh(6,FloatArray(18),FloatArray(12),FloatArray(24){if(it%4==0)1f else 0f},
            IntArray(24){it/4%5},intArrayOf(1,2,3,4,5),emptyList(),listOf(part),sourceSkin="test" to 1L)
        val meshes=mutableListOf(body)
        if(duplicate)meshes+=body
        if(ring)meshes+=body.copy(node=8,sourceSkin=null,bones=IntArray(0),parts=listOf(part.copy(material="actor_halo",
            nativeRenderer=23,jpMaterial="halo",shaderId=1L)))
        return NativeActor("actor",nodes,meshes,emptyMap(),"CHINA/73").also {
            it.linkedHaloSocket=LinkedHaloSocket(7,if(ring)null else 1)
        }
    }

    @Test fun splitBodyAndHeadKeepBothSkinsAndNestedHaloMaterials() {
        val base=native()
        val head=base.nodes[6].copy(name="actor_hair",path="root/actor_hair")
        val ring=base.nodes[8].copy(parent=8,path=base.nodes[8].path+"/halo")
        val skin=base.meshes[0]
        val torso=skin.copy(indices=IntArray(24){1+it/4%4})
        val hair=skin.copy(node=9,indices=IntArray(24))
        val face=head.copy(name="actor_Face_Outline",path="root/actor_Face_Outline")
        val faceSkin=hair.copy(node=11,parts=listOf(skin.parts.single().copy(material="actor_face")))
        val halo=base.meshes[1].copy(node=10,parts=List(2){base.meshes[1].parts.single()})
        val actor=NativeActor(base.key,base.nodes+head+ring+face,listOf(torso,hair,faceSkin,halo),emptyMap(),base.origin)
        actor.linkedHaloSocket=base.linkedHaloSocket
        val proof=requireNotNull(UnityLiveRecast.originalSticker(actor,actor.key,actor.origin,"cut"))
        assertArrayEquals(arrayOf("body","actor_hair","actor_Face_Outline"),proof.body)
        assertArrayEquals(arrayOf("Bip001_Head/HaloRoot/halo/halo"),proof.halo.rendererPaths())
    }

    @Test fun headMountedSlotsShareTheRoleAndPropsCannotSupplyItsRoot() {
        val model=native()
        val head=model.nodes[1]
        val slot=model.nodes[7].copy(name="Halo_Position",path=head.path+"/Halo_Position")
        val other=slot.copy(name="Halo_Position_2",path=head.path+"/Halo_Position_2")
        val a=model.nodes[8].copy(path=slot.path+"/halo")
        val b=a.copy(parent=9,path=other.path+"/halo")
        val bone=head.copy(name="bone_root",path="root/bone_root")
        val prop=head.copy(name="Ex_Root",path="root/Ex_Root")
        val dummy=bone.copy(parent=12,path=prop.path+"/bone_root")
        val actor=NativeActor(model.key,model.nodes.take(7)+listOf(slot,a,other,b,bone,prop,dummy),
            model.meshes+model.meshes[1].copy(node=10),emptyMap(),model.origin)
        assertArrayEquals(arrayOf("Bip001_Head/Halo_Position/halo","Bip001_Head/Halo_Position_2/halo"),
            actor.personalHaloProof(live=true).rendererPaths())
        val duplicate=NativeActor(model.key,actor.nodes,actor.meshes+actor.meshes.last(),emptyMap(),model.origin)
        assertEquals(HaloState.Unproven,duplicate.personalHaloProof(live=true).state)
        val live=UnityLivePose(actor,2f)
        val target=NativeActor("other",model.nodes+bone,emptyList(),emptyMap(),model.origin)
        assertEquals(11,RigPlayback(target,actor,live).pairs.last())
    }

    private fun directHaloModel(homogeneous:Boolean=false):NativeActor {
        val base=native()
        val head=base.nodes[1]
        val slotA=base.nodes[7].copy(name="Halo_Position",path=head.path+"/Halo_Position")
        val slotB=slotA.copy(name="Halo_Position_2",path=head.path+"/Halo_Position_2")
        val a=base.nodes[8].copy(path=slotA.path+"/halo")
        val b=a.copy(parent=9,path=slotB.path+"/halo")
        val ring=base.meshes[1]
        val outer=if(homogeneous)ring.copy(node=10) else ring.copy(
            node=10,positions=FloatArray(12),uv=FloatArray(8),weights=FloatArray(16),indices=IntArray(16),
            parts=listOf(ring.parts.single().copy(indices=intArrayOf(0,1,2,0,2,3),
                material="outer_halo",jpMaterial="fixture:2")))
        return NativeActor(base.key,base.nodes.take(7)+listOf(slotA,a,slotB,b),
            base.meshes+outer,emptyMap(),base.origin)
    }

    @Test fun unlikeHeadLeavesCarryIndependentIdentityAcrossTheV2Wire() {
        val model=directHaloModel()
        val original=requireNotNull(UnityLiveRecast.originalSticker(model,model.key,model.origin,"cut"))
        val halo=original.halo
        assertEquals(HaloState.VerifiedPresent,halo.state)
        assertTrue(halo.direct)
        assertEquals(listOf(
            PersonalHaloLeaf("Bip001_Head/Halo_Position/halo","actor_halo",6),
            PersonalHaloLeaf("Bip001_Head/Halo_Position_2/halo","outer_halo",4),
        ),halo.leaves)
        val json=com.google.gson.Gson().toJson(original.wire(v2=true))
        val packet=com.google.gson.JsonParser.parseString(json).asJsonObject
        assertFalse(packet.has("ring")) // V2 only gets paths from the per-leaf descriptors.
        val evidence=packet.getAsJsonObject("halo")
        assertFalse(evidence.has("material"))
        assertEquals(2,evidence["version"].asInt)
        assertEquals(2,evidence.getAsJsonArray("leaves").size())
        // The Editor fixture consumes these production wire fields, not a hand-rewritten JSON schema.
        println("KIVOTOS_U04_KOTLIN_WIRE "+json)
    }

    @Test fun mixedLeavesCannotUseTheLegacyPairedRecastOrStickerProof() {
        val heterogeneous=directHaloModel().personalHaloProof(live=true)
        val single=native().personalHaloProof(live=true)
        assertFalse(heterogeneous.legacyCompatible)
        for((source,receiver) in listOf(heterogeneous to single,single to heterogeneous)) {
            val failure=assertThrows(IllegalStateException::class.java){requireLegacyPersonalHalos(source,receiver)}
            assertTrue(failure.message.orEmpty().contains("Unity"))
        }
        val original=directHaloModel().let{requireNotNull(UnityLiveRecast.originalSticker(it,it.key,it.origin,"cut"))}
        assertThrows(IllegalStateException::class.java){original.wire(v2=false)}
        val equal=directHaloModel(homogeneous=true).personalHaloProof(live=true)
        requireLegacyPersonalHalos(equal,single)
        assertEquals("actor_halo",equal.wire(v2=false)["material"])
        assertEquals(6,equal.wire(v2=false)["vertices"])
        assertFalse(equal.wire(v2=false).containsKey("leaves"))
        assertEquals(2,equal.rendererPaths().size)
        val empty=native(ring=false).personalHaloProof(live=true)
        assertEquals(0,empty.wire(v2=false)["vertices"])
        assertTrue(empty.legacyCompatible)
    }

    @Test fun directProofRequiresUniqueRigidChainAndNonSyntheticMeshData() {
        val model=directHaloModel()
        val leaf=model.meshes.last()
        fun reject(meshes:List<RigMesh>,nodes:List<RigNode> = model.nodes){
            val actual=NativeActor(model.key,nodes,meshes,emptyMap(),model.origin)
            assertEquals(HaloState.Unproven,actual.personalHaloProof(live=true).state)
        }
        reject(model.meshes+leaf) // two renderers on the same exact leaf
        reject(model.meshes+leaf.copy(parts=listOf(leaf.parts.single().copy(material="skin"))))
        reject(model.meshes.dropLast(1)+leaf.copy(positions=FloatArray(0)))
        reject(model.meshes.dropLast(1)+leaf.copy(bones=intArrayOf(1),sourceSkin="bad" to 1L))
        reject(model.meshes.dropLast(1)+leaf.copy(parts=listOf(leaf.parts.single().copy(jpMaterial=""))))
        reject(model.meshes.dropLast(1)+leaf.copy(parts=listOf(leaf.parts.single().copy(indices=intArrayOf(0,2,4)))))
        reject(model.meshes, model.nodes+model.nodes.last()) // repeated exact leaf path
        reject(model.meshes, model.nodes+model.nodes[9]) // ambiguous parent path
        reject(model.meshes, model.nodes.dropLast(1)+model.nodes.last().copy(parent=0))
        reject(model.meshes, model.nodes.dropLast(1)+model.nodes.last().copy(parent=0,path="root/unrelated/halo"))
    }

    @Test fun originalFollowDoesNotDependOnStickerOrBodyQualification() {
        val model=native()
        val actor=NativeActor(model.key,model.nodes,emptyList(),emptyMap(),model.origin)
        actor.linkedHaloSocket=model.linkedHaloSocket
        assertNull(UnityLiveRecast.originalSticker(actor,actor.key,actor.origin,"cut"))
        val follow=requireNotNull(actor.haloOffset())
        assertEquals("Bip001_Head",follow.head)
        assertEquals(3,follow.position.size)
        assertEquals(4,follow.rotation.size)
        actor.linkedHaloSocket=null
        assertEquals("",actor.withNestedHalo(""))
    }

    @Test fun originalActorRequiresAnExactPhysicalBodySameOriginAndVerifiedHalo() {
        fun proof(actor:NativeActor)=UnityLiveRecast.originalSticker(actor,"actor","CHINA/73","cut")
        val present=requireNotNull(proof(native()))
        assertArrayEquals(arrayOf("body"),present.body)
        assertEquals(HaloState.VerifiedPresent,present.halo.state)
        assertArrayEquals(arrayOf("Bip001_Head/HaloRoot/halo"),present.halo.rendererPaths())
        val absent=requireNotNull(proof(native(ring=false)))
        assertEquals(HaloState.VerifiedAbsent,absent.halo.state)
        assertTrue(absent.halo.rendererPaths().isEmpty())
        assertNull(proof(native(duplicate=true)))
        assertNull(proof(native().also {it.linkedHaloSocket=null}))
        assertNull(proof(native().also {it.origin="CHINA/74"}))
        assertNull(UnityLiveRecast.originalSticker(native(),"other","CHINA/73","cut"))
        assertNull(proof(native().also {it.meshes.first().weights[0]=Float.NaN}))
    }

    @Test fun nestedSessionRejectsTheWrongActorOrCutEvenWithMatchingToken() {
        val evidence=requireNotNull(UnityLiveRecast.originalSticker(native(),"actor","CHINA/73","cut"))
        fun session(key:String,cut:String)=UnityBundleBridge.Session(key,cut,emptyMap(),{byteArrayOf()},{},
            originalSticker=evidence)
        assertEquals(0,session("other","cut").sticker.token)
        assertEquals(0,session("actor","other").sticker.token)
        val original=session("actor","cut")
        assertTrue(original.sticker.token>0)
        assertFalse(original.sticker.available(original.playbackGate))
    }
}
