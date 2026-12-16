package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.PI

/** Synthetic serialized objects exercise data provenance and clock rules.
 * This deliberately does not represent CN/JP game assets or a device result. */
class C10FocusedTest {
    private fun archive(name:String,vararg external:String):UnityArchive {
        val header=ByteBuffer.allocate(72).apply {
            put("UnityFS\u0000".toByteArray()).putInt(7).put(0).put(0)
            putLong(capacity().toLong()).putInt(24).putInt(24).putInt(0)
        }
        val data=ByteBuffer.allocate(256).apply {
            position(8);putInt(22)
            position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(external.size)
            for(path in external)put(ByteArray(21)).put(path.toByteArray()).put(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        return UnityArchive(name,header.array()).apply {assets+=UnityAsset(name,data)}
    }
    private fun UnityAsset.add(id:Long,type:Int,name:String="",vararg fields:Pair<String,Any>):UnityObject {
        val raw=name.toByteArray()
        val data=ByteBuffer.allocate(4+raw.size).order(ByteOrder.LITTLE_ENDIAN).apply {putInt(raw.size);put(raw);rewind()}
        val values=mapOf("m_Name" to name,*fields)
        return UnityObject(this,id,type,data){values}.also {objects[id]=it}
    }
    private fun ref(id:Long,file:Int=0)=mapOf("m_FileID" to file,"m_PathID" to id)
    private fun component(id:Long)=mapOf("component" to ref(id))



    private fun crc(s:String)=CRC32().apply {update(s.toByteArray())}.value.toInt()
    private val zero=floatArrayOf(0f,0f,0f)
    private val one=floatArrayOf(1f,1f,1f)
    private val rgb=mapOf("r" to 1f,"g" to 1f,"b" to 1f,"a" to 1f)
    private fun rigNode(s:String,parent:Int,path:String=s,active:Boolean=true,x:Float=0f,q:FloatArray=identityRotation)=
        RigNode(s,parent,path,floatArrayOf(x,0f,0f),q,one,true,activeSelf=active)
    private fun UnityAsset.animation(id:Long,rows:List<Map<String,Any>>,data:FloatArray,dense:Boolean=false)=
        add(id,74,"Motion",
            "m_ClipBindingConstant" to mapOf("genericBindings" to rows),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to mapOf(
                "m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
                "m_DenseClip" to mapOf("m_SampleArray" to if(dense)data else FloatArray(0),"m_CurveCount" to if(dense)rows.size else 0,
                    "m_SampleRate" to 1f,"m_BeginTime" to 0f),
                "m_ConstantClip" to mapOf("data" to if(dense)FloatArray(0) else data)))))
    private fun row(type:Int,key:Int,path:String="",script:Map<String,Any>?=null)=
        mapOf("typeID" to type,"path" to crc(path),"attribute" to key,"customType" to 0) +
            script?.let {mapOf("script" to it)}.orEmpty()
    private fun clip(name:String,from:Float=0f,duration:Float=4f,source:UnityObject?=null,offset:Float=0f,
                     pre:Float=0f,post:Float=0f,control:UnityObject?=null,controlSlot:UnityObject?=null)=
        DirectorClip(name,from,duration,offset,1f,0f,0f,source,"/fixture",
            control=control,controlAsset=controlSlot,preHold=pre,postHold=post)
    private fun body(source:UnityObject)=DirectorTrack("Body","角色",listOf(clip("body",source=source)),emptyList())
    private fun UnityAsset.script(id:Long,name:String,ns:String="UnityEngine.Timeline")=
        add(id,115,name,"m_ClassName" to name,"m_Namespace" to ns)

    @Test fun serializedTimelineOutputOrderIncludesMarkerMutedAndNestedButNeverShiftsUnresolved(){
        val a=archive("cab-ord")
        val b=archive("cab-sub","cab-ord")
        val x=a.assets.single();val y=b.assets.single()
        y.script(1,"MarkerTrack")
        x.script(2,"GroupTrack");x.script(3,"AnimationTrack");x.script(4,"ActivationTrack")
        y.add(90,114,"Child","m_Script" to ref(4,1))
        // Parent-child of the same exact class has no separate output slot.
        y.add(91,114,"Layer","m_Script" to ref(3,1))
        y.add(5,114,"Marker","m_Script" to ref(1))
        x.add(6,114,"Group","m_Script" to ref(2),"m_Children" to listOf(ref(8)))
        x.add(8,114,"Group Animation","m_Script" to ref(3))
        x.add(7,114,"Muted","m_Script" to ref(3),"m_Muted" to true)
        // Main CAB needs its own ref table for the children from another CAB.
        val root=y.add(9,114,"Timeline","m_Tracks" to listOf(ref(6,1),ref(7,1),ref(10)),"m_MarkerTrack" to ref(5))
        y.add(10,114,"Animation","m_Script" to ref(3,1),"m_Children" to listOf(ref(91),ref(90)))
        val lib=UnityLibrary(listOf(a,b))
        val outputs=lib.directorOutputSlots(root)
        assertEquals(listOf("cab-sub" to 5L,"cab-ord" to 7L,"cab-sub" to 10L,"cab-ord" to 8L,"cab-sub" to 90L),
            outputs.map {it.first})
        val sets=listOf(listOf(1 to "anim",4 to "go"),listOf(1 to "anim",4 to "go-conflict"))
        val common=matchLocalOutputs(outputs,sets){target,type->if(target.startsWith("anim"))type=="AnimationTrack" else type=="ActivationTrack"}
        assertEquals(mapOf(("cab-ord" to 7L) to "anim"),common)
        val malformed=y.add(11,114,"Bad","m_Tracks" to listOf(ref(6,1),ref(999),ref(7,1)))
        assertTrue(lib.directorOutputSlots(malformed).isEmpty())
    }

    @Test fun environmentFixturesUseBindingOrdinalIndependentClockGatesAndNoActorRootLeak(){
        val archive=archive("cab-fixture")
        val a=archive.assets.single()
        val nodes=listOf(rigNode("root",-1),rigNode("environment",0,active=false),rigNode("camera",1,active=false),
            rigNode("sun",1),rigNode("characterLight",1),rigNode("spots",1,active=false),rigNode("spot",5,x=3f),
            rigNode("fill",1))
        val refs=LocalLampLinks()
        fun put(n:Int,id:Long,type:Int,vararg fields:Pair<String,Any>):UnityObject =
            a.add(id,type,"Object",*fields).also {refs.visit(n,it)}
        put(2,21,20);put(3,31,108);put(4,42,95);put(4,41,114,"m_Enabled" to true)
        put(5,50,1);put(6,61,108);put(6,62,95);put(7,71,108);put(1,10,1)
        put(1,11,114,"m_Enabled" to true,"TimelineLight" to ref(31),"TimelineCamera" to ref(21),"TimelineCharLight" to ref(41))
        val set=mapOf("keyList" to intArrayOf(1,2,3),"valueList" to listOf(
            mapOf("localId" to 0L,"binding" to ref(62)),mapOf("localId" to 0L,"binding" to ref(50)),
            mapOf("localId" to 0L,"binding" to ref(42))))
        put(0,1,114,"exSkillCutInBindingData" to listOf(set))
        val director=put(0,2,114)
        put(0,3,320,"m_PlayableAsset" to ref(2),"m_ExposedReferences" to mapOf("m_References" to
            listOf(mapOf("first" to "existing","second" to ref(50)))))
        val activeController=a.add(88,114,"Control","prefabGameObject" to ref(0),"active" to true,
            "sourceGameObject" to mapOf("exposedName" to "existing","defaultValue" to ref(0)))
        val cFrame=clip("scenecontrol",.25f,3.5f,controlSlot=activeController)
        val powered=a.animation(100,listOf(row(108,crc("m_Intensity")),row(108,crc("m_Enabled"))),floatArrayOf(4f,1f))
        val rot=a.animation(101,listOf(row(4,2)),floatArrayOf(0f,.70710677f,0f,.70710677f))
        val empty=a.animation(102,emptyList(),FloatArray(0))
        val base=a.animation(103,listOf(row(4,1)),floatArrayOf(6f,0f,0f))
        val scene=linkedMapOf(3 to mapOf("m_Type" to 1,"m_Enabled" to false,"m_Intensity" to 1f,"m_Color" to rgb),
            6 to mapOf("m_Type" to 0,"m_Enabled" to false,"m_Intensity" to 0f,"m_Color" to rgb,
                "m_Range" to 5f,"m_InnerSpotAngle" to 24f,"m_SpotAngle" to 60f,"m_CullingMask" to mapOf("m_Bits" to (1 shl 7))),
            7 to mapOf("m_Type" to 1,"m_Enabled" to true,"m_Intensity" to 150f,"m_Color" to rgb))
        val lan=DirectorTrack("arbitrary name","灯光",listOf(clip("lamp",.75f,2f,powered)),emptyList(),120,
            sourceCab=a.name)
        val gate=DirectorTrack("not english","显隐",listOf(clip("activate",1f,1f)),emptyList(),121,sourceCab=a.name,activation=true)
        val char=DirectorTrack("hidden non-light animation","角色",listOf(clip("dir",source=rot)),emptyList(),122,sourceCab=a.name)
        val cut=DirectorAsset("fixture",listOf(body(base),lan,gate,char,DirectorTrack("control","特效",listOf(cFrame),emptyList())),
            "/synthetic",playable=director,outputSlots=listOf(
                ((a.name to 98L) to "MarkerTrack"),((a.name to 120L) to "AnimationTrack"),
                ((a.name to 121L) to "ActivationTrack"),((a.name to 122L) to "AnimationTrack")))
        val rig=NativeActor("fixture",nodes,emptyList(),emptyMap())
        val env=localDirectorLighting(nodes,UnityAnimation(rig,empty,mapOf(0 to 0)),2,emptyMap(),scene,mapOf(0 to 0),emptyList(),refs)
        val warnings=mutableListOf<String>()
        val plan=env.bind(cut){warnings+=it}
        assertTrue(warnings.toString(),warnings.isEmpty())
        assertEquals(setOf(lan,char),plan.tracks)
        for(seconds in listOf(.9f,1f,1.001f,1.999f,2f,1f)){
            val lights=requireNotNull(env.lights(0f,seconds,plan))
            assertEquals(1f,requireNotNull(lights.sun).intensity,0f)
            assertArrayEquals(floatArrayOf(-1f,0f,0f),lights.sun!!.direction.array(),1e-5f)
            if(seconds in 1f..<2f){
                val spot=lights.points.single()
                assertEquals(4f,spot.linear.x,0f)
                assertEquals(3f,spot.position.x,0f)
                assertTrue(spot.includes(7));assertFalse(spot.includes(8))
                assertEquals(cos(PI/6).toFloat(),requireNotNull(spot.spot).outer,1e-6f)
            }else assertTrue(lights.points.isEmpty())
        }
    }

    @Test fun localVolumeAppliesOnlyExactScriptAndHoldsEdgesOnRewind(){
        val archive=archive("cab-volume")
        val a=archive.assets.single()
        val script=a.script(10,"Volume","UnityEngine.Rendering")
        val impostor=a.script(11,"Other")
        val anim=a.animation(30,emptyList(),FloatArray(0))
        val bodySource=a.animation(31,listOf(row(4,1)),floatArrayOf(4f,0f,0f))
        val nodes=listOf(rigNode("host",-1),rigNode("volume",0))
        val rig=NativeActor("fixture",nodes,emptyList(),emptyMap())
        val stage=UnityAnimation(rig,anim,mapOf(0 to 0))
        val links=LocalLampLinks()
        links.visit(1,a.add(41,95,"Animator"))
        links.visit(0,a.add(40,320,"Director","m_SceneBindings" to listOf(mapOf("key" to ref(42),"value" to ref(41)))))
        val parameters=mapOf("mode" to 1f,"gaussianStart" to 0f,"gaussianEnd" to 15f)
        val volume=LocalDepthVolume(1,true,0f,.75f,parameters,a.name to script.id)
        val depth=LocalDirectorDepth(0,true,listOf(volume),nodes,stage,.1f,90f)
        fun selected(script:UnityObject):Pair<DirectorMotion,LocalLampPlan>{
            val rows=listOf(row(114,crc("weight"),script=ref(script.id)))
            val weights=a.animation(61,rows,floatArrayOf(.25f,.5f,.75f,1f),dense=true)
            val track=DirectorTrack("volume","后处理",listOf(clip("weight",1f,1f,weights,pre=.5f,post=.5f)),
                emptyList(),42L,sourceCab=a.name)
            val asset=DirectorAsset("Volume",listOf(body(bodySource),track),"/fixture")
            return DirectorMotion(asset,rig,emptyMap()) to buildLampPlan(asset,nodes,emptyMap(),links,{},volumes=depth.volumeScripts)
        }
        val (motion,plan)=selected(script)
        assertEquals(emptySet<Int>(),plan.unsupported)
        for((t,w) in listOf(.49f to .75f,.5f to .25f,1f to .25f,1.5f to .375f,2.5f to .5f,2.51f to .75f,.5f to .25f)){
            val frame=requireNotNull(depth.frame(motion,t,0f,plan))
            assertEquals(10f*(1f-w),frame.start,1e-5f)
        }
        val (wrong,rejected)=selected(impostor)
        assertEquals(setOf(1),rejected.unsupported)
        assertNull(depth.frame(wrong,1.5f,0f,rejected))
    }

    @Test fun opticalInputsAreFiniteBoundedAndDisabledModeCannotInventBlur(){
        assertNull(localDepthFrame(mapOf("mode" to 0f),.1f,100f))
        assertNull(localDepthFrame(mapOf("mode" to 1f),Float.NaN,100f))
        assertNull(localDepthFrame(mapOf("mode" to 2f,"aperture" to Float.POSITIVE_INFINITY),.1f,100f))
        assertNull(localDepthFrame(mapOf("mode" to 2f,"focusDistance" to .1f,"focalLength" to 300f),.1f,100f))
        val gaussian=requireNotNull(localDepthFrame(mapOf("mode" to 1f,"gaussianEnd" to 2f,"gaussianStart" to 5f,
            "gaussianMaxRadius" to 99f),.1f,100f))
        assertEquals(5f,gaussian.end,0f)
        assertEquals(1.5f,gaussian.radius,0f)
        val bokeh=requireNotNull(localDepthFrame(mapOf("mode" to 2f,"focusDistance" to .9f,"focalLength" to 135f,
            "aperture" to 2.8f,"bladeCount" to 100f),.1f,100f))
        assertEquals(9,bokeh.blades)
        assertTrue(bokeh.coefficient>0f && bokeh.coefficient.isFinite())
    }

    @Test fun authoredInstancesFollowTheSameActorAndTimeOnStage(){
        val a=archive("cab-copy-shared").assets.single()
        val objectSource=a.add(1,1,"Control Prefab")
        val slot=a.add(2,114,"Control")
        val bodyFrame=a.animation(9,listOf(row(4,1,"bone_root/Bip001 Head"),row(4,1,"bone_root/Bip001 Pelvis"),
            row(4,1,"bone_root/Bip001 L Hand")),floatArrayOf(5f,0f,0f,0f,1f,0f,0f,0f,4f))
        fun actor(n:String,wrapped:Boolean=false,material:String="cab-mat:19",origin:String="JP"):NativeActor {
            val prefix=if(wrapped)"control/" else ""
            val root=if(wrapped)1 else 0
            val nodes=(if(wrapped)listOf(rigNode("control",-1)) else emptyList())+listOf(
                rigNode(n,root-1,prefix+n),rigNode("bone_root",root,prefix+n+"/bone_root"),
                rigNode("Bip001 Head",root+1,prefix+n+"/bone_root/Bip001 Head"),
                rigNode("Bip001 Pelvis",root+1,prefix+n+"/bone_root/Bip001 Pelvis"),
                rigNode("Bip001 L Hand",root+1,prefix+n+"/bone_root/Bip001 L Hand"),
                rigNode("body",root,prefix+n+"/body"))
            val mesh=RigMesh(root+5,FloatArray(9),FloatArray(6),FloatArray(0),IntArray(0),intArrayOf(root+2,root+3,root+4),
                emptyList(),listOf(RigPart(intArrayOf(0,1,2),RigTexture(1,1,4,ByteArray(4)),floatArrayOf(1f,1f,1f,1f),0f,
                    jpMaterial=material,nativeRenderer=137)),sourceSkin=a.name to 7L)
            return NativeActor(n,nodes,listOf(mesh),emptyMap(),origin=origin)
        }
        val source=actor("original")
        val primary=DirectorMotion(DirectorAsset("primary",listOf(body(bodyFrame)),"/fixture"),source,emptyMap())
        fun child(x:Int,rig:NativeActor):BoundCutActor {
            val lane=body(bodyFrame).copy(clips=listOf(clip("nested",.5f,3f,bodyFrame)))
            val motion=DirectorMotion(DirectorAsset("nested",listOf(lane),"/nested"),rig,emptyMap(),rig.pathMap(1))
            return BoundCutActor(clip("copy "+x,1f,2f,control=objectSource,controlSlot=slot),motion,rig,listOf(
                listOf(clip("show",1.5f,.25f),clip("show again",2.1f,.4f))),1)
        }
        val rejected=listOf(child(0,actor("projected",true,material="cab-projection:20")),child(1,actor("peer",true,origin="CN")))
        val keep=(2..5).map {child(it,actor("independent-"+it,true))}
        val candidates=rejected+keep
        val copies=primary.eligibleLocalCopies(candidates)
        assertEquals(keep,copies.map {it.embedded})
        assertTrue(copies.all {it.owner===primary && it.parts.map {part->part.at to part.end}==listOf(1.5f to 1.75f,2.1f to 2.5f)})
        primary.localControls=BoundCutControls(copies=copies)
        val selected=actor("selected")
        val stage=LocalDirectorStage()
        val host=StageMember(RigPlayback(selected,source,primary))
        val active=stage.members(listOf(host),1.6f)
        assertEquals(5,active.size)
        assertTrue(active.all {it.playback.actor===selected && it.playback.edits===host.playback.edits && it.place===host.place})
        assertEquals(listOf(host),stage.members(listOf(host),1.75f))
        assertEquals(5,stage.members(listOf(host),2.2f).size)
        assertEquals(listOf(host),stage.members(listOf(host),primary.duration))
        assertEquals(active,stage.members(listOf(host),1.6f))
    }

    @Test fun stationaryParticlesUseNativeResolvedMaterialAndExactScheduleOnRewind(){
        val archive=archive("cab-particle")
        val a=archive.assets.single()
        fun status(value:Int)=mapOf("val" to value,"name" to "")
        val blend=mapOf("srcBlend" to status(5),"destBlend" to status(10),"srcBlendAlpha" to status(1),"destBlendAlpha" to status(10),
            "blendOp" to status(0),"blendOpAlpha" to status(0))
        val pass=mapOf("rtBlend0" to blend,"zTest" to status(4),"zWrite" to status(0),"m_Name" to "Forward")
        a.add(1,48,"Unlit","m_ParsedForm" to mapOf("m_Name" to "Universal Render Pipeline/Particles/Unlit",
            "m_SubShaders" to listOf(mapOf("m_Passes" to listOf(mapOf("m_State" to pass)))),
            "m_PropInfo" to mapOf("m_Props" to emptyList<Any>())))
        a.add(2,28,"Tex","m_Width" to 1,"m_Height" to 1,"m_TextureFormat" to 4,"m_ColorSpace" to 1,
            "m_StreamData" to mapOf("size" to 0),"image data" to byteArrayOf(-1,-1,-1,-1),
            "m_TextureSettings" to mapOf("m_WrapU" to 1,"m_WrapV" to 1,"m_FilterMode" to 1))
        fun pair(k:String,v:Any)=mapOf("first" to k,"second" to v)
        a.add(3,21,"Material","m_Shader" to ref(1),"m_CustomRenderQueue" to -1,"m_ValidKeywords" to listOf("_SURFACE_TYPE_TRANSPARENT"),
            "m_SavedProperties" to mapOf("m_TexEnvs" to listOf(pair("_BaseMap",mapOf("m_Texture" to ref(2),
                "m_Scale" to mapOf("x" to 1f,"y" to 1f),"m_Offset" to mapOf("x" to 0f,"y" to 0f)))),
                "m_Colors" to listOf(pair("_BaseColor",rgb)),"m_Floats" to listOf(pair("_Surface",1f))))
        val r=a.add(4,199,"Renderer","m_Enabled" to true,"m_RenderMode" to 0,"m_RenderAlignment" to 0,
            "m_Materials" to listOf(ref(3)),"m_SortingOrder" to 2,"m_SortingFudge" to 1f,
            "m_Pivot" to mapOf("x" to 0f,"y" to 0f,"z" to 0f))
        val initial=mapOf("startSpeed" to 0f,"gravityModifier" to 0f,"rotation3D" to false,"randomizeRotationDirection" to false,
            "startLifetime" to .5f,"maxNumParticles" to 5,"startSize" to 2f,"startRotation" to 0f,
            "startColor" to mapOf("minMaxState" to 0,"maxColor" to rgb))
        val bursts=listOf(mapOf("countCurve" to 2f,"cycleCount" to 1,"time" to .25f,"probability" to 1f))
        val emission=mapOf("enabled" to true,"rateOverDistance" to 0f,"rateOverTime" to 2f,"m_Bursts" to bursts)
        val fields=mapOf("prewarm" to false,"simulationSpeed" to 1f,"startDelay" to .25f,"lengthInSec" to 1f,"looping" to false,
            "InitialModule" to initial,"EmissionModule" to emission,"scalingMode" to 0,"simulationSpace" to 0)
        val window=clip("effects",1f,2f,offset=.25f)
        val matrix=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val reader=LocalParticleMaterials(UnityLibrary(listOf(archive)))
        fun read(src:Map<String,Any>,renderer:Map<String,Any> = r.fields(),anchor:LocalParticleAnchor=LocalParticleAnchor.Actor(2))=
            LocalParticleEmitter.read(window,anchor,7,src,r,renderer,matrix,one,reader)
        val fx=requireNotNull(read(fields))
        assertEquals(4,fx.material.image.format)
        assertTrue(fx.material.srgb)
        assertEquals(5,fx.material.source);assertEquals(10,fx.material.destination)
        fun counts(t:Float)=buildList {fx.images(t){add(it.count)}}
        val warm=requireNotNull(read(fields+mapOf("prewarm" to true,"looping" to true,"startDelay" to 0f)))
        fun warmed(t:Float)=buildList {warm.images(t){add(it.count)}}
        assertEquals(listOf(1,2),warmed(1f))
        assertEquals(warmed(1f),warmed(2f))
        assertTrue(warmed(.99f).isEmpty())
        assertEquals(listOf(1,2),warmed(1f))
        assertTrue(counts(1.24f).isEmpty())
        assertEquals(listOf(2),counts(1.25f))
        assertEquals(listOf(2,1),counts(1.5f))
        assertEquals(listOf(1),counts(1.75f))
        assertTrue(counts(3f).isEmpty())
        assertEquals(listOf(2),counts(1.25f))
        assertNull(read(fields,r.fields()+("m_Materials" to listOf(ref(0)))))
        assertThrows(IllegalArgumentException::class.java){read(fields+("NoiseModule" to mapOf("enabled" to true)))}
        assertThrows(IllegalArgumentException::class.java){read(fields+("simulationSpace" to 1))}
        assertThrows(LocalParticleBudget::class.java){read(fields+("EmissionModule" to (emission+("rateOverTime" to 200f))))}
    }

    @Test fun cafeBurstsDetachAtBirthAndRewindToTheSamePositions(){
        val archive=archive("cab-cafe-fx")
        val a=archive.assets.single()
        fun fixed(v:Int)=mapOf("val" to v,"name" to "<noninit>")
        val blend=mapOf("srcBlend" to fixed(5),"destBlend" to fixed(10),"srcBlendAlpha" to fixed(5),
            "destBlendAlpha" to fixed(10),"blendOp" to fixed(0),"blendOpAlpha" to fixed(0))
        val pass=mapOf("rtBlend0" to blend,"zTest" to fixed(4),"zWrite" to fixed(0))
        a.add(1,48,"FX","m_ParsedForm" to mapOf("m_Name" to "DSFX/FX_SHADER_AlphaBlend_0",
            "m_SubShaders" to listOf(mapOf("m_Passes" to listOf(mapOf("m_State" to pass)))),
            "m_PropInfo" to mapOf("m_Props" to emptyList<Any>())))
        a.add(2,28,"Tex","m_Width" to 1,"m_Height" to 1,"m_TextureFormat" to 4,"m_ColorSpace" to 1,
            "m_StreamData" to mapOf("size" to 0),"image data" to byteArrayOf(-1,-1,-1,-1),
            "m_TextureSettings" to mapOf("m_WrapU" to 1,"m_WrapV" to 1,"m_FilterMode" to 1))
        fun pair(k:String,v:Any)=mapOf("first" to k,"second" to v)
        a.add(3,21,"Material","m_Shader" to ref(1),"m_CustomRenderQueue" to -1,
            "m_SavedProperties" to mapOf("m_TexEnvs" to listOf(pair("_Texture",mapOf("m_Texture" to ref(2),
                "m_Scale" to mapOf("x" to 1f,"y" to 1f),"m_Offset" to mapOf("x" to 0f,"y" to 0f)))),
                "m_Colors" to listOf(pair("_Color",rgb)),"m_Floats" to listOf(pair("_Multiply",1f),
                    pair("_Custom_Data_Offset_Use",0f),pair("_RGBRGBA",0f))))
        fun xyz(v:Float)=mapOf("x" to v,"y" to v,"z" to v)
        val r=a.add(4,199,"Renderer","m_Enabled" to true,"m_RenderMode" to 1,"m_RenderAlignment" to 0,
            "m_Materials" to listOf(ref(3),ref(0)),"m_SortingOrder" to 0,"m_SortingFudge" to 0f,"m_Pivot" to xyz(0f),
            "m_VelocityScale" to 0f,"m_CameraVelocityScale" to 0f,"m_LengthScale" to -2f)
        val initial=mapOf("startSpeed" to 2f,"gravityModifier" to .1f,"rotation3D" to false,"randomizeRotationDirection" to 0f,
            "startLifetime" to .5f,"maxNumParticles" to 5,"startSize" to mapOf("minMaxState" to 3,"minScalar" to .1f,"scalar" to .4f),
            "startRotation" to 0f,"startColor" to mapOf("minMaxState" to 0,"maxColor" to rgb))
        val bursts=listOf(mapOf("countCurve" to 2f,"cycleCount" to 1,"time" to .25f,"probability" to 1f))
        val shape=mapOf("enabled" to true,"type" to 4,"angle" to 0f,"m_Position" to xyz(0f),"m_Rotation" to xyz(0f),
            "m_Scale" to xyz(1f),"randomDirectionAmount" to 0f,"randomPositionAmount" to 0f,"sphericalDirectionAmount" to 0f,
            "radius" to mapOf("value" to 0f,"mode" to 0),"radiusThickness" to 1f)
        val fields=mapOf("prewarm" to false,"simulationSpeed" to 2f,"startDelay" to .25f,"lengthInSec" to 1f,"looping" to false,
            "InitialModule" to initial,"ShapeModule" to shape,"scalingMode" to 0,"moveWithTransform" to 0,"randomSeed" to 421,
            "EmissionModule" to mapOf("enabled" to true,"rateOverDistance" to 0f,"rateOverTime" to 0f,"m_Bursts" to bursts))
        val window=clip("effects",1f,2f,offset=.125f).copy(speed=2f)
        val model=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val fx=requireNotNull(LocalParticleEmitter.read(window,LocalParticleAnchor.Actor(0),0,fields,r,r.fields(),model,one,
            LocalParticleMaterials(UnityLibrary(listOf(archive))),cafe=true))
        assertTrue(fx.material.redMask)
        fun frame(t:Float)=buildList {
            fx.images(t){
                assertEquals(1.0625f,it.birth,0f)
                val center=FloatArray(3)
                val motion=requireNotNull(it.flight)
                motion.advance(model,center,it.elapsed)
                assertEquals(-2f,motion.stretch,0f)
                add(listOf(center[1],center[2],it.sizeX))
            }
        }
        assertTrue(frame(1.06f).isEmpty())
        val at=frame(1.125f)
        assertEquals(2,at.size)
        assertTrue(at.all { it[0]<0f && it[2] in 0.1f..0.4f })
        assertEquals(.5f,at.first()[1],.00001f)
        assertTrue(frame(1.1875f).isEmpty())
        assertEquals(at,frame(1.125f))
    }
}
