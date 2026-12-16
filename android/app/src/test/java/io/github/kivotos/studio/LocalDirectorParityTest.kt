package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Tiny synthetic Unity objects. No game files, device, network or Android mocks required. */
class LocalDirectorParityTest {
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
    private fun UnityAsset.prefab(id:Long,name:String,slots:List<Map<String,Any>>):UnityObject {
        val root=add(id,1,name,"m_Component" to listOf(component(id+1)))
        add(id+1,4,"","m_Children" to listOf(ref(id+2)))
        add(id+2,4,"","m_GameObject" to ref(id+3),"m_Children" to emptyList<Any>())
        add(id+3,1,"Panel","m_Component" to listOf(component(id+2),component(id+4)))
        add(id+4,137,"","m_Materials" to slots)
        return root
    }

    @Test fun nullSlotExceptionsFollowOnlySelectedControlAndRejectAmbiguousPaths(){
        val root=archive("cab-main","cab-aux")
        val dependency=archive("cab-aux")
        val asset=dependency.assets.single()
        val empty=asset.prefab(10,"Band",listOf(ref(0),ref(0)))
        val nonEmpty=asset.prefab(20,"Band",listOf(ref(23423)))
        val mixed=asset.prefab(30,"Mixed",listOf(ref(0),ref(1)))
        val external=asset.prefab(40,"External",listOf(ref(0,1)))
        val unselected=asset.prefab(50,"OtherCut",listOf(ref(0)))
        val lib=UnityLibrary(listOf(root)){cab->assertEquals("cab-aux",cab);dependency}
        assertSame(empty,lib.resolve(root.assets.single(),ref(10,1)))
        assertFalse(lib.assets.containsKey("cab-aux"))
        assertEquals(listOf("Band/Panel"),authoredEmptyMaterialPaths(lib,listOf(empty,mixed,external)))
        assertTrue(authoredEmptyMaterialPaths(lib,listOf(empty,nonEmpty)).isEmpty())
        assertTrue(authoredEmptyMaterialPaths(lib,listOf(nonEmpty,empty)).isEmpty())
        assertEquals(listOf("OtherCut/Panel"),authoredEmptyMaterialPaths(lib,listOf(unselected)))
    }

    @Test fun directorDependenciesRespectTheCatalogButPreferLikelyAnimationOwners(){
        val mesh="actor-meshes-local.bundle"
        val foreign="peer-prefabs-extra.bundle"
        val anim="scene-animationclips-local.bundle"
        val extra="other-asset.bundle"
        val groups=listOf(listOf(extra,foreign,mesh),listOf(anim,foreign))
        assertEquals(listOf(mesh,foreign,anim,extra),directorDependencyCandidates(listOf(mesh),groups))
    }

    @Test fun largeCatalogKeepsCaseInsensitiveSuffixAndFirstAuthoredMatch(){
        val bulk=(0 until 214).map {"/AddressableAsset/Cafe/Chair"+it+".prefab"}
        val single="/Chair0.prefab"
        for(paths in listOf(listOf(single)+bulk,bulk+single,bulk+"air1.prefab",listOf("air1.prefab")+bulk)){
            val matcher=UnityAddressSuffixes(paths)
            for(asset in bulk.map {"Assets/"+it.lowercase()}+
                listOf("Other/Chair0.prefab","Other/CHAIR1.PREFAB","Chair1.prefab","Assets/Cafe/Chair1234.prefab")){
                val expected=paths.firstOrNull {asset.endsWith(it,true)}
                assertEquals(expected,matcher.match(asset))
                if(expected!=null){
                    assertTrue(matcher.mayMatch(asset))
                    assertTrue(matcher.mayMatch(asset.substringAfterLast('/')))
                }
            }
        }
    }

    @Test fun splitDirectorNamesDiscoverTheirExactLocalOwnerAndRejectChildOnlyLanes(){
        val owners=mapOf("ch0229" to "ch0229_cutin_01","ch0294" to "ch0294_cutin_02",
            "ch0331" to "ch0331_excutin","ch0304" to "ch0304_ex01_motion_cutin01",
            "ch0222" to "ch0222_exs_cutin","ch0322" to "sm032201_ch0322_motion_cutin",
            "ch0058" to "ex_ch0058_ex1_cutin","moe_original" to "moe_ex1_cutin")
        val region=GameRegion.CHINA
        val files=owners.flatMap {(key,label)->listOf(
            GameBundle(region,"character-$key-_mxload-prefabs-0.bundle",32),
            GameBundle(region,"$label-_mxload-timelines-0.bundle",32),
            GameBundle(region,"character-$key-_mxload-animationclips-0.bundle",32))}
        val catalog=GameCatalog(region,files)
        assertEquals(owners.keys.sorted(),catalog.localDirectorKeys())
        owners.forEach {(key,label)->
            val matches=localDirectorBundles(catalog,key)
            assertTrue(matches.any {it.name.startsWith("$label-_mxload-timelines-")})
            assertTrue(matches.any {it.name.startsWith("character-$key-_mxload-animationclips-")})
            assertTrue(DirectorAsset(label,emptyList(),"/Character/Timeline/$label.playable").isMainCut())
            assertFalse(DirectorAsset("${label}_Piano",emptyList(),"/Character/Timeline/${label}_Piano.playable").isMainCut())
        }
    }

    private fun UnityAsset.clip(id:Long,name:String,property:Int,values:FloatArray,
                                events:List<Map<String,Any>> = emptyList(),duration:Float=4f):UnityObject {
        val bindings=listOf(mapOf("typeID" to 4,"attribute" to property,"path" to 0,"customType" to 0))
        val data=mapOf("m_StreamedClip" to mapOf("data" to IntArray(0),"curveCount" to 0),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 30f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to values))
        return add(id,74,name,"m_ClipBindingConstant" to mapOf("genericBindings" to bindings),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to duration,"m_Clip" to mapOf("data" to data)),
            "m_Events" to events)
    }
    private val actor=NativeActor("test",listOf(RigNode("root",-1,"root",FloatArray(3),identityRotation,
        floatArrayOf(1f,1f,1f),true)),emptyList(),emptyMap())
    private fun lane(vararg clips:DirectorClip)=DirectorTrack("Body","角色",clips.toList(),emptyList())

    @Test fun overlappingClipsBlendWithoutRestLeakAndIndependentTracksKeepBodyMotion(){
        val asset=archive("cab-a").assets.single()
        val a=asset.clip(1,"A",1,floatArrayOf(10f,0f,0f))
        val b=asset.clip(2,"B",1,floatArrayOf(20f,0f,0f))
        val s=asset.clip(3,"Scale",3,floatArrayOf(2f,3f,4f))
        val motion=DirectorMotion(DirectorAsset("Test",listOf(
            lane(DirectorClip("A",0f,2f,0f,1f,0f,1f,a,"/1"),DirectorClip("B",1f,2f,0f,1f,1f,0f,b,"/2")),
            lane(DirectorClip("Scale",0f,3f,0f,1f,0f,0f,s,"/3"))),"/test"),actor,emptyMap())
        fun at(t:Float)=motion.sample(actor.nodes,t).single()
        assertEquals(10f,at(.5f).position[0],1e-6f)
        assertEquals(15f,at(1.5f).position[0],1e-6f)
        assertArrayEquals(floatArrayOf(2f,3f,4f),at(1.5f).scale,1e-6f)
        assertEquals(20f,at(3f).position[0],1e-6f)
        assertEquals(15f,at(1.5f).position[0],1e-6f)
        assertArrayEquals(FloatArray(3),actor.nodes.single().position,0f)
    }

    @Test fun trimmedNestedDirectorPreservesItsClockFadesAndPriorMouthCueOnRewind(){
        val source=archive("cab-main").assets.single().clip(1,"Body",1,FloatArray(3),listOf(
            mapOf("time" to .3f,"functionName" to "SetMouthTile","intParameter" to 603),
            mapOf("time" to .9f,"functionName" to "SetHorizontallyFlippedMouthTile","intParameter" to 401),
            mapOf("time" to 1.25f,"functionName" to "SetMouthTileToDefault"),
            mapOf("time" to 2.5f,"functionName" to "SetMouthTile","intParameter" to 500)))
        val parent=DirectorClip("Control",4f,1f,1.5f,2f,0f,0f,null,"/ctl")
        val child=DirectorClip("Child",1f,4f,.5f,.5f,1f,0f,source,"/body")
        val nested=requireNotNull(child.within(parent))
        assertEquals(.5f,nested.weight(4f),1e-6f)
        assertEquals(child.local(parent.local(4.92f)),nested.local(4.92f),1e-6f)
        val motion=DirectorMotion(DirectorAsset("Test",listOf(lane(nested)),"/test"),actor,emptyMap())
        assertNull(motion.mouthTile(3.9f))
        assertEquals(603,motion.mouthTile(4f))
        assertEquals(-401,motion.mouthTile(4.2f))
        assertNull(motion.mouthTile(4.92f))
        assertEquals(603,motion.mouthTile(4f))
        assertNull(child.within(parent.copy(offset=6f)))
        assertNull(child.within(parent.copy(speed=0f)))
    }

    private fun UnityAsset.catalog(vararg names:Pair<String,Long>){
        add(1000,142,"Container","m_Container" to names.map {(name,id)->
            mapOf("first" to "/Character/Timeline/$name.playable","second" to mapOf("asset" to ref(id)))
        })
    }
    private fun entry(slot:Long,length:Float)=mapOf("m_Asset" to ref(slot),"m_DisplayName" to "Segment",
        "m_Start" to 0f,"m_Duration" to length,"m_ClipIn" to 0f,"m_TimeScale" to 1f,
        "m_EaseInDuration" to 0f,"m_EaseOutDuration" to 0f)

    @Test fun sameNamedExternalControlsKeepTheirOwnChildDirectorsAndHandoffFrame(){
        val root=archive("cab-parent","cab-child")
        val deps=archive("cab-child")
        val parent=root.assets.single()
        parent.catalog("Test_EX1_CutIn" to 1L)
        parent.add(1,114,"Test","m_Tracks" to listOf(ref(2),ref(3)))
        parent.add(2,114,"Recorded","m_Clips" to emptyList<Any>(),"m_Muted" to true,
            "m_InfiniteClip" to ref(4),"m_Children" to emptyList<Any>())
        parent.add(3,114,"Control Track","m_Children" to emptyList<Any>(),
            "m_Clips" to listOf(entry(5,2f),entry(6,2f)+("m_Start" to 2f)))
        parent.clip(4,"Test_Cam",1,FloatArray(3))
        for(i in 1..2){
            val base=i*100L
            parent.add(4L+i,114,"Control","prefabGameObject" to ref(base,1))
            with(deps.assets.single()){
                add(base,1,"Twin","m_Component" to listOf(component(base+1)))
                add(base+1,4,"","m_Children" to listOf(ref(base+2)))
                add(base+2,4,"","m_GameObject" to ref(base+3),"m_Children" to emptyList<Any>())
                add(base+3,1,"Child","m_Component" to listOf(component(base+2),component(base+4)))
                add(base+4,320,"","m_PlayableAsset" to ref(base+5))
                add(base+5,114,"","m_Tracks" to listOf(ref(base+6)))
                add(base+6,114,"Animation Track","m_Children" to emptyList<Any>(),
                    "m_Clips" to listOf(entry(base+7,2f)))
                add(base+7,114,"","m_Clip" to ref(base+8))
                clip(base+8,"Test_Exs_Cutin_$i",1,floatArrayOf(i.toFloat(),0f,0f))
            }
        }
        val cut=localDirectors(UnityLibrary(listOf(root)){deps}).single()
        assertEquals(1,cut.cameraClips.size)
        assertEquals(2,cut.performers.size)
        assertEquals(listOf("Test_Exs_Cutin_1","Test_Exs_Cutin_2"),cut.performers.map {it.clips.single().animation?.name})
        val motion=DirectorMotion(cut,actor,emptyMap())
        for(t in listOf(0f,1.999f,2f,3.8f,4f,1.999f)){
            assertEquals(if(t<2f)1f else 2f,motion.sample(actor.nodes,t).single().position[0],1e-6f)
        }
    }

    // A local, authored control prefab with an Animator, ordinary textured
    // renderer, activation window, and a same-pathID binding in another CAB.
    private enum class Override { NONE, INHERITED, MUTED, MASKED, DISABLED_MASK, CUSTOM, BROKEN, REVERSE_BINDING, COLOR, ROOT_ON, ROOT_OFF }
    private fun localPanel(exposed:String="",material:Long=18L,update:Boolean=true,
                           repeat:Boolean=false,asMainRole:Boolean=false,layer:Override=Override.NONE):DirectorMotion {
        val root=archive("cab-host","cab-panel")
        val panel=archive("cab-panel","unity default resources","cab-timeline","cab-decoy")
        val timeline=archive("cab-timeline")
        val decoy=archive("cab-decoy")
        with(root.assets.single()){
            catalog("Test_EX1_CutIn" to 1L)
            add(1,114,"Root","m_Tracks" to listOf(ref(2),ref(3)))
            add(2,114,"Body","m_Children" to emptyList<Any>(),"m_Clips" to listOf(entry(4,6f)))
            val segment=entry(6,3f)+mapOf("m_Start" to 1f,"m_ClipIn" to .5f,"m_TimeScale" to 2f)
            val controls=if(repeat)listOf(segment,segment+("m_Start" to 1.5f)) else listOf(segment)
            add(3,114,"Control","m_Children" to emptyList<Any>(),"m_Clips" to controls)
            add(4,114,"","m_Clip" to ref(5))
            clip(5,"Test_Body",1,FloatArray(3),duration=6f)
            add(6,114,"Control","prefabGameObject" to ref(10,1),"updateDirector" to update,
                "sourceGameObject" to mapOf("defaultValue" to ref(0),"exposedName" to exposed),"active" to true)
        }
        with(panel.assets.single()){
            fun vec(x:Float=0f,y:Float=0f,z:Float=0f)=mapOf("x" to x,"y" to y,"z" to z)
            fun transformAt(id:Long,owner:Long,parent:Long,offset:Float,children:List<Map<String,Any>>) {
                add(id,4,"","m_GameObject" to ref(owner),"m_Father" to ref(parent),"m_Children" to children,
                    "m_LocalPosition" to vec(offset),"m_LocalScale" to vec(1f,1f,1f),
                    "m_LocalRotation" to (vec()+("w" to 1f)))
            }
            add(10,1,"Companion","m_Component" to listOf(component(11),component(12)))
            transformAt(11,10,0,7f,listOf(ref(14)))
            val overrides=when(layer){
                Override.BROKEN->listOf(mapOf("key" to ref(26,2),"value" to ref(999)))
                Override.REVERSE_BINDING->listOf(mapOf("key" to ref(26,2),"value" to ref(15)))
                else->emptyList()
            }
            add(12,320,"","m_PlayableAsset" to ref(20,2),"m_SceneBindings" to overrides+listOf(
                mapOf("key" to ref(21,3),"value" to ref(15)),
                mapOf("key" to ref(21,2),"value" to ref(15)),
                mapOf("key" to ref(22,2),"value" to ref(13))))
            add(13,1,"Prop","m_Component" to listOf(component(14),component(15),component(16),component(17)))
            transformAt(14,13,11,4f,emptyList())
            add(15,95,"","m_GameObject" to ref(13))
            add(16,33,"","m_Mesh" to ref(10210,1))
            add(17,23,"","m_Enabled" to true,"m_Materials" to listOf(ref(material)))
            val colors=if(layer!=Override.COLOR)emptyList() else listOf(mapOf("first" to "_Color",
                "second" to mapOf("r" to .8f,"g" to .5f,"b" to .3f,"a" to .6f)))
            add(18,21,"Panel","m_Shader" to ref(42),"m_SavedProperties" to mapOf(
                "m_Colors" to colors,"m_TexEnvs" to listOf(
                    mapOf("first" to "_MainTex","second" to mapOf("m_Texture" to ref(19))))))
            add(19,28,"Pixel","m_Width" to 1,"m_Height" to 1,"m_TextureFormat" to 4,
                "m_StreamData" to mapOf("size" to 0),"image data" to byteArrayOf(10,20,30,-1))
        }
        val child=timeline.assets.single()
        child.add(20,114,"Child","m_Tracks" to listOf(ref(21),ref(22)))
        val children=if(layer==Override.NONE)emptyList() else listOf(ref(26))
        child.add(21,114,"Motion","m_Children" to children,"m_TrackOffset" to 0,"m_Clips" to listOf(entry(23,7f)))
        if(layer!=Override.NONE){
            val attr=if(layer==Override.CUSTOM)"m_Unrelated" else "m_TrackOffset"
            child.add(26,114,"Layer",attr to 0,"m_Children" to emptyList<Any>(),"m_Muted" to (layer==Override.MUTED),
                "m_ApplyAvatarMask" to (layer!=Override.DISABLED_MASK),
                "m_AvatarMask" to ref(if(layer in listOf(Override.MASKED,Override.DISABLED_MASK,Override.ROOT_ON,Override.ROOT_OFF))29 else 0),
                "m_Clips" to listOf(entry(27,1f)+("m_Start" to 1.5f)))
            child.add(27,114,"","m_Clip" to ref(28))
            if(layer==Override.ROOT_ON || layer==Override.ROOT_OFF)
                child.add(29,319,"Mask","m_Elements" to listOf(element("",if(layer==Override.ROOT_ON)1f else 0f)))
            if(layer==Override.COLOR)child.colors(28,listOf(colorChannel("_Color",7,23)),floatArrayOf(.2f))
            else child.clip(28,"Override",1,floatArrayOf(9f,0f,0f),duration=1f)
        }
        child.add(22,114,"Toggle","m_PostPlaybackState" to 3,"m_Children" to emptyList<Any>(),
            "m_Clips" to listOf(entry(24,2f)+("m_Start" to 1f)))
        child.add(23,114,"","m_Clip" to ref(25))
        child.add(24,114,"Activation")
        val anim=child.clip(25,"Panel_Open",1,floatArrayOf(2f,0f,0f),listOf(mapOf(
            "time" to 1.5f,"functionName" to "SetMouthTile","intParameter" to 101)),duration=7f)
        decoy.assets.single().add(21,114,"Decoy")
        val lib=UnityLibrary(listOf(root)){cab->when(cab){
            "cab-panel"->panel;"cab-timeline"->timeline;"cab-decoy"->decoy;else->null
        }}
        var cut=localDirectors(lib).single()
        if(asMainRole)cut=cut.copy(performers=listOf(lane(DirectorClip(
            "Main",1f,3f,0f,1f,0f,0f,anim,"cab-timeline/25"))))
        return DirectorMotion(cut,actor,emptyMap()).also {it.bindLocalControls(lib,"CHINA/73")}
    }

    private fun element(path:String,weight:Float)=mapOf("m_Path" to path,"m_Weight" to weight)

    @Test fun localAvatarMaskUsesExternalPPtrExactPathsAndOriginalCurveColumns(){
        val root=archive("cab-main","cab-masks")
        val other=archive("cab-masks")
        val a=root.assets.single()
        val skeleton=listOf(actor.nodes.single(),
            actor.nodes.first().copy(name="L",parent=0,path="root/L"),
            actor.nodes.first().copy(name="Hand",parent=1,path="root/L/Hand"),
            actor.nodes.first().copy(name="R",parent=0,path="root/R"),
            actor.nodes.first().copy(name="Hand",parent=3,path="root/R/Hand"))
        val body=NativeActor("Mask",skeleton,emptyList(),emptyMap())
        val paths=body.pathMap(0)
        val rows=skeleton.indices.map {i->mapOf("path" to paths.keys.single {paths[it]==i},
            "typeID" to 4,"attribute" to 1,"customType" to 0)}
        fun positions(x:Float)=FloatArray(skeleton.size*3){i->if(i%3==0)x+i/3 else 0f}
        val base=a.colors(1,rows,positions(10f))
        a.colors(2,rows,positions(30f))
        a.add(3,114,"","m_Clip" to ref(2))
        // An object with exactly the same pathID in the wrong CAB is a decoy.
        a.add(4,319,"Mask","m_Elements" to listOf(element("",1f)))
        other.assets.single().add(4,319,"Mask","m_Elements" to listOf(
            element("",0f),element("L",0f),element("L/Hand",1f),element("R",1f),element("R/Hand",0f)))
        val override=a.add(5,114,"Upper","m_Children" to emptyList<Any>(),
            "m_Clips" to listOf(entry(3,2f)+mapOf("m_Start" to 1f,"m_EaseInDuration" to 1f)),
            "m_AvatarMask" to ref(4,1),"m_ApplyAvatarMask" to 1)
        val lib=UnityLibrary(listOf(root)){assertEquals("cab-masks",it);other}
        val masked=requireNotNull(lib.readDirectorTrack(override))
        val under=lane(DirectorClip("Under",0f,5f,0f,1f,0f,0f,base,"/1"))
        val motion=DirectorMotion(DirectorAsset("Test",listOf(under,masked),"/test"),body,emptyMap())
        assertTrue(motion.controlWarnings.toString(),motion.controlWarnings.isEmpty())
        fun sample(t:Float)=motion.sample(skeleton,t).map {it.position[0]}
        assertEquals(listOf(10f,11f,12f,13f,14f),sample(.9f))
        assertEquals(listOf(10f,11f,22f,23f,14f),sample(1.5f))
        assertEquals(listOf(10f,11f,32f,33f,14f),sample(2.5f))
        assertEquals(listOf(10f,11f,12f,13f,14f),sample(3f))
        assertEquals(listOf(10f,11f,22f,23f,14f),sample(1.5f))
    }

    @Test fun localAvatarMaskKeepsUnmaskedParentForInvalidRowsOrNonTransformClips(){
        val root=archive("cab-rig")
        val a=root.assets.single()
        val lib=UnityLibrary(listOf(root))
        val base=a.clip(1,"Base",1,floatArrayOf(3f,0f,0f))
        val under=lane(DirectorClip("Base",0f,4f,0f,1f,0f,0f,base,"/1"))
        a.clip(2,"Override",1,floatArrayOf(20f,0f,0f))
        val upper=a.add(3,114,"Layer","m_Children" to emptyList<Any>(),"m_Clips" to emptyList<Any>(),
            "m_InfiniteClip" to ref(2),"m_AvatarMask" to ref(4))
        fun read(rows:List<Map<String,Any>>,type:Int=319,second:DirectorClip?=null):DirectorMotion {
            a.add(4,type,"Mask","m_Elements" to rows)
            val recorded=requireNotNull(lib.readDirectorTrack(upper))
            val layer=if(second!=null)recorded.copy(clips=recorded.clips+second) else recorded
            return DirectorMotion(DirectorAsset("Test",listOf(under,layer),"/test"),actor,emptyMap())
        }
        fun rejected(m:DirectorMotion){
            assertTrue(m.controlWarnings.toString(),m.controlWarnings.single().contains("AvatarMask"))
            assertEquals(3f,m.sample(actor.nodes,1f).single().position[0],0f)
        }
        rejected(read(emptyList()))
        rejected(read(listOf(element("",1f)),type=114))
        rejected(read(listOf(element("",1f),element("",0f))))
        rejected(read(listOf(element("",.5f))))
        rejected(read(listOf(element("",Float.NaN))))
        rejected(read(listOf(element("//",1f))))
        val color=a.colors(6,listOf(colorChannel("_Color",4,23)),floatArrayOf(.1f))
        rejected(read(listOf(element("",1f)),second=DirectorClip("Color",2f,1f,0f,1f,0f,0f,color,"/6")))
        val disabled=read(listOf(element("",0f)))
        assertTrue(disabled.controlWarnings.isEmpty())
        assertEquals(3f,disabled.sample(actor.nodes,1f).single().position[0],0f)
        val enabled=read(listOf(element("",1f)))
        assertEquals(20f,enabled.sample(actor.nodes,1f).single().position[0],0f)
    }

    @Test fun localAvatarMaskOnNestedControlsUsesItsOwnAnimatorRootAndRestoresOnExit(){
        for((layer,expected) in mapOf(Override.ROOT_ON to 9f,Override.ROOT_OFF to 2f)){
            val motion=localPanel(layer=layer)
            assertTrue(motion.controlWarnings.toString(),motion.controlWarnings.isEmpty())
            val host=StageMember(RigPlayback(actor,actor,motion))
            for(t in listOf(1.49f,1.5f,2f,1.5f)){
                val pose=motion.directorProps(host,t).single().playback.pose(t)
                assertEquals(7f,pose[0].position[0],0f)
                assertEquals(if(t>=1.5f && t<2f)expected else 2f,pose[1].position[0],0f)
            }
        }
    }

    @Test fun nestedOverrideInheritsOnlyAnAnimationBindingAndFollowsAuthoredOrder(){
        for(layer in listOf(Override.INHERITED,Override.REVERSE_BINDING,Override.DISABLED_MASK)){
            val motion=localPanel(layer=layer)
            val host=StageMember(RigPlayback(actor,actor,motion))
            fun x(t:Float)=motion.directorProps(host,t).single().playback.pose(t)[1].position[0]
            assertTrue(motion.controlWarnings.joinToString(),motion.controlWarnings.isEmpty())
            assertEquals(2f,x(1.49f),0f)
            assertEquals(9f,x(1.5f),0f)
            assertEquals(2f,x(2f),0f)
            assertEquals(9f,x(1.5f),0f)
        }
    }
    @Test fun nestedOverridesNeverAssumeAParentForUnknownMutedMaskedOrBrokenBindings(){
        for(layer in listOf(Override.CUSTOM,Override.MUTED,Override.MASKED,Override.BROKEN)){
            val motion=localPanel(layer=layer)
            val host=StageMember(RigPlayback(actor,actor,motion))
            assertEquals(layer==Override.MASKED,motion.controlWarnings.any {"AvatarMask" in it})
            assertEquals(2f,motion.directorProps(host,1.5f).single().playback.pose(1.5f)[1].position[0],0f)
        }
    }
    @Test fun nestedLocalAnimatorPreservesRealAncestorSkinClockActivationAndFace(){
        val shot=localPanel()
        assertTrue(shot.controlWarnings.joinToString(),shot.controlWarnings.isEmpty())
        assertTrue(shot.hasLocalControls)
        val host=StageMember(RigPlayback(actor,actor,shot),Placement(x=8f))
        for(t in listOf(1.249f,2.25f,5f,6f))assertTrue(shot.directorProps(host,t).isEmpty())
        for(t in listOf(1.25f,1.5f,2.2f,1.25f)){
            val prop=shot.directorProps(host,t).single()
            assertSame(host.place,prop.place)
            assertEquals("CHINA/73",prop.playback.actor.origin)
            val mesh=prop.playback.actor.meshes.single()
            assertEquals(1,mesh.node)
            assertArrayEquals(byteArrayOf(10,20,30,-1),mesh.parts.single().texture?.pixels)
            val positions=prop.playback.pose(t)
            assertEquals(7f,positions[0].position[0],0f)
            assertEquals(2f,positions[1].position[0],0f)
            assertEquals(if(t>=1.5f)101 else null,prop.playback.mouthTile(t))
        }
        val off=host.copy(playback=RigPlayback(actor,actor,shot,RigEdits(exEffects=false)))
        assertTrue(shot.directorProps(off,1.5f).isEmpty())
    }

    @Test fun overlappingEventsGetDistinctInstancesAndDoNotLeakIntoLinkedBattle(){
        val shot=localPanel(repeat=true)
        val host=StageMember(RigPlayback(actor,actor,shot))
        val concurrent=shot.directorProps(host,1.8f)
        assertEquals(2,concurrent.size)
        assertSame(concurrent[0].playback.actor,concurrent[1].playback.actor)
        assertNotSame(concurrent[0].playback,concurrent[1].playback)
        assertEquals(101,concurrent[0].playback.mouthTile(1.8f))
        assertNull(concurrent[1].playback.mouthTile(1.8f))
        val linked=BattleSequence(shot,shot)
        assertEquals(2,linked.directorProps(host,1.8f).size)
        assertTrue(linked.directorProps(host,shot.duration+1.8f).isEmpty())
    }

    @Test fun controlsNeverDuplicateSelectedRolesOrGuessMissingDataAndAnchors(){
        for(shot in listOf(localPanel(update=false),localPanel(asMainRole=true))){
            assertFalse(shot.hasLocalControls)
            assertTrue(shot.controlWarnings.isEmpty())
        }
        for(shot in listOf(localPanel(exposed="hand_socket"),localPanel(material=9999))){
            assertFalse(shot.hasLocalControls)
            assertTrue(shot.controlWarnings.isNotEmpty())
            assertEquals(0f,shot.sample(actor.nodes,1.5f).first().position[0],0f)
        }
    }

    @Test fun mountedControlsKeepWorldBasisOnManualCameraAndNeverDuplicateEquipment(){
        val shot=localPanel()
        val mounted=LocalDirectorStage()
        val driver=StageMember(RigPlayback(actor,actor,shot,RigEdits(exEffects=false)),Placement(x=3f,scale=2f))
        val hand=StageAnchor(driver,0)
        val host=StageMember(RigPlayback(actor,actor,shot,RigEdits(exCamera=false)),
            Placement(x=4f,scaleX=.5f),hand)
        val gear=host.copy(only=setOf(0))
        val actors=listOf(driver,host,gear)
        assertSame(driver,actors.directorMember(host.playback))
        assertNull(listOf(host,gear).directorMember(host.playback))
        for(t in listOf(1.5f,2f,1.5f)){
            val extras=mounted.members(actors,t)
            assertEquals(actors,extras.take(3))
            val prop=extras.drop(3).single()
            assertSame(host.place,prop.place)
            assertSame(host.anchor,prop.anchor)
            // Identity rotations in this fixture: world X = parent pivot +
            // parent scale * (mount offset + mount X scale * rig offsets).
            val fixture=prop.playback.pose(t).sumOf {it.position[0].toDouble()}.toFloat()
            val carrier=prop.anchor!!.host
            val socket=carrier.playback.pose(t)[0].position[0]
            val x=carrier.place.x+carrier.place.scale*(socket+prop.place.x+prop.place.scaleX!!*fixture)
            assertEquals(20f,x,1e-6f)
        }
        assertEquals(actors,mounted.members(actors,2.25f))
        val muted=host.copy(playback=RigPlayback(actor,actor,shot,RigEdits(exCamera=false,exEffects=false)))
        assertEquals(listOf(muted),mounted.members(listOf(muted),1.5f))
        val other=host.copy(place=Placement(x=-3f),anchor=null)
        val extras=mounted.members(listOf(host,other),1.5f).drop(2)
        assertEquals(listOf(4f,-3f),extras.map {it.place.x})
        // Equipment's inverse bone index cannot address the prop's independent rig.
        val equipment=host.copy(anchor=StageAnchor(driver,0,999))
        assertEquals(listOf(equipment),mounted.members(listOf(equipment),1.5f))
    }

    @Test fun workbenchCutLinkKeepsTimeButSelectingStandaloneSkillChangesPlayback(){
        val asset=archive("cab-clock").assets.single()
        val body=asset.clip(90,"Body",1,floatArrayOf(1f,0f,0f),duration=12f)
        val bound=lane(DirectorClip("actor",0f,12f,0f,1f,0f,0f,body,"/90"))
        val shot=DirectorMotion(DirectorAsset("Cut",listOf(bound),"/cut"),actor,emptyMap())
        val skill=UnityAnimation(actor,asset.clip(91,"Skill",1,floatArrayOf(2f,0f,0f)))
        val slot=ActorSlot()
        fun identity(motion:SampledAnimation):WorkbenchResetIdentity {
            slot.playback=RigPlayback(actor,actor,motion)
            return workbenchResetIdentity(strictWorkbenchMotionKey(2,false,listOf(slot)),null,listOf(slot))
        }
        val cut=identity(shot)
        val clock=WorkbenchTransportClock(cut)
        val at=Float.fromBits(0x40e195d8)
        clock.seconds.floatValue=at
        val linked=identity(BattleSequence(shot,skill))
        assertEquals(cut,linked)
        clock.applyCommit(linked,linked)
        assertEquals(at,clock.seconds.floatValue,0f)
        val unlinked=identity(shot)
        clock.applyCommit(unlinked,unlinked)
        assertEquals(at,clock.seconds.floatValue,0f)
        val standalone=identity(skill)
        assertNotEquals(cut,standalone)
        clock.applyCommit(standalone,standalone)
        assertEquals(0f,clock.seconds.floatValue,0f)
    }

    @Test fun localCastStaysPerSlotAcrossManualSeekAndExitsExactlyAtBattle(){
        val file=archive("cab-actors").assets.single()
        fun role(id:Long,x:Float,at:Float,length:Float):DirectorTrack {
            val clip=file.clip(id,"Role$id",1,floatArrayOf(x,0f,0f))
            return lane(DirectorClip("role",at,length,0f,1f,0f,0f,clip,"/$id"))
        }
        val cut=DirectorAsset("Test",listOf(role(3,3f,0f,3f)),"/test",performers=
            listOf(role(1,1f,0f,1f),role(2,2f,.5f,1.5f)))
        val shot=DirectorMotion(cut,actor,emptyMap())
        val next=DirectorMotion(cut.copy(performers=emptyList()),actor,emptyMap())
        val linked=BattleSequence(shot,next)
        val before=RigEdits(exCamera=false,exEffects=false)
        val host=StageMember(RigPlayback(actor,actor,linked,before),Placement(x=43f))
        val stage=LocalDirectorStage()
        fun roles(t:Float)=stage.members(listOf(host),t)
        val first=roles(.5f)
        assertEquals(listOf(1f,2f),first.map {it.playback.pose(.5f).single().position[0]})
        assertTrue(first.all {it.place===host.place && it.playback.edits===before})
        assertSame(first[1].playback,roles(1f).single().playback)
        assertTrue(roles(2f).isEmpty())
        assertSame(host,roles(3f).single())
        assertEquals(3f,roles(3.2f).single().playback.pose(3.2f).single().position[0],0f)
        assertSame(first[0].playback,roles(.5f).first().playback)
        val other=NativeActor("other",actor.nodes,emptyList(),emptyMap(),"JAPAN/fixture")
        val borrowed=host.copy(playback=RigPlayback(other,actor,linked,before))
        val both=stage.members(listOf(host,borrowed),.5f)
        assertEquals(listOf(false,false,true,true),both.map {it.localBorrowedCut(.5f)})
        assertSame(other,both.last().playback.actor)
        assertFalse(borrowed.localBorrowedCut(3f))
        assertFalse(borrowed.copy(only=setOf(1)).localBorrowedCut(.5f))
    }

    @Test fun cameraFreePianoHasIndependentClockAtExactCutAndNoBattleLeak(){
        val file=archive("cab-piano").assets.single()
        val anim=file.clip(10,"Piano",1,floatArrayOf(4f,0f,0f),duration=12f)
        val clip=DirectorClip("note",0f,12f,0f,1f,0f,0f,anim,"/10")
        val shot=DirectorMotion(DirectorAsset("Test",listOf(lane(clip)),"/test"),actor,emptyMap())
        shot.prop=DirectorProp(actor,listOf(clip.copy(start=4.64f,length=1f)),clip)
        val host=StageMember(RigPlayback(actor,actor,BattleSequence(shot,shot),RigEdits(exCamera=false)))
        val stage=LocalDirectorStage()
        fun drawn(t:Float)=stage.members(listOf(host),t)
        assertEquals(1,drawn(3.5f).size)
        for(t in (589..592).map {it/120f}+listOf(4.92f,11f,4.92f,12f,12.2f)){
            val list=drawn(t)
            assertSame(host,list.first())
            assertEquals(if(t in 4.64f..5.63f)2 else 1,list.size)
        }
        shot.prop=DirectorProp(actor,listOf(clip.copy(length=1f)),clip)
        val frozen=host.copy(sync=false)
        assertTrue(stage.members(listOf(frozen),4.92f).drop(1).single().sync==false)
    }

    private fun colorChannel(name:String="_Tint",selector:Int=4,type:Int=137,custom:Int=22,ptr:Boolean=false):Map<String,Any> {
        val id=java.util.zip.CRC32().apply {update(name.toByteArray())}.value.toInt() and 0x0fffffff
        return mapOf("path" to 0,"attribute" to ((selector shl 28) or id),"typeID" to type,
            "customType" to custom,"isPPtrCurve" to ptr)
    }
    private fun UnityAsset.colors(id:Long,bindings:List<Map<String,Any>>,values:FloatArray,dense:Boolean=false):UnityObject {
        val data=mapOf("m_StreamedClip" to mapOf("data" to IntArray(0),"curveCount" to 0),
            "m_DenseClip" to mapOf("m_SampleArray" to if(dense)values else FloatArray(0),
                "m_CurveCount" to if(dense)bindings.size else 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to if(dense)FloatArray(0) else values))
        return add(id,74,"color-$id","m_ClipBindingConstant" to mapOf("genericBindings" to bindings),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to data)))
    }

    @Test fun localColorCurvesReachTheAuthoredControlRendererAndRespectActivation(){
        val shot=localPanel(layer=Override.COLOR)
        val host=StageMember(RigPlayback(actor,actor,shot))
        assertTrue(shot.controlWarnings.joinToString(),shot.controlWarnings.isEmpty())
        for(t in listOf(1.49f,1.5f,1.9f,2f,1.5f)){
            val prop=shot.directorProps(host,t).single()
            val mesh=prop.playback.actor.meshes.single()
            val part=mesh.parts.single()
            assertEquals(1,mesh.node)
            assertEquals(23,part.nativeRenderer)
            assertEquals("_Color",part.nativeColorProperty)
            assertArrayEquals(floatArrayOf(.8f,.5f,.3f,if(t>=1.5f && t<2f).2f else .6f),
                prop.localDirectorColor(mesh,part,t),1e-6f)
            assertEquals(.6f,part.color[3],0f)
        }
    }

    private fun tinted(vararg layers:DirectorTrack):Pair<StageMember,RigMesh>{
        val base=archive("cab-material").assets.single().clip(10,"Body",1,floatArrayOf(1f,0f,0f))
        val part=RigPart(IntArray(0),null,floatArrayOf(.5f,.4f,.3f,.8f),0f,shaderId=42,
            transparent=true,nativeRenderer=137,nativeColorProperty="_Tint")
        val mesh=RigMesh(0,FloatArray(0),FloatArray(0),FloatArray(0),IntArray(0),IntArray(0),emptyList(),listOf(part))
        val a=NativeActor("A",actor.nodes,listOf(mesh),emptyMap(),"CHINA/fixture")
        val track=lane(DirectorClip("body",0f,4f,0f,1f,0f,0f,base,"/10"))
        val motion=DirectorMotion(DirectorAsset("Test",listOf(track)+layers,"/tint"),a,emptyMap())
        return StageMember(RigPlayback(a,a,BattleSequence(motion,motion),RigEdits(exCamera=false))) to mesh
    }

    @Test fun colorLayersUseAbsoluteValuesOurLocalClockAndTheUnchangedParentPose(){
        val file=archive("cab-tints").assets.single()
        val red=file.colors(1,listOf(colorChannel()),floatArrayOf(.25f,.75f),dense=true)
        val green=file.colors(2,listOf(colorChannel(selector=5)),floatArrayOf(.7f))
        val (host,mesh)=tinted(lane(DirectorClip("r",1f,2f,.25f,1.5f,0f,0f,red,"/1")),
            lane(DirectorClip("g",0f,4f,0f,1f,0f,0f,green,"/2")))
        val part=mesh.parts.single()
        fun sample(t:Float)=host.localDirectorColor(mesh,part,t)
        for(t in listOf(1.25f,2f,3f,1.25f)){
            val value=if(t>=3f).5f else if(t>=2f).75f else .5625f
            assertArrayEquals(floatArrayOf(value,.7f,.3f,.8f),sample(t),1e-6f)
            assertEquals(1f,host.playback.pose(t).single().position[0],0f)
        }
        assertSame(part.color,sample(4f))
        assertSame(part.color,sample(4.92f))
        assertEquals(.5f,part.color[0],0f)
    }

    @Test fun colorFadesBlendWithoutMultiplyingTintOrTransferringToUnrelatedRigs(){
        val file=archive("cab-fades").assets.single()
        val a=file.colors(1,listOf(colorChannel(),colorChannel(selector=7)),floatArrayOf(.1f,.4f))
        val b=file.colors(2,listOf(colorChannel()),floatArrayOf(.7f))
        val (host,mesh)=tinted(lane(DirectorClip("a",0f,2f,0f,1f,0f,1f,a,"/1"),
            DirectorClip("b",1f,2f,0f,1f,1f,0f,b,"/2")))
        val part=mesh.parts.single()
        assertArrayEquals(floatArrayOf(.4f,.4f,.3f,.6f),host.localDirectorColor(mesh,part,1.5f),1e-6f)
        val opaque=part.copy(opaque=true,transparent=false)
        assertArrayEquals(floatArrayOf(.1f,.4f,.3f,.8f),host.localDirectorColor(mesh,opaque,.5f),1e-6f)
        val other=NativeActor("B",actor.nodes,listOf(mesh),emptyMap(),"CHINA/fixture")
        val p=host.playback
        val borrowed=host.copy(playback=RigPlayback(other,p.driver,p.animation))
        val muted=host.copy(playback=RigPlayback(p.actor,p.driver,p.animation,RigEdits(exEffects=false)))
        for(member in listOf(borrowed,muted,host.copy(only=setOf(0)))){
            assertSame(part.color,member.localDirectorColor(mesh,part,.5f))
        }
        for(ineligible in listOf(part.copy(nativeRenderer=23),part.copy(nativeColorProperty="_Color"),
            part.copy(nativeColorProperty=null),part.copy(shaderId=0),
            part.copy(texture=RigTexture(1,1,RigTexture.ENCODED,byteArrayOf())))){
            assertSame(part.color,host.localDirectorColor(mesh,ineligible,.5f))
        }
    }

    @Test fun invalidDuplicateHdrPointerAndOtherShaderChannelsDoNotOverwriteColors(){
        val file=archive("cab-skip").assets.single()
        val prop=mapOf("first" to "_Color")
        assertNull(nativeColorProperty(mapOf("m_Colors" to listOf(prop,prop)),"_Color"))
        assertNull(nativeColorProperty(mapOf("m_Colors" to listOf(prop)),"_Tint"))
        val rows=listOf(colorChannel(custom=21),colorChannel(ptr=true),colorChannel(selector=8),
            colorChannel(selector=0),colorChannel(name="_EmissionColor"),colorChannel(type=108))
        val fixtures=rows.mapIndexed {idx,row->file.colors(idx.toLong()+1,listOf(row),floatArrayOf(.1f))}+
            file.colors(7,listOf(colorChannel(),colorChannel()),floatArrayOf(.8f,.3f))+
            file.colors(8,listOf(colorChannel()),floatArrayOf(Float.NaN))+
            file.colors(9,listOf(colorChannel()),floatArrayOf(4f))
        for(source in fixtures){
            val (host,mesh)=tinted(lane(DirectorClip("test",0f,3f,0f,1f,0f,0f,source,"/0")))
            val part=mesh.parts.single()
            assertSame(source.name,part.color,host.localDirectorColor(mesh,part,.5f))
        }
    }

    @Test fun propUsesParentTimeAtExactSeekAndTheFourSurrounding120HzSamples(){
        val asset=archive("cab-prop").assets.single()
        val source=asset.clip(1,"Piano",1,FloatArray(3),duration=12f)
        val fields=source.fields()
        val muscle=fields["m_MuscleClip"].fields()
        val data=muscle["m_Clip"].fields()["data"].fields()+mapOf(
            "m_ConstantClip" to mapOf("data" to FloatArray(0)),
            "m_DenseClip" to mapOf("m_CurveCount" to 3,"m_SampleRate" to 1f,"m_BeginTime" to 0f,
                "m_SampleArray" to FloatArray(39){if(it%3==0)it/3f else 0f}))
        val sourceClip=asset.add(2,74,"Piano","m_ClipBindingConstant" to fields.getValue("m_ClipBindingConstant"),
            "m_MuscleClip" to muscle.plus("m_Clip" to mapOf("data" to data)))
        val control=DirectorClip("Control",3.5f,4f,.3f,1.5f,0f,0f,null,"/ctl")
        val track=DirectorClip("Child",.25f,11f,.5f,.5f,0f,0f,sourceClip,"/child")
        val prop=DirectorProp(actor,listOf(control),track)
        val host=StageMember(RigPlayback(actor,actor,UnityAnimation(actor,source)),Placement(x=3f,yaw=30f))
        val samples=listOf(3.5f,4.9f,4.92f,11f,4.92f)+(589..592).map {it/120f}+listOf(4.98f,5f)
        for(t in samples){
            val member=prop.member(host,t)
            if(t==11f){assertNull(member);continue}
            assertSame(host.place,requireNotNull(member).place)
            val expected=.5f+(.3f+(t-3.5f)*1.5f-.25f)*.5f
            assertEquals(expected,member.playback.pose(t).single().position[0],1e-6f)
        }
    }

    private fun missingCameraCut(cab:String):DirectorAsset {
        val root=archive(cab)
        with(root.assets.single()){
            catalog("Reizyo_Original_EX1_CutIn" to 1L)
            add(1,114,"Timeline","m_Tracks" to listOf(ref(2),ref(3),ref(4),ref(5)))
            val body="Reizyo_Original_Exs_Cutin"
            add(2,114,"Animation Track","m_InfiniteClip" to ref(0),"m_Children" to emptyList<Any>(),
                "m_Clips" to listOf(entry(6,4f)+("m_DisplayName" to "Reizyo_Original_Exs_Cam")))
            add(3,114,"Animation Track (1)","m_Children" to emptyList<Any>(),
                "m_Clips" to listOf(entry(7,4f)+("m_DisplayName" to body)))
            add(4,114,"FX_BG2_Motion","m_InfiniteClip" to ref(9),"m_Clips" to emptyList<Any>(),"m_Children" to emptyList<Any>())
            add(5,114,"FX_Bar","m_InfiniteClip" to ref(10),"m_Clips" to emptyList<Any>(),"m_Children" to emptyList<Any>())
            add(6,114,"Camera","m_Clip" to ref(0))
            add(7,114,"Body","m_Clip" to ref(8))
            clip(8,body,1,floatArrayOf(2f,0f,0f),events=listOf(
                mapOf("time" to 1f,"functionName" to "SetMouthTile","intParameter" to 31)))
            clip(9,"Recorded (3)",1,floatArrayOf(70f,0f,0f),duration=2.1666667f)
            clip(10,"Recorded (2)",1,floatArrayOf(90f,0f,0f),duration=3.7666667f)
        }
        return localDirectors(UnityLibrary(listOf(root))).single().copy(bindings="original")
    }

    @Test fun explicitMissingCameraAllowsOnlyTheMatchingLocalBodyButNeverBypassesOriginalPlayback(){
        for(cab in listOf("cab-cn","cab-jp")){
            val original=missingCameraCut(cab)
            assertTrue(original.canPreviewWithoutCamera)
            assertTrue(original.authoredMotionIssue.orEmpty().contains("本机原镜头为空"))
            assertTrue(original.authoredMotionIssue.orEmpty().contains("$cab/0"))
            assertThrows(IllegalStateException::class.java){DirectorMotion(original,actor,emptyMap())}
            val preview=original.withoutMissingCamera()
            assertThrows(IllegalStateException::class.java){original.requireAuthoredMotion()}
            assertThrows(IllegalStateException::class.java){preview.requireAuthoredMotion()}
            assertEquals("original",original.bindings)
            assertEquals("",preview.bindings)
            assertNull(original.bodyPreview)
            assertSame(original.actorClips.first(),preview.bodyPreview)
            assertEquals(original.tracks,preview.tracks)
            assertEquals(4,preview.tracks.size)
            val motion=DirectorMotion(preview,actor,emptyMap())
            assertEquals(4f,motion.duration,0f)
            for(t in listOf(0f,1f,2.5f,3.9f,4f,.5f)){
                assertNull(motion.camera(t,16f/9))
                assertEquals(2f,motion.sample(actor.nodes,t).single().position[0],0f)
                assertEquals(if(t>=1f)31 else null,motion.mouthTile(t))
            }
        }
    }

    @Test fun cameraPreviewRejectsMissingBodyUnresolvedNonzeroAmbiguityOrDifferentWindow(){
        val original=missingCameraCut("cab-old")
        val lane=original.roots.first()
        val empty=lane.clips.single()
        val body=original.roots[1]
        val motion=body.clips.single()
        fun change(clip:DirectorClip)=original.copy(roots=listOf(lane.copy(clips=listOf(clip)))+original.roots.drop(1))
        for(cut in listOf(
            change(empty.copy(label="Reizyo_Original_Exs_Cutin")),
            change(empty.copy(label="Other_Exs_Cam")),
            change(empty.copy(emptyAnimation=false,asset="cab-old/1234")),
            change(empty.copy(asset="cab-old/1234")),
            change(empty.copy(length=3.9f)),
            original.copy(roots=original.roots+lane),
            original.copy(roots=original.roots+body),
            original.copy(roots=listOf(lane,body.copy(clips=listOf(motion.copy(animation=null))))),
            original.copy(roots=original.roots+body.copy(kind="镜头")),
            original.copy(name="Other_EX1_CutIn"))){
            assertFalse(cut.canPreviewWithoutCamera)
            assertThrows(IllegalStateException::class.java){cut.withoutMissingCamera()}
        }
    }

    @Test fun onlyAnExplicitlyEmptyAnimationFailsPreflightAndTheNewCutIsStillDistinct(){
        val archive=archive("cab-main")
        val asset=archive.assets.single()
        asset.catalog("Reizyo_Original_EX1_CutIn" to 1L,"Reizyo_Original_New_EX1_Cutin" to 2L)
        asset.add(1,114,"Old","m_Tracks" to listOf(ref(3)))
        asset.add(2,114,"New","m_Tracks" to listOf(ref(4),ref(5),ref(6)))
        asset.add(3,114,"Animation Track","m_Clips" to listOf(entry(7,4f)),
            "m_Children" to emptyList<Any>(),"m_InfiniteClip" to ref(0))
        asset.add(4,114,"Animation Track","m_Clips" to emptyList<Any>(),
            "m_Children" to emptyList<Any>(),"m_InfiniteClip" to ref(8))
        asset.add(5,114,"Audio","m_Clips" to listOf(entry(9,1f)),"m_Children" to emptyList<Any>())
        asset.add(6,114,"Animation Track","m_Clips" to listOf(entry(10,2f)),
            "m_Children" to emptyList<Any>(),"m_InfiniteClip" to ref(0))
        asset.add(7,114,"Empty","m_Clip" to ref(0))
        asset.clip(8,"Body",1,FloatArray(3),duration=8.833333f)
        asset.add(9,114,"No sound","m_Clip" to ref(0))
        asset.add(10,114,"Not loaded","m_Clip" to ref(999))
        val cuts=localDirectors(UnityLibrary(listOf(archive)))
        assertEquals(2,cuts.size)
        val error=assertThrows(IllegalStateException::class.java){cuts[0].requireAuthoredMotion()}
        assertTrue(error.message.orEmpty().contains("Animation Track/Segment"))
        assertEquals(4f,cuts[0].duration,0f)
        cuts[1].requireAuthoredMotion()
        assertEquals(8.833333f,cuts[1].duration,1e-5f)
        assertEquals("Body",cuts[1].actorClips.single().animation?.name)
    }

    private fun crcPath(s:String)=java.util.zip.CRC32().apply {update(s.toByteArray())}.value.toInt()
    private fun lensActor(flags:Int=2,extra:Boolean=false,broken:Boolean=false,duplicate:Boolean=false,
                          duplicateCamera:Boolean=false,foreign:String=""):RigPlayback {
        val root=archive("cab-lens")
        val a=root.assets.single()
        fun vec(x:Float=0f,y:Float=0f,z:Float=0f)=mapOf("x" to x,"y" to y,"z" to z)
        fun node(id:Long,name:String,components:List<Long>,children:List<Long>,q:FloatArray=identityRotation){
            a.add(id,1,name,"m_Component" to (listOf(component(id+1))+components.map(::component)),"m_IsActive" to true)
            a.add(id+1,4,"","m_GameObject" to ref(id),"m_Children" to children.map {ref(it+1)},
                "m_LocalPosition" to vec(),"m_LocalScale" to vec(-3f,2f,4f),
                "m_LocalRotation" to (vec(q[0],q[1],q[2])+("w" to q[3])))
        }
        fun address(path:String,id:Long)=mapOf("first" to path,"second" to mapOf("asset" to ref(id)))
        val foreignAddress=when(foreign){
            "other-folder"->listOf(address("/Misc/Test.prefab",90))
            "unbound","duplicate"->listOf(address("/Other/Test/Test.prefab",90))
            "alias"->listOf(address("/Other/Test/Test.prefab",10))
            else->emptyList()
        }
        if(foreignAddress.isNotEmpty()){
            node(90,"Test",emptyList(),if(foreign=="unbound")emptyList() else listOf(94))
            node(94,"Cam",listOf(96),emptyList())
            a.add(96,20,"","m_ClearFlags" to 3)
        }
        a.add(1000,142,"Container","m_Container" to foreignAddress+address("/Character/Test/Test.prefab",10))
        val y90=floatArrayOf(0f,.70710677f,0f,.70710677f)
        node(10,"Test",emptyList(),if(duplicateCamera)listOf(20,30,50,60,70) else listOf(20,30,50,60))
        node(20,"Cam",listOf(22),emptyList())
        if(duplicateCamera)node(70,"Cam",listOf(22),emptyList())
        a.add(22,20,"","m_ClearFlags" to flags,"m_BackGroundColor" to mapOf("r" to .1f,"g" to .4f,"b" to .7f,"a" to 0f))
        node(30,"Pivot",emptyList(),if(foreign=="tied")listOf(40,70) else listOf(40),y90)
        if(foreign=="tied"){
            node(70,"Cam",listOf(72),emptyList())
            a.add(72,20,"","m_ClearFlags" to 3)
        }
        node(40,"Sun",listOf(42),emptyList())
        node(50,"Fill",listOf(52),emptyList())
        node(60,"Point",listOf(62),emptyList())
        fun lamp(id:Long,type:Int,power:Float,on:Boolean){
            a.add(id,108,"","m_Enabled" to on,"m_Type" to type,"m_Intensity" to power,
                "m_Color" to mapOf("r" to 1f,"g" to .5f,"b" to 0f,"a" to 1f))
        }
        lamp(42,1,1f,true)
        lamp(52,1,90f,extra)
        lamp(62,2,100f,true)
        fun ch(type:Int,path:String,key:String,ptr:Boolean=false)=mapOf("typeID" to type,"path" to crcPath(path),
            "attribute" to crcPath(key),"customType" to 0,"isPPtrCurve" to ptr)
        val bg=ch(20,"Cam","m_BackGroundColor.r",broken)
        val rows=mutableListOf(bg,ch(108,"Pivot/Sun","m_Intensity"),
            ch(108,"Pivot/Sun","m_Color.b"),ch(1,"Pivot","m_IsActive"))
        val frames=mutableListOf(.1f,1f,.1f,1f,.9f,5f,.5f,0f)
        if(duplicate){rows+=bg;frames.add(4,.3f);frames+=.8f}
        val cameraSource=a.colors(80,rows,frames.toFloatArray(),dense=true)
        val camera=localCamera(UnityLibrary(listOf(root)),"Test",cameraSource)
        val window=DirectorClip("Camera",1f,2f,.25f,.5f,0f,0f,cameraSource,"/80")
        val body=a.clip(81,"Body",1,FloatArray(3))
        val motion=DirectorMotion(DirectorAsset("Cut",listOf(lane(DirectorClip("A",0f,4f,0f,1f,0f,0f,body,"/81")),
            DirectorTrack("Cam","镜头",listOf(window),emptyList())),"/fixture"),actor,mapOf(window to camera))
        return RigPlayback(actor,actor,motion)
    }

    @Test fun sameNamedDirectorsKeepObjectIdentityAndExactAddressUntilSelection(){
        val root=archive("cab-cuts")
        val a=root.assets.single()
        val title="Demo_EX1_CutIn"
        fun row(prefix:String,id:Long)=mapOf("first" to "Assets/$prefix/$title.playable","second" to mapOf("asset" to ref(id)))
        val shadow=a.add(1,114,title,"m_Tracks" to emptyList<Any>())
        val original=a.add(2,114,title,"m_Tracks" to emptyList<Any>())
        a.add(3,74,title)
        a.add(1000,142,"Container","m_Container" to listOf(row("Foreign",1),row("Demo",3),
            row("Demo",2),row("Alias",2),row("Demo",2)))
        val cuts=localDirectors(UnityLibrary(listOf(root)))
        assertEquals(3,cuts.size)
        for(order in listOf(cuts,cuts.reversed())){
            assertSame(original,order.uniqueMainCuts("demo").single().playable)
            assertSame(shadow,order.uniqueMainCuts("foreign").single().playable)
            assertTrue(order.uniqueMainCuts("unknown").isEmpty())
            val real=order.single {it.assetPath.contains("/Demo/")}
            assertTrue((order+real.copy(playable=shadow)).uniqueMainCuts("demo").isEmpty())
        }
    }

    @Test fun cameraChecksEveryMatchingRootWithoutBindingAnUnrelatedOrTiedCandidate(){
        val studio=StageStyle()
        for(case in listOf("unbound","alias","other-folder")){
            val take=lensActor(foreign=case)
            assertNotNull(case,take.localDirectorLook(1f,studio,studio.backgroundColor(false)))
        }
        for(case in listOf("duplicate","tied")){
            assertThrows(case,IllegalStateException::class.java){lensActor(foreign=case)}
        }
    }

    @Test fun cameraLookRunsOnAuthoredClockAndPreservesAlphaChromaAndStageChoice(){
        val p=lensActor()
        val studio=StageStyle()
        val bg=studio.backgroundColor(false)
        fun at(t:Float)=p.localDirectorLook(t,studio,bg)
        assertNull(at(.99f))
        assertArrayEquals(floatArrayOf(.3f,.4f,.7f),at(1f)?.background,1e-5f)
        assertArrayEquals(floatArrayOf(.9f,.4f,.7f),at(2.5f)?.background,1e-5f)
        assertNull(at(3f))
        assertArrayEquals(floatArrayOf(.3f,.4f,.7f),at(1f)?.background,1e-5f)
        assertNull(p.localDirectorLook(1f,studio,0))
        assertNull(p.localDirectorLook(1f,studio,0xff00ff00.toInt()))
        for(background in listOf("透明","纯色","色键"))
            assertNull(p.localDirectorLook(1f,studio.copy(background=background,rgb=bg),bg))
        assertNull(lensActor(flags=3).localDirectorLook(1f,studio,bg))
        assertNull(lensActor(broken=true).localDirectorLook(1f,studio,bg))
        assertNull(lensActor(duplicate=true).localDirectorLook(1f,studio,bg))
        assertNull(lensActor(duplicateCamera=true).localDirectorLook(1f,studio,bg))
    }

    @Test fun localSunUsesNegativeForwardNotParentScaleAndNeverOverridesASeparateSlot(){
        val p=lensActor()
        val soft=StageStyle(shading="柔光")
        val member=StageMember(p,Placement(x=3f,yaw=45f,scale=2f))
        val look=requireNotNull(p.localDirectorLook(1f,soft,0))
        val sun=requireNotNull(look.sunFor(member))
        assertEquals(2f,sun.intensity,1e-6f)
        assertArrayEquals(floatArrayOf(-1f,0f,0f),sun.direction.array(),1e-5f)
        assertArrayEquals(floatArrayOf(2f,.4280823f,.0662095f),sun.linear.array(),1e-5f)
        assertNull(look.sunFor(member.copy(sync=false)))
        assertNull(look.sunFor(member.copy(only=setOf(1))))
        assertNull(look.sunFor(member.copy(playback=RigPlayback(p.actor,p.driver,p.animation))))
        assertNull(p.localDirectorLook(2f,soft,0)) // inactive ancestor
        assertNull(p.localDirectorLook(1f,StageStyle(),0))
        for(e in listOf(RigEdits(exCamera=false),RigEdits(exEffects=false)))
            assertNull(RigPlayback(p.actor,p.driver,p.animation,e).localDirectorLook(1f,soft,soft.backgroundColor(true)))
        val brighter=lensActor(extra=true)
        assertEquals(90f,requireNotNull(brighter.localDirectorLook(1f,soft,0)?.sunFor(StageMember(brighter))).intensity,0f)
        val motion=requireNotNull(p.animation.localDirector)
        val linked=RigPlayback(actor,actor,BattleSequence(motion,motion))
        assertNotNull(linked.localDirectorLook(1f,soft,0))
        assertNull(linked.localDirectorLook(5f,soft,0))
    }

    private fun pointTrack(scalar:Boolean=true,byIndex:Boolean=false,ambiguous:Boolean=false,
                           offsets:Boolean=false):Pair<RigPlayback,DirectorTrack> {
        val root=archive("cab-actor","cab-timeline")
        val times=archive("cab-timeline")
        val a=root.assets.single()
        val d=times.assets.single()
        fun vec(x:Float=0f,y:Float=0f,z:Float=0f)=mapOf("x" to x,"y" to y,"z" to z)
        fun node(id:Long,name:String,components:List<Long>,children:List<Long>,scale:Float,x:Float){
            a.add(id,1,name,"m_Component" to (listOf(component(id+1))+components.map(::component)),"m_IsActive" to true)
            a.add(id+1,4,"","m_GameObject" to ref(id),"m_Children" to children.map {ref(it+1)},
                "m_LocalPosition" to vec(x),"m_LocalScale" to vec(scale,1f,1f),"m_LocalRotation" to (vec()+("w" to 1f)))
        }
        a.add(1000,142,"Container","m_Container" to listOf(
            mapOf("first" to "/Character/Test/Test.prefab","second" to mapOf("asset" to ref(10)))))
        node(10,"Test",listOf(12,13),listOf(20,30),2f,3f)
        node(20,"Cam",listOf(22),emptyList(),1f,0f)
        node(30,"NotReferencedByName",listOf(32,33),emptyList(),1f,5f)
        a.add(22,20,"")
        a.add(32,108,"","m_Enabled" to true,"m_Type" to 2,"m_Intensity" to 2f,"m_Range" to 3f,
            "m_CullingMask" to mapOf("m_Bits" to (1 shl 8)),
            "m_Color" to mapOf("r" to 1f,"g" to 1f,"b" to 1f,"a" to 1f))
        a.add(33,95,"","m_GameObject" to ref(30))
        val scene=mutableListOf(mapOf("key" to ref(42),"value" to ref(123)))
        if(!byIndex)scene+=mapOf("key" to ref(42,1),"value" to ref(33))
        if(ambiguous)scene+=mapOf("key" to ref(42,1),"value" to ref(999))
        a.add(12,320,"","m_SceneBindings" to scene)
        val sets=if(byIndex)listOf(mapOf("valueList" to listOf(mapOf("localId" to 42L,"binding" to ref(33))))) else emptyList()
        a.add(13,114,"","exSkillCutInBindingData" to sets)
        val cam=a.colors(80,listOf(mapOf("typeID" to 20,"path" to crcPath("Cam"),"attribute" to 0,"customType" to 0)),
            floatArrayOf(1f))
        val bindings=mutableListOf(mapOf("typeID" to 4,"path" to 0,"attribute" to 1,"customType" to 0))
        if(scalar)bindings+=mapOf("typeID" to 108,"path" to 0,"attribute" to crcPath("m_Intensity"),"customType" to 0)
        val v=if(scalar)floatArrayOf(1f,2f,0f,4f) else floatArrayOf(1f,2f,0f)
        d.colors(41,bindings,v)
        val track=d.add(42,114,"Arbitrary Track","m_InfiniteClip" to ref(41),"m_Children" to emptyList<Any>(),
            "m_Clips" to emptyList<Any>(),"m_Position" to vec(if(offsets)1f else 0f))
        val library=UnityLibrary(listOf(root,times))
        val recorded=requireNotNull(library.readDirectorTrack(track))
        val camera=localCamera(library,"Test",cam)
        val shot=DirectorClip("Camera",0f,5f,1f,3f,0f,0f,cam,"/80")
        val body=a.clip(81,"Body",1,floatArrayOf(6f,0f,0f),duration=5f)
        val cut=DirectorAsset("Test",listOf(lane(DirectorClip("A",0f,5f,0f,1f,0f,0f,body,"/81")),
            DirectorTrack("Cam","镜头",listOf(shot),emptyList()),recorded),"/fixture")
        val motion=DirectorMotion(cut,actor,mapOf(shot to camera))
        return RigPlayback(actor,actor,motion) to recorded
    }

    @Test fun recordedPointLightHasItsOwnClockWorldSpaceAndLayerNotActorRoot(){
        for(indexed in listOf(true,false))for(scalar in listOf(true,false)){
            val (p,recorded)=pointTrack(scalar,indexed)
            val motion=requireNotNull(p.animation.localDirector)
            assertEquals(if(scalar)"灯光" else "角色",recorded.kind)
            assertTrue(motion.controlWarnings.toString(),motion.controlWarnings.isEmpty())
            val member=StageMember(p,Placement(x=8f,yaw=77f))
            for(t in listOf(1f,3f,1f)){
                val lights=requireNotNull(p.localDirectorLook(t,StageStyle(shading="柔光"),0)?.forMember(member))
                assertNull(lights.sun)
                val point=lights.points.single()
                assertArrayEquals(floatArrayOf(5f,2f,0f),point.position.array(),1e-5f)
                assertEquals(if(scalar)4f else 2f,point.linear.x,1e-6f)
                assertEquals(3f,point.range,0f)
                assertTrue(point.includes(8))
                assertFalse(point.includes(null))
                assertFalse(point.includes(7))
                assertEquals(6f,motion.sample(actor.nodes,t).single().position[0],0f)
            }
        }
    }

    @Test fun unboundOrUnsupportedLightNeverRewritesTheActorRoot(){
        for(pair in listOf(pointTrack(ambiguous=true),pointTrack(offsets=true))){
            val motion=requireNotNull(pair.first.animation.localDirector)
            assertTrue(motion.controlWarnings.any {"灯光" in it})
            assertEquals(6f,motion.sample(actor.nodes,1f).single().position[0],0f)
        }
    }
}
