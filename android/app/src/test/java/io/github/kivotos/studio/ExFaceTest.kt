package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExFaceTest {
    private fun localActor(folder:String,key:String):NativeActor {
        val directory=System.getenv(folder)
        assumeTrue(directory!=null)
        val files=File(directory!!).listFiles()!!.filter {file->
            file.name.contains("-characters-_mxcommon-") || file.name.contains("-$key-") &&
                listOf("meshes","materials","textures","animationclips").any {file.name.contains("-_mxdependency-$it-")}
        }
        return ActorReader(UnityLibrary(files)).load(key)
    }

    @Test fun airiChangesMouthWhileBlinkingAndRestoresTheFirstFrameOnSeek(){
        val actor=localActor("KIVOTOS_AIRI_FIXTURES","airi_original")
        val face=requireNotNull(actor.face)
        assertEquals(64,face.eyes?.width)
        assertEquals(1024,face.mouth?.texture?.width)
        val playback=RigPlayback(actor,actor,RigAnimation(actor,actor.clips.getValue("Airi_Original_Exs")))
        assertEquals(3.4f,playback.animation.duration,1e-5f)
        fun tile(time:Float)=face.sample(playback.edits,null,playback.mouthTile(time),true).transform
        val first=playback.pose(0f)
        assertArrayEquals(floatArrayOf(.5f,.5f,.375f,.75f),tile(0f),1e-6f)
        val blink=playback.pose(1.7f)
        val eyes=actor.nodes.indices.filter {actor.nodes[it].name.contains("eye",true)}
        assertTrue(eyes.any {i->!first[i].rotation.contentEquals(blink[i].rotation) ||
            !first[i].scale.contentEquals(blink[i].scale) || !first[i].position.contentEquals(blink[i].position)})
        assertArrayEquals(floatArrayOf(.5f,.5f,.25f,.5f),tile(1.7f),1e-6f)
        assertEquals(401,playback.mouthTile(1.8f))
        val rewound=playback.pose(0f)
        for(i in eyes)assertArrayEquals(first[i].rotation,rewound[i].rotation,1e-6f)
        assertEquals(603,playback.mouthTile(0f))
        assertArrayEquals(face.mouth!!.bind,tile(0f),1e-6f)
    }

    @Test fun matchingBangsNeedExplicitBindingAcrossModels(){
        val aru=localActor("KIVOTOS_CN_FIXTURES","aru_original")
        val airi=localActor("KIVOTOS_AIRI_FIXTURES","airi_original")
        val move=RigAnimation(airi,airi.clips.getValue("Airi_Original_Exs"))
        val name="bone_hair_F_01"
        val i=aru.nodes.indexOfFirst {it.name==name}
        val playback=RigPlayback(aru,airi,move)
        assertNull(playback.mappedBone(i))
        val base=playback.pose(1.7f)[i].rotation
        val after=SpringMotion(playback,null).pose(1.7f)[i].rotation
        val dot=base.indices.sumOf {k->(base[k]*after[k]).toDouble()}
        assertTrue(kotlin.math.abs(dot)>=kotlin.math.cos(Math.toRadians(19.0/2))-1e-5)
        val edits=RigEdits(overrides=mapOf(name to JointEdit(source=name)))
        assertEquals(name,RigPlayback(aru,airi,move,edits).mappedBone(i))
        assertEquals(name,RigPlayback(airi,airi,move).mappedBone(airi.nodes.indexOfFirst {it.name==name}))
    }

    @Test fun originalAndSwappedActorsKeepTheirOwnTextureBindings(){
        val aru=localActor("KIVOTOS_CN_FIXTURES","aru_original")
        val haruna=localActor("KIVOTOS_CN_FIXTURES","haruna_original")
        for((actor,driver) in listOf(aru to haruna,haruna to aru)){
            val own=requireNotNull(actor.face)
            val motion=requireNotNull(driver.face)
            val clip=driver.clips.values.single {it.name.endsWith("_Normal_Idle",true)}
            val p=RigPlayback(actor,driver,RigAnimation(driver,clip),RigEdits(eyeSource="动作 B",mouthSource="演员 A"))
            assertEquals(if(driver===aru)401 else 704,p.mouthTile(.8f))
            val sample=own.sample(p.edits,p.motionFace,p.mouthTile(.8f),true)
            assertSame(motion.eyes,sample.donor?.eyes)
            assertSame(own.mouth,sample.mouth)
            assertNull(own.sample(RigEdits(),p.motionFace,null,true).donor)
        }
    }

    @Test fun irisAndAtlasSelectionAreIndependentAndIgnorePropMaterials(){
        val cells=intArrayOf(0,1,2,1,3,2,4,5,6,5,7,6)
        val xyz=floatArrayOf(-3f,0f,0f,-2f,0f,0f,-3f,1f,0f,-2f,1f,0f,2f,0f,0f,3f,0f,0f,2f,1f,0f,3f,1f,0f)
        fun image()=RigTexture(128,128,RigTexture.ENCODED,ByteArray(0))
        fun mesh(id:String,left:Float,right:Float,otherLeft:Float,otherRight:Float,grid:Int):RigMesh {
            fun rect(a:Float,b:Float)=floatArrayOf(a,.1f,b,.1f,a,.6f,b,.6f)
            val uv=rect(left,right)+rect(otherLeft,otherRight)
            val part=RigPart(cells,image(),FloatArray(4),0f,material="ch0079_eyemouth".takeIf {id=="actor"} ?: "donor_eyemouth",
                mouth=image(),mouthST=floatArrayOf(4f/grid,4f/grid,0f,.75f),jpMaterial=id,mouthGrid=intArrayOf(grid,grid))
            return RigMesh(0,xyz,uv,FloatArray(0),IntArray(0),IntArray(0),emptyList(),listOf(part))
        }
        val prop=mesh("prop",0f,.01f,0f,.01f,8)
        val actor=NativeActor("A",emptyList(),listOf(prop,mesh("actor",.2f,.8f,.8f,.2f,4)),emptyMap())
        val a=requireNotNull(actor.face)
        val b=requireNotNull(NativeActor("B",emptyList(),listOf(prop,mesh("b",.05f,.45f,.55f,.95f,8)),emptyMap()).face)
        val c=ExFace("C",image(),a.mouth,a.iris)
        val e=RigEdits(eyeSource="动作 B",mouthSource="动作 C",faceDonor=c)
        val selected=a.sample(e,b,-203,true)
        assertSame(b.eyes,selected.donor?.eyes)
        assertTrue(selected.remap)
        assertArrayEquals(floatArrayOf(.2f,.1f,.8f,.6f,.8f,.1f,.2f,.6f),a.iris,1e-6f)
        assertArrayEquals(floatArrayOf(-1f,1f,1f,.5f),selected.transform,1e-6f)
        assertSame(b.mouth,a.sample(RigEdits(),b,102,true).mouth)
        assertSame(a.mouth,a.sample(RigEdits(),b,203,true).mouth)
        assertArrayEquals(floatArrayOf(-.5f,.5f,.625f,.875f),a.sample(RigEdits(),b,-704,true).transform,1e-6f)
        assertSame(c.eyes,a.sample(e.copy(eyeSource="动作 C",mouthSource="动作 B"),b,null,true).donor?.eyes)
        assertNull(actor.exFaces.getValue(prop.parts[0].passKey).sample(e,b,null,false).donor)
    }

    @Test fun maskedDonorEyeDoesNotCollapseTheActor(){
        val bind=RigNode("bone_eye_L",-1,"bone_eye_L",floatArrayOf(-.02f,.03f,.04f),identityRotation,floatArrayOf(1f,1f,1f),true)
        val a=NativeActor("A",listOf(bind),emptyList(),emptyMap())
        val b=NativeActor("B",listOf(bind),emptyList(),emptyMap())
        val move=object:SampledAnimation {
            override val duration=1f
            override fun sample(nodes:List<RigNode>,seconds:Float)=listOf(
                if(seconds==0f)LocalPose(FloatArray(3),FloatArray(4),FloatArray(3))
                else LocalPose(floatArrayOf(-.04f,.06f,.08f),floatArrayOf(0f,0f,.6f,.8f),floatArrayOf(.0005f,.5f,1.25f)))
        }
        val p=RigPlayback(a,b,move)
        assertArrayEquals(bind.position,p.pose(0f).single().position,1e-6f)
        assertArrayEquals(bind.scale,p.pose(0f).single().scale,1e-6f)
        assertArrayEquals(floatArrayOf(1f,.5f,1.25f),p.pose(1f).single().scale,1e-6f)
        assertArrayEquals(floatArrayOf(0f,0f,.6f,.8f),p.pose(1f).single().rotation,1e-6f)
    }
}
