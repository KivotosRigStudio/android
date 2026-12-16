package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class DetachedHaloTest {
    @Test fun followsHeadTranslationInActorSpaceWhileStayingUpright(){
        fun node(name:String,parent:Int,y:Float)=RigNode(name,parent,name,floatArrayOf(0f,y,0f),
            identityRotation,floatArrayOf(1f,1f,1f),true)
        val nodes=listOf(node("root",-1,7f),node("neck",0,1f),node("head",1,1f),node("HaloRoot",0,3f))
        val pose=nodes.map {LocalPose(it.position,it.rotation,it.scale)}
        pose[0].position=floatArrayOf(0f,10f,0f)
        pose[1].rotation=floatArrayOf(0f,0f,.70710677f,.70710677f)
        followDetachedHalo(nodes,pose,2,3)
        assertArrayEquals(floatArrayOf(-1f,2f,0f),pose[3].position,1e-5f)
        assertSame(identityRotation,pose[3].rotation)
    }
}
