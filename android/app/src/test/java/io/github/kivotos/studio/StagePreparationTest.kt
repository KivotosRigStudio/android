package io.github.kivotos.studio

import java.util.concurrent.FutureTask
import org.junit.Assert.*
import org.junit.Test

class StagePreparationTest {
    @Test fun queuedSampleIsClaimedOnceEvenIfItsWorkerArrivesLater(){
        var calls=0
        val queued=FutureTask { ++calls }
        assertEquals(1,queued.awaitStagePose())
        queued.run()
        assertEquals(1,queued.awaitStagePose())
        assertEquals(1,calls)
    }

    @Test fun previewCopiesShareMeshFailureButExportsAndNewActorsStillAttemptPreparation(){
        fun actor()=NativeActor("same-key",emptyList(),emptyList(),emptyMap())
        val source=actor()
        val failed=mutableSetOf<NativeActor>()
        val reports=mutableListOf<String>()
        var uploads=0
        fun tryMesh(a:NativeActor,preview:Boolean=true)=prepareStageActor<Int>(a,preview,failed,{reports+=it}){
            uploads++
            error("bad upload")
        }
        repeat(10){
            failed.retainAll(setOf(source))
            assertNull(tryMesh(source))
        }
        assertEquals(1,uploads)
        assertEquals(listOf("bad upload"),reports)
        assertThrows(IllegalStateException::class.java){tryMesh(source,false)}
        assertEquals(2,uploads)
        assertNull(tryMesh(actor()))
        assertEquals(3,uploads)
        failed.clear()
        assertNull(tryMesh(source))
        assertEquals(4,uploads)
        assertEquals(3,reports.size)
    }

    @Test fun everyIncompleteMeshAndJointBufferIsReleasedOnce(){
        val released=mutableListOf<Int>()
        fun upload(fail:Boolean):Int=withPreparedBuffers({ids->released+=ids.filter {it!=0}}){pending->
            pending+=intArrayOf(1,2,3,0)
            pending+=intArrayOf(4)
            pending+=intArrayOf(5,6,7,8)
            if(fail)error("invalid texture")
            3
        }
        assertThrows(IllegalStateException::class.java){upload(true)}
        assertEquals(listOf(5,6,7,8,4,1,2,3),released)
        assertEquals(3,upload(false))
        assertEquals(8,released.size)
    }

    @Test fun longPreviewJumpBoundsHistoryButExportStillIntegratesFromStart(){
        fun node(name:String,parent:Int,y:Float)=RigNode(name,parent,name,
            floatArrayOf(0f,y,0f),identityRotation,floatArrayOf(1f,1f,1f),true)
        val actor=NativeActor("fixture",listOf(node("root",-1,0f),node("hair",0,.1f),node("tip",1,.05f)),
            emptyList(),emptyMap())
        val times=mutableListOf<Float>()
        val motion=object:SampledAnimation{
            override val duration=10f
            override fun sample(nodes:List<RigNode>,seconds:Float):List<LocalPose>{
                times+=seconds
                return nodes.map{LocalPose(it.position,it.rotation,it.scale)}
            }
        }
        val playback=RigPlayback(actor,actor,motion)
        val export=SpringMotion(playback,null)
        val preview=SpringMotion(playback,null,interactive=true)
        val exact=export.pose(6f)
        assertEquals(183,times.size) // 1 current pose + 182 historical frames
        assertTrue(0f in times)
        times.clear()
        val shown=preview.pose(6f)
        assertEquals(6,times.size)
        assertTrue(times.all{it>=5.89f})
        assertArrayEquals(exact[1].rotation,shown[1].rotation,1e-5f)
        times.clear()
        preview.pose(6.01f)
        assertEquals(1,times.size)
        times.clear()
        preview.pose(2.2f)
        assertTrue(times.size<=6 && times.all{it>=2.09f})
        times.clear()
        export.pose(2.2f)
        assertTrue(times.size>60 && 0f in times)
    }
}
