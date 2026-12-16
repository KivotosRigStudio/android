package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class OrdinaryBranchPairingTest {
    private val unitScale = floatArrayOf(1f, 1f, 1f)
    private val noExtras = RigEdits(gripIK = false, antiClip = false)

    private fun cast(key: String, prop: Boolean): NativeActor {
        val nodes = mutableListOf<RigNode>()
        fun add(leaf: String, parent: Int, x: Float = 0f) {
            val path = if (parent < 0) leaf else nodes[parent].path + "/" + leaf
            nodes += RigNode(leaf, parent, path, floatArrayOf(x, 0f, 0f), identityRotation,
                unitScale, visible = true)
        }
        add(key, -1)
        add("Bip001", 0)
        add("BodyRig", 1)
        add("Bip001 L Forearm", 2)
        add("Bip001 L Hand", 3, .2f)
        if (prop) {
            add("PropRig", 1)
            add("Bip001 L Forearm", 5)
            add("Bip001 L Hand", 6, .2f)
        }
        return NativeActor(key, nodes, emptyList(), emptyMap(), "CHINA/fixture")
    }

    private fun byCrc(relative: String) = CRC32().apply { update(relative.toByteArray(Charsets.UTF_8)) }.value.toInt()

    private fun clip(driver: NativeActor, label: String, relative: String, sign: Float,
                     explicitPath: Boolean=false, classId: Int=74): UnityAnimation {
        val header = ByteBuffer.allocate(96).apply {
            position(8); putInt(22); position(24); putLong(capacity().toLong())
            position(48); order(ByteOrder.LITTLE_ENDIAN)
            put(0); putInt(13); put(1); repeat(4) { putInt(0) }
            rewind(); order(ByteOrder.BIG_ENDIAN)
        }
        val asset = UnityAsset("cab-ordinary-dual-branch-fixture", header)
        val rows = listOf(mapOf("typeID" to 4, "path" to byCrc(relative), "attribute" to 2, "customType" to 0))
        val q = .70710677f
        val dense = mapOf("m_SampleArray" to floatArrayOf(0f,0f,0f,1f, 0f,0f,sign*q,q, 0f,0f,sign*q,q),
            "m_CurveCount" to 4, "m_SampleRate" to 1f, "m_BeginTime" to 0f)
        val channels = mapOf("m_StreamedClip" to mapOf("curveCount" to 0, "data" to IntArray(0)),
            "m_DenseClip" to dense, "m_ConstantClip" to mapOf("data" to FloatArray(0)))
        val obj = UnityObject(asset, 74, classId, ByteBuffer.allocate(4)) {
            mapOf("m_Name" to label, "m_ClipBindingConstant" to mapOf("genericBindings" to rows),
                "m_MuscleClip" to mapOf("m_StartTime" to 0f, "m_StopTime" to 2f, "m_Clip" to mapOf("data" to channels)))
        }
        return UnityAnimation(driver,obj,if(explicitPath)driver.pathMap(0) else null)
    }

    private data class Fixture(val a: NativeActor, val b: NativeActor, val body: UnityAnimation, val prop: UnityAnimation)
    private fun inputs(): Fixture {
        val a = cast("Receive", prop = false)
        val b = cast("Donor", prop = true)
        val body = "Bip001/BodyRig/Bip001 L Forearm"
        val prop = "Bip001/PropRig/Bip001 L Forearm"
        assertEquals(-1942689009,byCrc(body))
        assertEquals(-1970022472,byCrc(prop))
        return Fixture(a,b,clip(b,"Normal_Strike",body,+1f),clip(b,"Normal_Turn",prop,-1f))
    }

    @Test fun twoClass74ClipsResolveToTwoDifferentRawBranchesAndOriginalPlaysBothCorrectly() {
        val f = inputs()
        assertEquals(setOf(3), f.body.animatedNodes)
        assertEquals(setOf(6), f.prop.animatedNodes)
        val selfBody = RigPlayback(f.b,f.b,f.body,noExtras).pose(1f)
        val selfProp = RigPlayback(f.b,f.b,f.prop,noExtras).pose(1f)
        assertEquals(.70710677f,selfBody[3].rotation[2],1e-6f)
        assertEquals(0f,selfBody[6].rotation[2],1e-6f)
        assertEquals(0f,selfProp[3].rotation[2],1e-6f)
        assertEquals(-.70710677f,selfProp[6].rotation[2],1e-6f)
    }

    @Test fun unmarkedClipStillShowsTheSameWitnessAsTheExactOldR7() {
        val f = inputs()
        val castBody = RigPlayback(f.a,f.b,f.body,noExtras)
        val castProp = RigPlayback(f.a,f.b,f.prop,noExtras)
        assertEquals(6,castBody.pairs[3])
        assertEquals(6,castProp.pairs[3])
        assertEquals(0f,castBody.pose(.25f)[3].rotation[2],1e-6f)
        assertEquals(0f,castBody.pose(1f)[3].rotation[2],1e-6f)
        assertEquals(-.70710677f,castProp.pose(1f)[3].rotation[2],1e-6f)
    }

    @Test fun sameParentChainKeepsBothClipsOnTheBodyWithoutLookingForTheMovingNode() {
        val f=inputs()
        f.body.markOrdinaryActorTake()
        f.prop.markOrdinaryActorTake()
        val body=RigPlayback(f.a,f.b,f.body,noExtras)
        val prop=RigPlayback(f.a,f.b,f.prop,noExtras)
        assertEquals(setOf(3),f.body.animatedNodes)
        assertEquals(setOf(6),f.prop.animatedNodes)
        assertEquals(3,body.pairs[3])
        assertEquals(3,prop.pairs[3])
        assertEquals(4,body.pairs[4])
        assertTrue(body.pose(.25f)[3].rotation[2]>.1f)
        assertEquals(.70710677f,body.pose(1f)[3].rotation[2],1e-6f)
        assertEquals(0f,prop.pose(.25f)[3].rotation[2],1e-6f)
        assertEquals(0f,prop.pose(1f)[3].rotation[2],1e-6f)
    }

    private fun rename(rig:NativeActor,key:String=rig.key,rename:(Int,String)->String):NativeActor {
        val nodes=mutableListOf<RigNode>()
        rig.nodes.forEachIndexed {i,old->
            val name=rename(i,old.name)
            val path=if(old.parent<0)name else nodes[old.parent].path+"/"+name
            nodes+=old.copy(name=name,path=path)
        }
        return NativeActor(key,nodes,emptyList(),emptyMap(),rig.origin)
    }

    @Test fun mirroredAncestorAndLeafMustAgreeButDoNotOverrideAManuallyNamedDonor() {
        val a=rename(cast("Receive",false)){i,name->if(i==2)"BodyRig L" else name}
        val b=rename(cast("Donor",true)){i,name->when(i){
            2->"BodyRig R"
            3,4->name.replace(" L "," R ")
            6->"BIP001_R_FOREARM" // same canonical name, different exact spelling
            7->"BIP001_R_HAND"
            else->name
        }}
        val body=clip(b,"Normal_Strike",b.nodes[3].path.substringAfter('/'),1f)
        body.markOrdinaryActorTake()
        val mirrored=noExtras.copy(mirror=true)
        assertEquals(3,RigPlayback(a,b,body,mirrored).pairs[3])
        val manual=mirrored.copy(overrides=mapOf(a.nodes[3].name to JointEdit(source=b.nodes[6].name,angles=listOf(4f,5f,6f))))
        assertEquals(6,RigPlayback(a,b,body,manual).pairs[3])
    }

    @Test fun duplicateTargetsCanBeMutedOrOverriddenIndividuallyAndEitherSourceCanBeSelected() {
        val f=inputs()
        val a=cast("Receive",prop=true)
        f.body.markOrdinaryActorTake()
        f.prop.markOrdinaryActorTake()
        val base=RigPlayback(a,f.b,f.body,noExtras)
        assertEquals(listOf(3,6),listOf(base.pairs[3],base.pairs[6]))
        val to=base.targetKeys
        val from=base.sourceKeys
        assertNotEquals(to.labels[3],to.labels[6])
        assertNotEquals(from.keys[3],from.keys[6])
        val manual=noExtras.copy(overrides=mapOf(to.keys[3] to JointEdit(source=from.keys[6])))
        val chosen=RigPlayback(a,f.b,f.prop,manual)
        assertEquals(6,chosen.pairs[3])
        assertEquals(-.70710677f,chosen.pose(1f)[3].rotation[2],1e-6f)
        assertNull(chosen.jointEdit(6))
        val muted=RigPlayback(a,f.b,f.body,noExtras.copy(overrides=mapOf(to.keys[6] to JointEdit(muted=true))))
        assertEquals(.70710677f,muted.pose(1f)[3].rotation[2],1e-6f)
        val alt=RigPlayback(a,f.b,f.body,noExtras.copy(overrides=mapOf(to.keys[6] to JointEdit(source=from.keys[3]))))
        assertEquals(3,alt.pairs[6])
        assertEquals(.70710677f,alt.pose(1f)[6].rotation[2],1e-6f)
        val next=cast("New",false)
        val changed=RigPlayback(a,next,clip(next,"Normal","Bip001/BodyRig/Bip001 L Forearm",1f),manual)
        assertNull(changed.jointEdit(3)?.source)
        assertEquals(3,changed.pairs[3])
    }

    @Test fun identicalPathsCanStillBeDistinguished() {
        val b=rename(cast("Donor",true)){i,name->if(i==5)"BodyRig" else name}
        val keys=JointKeys(b.nodes)
        assertEquals(b.nodes[3].path,b.nodes[6].path)
        assertNotEquals(keys.keys[3],keys.keys[6])
        assertNotEquals(keys.labels[3],keys.labels[6])
        assertEquals(3,keys.index(keys.keys[3]))
        assertEquals(6,keys.index(keys.keys[6]))
    }

    @Test fun unmatchedOrAmbiguousParentChainRetainsPriorSelection() {
        val f=inputs()
        f.body.markOrdinaryActorTake()
        val unrelated=rename(f.a){i,name->if(i==2)"OtherRig" else name}
        assertEquals(6,RigPlayback(unrelated,f.b,f.body,noExtras).pairs[3])
        val ambiguous=rename(f.b){i,name->if(i==5)"BodyRig" else name}
        val body=clip(ambiguous,"Normal_Strike","Bip001/BodyRig/Bip001 L Forearm",1f)
        body.markOrdinaryActorTake()
        assertEquals(6,RigPlayback(f.a,ambiguous,body,noExtras).pairs[3])
    }

    @Test fun uniqueNamesKeepLegacyMatchingEvenWithDifferentParents() {
        val a=rename(cast("Receive",false)){i,name->if(i==2)"OtherRig" else name}
        val b=cast("Donor",false)
        val body=clip(b,"Normal_Strike","Bip001/BodyRig/Bip001 L Forearm",1f)
        body.markOrdinaryActorTake()
        assertTrue(body.hasOrdinaryActorTake(b))
        assertEquals(3,RigPlayback(a,b,body,noExtras).pairs[3])
    }

    @Test fun ordinaryChainFollowsTheSameBodyOnSeekAndReturn() {
        val f=inputs()
        val tail=clip(f.b,"Normal_End","Bip001/BodyRig/Bip001 L Forearm",-1f)
        f.body.markOrdinaryActorTake()
        // A wrapped marked first segment is sufficient when the rest belong to exactly the same rig.
        val ref=RigPlayback(f.a,f.b,f.body,noExtras)
        for(enabled in listOf(false,true)){
            val chain=ClipChain(listOf(f.body,tail),enabled=enabled)
            val mixed=RigPlayback(f.a,f.b,chain,noExtras)
            assertEquals(3,mixed.pairs[3])
            for(t in listOf(0f,.25f,.5f,1f,3f,.25f)){
                val expected=if(t>=2f && enabled)-.70710677f else ref.pose(t)[3].rotation[2]
                assertEquals(expected,mixed.pose(t)[3].rotation[2],1e-6f)
            }
        }
    }

    @Test fun explicitPathsNonClass74ExAndOtherClipWrappersAreNotOptedIn() {
        val f=inputs()
        val path="Bip001/BodyRig/Bip001 L Forearm"
        for(other in listOf(
            clip(f.b,"Normal_Strike",path,1f,explicitPath=true),
            clip(f.b,"Normal_Strike",path,1f,classId=114),
            clip(f.b,"Donor_Exs_1",path,1f)
        )){
            other.markOrdinaryActorTake()
            assertFalse(other.hasOrdinaryActorTake(f.b))
            assertEquals(6,RigPlayback(f.a,f.b,other,noExtras).pairs[3])
        }
        f.body.markOrdinaryActorTake()
        for(wrapper in listOf(ClipChain(listOf(f.body,f.prop),joint=true,enabled=true),
            RecastTrack(listOf(RecastPart(f.body)),f.body.duration))){
            assertEquals(6,RigPlayback(f.a,f.b,wrapper,noExtras).pairs[3])
        }
    }

    @Test fun disabledInvalidTailDoesNotPreventReloadingAValidFirstSegment() {
        val f=inputs()
        val full=rename(f.b){_,name->name}
        val empty=clip(f.b,"Normal_End","Other/NoSuchJoint",-1f)
        val chain=ClipChain(listOf(f.body,empty)).also {it.markOrdinaryTakes()}
        val loaded=RigPlayback(f.a,full,chain,noExtras)
        assertEquals(.70710677f,loaded.pose(1f)[3].rotation[2],1e-6f)
        assertThrows(IllegalArgumentException::class.java){
            (loaded.animation as ClipChain).copy(enabled=true).requireUsableOrdinaryTake()
        }
    }

    @Test fun sameModelStaysOnItsOwnPathAndNewDonorBindsAgainstItsOwnNodes() {
        val f=inputs()
        f.body.markOrdinaryActorTake()
        val same=rename(f.b){_,name->name}
        assertEquals(3,RigPlayback(f.b,f.b,f.body,noExtras).pairs[3])
        assertEquals(6,RigPlayback(same,f.b,f.body,noExtras).pairs[3])
        assertFalse(f.body.hasOrdinaryActorTake(same))
        val replaced=RigPlayback(f.a,same,f.body,noExtras)
        assertEquals(3,replaced.pairs[3])
        assertTrue((replaced.animation as UnityAnimation).hasOrdinaryActorTake(same))
        assertTrue(f.body.hasOrdinaryActorTake(f.b))
        // Extra nodes in a full model must shift the binding and the pair together.
        val nodes=same.nodes.map {it.copy(parent=if(it.parent>0)it.parent+1 else it.parent)}.toMutableList()
        nodes.add(1,nodes[0].copy(parent=0,name="New",path="Donor/New"))
        val full=NativeActor(same.key,nodes,emptyList(),emptyMap(),same.origin)
        val chain=ClipChain(listOf(f.body,f.prop),enabled=true).also {it.markOrdinaryTakes()}
        for(motion in listOf(f.body,chain,chain.copy(enabled=false))){
            val mixed=RigPlayback(f.a,full,motion,noExtras)
            assertEquals(4,mixed.pairs[3])
            val expected=RigPlayback(f.a,f.b,motion,noExtras)
            for(t in listOf(0f,.25f,.5f,1f,3f,.25f))
                assertArrayEquals(expected.pose(t)[3].rotation,mixed.pose(t)[3].rotation,1e-6f)
        }
        assertThrows(IllegalArgumentException::class.java){
            RigPlayback(f.a,rename(same,"Different"){_,name->name},f.body,noExtras)
        }
    }
}
