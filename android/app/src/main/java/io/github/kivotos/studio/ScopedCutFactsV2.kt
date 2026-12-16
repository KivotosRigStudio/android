package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections

internal class LocalTimelineObservation(val entry:ScopedContainerEntryV2,clips:List<LocalControlOccurrence>) {
    val clips=Collections.unmodifiableList(ArrayList(clips))
}

internal class ScopedPhysicalFactsV2(
    val declaration:ScopedBundleObservationV2,objects:List<ScopedObservedRawObjectV2>,
    addresses:List<ScopedContainerEntryV2>,payloadEntries:List<ScopedBundlePayloadEntryV2>,
    actorWalks:List<ScopedActorWalkV23>,sourceControls:List<ScopedControlSourceV24>,
    val localTimeline:LocalTimelineObservation?=null
) {
    constructor(declaration:ScopedBundleObservationV2,objects:List<ScopedObservedRawObjectV2>,
        addresses:List<ScopedContainerEntryV2>,payloadEntries:List<ScopedBundlePayloadEntryV2>):
        this(declaration,objects,addresses,payloadEntries,emptyList())
    constructor(declaration:ScopedBundleObservationV2,objects:List<ScopedObservedRawObjectV2>,
        addresses:List<ScopedContainerEntryV2>,payloadEntries:List<ScopedBundlePayloadEntryV2>,actorWalks:List<ScopedActorWalkV23>):
        this(declaration,objects,addresses,payloadEntries,actorWalks,emptyList())
    val sourceControls=Collections.unmodifiableList(ArrayList(sourceControls))
    val actorWalks=Collections.unmodifiableList(ArrayList(actorWalks))
    val objects=Collections.unmodifiableList(ArrayList(objects))
    val addresses=Collections.unmodifiableList(ArrayList(addresses))
    val payloadEntries=Collections.unmodifiableList(ArrayList(payloadEntries))
}

// A batch is evidence only as the exact reference still held by its loaded owner.
// Fields are deliberately insufficient to forge authorization by deserializing a "matching" DTO.
internal class ScopedObservedBatchV2(
    rows:List<ScopedCutRowV2>,requested:List<ScopedCutAddressV2>,facts:List<ScopedPhysicalFactsV2>
) {
    val rows=Collections.unmodifiableList(ArrayList(rows))
    val requested=Collections.unmodifiableList(ArrayList(requested))
    val facts=Collections.unmodifiableList(ArrayList(facts))
}

// A single take worker at a time. A failed take is terminal, so reservations are never reused.
// Cumulative bounds across all rows, not just per CAB: do not retain 1024 * 8192 records.
internal class ScopedInventoryBudgetV2 {
    private var facts=65_536
    private var strings=2_097_152
    private var cabs=32_768
    private var external=65_536
    fun reserve(n:Int){require(n in 0..facts);facts-=n}
    fun text(n:Int){require(n in 0..strings);strings-=n}
    fun cab(){require(cabs>0);--cabs}
    fun externals(n:Int){require(n in 0..external);external-=n}
}

// Pin the shared serialized-v22 Class 142 type record from
// classID through the end of the local string blob (58 nodes + 242 bytes), not its hash field
// or a guessed class layout. Both existing sealed synthetic archives expose this exact schema.
// This is not a publisher signature and says nothing about unsupported data on an installation.
internal fun requireScopedContainerSchemaV2(type:ByteBuffer) {
    val digest=MessageDigest.getInstance("SHA-256")
    digest.update(type.duplicate())
    require(type.remaining()==2_129 && digest.digest().scopedHexV2()==
        "77fb9b60cbe3d4bca42102f9dd62a57de3e242accf6abab5e8fce5e69bc4c162")
}

// Consume the complete typed payload, not just a suffix or a byte-pattern match. No resolver,
// external file lookup, generic object graph decoder, retained buffer, or JNI call is involved.
internal fun readScopedContainerV2(
    input:ByteBuffer,declaring:ScopedObservedRawObjectV2,externalCount:Int,
    budget:ScopedInventoryBudgetV2,active:()->Boolean
):List<ScopedContainerEntryV2> {
    require(input.order()==ByteOrder.LITTLE_ENDIAN && input.position()==0 && input.limit() in 1..4_194_304)
    require(declaring.classId==142 && declaring.signedPathId!=0L && externalCount in 0..256)
    fun count(max:Int):Int=input.int.also {require(it in 0..max)}
    fun align(){val n=(-input.position()) and 3; require(n<=input.remaining());input.position(input.position()+n)}
    fun string(max:Int):String {
        val n=count(minOf(max,input.remaining()-4))
        val text=input.slice().apply {limit(n)}
        val decoded=Charsets.UTF_8.newDecoder().decode(text).toString()
        require('\u0000' !in decoded)
        input.position(input.position()+n);align()
        return decoded
    }
    val bundleName=string(1024)
    require(bundleName.isNotBlank())
    val preloadCount=count(65_536)
    require(preloadCount*12<=input.remaining())
    val preloadStart=input.position()
    repeat(preloadCount) {i->
        if(i and 255==0)check(active())
        val f=input.int;val p=input.long
        require(f in 0..externalCount && (p!=0L || f==0))
    }
    val entries=count(8_192)
    budget.reserve(entries)
    var lookupBudget=1_048_576
    val result=List(entries) {i->
        if(i and 63==0)check(active())
        val key=string(1024)
        require(key.isNotBlank())
        budget.text(key.length)
        val at=count(preloadCount);val length=count(preloadCount-at)
        val file=input.int;val id=input.long
        require(file in 0..externalCount && id!=0L && length in 1..lookupBudget)
        lookupBudget-=length
        // Ensure the raw asset itself occurs inside this entry's declared preload range.
        require((at until at+length).any {j->
            val off=preloadStart+j*12
            input.getInt(off)==file && input.getLong(off+4)==id
        })
        ScopedContainerEntryV2(declaring,key,file,id)
    }
    // m_MainAsset, compatibility, name, dependencies, streamed flag, explicit layout, path flags,
    // m_SceneHashes. These fields are not declarations of a role or proof of a PPtr target.
    val start=count(preloadCount);count(preloadCount-start)
    val file=input.int;val id=input.long
    require(file in 0..externalCount && (id!=0L || file==0))
    input.int;string(1024)
    repeat(count(4096)){if(it and 63==0)check(active());string(1024)}
    require(input.get().toInt()==0) // A streamed-scene bundle is outside this profile.
    align()
    input.int;input.int
    repeat(count(4096)){if(it and 63==0)check(active());string(1024);string(1024)}
    require(!input.hasRemaining())
    check(active())
    return result
}
