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
private object SourcePairV24 {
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
private class SimulatedCutV24(timelineId:Long=6739632702429773200L,includeInnerInTimeline:Boolean=true,
    private val recipientAddress:String="assets/fullcutproofassets/actor.prefab"):ScopedCutAuthorityV2,ScopedCutReaderV2 {
    private val region=GameRegion.CHINA
    private val pair=SourcePairV24
    val facts=pair.names.mapIndexed {i,n->LocalExBundleFact("fixture/"+n+".bundle",pair.sizes[i])}
    private val catalog=GameCatalog(region,facts.map {GameBundle(region,it.path,it.size)},"fixture-v2")
    private val scan=GameScan(setOf(region),catalog,emptyList())
    private val timeline="assets/fullcutproofassets/outer.playable"
    val innerMask=if(includeInnerInTimeline)7 else 5
    private val groups=listOf(
        LocalExRoleGroup(LocalExSelectionRole.ORIGINAL_ACTOR,"/stage/stage.prefab",facts[0],facts),
        LocalExRoleGroup(LocalExSelectionRole.TIMELINE,timeline,facts[0],if(includeInnerInTimeline)facts else facts.take(1)),
        LocalExRoleGroup(LocalExSelectionRole.RECIPIENT_ACTOR,"/actor/actor.prefab",facts[1],listOf(facts[1])))
    private val selection=LocalExSelectionDescription(catalog,"stage","actor",
        LocalExTimelineFact(timeline,facts[0],facts[0],timelineId),groups,facts,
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
        if(!allowed || current.get()!==owner || rows.map {it.roleMask}!=listOf(3,innerMask))return null
        val addresses=listOf("assets/fullcutproofassets/stage.prefab",timeline,recipientAddress)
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
private class RoundV24(val h:SimulatedCutV24) {
    val owner=h.bind()
    val loads=ScopedCutLoadsV2.prepare(h,owner)!!
    val t=owner.token
    val m=loads.manifestSha
    fun begin()=loads.beginV2(2,t,m)
    fun take(i:Int)=loads.takeV2(2,t,m,i,h.facts[i].path,if(i==0)3 else h.innerMask)
    fun ack(i:Int,sha:String)=loads.ackV2(2,t,m,i,h.facts[i].path,if(i==0)3 else h.innerMask,sha)
    fun match(i:Int,sha:String)=loads.matchesTransferV2(2,t,m,i,h.facts[i].path,if(i==0)3 else h.innerMask,sha)
    fun current()=loads.isCurrentV2(2,t,m)
    fun finish()=loads.finishV2(2,t,m)
}


class ScopedCutLoadsV24Test {
    @org.junit.Before fun requireSyntheticFixtureDirectory() {
        org.junit.Assume.assumeTrue("Set STUDIO_SCOPED_CUT_FIXTURES to run the checksum-locked synthetic bundle suite",
            !System.getenv("STUDIO_SCOPED_CUT_FIXTURES").isNullOrBlank())
    }
    @Test fun jniOwnerCanResolveOnlyAfterFinalAckAndBeforeRetirement() {
        val h=SimulatedCutV24()
        val owner=h.bind()
        val bridge=UnityScopedCutJniV2
        val handle=bridge.issueExplicit(h,owner)!!
        val t=handle.token
        val m=handle.manifestSha
        assertTrue(bridge.beginV2(2,t,m))
        try {
            for(i in 0..1){
                val key=h.facts[i].path
                val mask=if(i==0)3 else h.innerMask
                val sha=SourcePairV24.digest(bridge.takeV2(2,t,m,i,key,mask)!!)
                assertTrue(bridge.matchesTransferV2(2,t,m,i,key,mask,sha))
                assertNull(handle.controlPrefabForOwner(owner))
                assertTrue(bridge.ackV2(2,t,m,i,key,mask,sha))
            }
            assertTrue(bridge.isCurrentV2(2,t,m))
            assertNull(handle.controlPrefabForOwner(SimulatedCutV24().bind()))
            assertEquals(h.facts.last().path,handle.controlPrefabForOwner(owner)!!.physical.row.exactKey)
            assertTrue(handle.cancelByOwner(owner))
            assertNull(handle.controlPrefabForOwner(owner))
            assertFalse(bridge.isCurrentV2(2,t,m))
        }finally{
            assertTrue(bridge.finishV2(2,t,m))
        }
        assertNull(handle.controlPrefabForOwner(owner))
        assertEquals(listOf(0,1),h.reads)
    }

    @Test fun exactOuterCapturesRawPrefabAcrossCabAndDoesNotGrantTheScene() {
        val h=SimulatedCutV24();val s=RoundV24(h)
        val plan=s.loads.selectedPlan(s.owner)!!
        assertTrue(s.begin())
        for(i in 0..1){
            val bytes=s.take(i)!!
            val sha=SourcePairV24.digest(bytes)
            assertTrue(s.match(i,sha))
            assertNull(s.loads.observedBatch(s.owner))
            assertTrue(s.ack(i,sha))
        }
        val batch=s.loads.observedBatch(s.owner)!!
        val first=batch.facts.first()
        val source=first.sourceControls.single()
        val stage=source.stage!!
        val cfg=source.controlClip.control!!
        assertSame(plan.requested[1],source.requested)
        assertSame(first.actorWalks.single(),stage.actor)
        assertSame(first.addresses.single{it.exactAssetAddress==source.requested.exactAddress},source.declaration)
        assertEquals(source.timeline.signedPathId,source.declaration.signedTargetPathId)
        assertEquals(source.timeline.signedPathId,stage.playableAsset.signedPathId)
        assertEquals(2,stage.bindings.size)
        assertEquals(cfg.propertyKey,stage.exposedName)
        assertEquals(stage.mountNode.owner.owner.pathId,stage.mount.signedPathId)
        assertTrue(stage.mountNode.childOrdinals.isNotEmpty())
        assertEquals(listOf(0,1,2),source.tracks.map {it.ordinal})
        assertEquals(listOf("ControlTrack","AnimationTrack","AnimationTrack"),source.tracks.map {it.kind.name})
        assertEquals("MarkerTrack",source.separateMarker.kind.name)
        assertTrue(source.separateMarker.clips.isEmpty())
        assertSame(source.controlTrack,source.tracks.first())
        assertEquals(0,source.controlClip.ordinal)
        assertEquals(2,source.tracks.flatMap{it.clips}.count {it.animation?.expectedTargetClass==74})
        assertTrue(cfg.active && cfg.updateDirector && !cfg.updateParticle && !cfg.updateITimeControl)
        assertEquals(0,cfg.defaultValue.fileId);assertEquals(0L,cfg.defaultValue.signedPathId)
        assertEquals(1,cfg.prefabGameObject.fileId)
        assertEquals(1,cfg.prefabGameObject.expectedTargetClass)
        assertTrue(cfg.prefabGameObject.signedPathId<0)
        assertFalse(source.nativeOwnerVerified)
        // Independent C11 exact TypeTree decode of this already resident self-authored array.
        val cab=UnityArchive(plan.rows.first().exactKey,SourcePairV24.data.first(),2*1024*1024).assets.single()
        val observed=localControlOccurrences(cab,source.declaration){s.current()}.single()
        val snapshot=SelectedControlTimeline.capture(cab,source.declaration.exactAssetAddress,
            source.timeline.signedPathId){s.current()}
        snapshot.verifyDelivery(plan.rows.first().exactKey,SourcePairV24.data.first()){s.current()}
        assertThrows(IllegalStateException::class.java){
            snapshot.copy(clips=emptyList()).verifyDelivery(plan.rows.first().exactKey,SourcePairV24.data.first()){true}
        }
        assertThrows(IllegalStateException::class.java){
            snapshot.verifyDelivery(plan.rows.first().exactKey,SourcePairV24.data.first()){false}
        }
        assertEquals(source.controlClip.clock,observed.clock)
        assertEquals(cfg.prefabGameObject,observed.prefab)
        assertEquals(source.controlTrack.target.signedPathId,observed.trackId)
        assertThrows(IllegalArgumentException::class.java){localControlOccurrences(cab,source.declaration){false}}
        fun read(id:Long)=cab.objects.getValue(id).fieldsExactForVerifiedExposure()
        val raw=read(source.controlClip.asset.signedPathId)
        val p=raw.getValue("prefabGameObject").fields()
        assertEquals(cfg.prefabGameObject.fileId,p["m_FileID"])
        assertEquals(cfg.prefabGameObject.signedPathId,p["m_PathID"])
        val original=read(source.controlTrack.target.signedPathId).getValue("m_Clips").rows().single()
        fun bits(field:String)=(original.getValue(field) as Double).toRawBits()
        assertEquals(ScopedClockV24(bits("m_Start"),bits("m_Duration"),bits("m_ClipIn"),bits("m_TimeScale"),
            original.getValue("m_PreExtrapolationMode") as Int,original.getValue("m_PostExtrapolationMode") as Int),
            source.controlClip.clock)
        val joined=joinCurrentScopedCutPostAckV2(s.loads,s.owner)
        assertTrue(joined.toString(),joined is ScopedCutBatchJoinV2.Observed)
        joined as ScopedCutBatchJoinV2.Observed
        assertFalse(joined.authorizesNativeStage)
        assertEquals(listOf(stage.actor.root.signedPathId,source.timeline.signedPathId,
            batch.facts.last().actorWalks.single().root.signedPathId),joined.roleRoots.map {it.resolved.target.signedPathId})
        val resolved=s.loads.resolveControlPrefab(s.owner,batch)!!
        assertEquals(1,resolved.physical.row.ordinal)
        assertEquals(1,resolved.classId)
        assertEquals(cfg.prefabGameObject.signedPathId,resolved.signedPathId)
        assertEquals(listOf(0,1),h.reads)
        assertTrue(s.loads.isBatchCurrent(s.owner,batch))
        h.invalidate()
        assertNull(s.loads.resolveControlPrefab(s.owner,batch))
        assertFalse(s.loads.isBatchCurrent(s.owner,batch));assertNull(s.loads.observedBatch(s.owner))
        assertTrue(s.finish())
    }

    private fun acknowledged(h:SimulatedCutV24):RoundV24 {
        val s=RoundV24(h)
        assertTrue(s.begin())
        for(i in 0..1){
            val sha=SourcePairV24.digest(s.take(i)!!)
            assertTrue(s.match(i,sha))
            assertTrue(s.ack(i,sha))
        }
        return s
    }

    @Test fun resolvedNestedCastChecksBothDeliveredBundlesAndAllOwnerCabs() {
        val bytes=SourcePairV24.data
        val bundles=SourcePairV24.names.mapIndexed {i,name->GameBundle(GameRegion.CHINA,"fixture/$name.bundle",bytes[i].size.toLong())}
        val pins=NestedDelivery()
        val archives=bundles.mapIndexed {i,file->
            pins.record(file,bytes[i])
            UnityArchive(file.name,bytes[i],2*1024*1024)
        }
        val lib=UnityLibrary(archives)
        val outer=archives[0].assets.single()
        val address="assets/fullcutproofassets/outer.playable"
        val id=6739632702429773200L
        val playable=UnityArchive(bundles.first().name,bytes[0],2*1024*1024).assets.single().objects.getValue(id)
        // The inner CAB resolves the external prefab. It may also be present as
        // a sibling in the owner's file; only an exact typed playable is selected.
        val proof=SelectedControlTimeline.captureGraph(lib,lib.assets.values.toList(),address,playable,pins){true}
        assertEquals(outer.name.lowercase(),proof.cabName)
        assertEquals(1,proof.clips.single().prefab.fileId)
        assertEquals(2,proof.delivery.size)
        for(i in listOf(1,0)){
            proof.verifyDelivery(bundles[i].path,bytes[i]){true}
            val changed=bytes[i].clone().also {it[it.lastIndex]=(it.last()+1).toByte()}
            assertThrows(IllegalStateException::class.java){proof.verifyDelivery(bundles[i].path,changed){true}}
        }
        assertThrows(IllegalArgumentException::class.java){
            SelectedControlTimeline.captureGraph(lib,listOf(outer,outer),address,playable,pins){true}
        }
        assertThrows(IllegalArgumentException::class.java){
            SelectedControlTimeline.captureGraph(UnityLibrary(archives.take(1)),listOf(outer),address,playable,pins){true}
        }
        assertThrows(IllegalStateException::class.java){
            SelectedControlTimeline.captureGraph(lib,listOf(outer),address,playable,pins){false}
        }
    }

    @Test fun splitDeclarationResolvesRealSignedTargetOutOfMultiCabUnityFs() {
        // Both source files are already hash-sealed fictional editor fixtures. Their
        // block directory is packed, but their one payload block is uncompressed.
        val pair=SourcePairV24.data
        val names=pair.map {UnityArchive("synthetic",it).assets.single().name}
        fun raw(index:Int,offset:Int):ByteArray {
            val size=java.nio.ByteBuffer.wrap(pair[index]).getLong(offset+24).toInt()
            return pair[index].copyOfRange(offset,offset+size)
        }
        fun pack(vararg cabs:Pair<String,ByteArray>):ByteArray {
            val payload=cabs.sumOf {it.second.size}
            val table=java.nio.ByteBuffer.allocate(16+4+10+4+cabs.sumOf {21+it.first.length})
            table.position(16)
            table.putInt(1).putInt(payload).putInt(payload).putShort(0)
            table.putInt(cabs.size)
            var offset=0L
            for((name,bytes) in cabs){
                table.putLong(offset).putLong(bytes.size.toLong()).putInt(4).put(name.toByteArray()).put(0)
                offset+=bytes.size
            }
            val result=java.nio.ByteBuffer.allocate(64+table.capacity()+payload)
            result.put(pair[0],0,64)
            result.putLong(30,result.capacity().toLong()).putInt(38,table.capacity()).putInt(42,table.capacity()).putInt(46,64)
            result.put(table.array())
            for((_,bytes) in cabs)result.put(bytes)
            return result.array()
        }
        val outer=raw(0,128)
        val inner=raw(1,144)
        val decl=outer.copyOf()
        val address="assets/fullcutproofassets/outer.playable"
        val id=6739632702429773200L
        val ascii=decl.toString(Charsets.ISO_8859_1)
        val addr=ascii.indexOf(address)
        require(addr>=0 && ascii.lastIndexOf(address)==addr)
        val field=((addr+address.length+3) and -4)+8
        val ptr=java.nio.ByteBuffer.wrap(decl).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        check(ptr.getInt(field)==0 && ptr.getLong(field+4)==id)
        ptr.putInt(field,1)
        val old=names[1]
        val target=names[0].toByteArray()
        require(target.size==old.length)
        val from=ascii.indexOf(old)
        require(from>=0)
        // Change only the external-file directory of the declaring CAB. Keep
        // its shadow playable at the same signed ID to catch name/id guessing.
        target.copyInto(decl,from)
        target.copyInto(decl,ascii.lastIndexOf(old))
        val bundle1=pack("CAB-dec1a" to decl)
        val bundle2=pack(names[1] to inner,names[0] to outer)
        val pins=NestedDelivery()
        fun mount(path:String,bytes:ByteArray):UnityArchive {
            val file=GameBundle(GameRegion.CHINA,path,bytes.size.toLong())
            pins.record(file,bytes)
            return UnityArchive(file.name,bytes,2*1024*1024)
        }
        val a=mount("declaration.bundle",bundle1)
        val b=mount("two.bundle",bundle2)
        val lookup=UnityLibrary(listOf(a,b))
        val actual=b.assets.last().objects.getValue(id)
        val shadow=a.assets.first().objects.getValue(id)
        val proof=SelectedControlTimeline.captureGraph(lookup,a.assets,address,actual,pins){true}
        assertEquals(actual.asset.name.lowercase(),proof.cabName)
        assertEquals(1,proof.clips.single().prefab.fileId)
        proof.verifyDelivery("two.bundle",bundle2){true}
        proof.verifyDelivery("declaration.bundle",bundle1){true}
        assertThrows(IllegalArgumentException::class.java){
            SelectedControlTimeline.captureGraph(lookup,a.assets,address,shadow,pins){true}
        }
    }

    @Test fun nestedPrefabCannotSubstituteForMissingRecipientAddress() {
        val s=acknowledged(SimulatedCutV24(recipientAddress="assets/fullcutproofassets/absent.prefab"))
        val batch=s.loads.observedBatch(s.owner)!!
        assertNotNull(batch.facts.first().sourceControls.single().controlClip.control)
        val rejected=joinCurrentScopedCutPostAckV2(s.loads,s.owner) as ScopedCutBatchJoinV2.Refused
        assertEquals(ScopedCutBatchStopV2.ROLE_PIN_REFUSED,rejected.reason)
        assertNull(s.loads.resolveControlPrefab(s.owner,batch))
        assertTrue(s.finish())
    }

    @Test fun metadataJoinPreservesClipOccurrencesAndRejectsAnUnresolvedTarget() {
        val s=acknowledged(SimulatedCutV24())
        val batch=s.loads.observedBatch(s.owner)!!
        val time=s.owner.selection.timeline
        val first=inspectScopedCabsV2(batch.rows.first(),TransferredBufferV2(SourcePairV24.data.first(),
            SourcePairV24.hashes.first()),2*1024*1024,{true},ScopedInventoryBudgetV2(),metadataTimeline=time.exactAssetAddress)
        val observed=first.localTimeline!!
        val clip=observed.clips.single()
        fun join(extra:LocalControlOccurrence):ScopedCutBatchJoinV2 {
            val facts=ScopedPhysicalFactsV2(first.declaration,first.objects,first.addresses,first.payloadEntries,
                emptyList(),emptyList(),LocalTimelineObservation(observed.entry,listOf(clip,extra)))
            return verifyScopedCutBatchFactsV2(batch.rows,time,ScopedObservedBatchV2(batch.rows,batch.requested,
                listOf(facts,batch.facts.last())))
        }
        val repeat=clip.copy(clipOrdinal=1)
        val ok=join(repeat) as ScopedCutBatchJoinV2.Observed
        assertEquals(listOf(0,1),ok.controls.map {it.clip.clipOrdinal})
        assertEquals(ok.controls.first().target,ok.controls.last().target)
        assertFalse(ok.authorizesNativeStage)
        val wrong=clip.prefab.copy(signedPathId=Long.MIN_VALUE)
        val bad=join(repeat.copy(prefab=wrong)) as ScopedCutBatchJoinV2.Refused
        assertEquals(ScopedCutBatchStopV2.RAW_USES_REFUSED,bad.reason)
        assertTrue(s.finish())
    }

    @Test fun actorMembershipAloneCannotSupplyTheTimelinePrefab() {
        val s=acknowledged(SimulatedCutV24(includeInnerInTimeline=false))
        val batch=s.loads.observedBatch(s.owner)!!
        assertEquals(5,batch.rows.last().roleMask)
        assertNull(s.loads.resolveControlPrefab(s.owner,batch))
        assertTrue(s.finish())
    }

    @Test fun controlResolutionRequiresTheSealedBatchAndLiveOwner() {
        val h=SimulatedCutV24();val s=acknowledged(h)
        val batch=s.loads.observedBatch(s.owner)!!
        val copy=ScopedObservedBatchV2(batch.rows,batch.requested,batch.facts)
        assertNull(s.loads.resolveControlPrefab(s.owner,copy))
        assertNull(s.loads.resolveControlPrefab(SimulatedCutV24().bind(),batch))
        assertNotNull(s.loads.resolveControlPrefab(s.owner,batch))
        assertTrue(s.loads.cancelFromHost(s.owner))
        assertNull(s.loads.resolveControlPrefab(s.owner,batch))
        assertTrue(s.finish())
        assertEquals(listOf(0,1),h.reads)
    }

    @Test fun alteredRealControlSchemaFailsBeforeReadingATemplate() {
        val h=SimulatedCutV24();val s=RoundV24(h)
        val plan=s.loads.selectedPlan(s.owner)!!
        val changed=SourcePairV24.data.first().copyOf()
        // Offset pertains ONLY to this exact checksum-locked synthetic fixture. Not a reader rule.
        val type=14912
        val b=java.nio.ByteBuffer.wrap(changed).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(114,b.getInt(type))
        assertEquals(32,b.getInt(type+39))
        changed[type+47]=(changed[type+47].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java){
            inspectScopedCabsV2(plan.rows.first(),TransferredBufferV2(changed,SourcePairV24.digest(changed)),
                2*1024*1024,{true},ScopedInventoryBudgetV2(),plan.requested)
        }
        assertTrue(h.reads.isEmpty())
        assertTrue(s.loads.abandonBeforeBegin(s.owner))
    }

    @Test fun currentExactAddressCannotReplaceDifferentSignedTimelineIdentity() {
        val h=SimulatedCutV24(-6739632702429773200L);val s=RoundV24(h)
        assertTrue(s.begin())
        assertNull(s.take(0));assertNull(s.take(1))
        assertEquals(listOf(0),h.reads)
        assertFalse(s.current());assertNull(s.loads.observedBatch(s.owner))
        assertTrue(s.finish())
    }
}
