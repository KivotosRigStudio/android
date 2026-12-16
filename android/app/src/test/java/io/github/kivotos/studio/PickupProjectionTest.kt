package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class PickupProjectionTest {
    private val unit=floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
    private val triangle=floatArrayOf(-.5f,-.5f,0f, .5f,-.5f,0f, 0f,.5f,0f)
    private val indices=intArrayOf(0,1,2)
    private val projection=PickupProjection(unit,400,200)
    private val ray=requireNotNull(projection.ray(200f,100f))

    @Test fun nearestVisibleTriangleWinsEvenWithReversedWinding(){
        val nearer=triangle.copyOf().apply {this[2]=-.3f;this[5]=-.3f;this[8]=-.3f}
        val far=ray.nearest(triangle,indices)
        assertEquals(1f,far,.00001f)
        assertEquals(.7f,ray.nearest(nearer,intArrayOf(2,1,0),far),.00001f)
        assertEquals(.7f,ray.nearest(triangle,indices,.7f),.00001f)
        val emptyCorner=requireNotNull(projection.ray(285f,65f))
        // Inside the mesh bounds but outside the triangle: leave this touch to orbit.
        assertTrue(emptyCorner.nearest(triangle,indices).isInfinite())
        assertTrue(ray.nearest(triangle,intArrayOf(1,1,1,4,-1,0,1)).isInfinite())
        for(z in listOf(1.1f,-1.1f)) {
            val clipped=triangle.copyOf().apply {this[2]=z;this[5]=z;this[8]=z}
            assertTrue(ray.nearest(clipped,indices).isInfinite())
        }
    }

    @Test fun mirroredFrontAndTopViewsKeepTheSurfaceOffset(){
        val origin=Placement(x=.25f,y=.1f,z=-.4f)
        val front=PickupProjection(unit.copyOf().also {it[0]=-1f},400,200)
        val grab=requireNotNull(front.plane(Point3(-.25f,.25f,.1f),origin))
        val result=requireNotNull(grab.at(300f,50f))
        assertEquals(0f,result.x,.00001f)
        assertEquals(.35f,result.y,.00001f)
        assertEquals(-.4f,result.z,.00001f)
        val top=PickupProjection(unit.copyOf().apply {this[5]=0f;this[6]=1f;this[9]=-1f;this[10]=0f},400,200)
        val overhead=requireNotNull(top.plane(Point3(0f,0f,0f),origin))
        val lifted=requireNotNull(overhead.at(225f,75f))
        assertEquals(.375f,lifted.x,.00001f)
        assertEquals(.1f,lifted.y,.00001f)
        assertEquals(-.15f,lifted.z,.00001f)
        assertNull(overhead.at(Float.NaN,0f))
    }

    @Test fun perspectivePressUsesActualHitDepthAndDoesNotDriftAlongTheFloor(){
        // Clip-space near maps to z=-1, far to -10. The held point is at z=-4.
        val inv=floatArrayOf(.5f,0f,0f,0f, 0f,.5f,0f,0f, 0f,0f,0f,-.45f, 0f,0f,-1f,.55f)
        val perspective=PickupProjection(inv,400,200)
        val plane=requireNotNull(perspective.plane(Point3(.5f,.5f,-4f),Placement(x=.3f,y=.2f)))
        val moved=requireNotNull(plane.at(300f,50f))
        assertEquals(.8f,moved.x,.00001f)
        assertEquals(.7f,moved.y,.00001f)
        assertEquals(0f,moved.z,.00001f)
        // For a pitched view the drag plane stays vertical unless viewing nearly overhead.
        val down=inv.copyOf().apply {this[5]=.4330127f;this[6]=-.25f;this[13]=-.5f;this[14]=-.8660254f}
        val tilted=PickupProjection(down,400,200)
        val lift=requireNotNull(tilted.plane(Point3(0f,-2f,-3.4641016f),Placement()))
        val result=requireNotNull(lift.at(200f,50f))
        assertTrue(result.y>0f)
        assertEquals(0f,result.z,.00001f)
    }

    @Test fun sideViewDragsAcrossDepthAndNearSingularProjectionIsIgnored(){
        val side=PickupProjection(unit.copyOf().apply {this[0]=0f;this[2]=1f;this[8]=-1f;this[10]=0f},400,200)
        val plane=requireNotNull(side.plane(Point3(0f,0f,0f),Placement()))
        val move=requireNotNull(plane.at(250f,75f))
        assertEquals(0f,move.x,.00001f)
        assertEquals(.25f,move.y,.00001f)
        assertEquals(.25f,move.z,.00001f)
        assertNull(PickupProjection(FloatArray(16),400,200).ray(0f,0f))
        assertNull(PickupProjection(unit,0,200).ray(0f,0f))
    }

    @Test fun currentVisibilityMorphAndPlacementDetermineWhoCanBeGrabbed(){
        val rest=object:SampledAnimation {
            override val duration=1f
            override fun sample(nodes:List<RigNode>,seconds:Float)=
                nodes.map {LocalPose(it.position,it.rotation,it.scale)}
        }
        val node=RigNode("Body",-1,"Root/Body",FloatArray(3),identityRotation,floatArrayOf(1f,1f,1f),true)
        val part=RigPart(indices,null,floatArrayOf(1f,1f,1f,1f),0f)
        val morph=RigMorph(FloatArray(9){if(it%3==0)1f else 0f},null,null)
        val mesh=RigMesh(0,triangle,FloatArray(6),FloatArray(0),IntArray(0),IntArray(0),emptyList(),
            listOf(part),morphs=listOf(morph))
        fun member(n:RigNode=node,m:RigMesh=mesh,edits:RigEdits=RigEdits()):StageMember {
            val actor=NativeActor("fixture",listOf(n),listOf(m),emptyMap())
            return StageMember(RigPlayback(actor,actor,rest,edits))
        }
        val pose=rest.sample(listOf(node),0f)
        val moved=unit.copyOf().apply {this[12]=-.95f}
        fun hit(m:StageMember,model:FloatArray=unit)=pickupSurface(ray,m,pose,arrayOf(unit),model)
        val actor=member()
        assertEquals(Point3(0f,0f,0f),hit(actor))
        assertNull(hit(actor.copy(exclude=setOf(0))))
        assertNull(hit(member(node.copy(rendererEnabled=false))))
        assertNull(hit(member(node.copy(path="Root/Halo"))))
        assertNull(hit(member(m=mesh.copy(group="Outline"))))
        assertNull(hit(member(edits=RigEdits(hidden=setOf("Body")))))
        assertNull(hit(actor,moved))
        pose.single().visible=false
        assertNull(hit(actor))
        pose.single().visible=true
        pose.single().morphWeights=floatArrayOf(1f)
        assertNull(hit(actor))
        assertNotNull(hit(actor,moved))
    }
}
