package io.github.kivotos.studio

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

// Fake authority and fictional role assignment to two sealed synthetic build outputs ONLY.
// Neither these grant labels nor the JVM digest echo are a live JNI / native render test.
private object SourcePair {
    val names=listOf("fulljoin-outer","fulljoin-inner")
    val sizes=listOf(68096L,149728L)
    val hashes=listOf("1988bf8a053a30b8abcc9b2a8d816dcbb511a5b267cff4b8888e78644fb78dbd",
        "7a468ca358bfab7b3d219b93a83ec2dc0833e90b16f0bcfbf58adc5512618ffc")
    val data=names.mapIndexed {i,n->
        val p=Path.of(requireNotNull(System.getenv("STUDIO_SCOPED_CUT_FIXTURES")),n).toAbsolutePath().normalize()
        check(p==p.toRealPath() && Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) && Files.size(p)==sizes[i])
        Files.readAllBytes(p).also {check(digest(it)==hashes[i])}
    }
    fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).scopedHexV2()
}
private class SimulatedCut:ScopedCutAuthorityV2,ScopedCutReaderV2 {
    private val region=GameRegion.CHINA
    private val pair=SourcePair
    val facts=pair.names.mapIndexed {i,n->LocalExBundleFact("fixture/"+n+".bundle",pair.sizes[i])}
    private val catalog=GameCatalog(region,facts.map {GameBundle(region,it.path,it.size)},"fixture-v2")
    private val scan=GameScan(setOf(region),catalog,emptyList())
    private val timeline="assets/fullcutproofassets/outer.playable"
    private val groups=listOf(
        LocalExRoleGroup(LocalExSelectionRole.ORIGINAL_ACTOR,"/stage/stage.prefab",facts[0],facts),
        LocalExRoleGroup(LocalExSelectionRole.TIMELINE,timeline,facts[0],facts),
        LocalExRoleGroup(LocalExSelectionRole.RECIPIENT_ACTOR,"/actor/actor.prefab",facts[1],listOf(facts[1])))
    private val selection=LocalExSelectionDescription(catalog,"stage","actor",
        LocalExTimelineFact(timeline,facts[0],facts[0],6739632702429773200L),groups,facts,
        summarizeLocalExBundleFootprint(facts),LocalExProofGap.entries.toSet())
    override val current=AtomicReference<ScopedCutParentV2?>()
    private val life=NestedResourceScopeV2<GameScan,ScopedCutReaderV2,LocalInstallation,LocalExSelectionDescription>()
    private val remote=Any()
    private val connection=Any()
    private val endpoint=PinnedCutEndpointV2(this,connection,remote,{connection},{remote})
    var allowed=true
    var install=LocalInstallation("1",100,50)
    var physicalChanged=false
    var onClose:(()->Unit)?=null
    val reads=mutableListOf<Int>()
    fun bind(total:Long=400000L):ScopedCutParentV2 {
        val ready=life.publishScan(life.beginTransition(),scan)!!
        val ticket=life.beginChoice(ready)!!
        val born=life.publishSelection(ticket,this,install,selection)!!
        return ScopedCutParentV2(scan,this,install,selection,200000,total,2*1024*1024,born).also {current.set(it)}
    }
    fun invalidate(){life.beginTransition()}
    override fun authorizeSnapshot(owner:ScopedCutParentV2,rows:List<ScopedCutRowV2>):List<ScopedCutAddressV2>? {
        if(!allowed || current.get()!==owner || rows.map {it.roleMask}!=listOf(3,7))return null
        val addresses=listOf("assets/fullcutproofassets/stage.prefab",timeline,"assets/fullcutproofassets/actor.prefab")
        return groups.mapIndexed {i,g->ScopedCutAddressV2(g.role,g.requestedAddress,g.catalogOwner.path,
            g.catalogOwner.path,addresses[i],if(i==1)114 else 1)}
    }
    override fun boundV2()=endpoint.isBound()
    override fun requireWorkerV2()=Unit
    override fun installation(region:GameRegion)=install
    override fun isCurrent()=true
    private fun mark(i:Int)=LocalAssetMark(pair.sizes[i],1,i+1L,100L,0L,100L,if(physicalChanged)2L else 1L)
    override fun marks(region:GameRegion,dirs:List<String>,files:List<String>):Map<String,LocalAssetMark?> {
        require(dirs.isEmpty() && files.size in 1..128)
        return files.associateWith {path->mark(catalog.bundles.indexOfFirst {it.gamePath==path})}
    }
    override fun readScopedV2(ticket:ScopedCutLoadsV2.Read):TransferredBufferV2=ticket.through(this,endpoint){r,file->
        check(r===remote)
        val i=catalog.bundles.indexOfFirst {it===file}
        reads.add(i)
        val input=object:ByteArrayInputStream(pair.data[i]){
            override fun close(){onClose?.invoke()}
        }
        ScopedInputV2(input){mark(i)}
    }
    override fun entries(region:GameRegion,dir:String):List<AdbFile> = error("unexpected listing")
    override fun packing(region:GameRegion,mark:LocalAssetMark):PackingList=error("unexpected packing")
    override fun readableDependencyIndex(region:GameRegion,mark:LocalAssetMark):Boolean=error("unexpected index")
    override fun readableBundle(region:GameRegion,path:String):Boolean=error("unexpected second open")
}
private class Round(val h:SimulatedCut) {
    val owner=h.bind()
    val loads=ScopedCutLoadsV2.prepare(h,owner)!!
    val t=owner.token
    val m=loads.manifestSha
    fun begin()=loads.beginV2(2,t,m)
    fun take(i:Int)=loads.takeV2(2,t,m,i,h.facts[i].path,if(i==0)3 else 7)
    fun ack(i:Int,sha:String)=loads.ackV2(2,t,m,i,h.facts[i].path,if(i==0)3 else 7,sha)
    fun match(i:Int,sha:String)=loads.matchesTransferV2(2,t,m,i,h.facts[i].path,if(i==0)3 else 7,sha)
    fun current()=loads.isCurrentV2(2,t,m)
    fun finish()=loads.finishV2(2,t,m)
}


class ScopedCutLoadsV23Test {
    @org.junit.Before fun requireSyntheticFixtureDirectory() {
        org.junit.Assume.assumeTrue("Set STUDIO_SCOPED_CUT_FIXTURES to run the checksum-locked synthetic bundle suite",
            !System.getenv("STUDIO_SCOPED_CUT_FIXTURES").isNullOrBlank())
    }
    @Test fun planIsExactAndOnlyTwoReadsProduceVerifiedScopedActorObservations() {
        val h=SimulatedCut();val s=Round(h)
        val plan=s.loads.selectedPlan(s.owner)!!
        assertSame(plan,s.loads.selectedPlan(s.owner))
        assertTrue(s.loads.isPlanCurrent(s.owner,plan));assertEquals(s.m,plan.manifestSha)
        assertFalse(s.loads.isPlanCurrent(s.owner,ScopedSelectedPlanV2(plan.rows,plan.requested,plan.manifestSha)))
        assertTrue(s.begin());assertNull(s.loads.selectedPlan(s.owner))
        for(i in 0..1) {
            val bytes=s.take(i)!!;val sha=SourcePair.digest(bytes)
            assertTrue(s.match(i,sha));assertNull(s.loads.observedBatch(s.owner))
            assertTrue(s.ack(i,sha))
        }
        val observation=s.loads.observedBatch(s.owner)!!
        assertTrue(s.loads.isBatchCurrent(s.owner,observation))
        for((i,r) in plan.rows.withIndex())assertSame(r,observation.rows[i])
        for((i,q) in plan.requested.withIndex())assertSame(q,observation.requested[i])
        val a=observation.facts[0].actorWalks.single()
        val b=observation.facts[1].actorWalks.single()
        assertSame(plan.requested[0],a.requested);assertSame(plan.requested[2],b.requested)
        assertEquals(-8089932924269870648L,a.root.signedPathId)
        assertEquals(-3987581228324030515L,b.root.signedPathId)
        assertFalse(b.nativeOwnerVerified)
        val owners=b.nodes.filter {n->n.owner.occurrences.any {it.kind==ArchiveComponentKindV2.SKIN_137}}
        val body=owners.single()
        val slot=body.owner.occurrences.single {it.kind==ArchiveComponentKindV2.SKIN_137}
        assertEquals(3646159776106899702L,slot.reference.target!!.pathId)
        assertTrue(slot.skin!!.returnsToExactOwner)
        assertEquals(12,slot.skin!!.bones.slots.size)
        assertEquals(1,slot.skin!!.materialSlots.slots.size)
        assertEquals(43,slot.skin!!.mesh.target!!.classId)
        assertTrue(body.childOrdinals.isNotEmpty())
        assertEquals(1,b.nodes.count {it.childOrdinals.isEmpty()})
        assertEquals(b.nodes.size,b.nodes.map {it.childOrdinals}.distinct().size)
        // Independent C11 exact typed-reader check against this already resident synthetic array.
        val source=UnityArchive(b.requested.physicalKey!!,SourcePair.data.last(),2*1024*1024)
        val cab=source.assets.single()
        val exact=cab.objects.getValue(body.owner.owner.pathId)
        val independent=observeMountedClass137V2(exact){true}!!
        assertEquals(independent,body.owner)
        assertEquals(listOf(0,1),h.reads)
        assertTrue(s.loads.isPlanCurrent(s.owner,plan))
        assertTrue(s.finish())
        assertFalse(s.loads.isPlanCurrent(s.owner,plan))
        assertFalse(s.loads.isBatchCurrent(s.owner,observation))
    }

    @Test fun alteredSkinTypeRefusesTheExactWalkAndNeverGuesses() {
        val h=SimulatedCut();val s=Round(h)
        val plan=s.loads.selectedPlan(s.owner)!!
        val row=plan.rows.last()
        val original=SourcePair.data.last()
        val u=java.nio.ByteBuffer.wrap(original).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val type=(144 until 134240).single {i->u.getInt(i)==137 && u.getInt(i+23)==84 && u.getInt(i+27)==821}
        val changed=original.copyOf()
        changed[type+31]=(changed[type+31].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java){
            inspectScopedCabsV2(row,TransferredBufferV2(changed,SourcePair.digest(changed)),
                2*1024*1024,{true},ScopedInventoryBudgetV2(),plan.requested)
        }
        assertNull(s.loads.observedBatch(s.owner))
        assertTrue(s.loads.abandonBeforeBegin(s.owner))
        assertFalse(s.loads.isPlanCurrent(s.owner,plan))
    }
}
