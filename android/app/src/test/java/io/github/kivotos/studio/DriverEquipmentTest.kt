package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class DriverEquipmentTest {
    private fun model(vararg groups:String):NativeActor {
        val nodes=(listOf("root")+groups).mapIndexed {i,n->
            RigNode(n,if(i==0)-1 else 0,"root/$n",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)
        }
        val meshes=groups.mapIndexed {i,n->RigMesh(i+1,FloatArray(0),FloatArray(0),FloatArray(0),
            IntArray(0),IntArray(0),emptyList(),emptyList(),group=n)}
        return NativeActor("driver",nodes,meshes,emptyMap(),"CHINA/73")
    }

    @Test fun retainedBRequestsMeshesAndKeepsIndependentControls(){
        val slot=ActorSlot()
        assertFalse(slot.needsDriverEquipment)
        val requested=Equipment(source="B",manualSource=true,hand=true)
        slot.weapon=requested
        slot.halo=Equipment(source="B")
        assertTrue(slot.needsDriverEquipment)
        slot.reconcileEquipment(model("body","SM01_weapon","halo"))
        assertSame(requested,slot.weapon)
        assertEquals("B",slot.halo.source)
        slot.reconcileEquipment(model("body","halo"))
        assertEquals("A",slot.weapon.source)
        assertTrue(slot.weapon.manualSource)
        assertFalse(slot.weapon.hand)
        assertEquals("B",slot.halo.source)
        slot.reconcileEquipment(model())
        assertEquals("A",slot.halo.source)
        assertFalse(slot.needsDriverEquipment)
    }

    @Test fun hiddenAndCChoicesAreNotReplacedByAnEmptyB(){
        val slot=ActorSlot()
        val donor=Equipment(source="C",donor=model("halo"))
        slot.weapon=Equipment(source="隐藏")
        slot.halo=donor
        slot.reconcileEquipment(model())
        assertEquals("隐藏",slot.weapon.source)
        assertSame(donor,slot.halo)
    }
}
