package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class AppendedMotionTest {
    private fun node(path:String,parent:Int=-1)=RigNode(path.substringAfterLast('/'),parent,path,
        FloatArray(3),floatArrayOf(0f,0f,0f,1f),FloatArray(3){1f},true)

    @Test fun duplicateLeafNeedsUniqueParentSuffixEvenWithDifferentRoot(){
        val source=listOf(node("B"),node("B/Right",0),node("B/Right/Finger",1))
        val target=listOf(node("A"),node("A/Left",0),node("A/Left/Finger",1),
            node("A/R",0),node("A/R/Finger",3))
        assertArrayEquals(intArrayOf(-1,3,4),glbDestinations(source,target))
        assertEquals(-1,glbDestinations(listOf(node("Finger")),target).single())
        assertEquals(-1,glbDestinations(source,target+node("A/R/Finger",3)).last())
        assertEquals(2,glbDestinations(source,source+node("A/R/Finger",3))[2])
        assertArrayEquals(intArrayOf(-1),glbDestinations(listOf(node("Unknown")),target))
    }

    @Test fun duplicateSourceBranchesDoNotOverwriteOneDestination(){
        val source=listOf(node("B"),node("B/Left",0),node("B/Left/Hand",1),node("B/Left/Hand",1))
        assertArrayEquals(intArrayOf(0,1,-1,-1),glbDestinations(source,source.take(3)))
        assertArrayEquals(intArrayOf(0,1,2,3),glbDestinations(source,source))
    }

    private fun rig(vararg ids:String)=NativeActor("fixture",emptyList(),emptyList(),
        ids.associateWith {name->RigClip(name){error("catalogue must not decode sample tracks")}})

    @Test fun importedNamesNeverOverwriteBuiltinsOrEarlierDocuments(){
        val driver=rig("Idle","Jump_Start","Jump_End")
        val first=rig("Idle","Jump_Start","Jump_End")
        val second=rig("Idle")
        val a=appendGlbClips(driver,emptyMap(),first)
        val b=appendGlbClips(driver,a.external,second)
        assertNotEquals("Idle",a.selected)
        assertNotEquals(a.selected,b.selected)
        val all=driver.clips+b.external
        assertEquals(7,all.size)
        assertSame(driver.clips["Idle"],all["Idle"])
        assertSame(first.clips["Idle"],all[a.selected])
        assertSame(second.clips["Idle"],all[b.selected])
        val start=a.external.keys.single {it.startsWith("Jump_Start")}
        assertSame(first.clips["Jump_End"],all[followingClips(start,all.keys,driver.key).single()])
        assertThrows(IllegalArgumentException::class.java){appendGlbClips(driver,b.external,rig())}
    }

    @Test fun repeatedAnimationNameInOneGlbGetsStableIndexAndAvoidsLiteralAlias(){
        val name=uniqueClipKey("Idle","GLB 2",setOf("Idle"))
        assertTrue("GLB 2" in name)
        assertNotEquals(name,uniqueClipKey("Idle","GLB 2",setOf("Idle",name)))
        assertEquals("Idle",uniqueClipKey("Idle","GLB 2",emptySet()))
    }

    @Test fun sameNameInUnityDependenciesKeepsBothAndPreservesDefault(){
        fun obj(owner:String,seconds:Float):UnityObject {
            val header=ByteBuffer.allocate(256).apply {
                position(8);putInt(22);position(24);putLong(capacity().toLong())
                position(48);order(ByteOrder.LITTLE_ENDIAN)
                put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(0)
                rewind();order(ByteOrder.BIG_ENDIAN)
            }
            val name=ByteBuffer.allocate(8).apply{putInt(4);put("Idle".toByteArray());rewind()}
            return UnityObject(UnityAsset(owner,header),17L,74,name){
                mapOf("m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to seconds))
            }
        }
        val objects=listOf(obj("a",1f),obj("b",2f),obj("c",3f))
        val index=unityClipIndex(objects)
        assertEquals(3,index.size)
        assertEquals(3f,index.getValue("Idle").duration)
        assertEquals(setOf(1f,2f,3f),index.values.map {it.duration}.toSet())
        assertEquals(index.keys,unityClipIndex(objects).keys)
    }
}
