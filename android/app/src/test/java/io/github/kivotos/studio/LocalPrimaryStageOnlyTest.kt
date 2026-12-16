package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class LocalPrimaryStageOnlyTest {
    private val lamp=PrimaryLightNode(11,0,true,false)
    private val root=PrimaryLightNode(0,-1,false,false)
    private fun transform(path:Int)=PrimaryLightChannel(path,4,1,false)
    @Test fun recordedTransformsOnOnlyLightAncestorAndLampAreNotAnActor() {
        assertTrue(actorFreeLightRecording(listOf(root,lamp),
            listOf(transform(0),transform(11),PrimaryLightChannel(11,108,201,false))))
        assertTrue(actorFreeLightRecording(listOf(root.copy(physicalLight=true)),listOf(transform(0))))
    }
    @Test fun wholeActorOrLightSharedWithBodyIsNeverDropped() {
        val body=PrimaryLightNode(12,0,false,true)
        assertFalse(actorFreeLightRecording(listOf(root,lamp,body),listOf(transform(0))))
        assertTrue(actorFreeLightRecording(listOf(root,lamp,body),listOf(transform(11))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp.copy(affectsActor=true)),listOf(transform(11))))
    }
    @Test fun missingLightWrongPathTypeAndDuplicateCrcAreNotProof() {
        assertFalse(actorFreeLightRecording(listOf(root),listOf(transform(0))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp),listOf(transform(10))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp,lamp),listOf(transform(11))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp),listOf(PrimaryLightChannel(11,137,1,false))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp),listOf(PrimaryLightChannel(11,108,1,true))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp),listOf(PrimaryLightChannel(0,108,1,false))))
        assertFalse(actorFreeLightRecording(listOf(root,lamp),listOf(PrimaryLightChannel(11,4,5,false))))
    }
    @Test fun localIdCannotOverrideConflictingCompleteOutputTables() {
        assertEquals("A",uniquePrimaryLightTarget(listOf("A"),listOf("A","A")))
        assertNull(uniquePrimaryLightTarget(listOf("A"),listOf("A","B")))
        assertNull(uniquePrimaryLightTarget(listOf("A","B"),emptyList()))
        assertNull(uniquePrimaryLightTarget<String>(emptyList(),emptyList()))
    }
}
