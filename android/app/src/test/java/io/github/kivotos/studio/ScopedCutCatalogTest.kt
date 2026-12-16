package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ScopedCutCatalogTest {
    private val timeline="assets/cut/ex.playable"
    private val targets=listOf("/a/a.prefab",timeline,"/b/b.prefab")
    private val assets=listOf("assets/actors/a/a.prefab",timeline,"assets/actors/b/b.prefab")
    private val bundles=listOf("a.bundle","ex.bundle","b.bundle")

    @Test fun cnRepeatedLocationRetainsLegacyDependenciesButLosesExactAddress() {
        val ids=listOf("0#a/a.prefab",timeline,"0#b/b.prefab")+bundles
        val locations=ByteBuffer.allocate(4+7*28).order(ByteOrder.LITTLE_ENDIAN)
        val buckets=ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        buckets.putInt(3)
        for(i in 0..2){
            locations.putInt(4+i*28,i).putInt(12+i*28,i)
            locations.putInt(4+(i+3)*28,i+3).putInt(12+(i+3)*28,-1)
            buckets.putInt(0).putInt(1).putInt(i+3)
        }
        locations.putInt(4+6*28,2).putInt(12+6*28,2)
        for(n in 6..7){
            locations.putInt(0,n)
            val observed=mutableMapOf<String,String?>()
            val rows=jsonDependencyRows(ids,listOf("assets/actors/"),locations,buckets,targets,observed)
            assertEquals(bundles,targets.map {rows.getValue(it).single()})
            assertEquals(if(n==6)assets else assets.take(2)+null,targets.map {observed[it]})
        }
        locations.putInt(4+6*28+24,74)
        val observed=mutableMapOf<String,String?>()
        jsonDependencyRows(ids,listOf("assets/actors/"),locations,buckets,targets,observed)
        assertEquals(assets,targets.map {observed[it]})
        // Different subasset types may share one address and owner, not conflicting owners.
        for((base,extra) in listOf(2 to 1,1 to 2)){
            locations.putInt(12+2*28,base).putInt(12+6*28,extra)
            val rows=jsonDependencyRows(ids,listOf("assets/actors/"),locations,buckets,targets,null)
            assertFalse(targets[2] in rows)
            assertEquals(listOf("a.bundle"),rows.getValue(targets[0]))
        }
    }

    @Test fun timelineEntryRequiresOneLocalTimelineAmongDistinctClips() {
        val container=ScopedObservedRawObjectV2("cab",1,142)
        val objects=listOf(114,74,74,74).mapIndexed {i,type->ScopedObservedRawObjectV2("cab",-2L-i,type)}
        val rows=objects.map {ScopedContainerEntryV2(container,timeline,0,it.signedPathId)}
        assertSame(rows.first(),localTimelineEntry(timeline,rows.reversed(),objects))
        assertThrows(IllegalArgumentException::class.java){localTimelineEntry(timeline,rows+rows.last(),objects)}
        assertThrows(IllegalArgumentException::class.java){
            localTimelineEntry(timeline,rows,objects.dropLast(1)+objects.last().copy(classId=114))
        }
        assertThrows(IllegalArgumentException::class.java){
            localTimelineEntry(timeline,rows.dropLast(1)+rows.last().copy(rawFileId=1),objects)
        }
    }

    @Test fun jpLateDuplicateDoesNotChangePlaybackOrderOrIssueSelection() {
        val data=ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(0x0de38942).putInt(2).putInt(16).putInt(8).putInt(0).putInt(28)
        data.putInt(12).putInt(64).putInt(80).putInt(96).putInt(112)
        data.position(256)
        fun string(s:String):Int {
            data.putInt(s.length)
            val pos=data.position()
            data.put(s.toByteArray())
            return pos
        }
        for(i in 0..2){
            val dependency=144+i*16
            data.putInt(dependency+4,string(bundles[i]))
            data.putInt(68+i*16,string(assets[i]))
            data.putInt(4).putInt(dependency)
            data.putInt(76+i*16,data.position()-4)
        }
        data.putInt(116,string("assets/other/b/b.prefab")).putInt(124,data.getInt(108))
        fun read()=cutBundlePlan(data.array(),GameRegion.JAPAN,"a","b",timeline,emptyList(),true)
        val first=read()
        assertEquals(assets,first.selectionRows!!.map {it.exactAddress})
        data.putInt(24,16)
        val second=read()
        assertNull(second.selectionRows)
        assertEquals(bundles,second.ordered)
        assertEquals(first.owners,second.owners)
        data.putInt(124,data.getInt(76))
        for((p,q) in listOf(96 to 112,112 to 96)){
            data.putInt(36,p).putInt(40,q)
            assertFalse(targets[2] in unityDependencyIndex(data.array(),GameRegion.JAPAN,targets))
            assertThrows(IllegalArgumentException::class.java){ read() }
        }
    }
}
