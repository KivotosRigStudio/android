package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class QualifiedControlTest {
    @Test fun signedIdsBelongToTheCabSelectedByTheDeclaringFile() {
        val owner=ScopedObservedRawObjectV2("outer",-11L,142)
        val address="assets/example.playable"
        val local=ScopedContainerEntryV2(owner,address,0,-8L)
        val split=local.copy(rawFileId=1)
        val targets=listOf(ScopedObservedRawObjectV2("outer",-8L,74),
            ScopedObservedRawObjectV2("target",-8L,114))
        fun lookup(row:ScopedContainerEntryV2)=targets[row.rawFileId]
        assertEquals(targets.last(),resolvedTimelineEntry(address,listOf(local,split),::lookup))
        assertThrows(IllegalArgumentException::class.java){
            resolvedTimelineEntry(address,listOf(local)){targets.last()}
        }
        assertThrows(IllegalArgumentException::class.java){
            resolvedTimelineEntry(address,listOf(split,split),::lookup)
        }
        assertThrows(IllegalArgumentException::class.java){
            resolvedTimelineEntry(address,listOf(split)){targets.last().copy(signedPathId=8)}
        }
        assertThrows(IllegalArgumentException::class.java){
            resolvedTimelineEntry(address,listOf(local,split)){lookup(it).copy(classId=114)}
        }
        // The local-only synthetic reader still refuses unqualified external references.
        assertThrows(IllegalArgumentException::class.java){localTimelineEntry(address,listOf(split),targets)}
    }
}
