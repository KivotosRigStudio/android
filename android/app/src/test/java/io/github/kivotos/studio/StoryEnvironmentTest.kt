package io.github.kivotos.studio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

/** Synthetic, hand-authored PPtrs only; no game bundle, screenshot, network
 * or renderer mocks. Exercise the same UnityLibrary resolver as the UI. */
class StoryEnvironmentTest {
    private val index by lazy {RecastIndex.read(File("src/main/assets/recast-lookup.tsv").bufferedReader(),
        File("src/main/assets/recast-scenes.tsv").bufferedReader())}

    @Test fun recordingOriginRotatesLocalMotionBeforeAddingTranslation(){
        val origin=StoryRecordingOrigin(floatArrayOf(1f,2f,3f),floatArrayOf(0f,90f,0f))
        val pose=LocalPose(floatArrayOf(0f,0f,2f),identityRotation,floatArrayOf(1f,2f,3f))
        origin.apply(pose)
        assertArrayEquals(floatArrayOf(3f,2f,3f),pose.position,1e-5f)
        assertArrayEquals(floatArrayOf(1f,0f,0f),rotate(pose.rotation,Point3(0f,0f,1f)).array(),1e-5f)
        assertArrayEquals(floatArrayOf(1f,2f,3f),pose.scale,0f)
    }

    @Test fun defaultIsScopedToEligibleScenesAndNotAPreviousManualOff() {
        val first=index.shows.first()
        val off=RecastRequest(first.id,includeBackground=false)
        assertTrue(RecastRequest(first.id).includeBackground)
        assertFalse(index.wantsStorySet(first.id,emptyList(),off,true))
        assertFalse(index.wantsStorySet(first.id,emptyList(),null,false))
        for(show in index.shows){
            val directed=show.story && show.badge!="supplemental"
            assertEquals(directed,index.wantsStorySet(show.id,emptyList(),null,true))
            if(show.id!=first.id)assertEquals(directed,index.wantsStorySet(show.id,emptyList(),off,true))
        }
        for(take in index.takes){
            val source=if(take.category=="aliases")index.byId.getValue(take.source) else take
            val directed=source.category=="takes" && index.byShow.getValue(source.source).badge!="supplemental"
            assertEquals(take.id,directed,index.wantsStorySet(take.id,emptyList(),null,true))
        }
        assertFalse(index.wantsStorySet("ex/42/0",emptyList(),null,true))
        val solo=index.byCategory.getValue("takes").first()
        val linked=listOf(solo.id)
        assertTrue(index.wantsStorySet(RECAST_LINEUP,linked,null,true))
        assertFalse(index.wantsStorySet(RECAST_LINEUP,linked,RecastRequest(RECAST_LINEUP,lineup=linked,includeBackground=false),true))
        assertFalse(index.wantsStorySet(RECAST_LINEUP,listOf(solo.id,"missing"),null,true))
        assertFalse(index.wantsStorySet(RECAST_LINEUP,listOf(solo.id,solo.id),null,true))
    }

    private fun archive(owner:String="mock",cab:String="cab-env",external:String?=null):UnityArchive {
        val header=ByteBuffer.allocate(72).apply {
            put("UnityFS\u0000".toByteArray()).putInt(7).put(0).put(0)
            putLong(capacity().toLong()).putInt(24).putInt(24).putInt(0)
        }
        val data=ByteBuffer.allocate(192).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(if(external==null)1 else 2)
            for(c in listOfNotNull("unity default resources",external))put(ByteArray(21)).put(c.toByteArray()).put(0)
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        return UnityArchive(owner,header.array()).also {it.assets+=UnityAsset(cab,data,owner)}
    }
    private fun scene(part:String="01_Original",fault:String="",reverse:Boolean=false,
                      mounted:String="",reads:MutableList<String> = mutableListOf()):Pair<NativeActor,StoryEnvironment> {
        val external=mounted.isNotEmpty()
        val owner=if(external)"control-owner.bundle" else "mock"
        val source=archive(owner,external=if(external)"cab-take" else null)
        val initialArchive=if(external)archive("take.bundle","cab-take","cab-env") else source
        val lib=UnityLibrary(listOf(initialArchive)){
            if(mounted in setOf("primed","unrelated") && it=="cab-env"){reads.add("PPtr");source} else null
        }
        val a=source.assets.single()
        val takeAsset=initialArchive.assets.single()
        val name=if(part=="direct")"ScCutScene_52000_02" else "ScCutScene_13000_"+part
        val root=if(part=="direct")name else "ScCutScene_13000_"+part.take(2)
        val show=index.shows.single {it.name==name}
        fun inAsset(sourceAsset:UnityAsset,id:Int,type:Int,label:String,vararg extra:Pair<String,Any>):UnityObject {
            val raw=label.toByteArray()
            val data=ByteBuffer.allocate(4+raw.size).order(ByteOrder.LITTLE_ENDIAN).apply {putInt(raw.size);put(raw);rewind()}
            val fields=mapOf("m_Name" to label,*extra)
            check(id.toLong() !in sourceAsset.objects)
            return UnityObject(sourceAsset,id.toLong(),type,data){fields}.also {sourceAsset.objects[it.id]=it}
        }
        fun add(id:Int,type:Int,label:String="",vararg extra:Pair<String,Any>)=inAsset(a,id,type,label,*extra)
        fun ref(id:Int,file:Int=0)=mapOf("m_FileID" to file,"m_PathID" to id.toLong())
        fun xyz(x:Float=0f,y:Float=0f,z:Float=0f)=mapOf("x" to x,"y" to y,"z" to z)
        fun node(id:Int,label:String,parent:Int,children:List<Int>,components:List<Int>,x:Float=0f):UnityObject {
            val go=add(id,1,label,"m_IsActive" to true,"m_Layer" to 4,
                "m_Component" to (listOf(id+1)+components).map {mapOf("component" to ref(it))})
            add(id+1,4,label,"m_GameObject" to ref(id),"m_Father" to ref(if(parent==0)0 else parent+1),
                "m_Children" to children.map {ref(it+1)},"m_LocalPosition" to xyz(x),
                "m_LocalScale" to xyz(1f,1f,1f),"m_LocalRotation" to (xyz()+("w" to 1f)))
            return go
        }
        fun renderer(id:Int){
            add(id,33,"Filter","m_Mesh" to if(fault=="noMesh")ref(0) else ref(10210,1))
            add(id+1,23,"Fixture","m_Enabled" to true,"m_Materials" to listOf(ref(if(fault=="material")99999 else 202)))
        }
        add(202,21,"Paper","m_Shader" to ref(111),"m_SavedProperties" to mapOf("m_Colors" to emptyList<Any>(),
            "m_TexEnvs" to listOf(mapOf("first" to if(fault=="channel")"_Main_TexRGBA" else "_MainTex","second" to mapOf("m_Texture" to ref(203))))))
        add(203,28,"Texture","m_Width" to 1,"m_Height" to 1,"m_TextureFormat" to 4,
            "m_StreamData" to mapOf("size" to 0),"image data" to byteArrayOf(119,23,80,-1))
        val head=node(10,if(fault=="orphan")"Unrelated" else root,0,listOf(20,30,80),listOf(12),x=10f)
        node(20,if(fault=="socket")"Camera001" else "MapSocket",10,emptyList(),if(fault=="socket")listOf(22,23) else emptyList(),x=4f)
        if(fault=="socket")renderer(22)
        node(30,"Wall",10,emptyList(),listOf(32,33),x=2f);renderer(32)
        node(80,"ScCutScene_CH1000_Mesh",10,emptyList(),listOf(82,83));renderer(82)
        val left=node(40,root+"a",0,emptyList(),listOf(42))
        val siblingMesh=fault.startsWith("sibling") || fault in setOf("clippedLead","clippedTail")
        val right=node(50,root+"b",0,if(siblingMesh)listOf(510) else emptyList(),listOf(52))
        if(siblingMesh){node(510,"BOnly",50,emptyList(),listOf(512,513));renderer(512)}
        node(60,"FX_"+root+"_BG_01",0,listOf(70),listOf(62),x=3f)
        node(70,"Pane",60,emptyList(),listOf(72,73,74),x=1f);renderer(72)
        add(74,95,"Motion","m_GameObject" to ref(70))
        val stray=node(90,root+"_Stage",0,emptyList(),listOf(92,93));renderer(92)
        fun binding(k:Int,v:Int)=mapOf("key" to ref(k),"value" to ref(v))
        fun director(id:Int,asset:Int,bindings:List<Map<String,Any>> = emptyList()) {
            val refs=if(id!=12)emptyList() else List(if(fault=="duplicate")2 else 1){
                mapOf("first" to "mount","second" to ref(if(fault=="target")9999 else 20))}
            add(id,320,"Director","m_GameObject" to ref(id-2),"m_PlayableAsset" to ref(asset),
                "m_SceneBindings" to bindings,"m_ExposedReferences" to mapOf("m_References" to refs))
        }
        director(12,100);director(42,110);director(52,when(fault){
            "siblingOut","siblingOverlap"->99991
            "siblingSame"->110
            "siblingUnknown"->0
            else->120
        })
        director(62,130,listOf(binding(131,70),binding(134,74)))
        fun timeline(id:Int,label:String,tracks:List<Int>)=add(id,114,label,"m_Tracks" to tracks.map {ref(it)})
        fun segment(slot:Int,start:Float,length:Float,rate:Float=1f,offset:Float=0f)=
            mapOf("m_Asset" to ref(slot),"m_DisplayName" to "Take","m_Start" to start,"m_Duration" to length,
                "m_ClipIn" to offset,"m_TimeScale" to rate,"m_EaseInDuration" to 0f,"m_EaseOutDuration" to 0f)
        fun control(slot:Int,go:Int,exposed:String="",default:Int=0)=add(slot,114,"Control","prefabGameObject" to ref(go),
            "sourceGameObject" to mapOf("exposedName" to exposed,"defaultValue" to ref(default)))
        fun track(id:Int,segments:List<Map<String,Any>>,vararg pairs:Pair<String,Any>)=add(id,114,"Track",
            "m_Children" to emptyList<Any>(),"m_Clips" to segments,*pairs)
        val base=timeline(100,root,listOf(101))
        val childA=timeline(110,root+"a",listOf(111))
        val childB=timeline(120,root+"b",listOf(121))
        val long=inAsset(takeAsset,160,114,name,"m_Tracks" to emptyList<Any>())
        val siblingStart=when(fault){
            "siblingOverlap","siblingOverlapValid","unresolvedOverlap","wrongPrefab","nilExposure"->5f
            "clippedLead"->2f
            else->6f
        }
        val first=if(fault=="clippedLead")segment(102,3f,3f,offset=1f) else segment(102,2f,4f)
        val outer=mutableListOf(first,segment(103,siblingStart,if(fault=="clippedLead")1f else 4f),segment(104,2f,6f,2f,.5f))
        track(101,if(part=="direct")emptyList() else if(reverse)outer.reversed() else outer)
        control(102,40)
        val mount=when(fault){
            "unresolvedOverlap","unresolvedOutside"->99995
            "wrongPrefab"->150 // an AnimationClip, not a GameObject
            "nilExposure"->0
            else->50
        }
        control(103,mount,default=if(mount!=50)30 else 0)
        control(104,60,"mount")
        val camera=inAsset(takeAsset,150,74,"Source_Cam")
        val cousin=inAsset(takeAsset,151,74,"Source_Cam")
        val cameraPtr=ref(150,if(external)2 else 0)
        add(112,114,"Clip","m_Clip" to cameraPtr);add(122,114,"Clip","m_Clip" to cameraPtr)
        track(111,listOf(segment(112,1f,2f)))
        track(121,listOf(segment(122,0f,3f)))
        val nestedUnknown=fault.startsWith("nestedUnknown")
        timeline(130,"Scenery",when {
            fault=="preplaced"->listOf(131,134,141)
            nestedUnknown->listOf(131,134,145)
            else->listOf(131,134)
        })
        if(nestedUnknown){
            control(146,99996,default=70)
            track(145,listOf(segment(146,if(fault=="nestedUnknownInside")2f else 18f,1f)))
        }
        if(fault=="preplaced"){
            add(142,114,"Preplaced","prefabGameObject" to ref(0),
                "sourceGameObject" to mapOf("exposedName" to "","defaultValue" to ref(70)))
            track(141,listOf(segment(142,2f,1f),segment(142,4f,1f)))
        }
        add(132,114,"Active")
        track(131,listOf(segment(132,1.5f,3f),segment(132,5.5f,1f)),"m_PostPlaybackState" to 0)
        add(135,114,"Clip","m_Clip" to ref(136));track(134,listOf(segment(135,0f,7f)))
        add(136,74,"Pane","m_ClipBindingConstant" to mapOf("genericBindings" to listOf(
            mapOf("typeID" to 4,"path" to 0,"attribute" to 1,"customType" to 0))),
            "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 7f,"m_Clip" to mapOf("data" to mapOf(
                "m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
                "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(24){i->if(i%3==0)i/3f else 0f},
                    "m_CurveCount" to 3,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
                "m_ConstantClip" to mapOf("data" to FloatArray(0))))))
        val asset=if(fault=="badPlayable")long else when{
            part=="direct"->base
            part.endsWith("a")->childA
            part.endsWith("b")->childB
            else->long
        }
        val extent=if(fault in setOf("siblingOut","siblingSame","siblingUnknown","clippedLead","unresolvedOutside"))4f else 8f
        val sourceShot=DirectorClip("Shot",0f,extent,0f,1f,0f,0f,if(fault=="collision")cousin else camera,"same-label")
        val cut=DirectorAsset(name,listOf(DirectorTrack("Camera","镜头",listOf(sourceShot),emptyList())),
            name+".playable",playable=asset)
        val otherParent=if(fault in setOf("decoy","hiddenReal","twoProven")){
            val decoy=node(300,root,0,emptyList(),listOf(302))
            node(310,root+"a",0,emptyList(),listOf(312))
            director(302,303);timeline(303,root,listOf(304))
            track(304,listOf(segment(305,1f,8f)));control(305,310)
            // Same internal title, different Playable PPtr unless explicitly
            // testing an actually ambiguous binding. There is no fake mesh.
            director(312,if(fault=="twoProven")110 else 316)
            timeline(316,root+"a",emptyList())
            listOf("alias/$root" to decoy)
        }else emptyList()
        val prefabs=listOf(root+"a" to left,root+"b" to right,"Stage" to stray)+otherParent+
            when(fault){
                "orphan","unlisted","hiddenReal"->emptyList()
                "sameObjectAliases"->listOf(root to head,"address/$root" to head)
                else->listOf(root to head)
            }
        if(fault.startsWith("nativeAlias")){
            val shadow=timeline(440,name,listOf(441));track(441,listOf(segment(112,0f,3f)))
            fun entry(prefix:String,id:Int)=mapOf("first" to "Assets/$prefix/$name.playable","second" to mapOf("asset" to ref(id)))
            add(400,142,"AliasContainer","m_Container" to listOf(entry("Shadow",440),entry("Original",110),entry("MirroredKey",110)))
            val rows=localDirectors(lib,true){it.equals(name,true)}
            assertEquals(listOf(440L,110L,110L),rows.map {it.playable?.id})
            val legacy=rows.single {it.playable===shadow}
            assertNull(rows.uniqueTimeline("unrelated",name))
            assertSame(childA,rows.uniqueTimeline("original",name)?.playable)
            val all=localStoryDirectorCandidates(lib,name)
            assertEquals(listOf(440L,110L),all.map {it.playable?.id})
            val sources=if(fault=="nativeAliasRetained")all.filter {it.storyPlayableKey()==legacy.storyPlayableKey()} else all
            val prepared=StoryEnvironment.prepare01a(lib,show,sources,prefabs){
                if(fault=="nativeAliasRetained")emptyList() else error("no additional archive may be opened")
            }
            assertSame(childA,prepared.cut.playable)
            return prepared.materialize("CHINA/fixture",emptySet())
        }
        if(mounted in setOf("primed","unrelated"))assertSame(head,lib.resolve(takeAsset,ref(10,2)))
        val bundle=GameBundle(GameRegion.CHINA,owner,2048)
        val front=GameBundle(GameRegion.CHINA,"take.bundle",2048)
        val other=GameBundle(GameRegion.CHINA,"unknown-owner.bundle",2048,available=false)
        val routes=mapOf("/$root.prefab" to if(mounted=="unrelated")listOf(other.name,owner) else listOf(owner,other.name))
        return StoryEnvironment.load(lib,show,cut,if(external)emptyList() else prefabs,"CHINA/fixture",emptySet()){
            val owners=storyPrefabOwners(GameCatalog(GameRegion.CHINA,listOf(bundle,front,other)),listOf(front),show.name,routes)
            owners.flatMap {authorized->lib.storyOwnerAssets(authorized.name){reads.add(authorized.name);source}}
        }
    }
    @Test fun originalParentAndNestedPropUseTheSocketAndAuthoredHalfOpenWindows(){
        val (model,motion)=scene()
        assertEquals("CHINA/fixture",model.origin)
        assertEquals(listOf("Wall","Pane"),model.meshes.map {model.nodes[it.node].name})
        assertFalse(model.nodes.any {it.name.contains("CH1000") || it.name.endsWith("_Stage")})
        val pane=model.nodes.indexOfFirst {it.name=="Pane"}
        val parent=model.nodes[pane].parent
        assertEquals("MapSocket",model.nodes[model.nodes[parent].parent].name)
        assertEquals(3f,model.nodes[parent].position[0],0f)
        fun frame(t:Float)=motion.sample(model.nodes,t)[pane]
        assertEquals(false,frame(.499f).visible);assertEquals(true,frame(.5f).visible)
        assertEquals(1.5f,frame(.5f).position[0],.00001f)
        assertEquals(2.5f,frame(1f).position[0],.00001f)
        assertEquals(false,frame(2f).visible);assertEquals(true,frame(2.5f).visible)
        assertEquals(false,frame(3f).visible)
        assertEquals(1.5f,frame(.5f).position[0],.00001f)
    }
    @Test fun reverseLookupAndSoloClockDoNotDependOnListOrder(){
        val (model,motion)=scene(part="02a",reverse=true)
        val pane=model.nodes.indexOfFirst {it.name=="Pane"}
        val solo=motion.forTake(StoryClock(listOf(StoryEdit(.5f,1.5f,1f,2f))))
        assertEquals(0f,solo.duration,0f)
        assertEquals(1.5f,solo.sample(model.nodes,1f)[pane].position[0],.00001f)
        assertEquals(2.5f,solo.sample(model.nodes,2f)[pane].position[0],.00001f)
        assertEquals(1.5f,solo.sample(model.nodes,0f)[pane].position[0],.00001f)
        val (second,secondTrack)=scene(part="02b")
        val other=second.nodes.indexOfFirst {it.name=="Pane"}
        assertEquals(false,secondTrack.sample(second.nodes,.5f)[other].visible)
    }
    @Test fun trainTypoAndPlatformEditMatchTheSameCameraObject(){
        for(part in listOf("03_Orginal","03b")){
            val (model,track)=scene(part)
            val pane=model.nodes.indexOfFirst {it.name=="Pane"}
            assertEquals(true,track.sample(model.nodes,0f)[pane].visible)
            assertEquals(2.5f,track.sample(model.nodes,0f)[pane].position[0],.0001f)
        }
    }
    @Test fun directDirectorAcceptsOnlyAnIdenticalPlayableAndStageExportIsOptIn(){
        val (model,track)=scene("direct")
        assertEquals(1,model.meshes.size)
        val member=StageMember(RigPlayback(model,model,track))
        val other=StageMember(RigPlayback(model,model,object:SampledAnimation {
            override val duration=1f
            override fun sample(nodes:List<RigNode>,seconds:Float)=emptyList<LocalPose>()
        }))
        assertEquals(listOf(other),listOf(member,other).withoutStorySet())
        assertNull(optionalStorySet {scene("direct","badPlayable")})
    }
    @Test fun missingAmbiguousAndSameNamedSourcesCannotAdmitAStrayPrefab(){
        for(fault in listOf("orphan","duplicate","target","collision","material"))
            assertNull(fault,optionalStorySet {scene(fault=fault)})
        assertNull(optionalStorySet {scene("01a","badPlayable")})
    }
    @Test fun internalRootAndCameraSocketRetainTransformsButNeverDrawTheCameraOwner() {
        val (fallback,_)=scene(fault="unlisted")
        assertEquals(2,fallback.meshes.size)
        val (model,motion)=scene(fault="socket")
        assertEquals(listOf("Wall","Pane"),model.meshes.map {model.nodes[it.node].name})
        val pane=model.nodes.indexOfFirst {it.name=="Pane"}
        assertEquals("Camera001",model.nodes[model.nodes[model.nodes[pane].parent].parent].name)
        assertEquals(true,motion.sample(model.nodes,.5f)[pane].visible)
    }
    @Test fun independentControlAndActivationWindowsIntersectRatherThanUnion() {
        val (model,motion)=scene(fault="preplaced")
        val pane=model.nodes.indexOfFirst {it.name=="Pane"}
        fun on(t:Float)=motion.sample(model.nodes,t)[pane].visible
        assertEquals(false,on(.5f));assertEquals(true,on(.75f));assertEquals(false,on(1.25f))
        assertEquals(true,on(1.75f));assertEquals(false,on(2f));assertEquals(false,on(2.5f))
    }
    @Test fun environmentTextureAndShaderFlagsComeFromTheBoundMaterialOnly() {
        val (model,_)=scene(fault="channel")
        assertTrue(model.meshes.all {it.parts.single().texture?.pixels?.first()==119.toByte()})
        fun values(write:Float)=listOf(mapOf("first" to "_DstBlend","second" to 1f),mapOf("first" to "_ZWrite","second" to write))
        assertTrue(storyAlphaBlend(listOf("_ENV_ALPHA_MODE"),emptyList()))
        assertTrue(storyAlphaBlend(null,values(0f)))
        assertFalse(storyAlphaBlend(null,values(1f)))
        assertFalse(storyAlphaBlend(null,emptyList()))
    }
    @Test fun oneIndependentlyAuthorizedPrefabOwnerSuppliesTheRealParentAndKeepsItsClock() {
        val reads=mutableListOf<String>()
        val (model,motion)=scene(mounted="fresh",reads=reads)
        assertEquals(listOf("control-owner.bundle"),reads)
        assertEquals(listOf("Wall","Pane"),model.meshes.map {model.nodes[it.node].name})
        val pane=model.nodes.indexOfFirst {it.name=="Pane"}
        assertEquals(false,motion.sample(model.nodes,.499f)[pane].visible)
        assertEquals(true,motion.sample(model.nodes,.5f)[pane].visible)
        reads.clear()
        assertEquals(2,scene(mounted="primed",reads=reads).first.meshes.size)
        assertEquals(listOf("PPtr"),reads)
        reads.clear()
        assertEquals(2,scene(reads=reads).first.meshes.size)
        assertTrue(reads.isEmpty())
    }
    @Test fun aSharedCachedCabIsNotAnOwnerAndAnOwnerDoesNotProveASameNamedLens() {
        val reads=mutableListOf<String>()
        assertNull(optionalStorySet {scene(mounted="unrelated",reads=reads)})
        assertEquals(listOf("PPtr"),reads)
        reads.clear()
        assertNull(optionalStorySet {scene(fault="collision",mounted="fresh",reads=reads)})
        assertEquals(listOf("control-owner.bundle"),reads)
    }
    @Test fun exactPrefabOwnerSelectionRejectsWrongKeysCrossRegionDuplicateAndUnboundedFiles() {
        val r=GameRegion.CHINA
        val exact=GameBundle(r,"control-owner.bundle",100)
        val suspicious=GameBundle(r,"sccutscene_13000_01-prefabs-unrelated.bundle",100)
        val overseas=GameBundle(GameRegion.JAPAN,"other-region.bundle",100)
        val shown="ScCutScene_13000_01_Original"
        val routes=mapOf("/ScCutScene_13000_01.prefab" to listOf(exact.name,suspicious.name),
            "/ScCutScene_13000_01a.prefab" to listOf(overseas.name),
            "/ScCutScene_13000_011.prefab" to listOf(suspicious.name),
            "/ScCutScene_13000_01.playable" to listOf(suspicious.name))
        fun select(options:List<GameBundle>,initial:List<GameBundle> = emptyList())=
            storyPrefabOwners(GameCatalog(r,options),initial,shown,routes)
        val options=listOf(exact,suspicious,overseas)
        assertEquals(listOf(exact),select(options))
        assertTrue(select(options,listOf(exact)).isEmpty())
        assertTrue(select(options+exact.copy(path="mirror/"+exact.name)).isEmpty())
        assertNull(optionalStorySet {select(listOf(exact.copy(size=25L*1024*1024)))})
    }
    @Test fun exact01aDirectorWinsOverAFalseSameNameButNeverTwoProvenParents(){
        for(fault in listOf("sameObjectAliases","decoy","hiddenReal")){
            val (model,motion)=scene(part="01a",fault=fault)
            assertEquals(fault,listOf("Wall","Pane"),model.meshes.map {model.nodes[it.node].name})
            val pane=model.nodes.indexOfFirst {it.name=="Pane"}
            assertEquals(fault,true,motion.sample(model.nodes,.5f)[pane].visible)
        }
        val (invalid,issue)=readStorySet {scene(part="01a",fault="twoProven")}
        assertNull(invalid)
        assertEquals(StorySetIssue.AMBIGUOUS_PARENT,issue)
    }

    @Test fun unavailableBackgroundReportsTheFailedPhaseWithoutDroppingActors(){
        val scenarios=listOf(
            Triple("01a","orphan",StorySetIssue.PARENT_NOT_FOUND),
            Triple("01a","badPlayable",StorySetIssue.UNBOUND_PARENT),
            Triple("direct","noMesh",StorySetIssue.NO_SCENERY_MESH),
            Triple("01a","material",StorySetIssue.UNREADABLE_SCENERY)
        )
        for((part,fault,expected) in scenarios){
            val (model,issue)=readStorySet {scene(part=part,fault=fault)}
            assertNull(fault,model);assertEquals(fault,expected,issue)
        }
        assertNull(readStorySet {scene(part="01a")}.second)
        assertThrows(CancellationException::class.java){readStorySet<String> {throw CancellationException()}}
    }

    @Test fun native01aSourceOutranksAliasOrderButCannotReplaceARetainedDifferentPlayable(){
        val (model,track)=scene(part="01a",fault="nativeAliases")
        assertEquals(listOf("Wall","Pane"),model.meshes.map {model.nodes[it.node].name})
        assertEquals(3f,track.duration,0f)
        val (wrong,issue)=readStorySet {scene(part="01a",fault="nativeAliasRetained")}
        assertNull(wrong);assertEquals(StorySetIssue.UNBOUND_PARENT,issue)
    }

    @Test fun unrelatedUnreadable01bDoesNotVeto01aOutsideItsAuthoredWindow(){
        val (model,track)=scene(part="01a",fault="siblingOut")
        assertEquals(listOf("Wall","Pane"),model.meshes.map {model.nodes[it.node].name})
        assertEquals(4f,track.duration,0f)
        val pane=model.nodes.indexOfFirst {it.name=="Pane"}
        assertEquals(true,track.sample(model.nodes,.5f)[pane].visible)
        val (wide,wideTrack)=scene(part="01a",fault="siblingOverlapValid")
        val second=wide.nodes.indexOfFirst {it.name=="BOnly"}
        assertTrue(second>=0)
        assertEquals(false,wideTrack.sample(wide.nodes,2.99f)[second].visible)
        assertEquals(true,wideTrack.sample(wide.nodes,3f)[second].visible)
    }

    @Test fun sameUnknownAndIntersectingUnreadableSiblingAreNeverSilentlySkipped(){
        for(fault in listOf("siblingSame","siblingUnknown","siblingOverlap")){
            val (model,problem)=readStorySet {scene(part="01a",fault=fault)}
            assertNull(fault,model)
            assertEquals(fault,if(fault=="siblingOverlap")StorySetIssue.UNREADABLE_SCENERY else StorySetIssue.AMBIGUOUS_PARENT,problem)
        }
    }

    @Test fun declaredPrefabDoesNotBecomeAnExposureEvenWithAValidMountTarget(){
        for(fault in listOf("unresolvedOverlap","wrongPrefab","nestedUnknownInside")){
            val (made,issue)=readStorySet {scene(part="01a",fault=fault)}
            assertNull(fault,made);assertEquals(fault,StorySetIssue.UNREADABLE_SCENERY,issue)
        }
        val (outside,track)=scene(part="01a",fault="unresolvedOutside")
        val wall=outside.nodes.indexOfFirst {it.name=="Wall"}
        assertEquals(true,track.sample(outside.nodes,.5f)[wall].visible)
        val (nested,nMotion)=scene(part="01a",fault="nestedUnknownOutside")
        val pane=nested.nodes.indexOfFirst {it.name=="Pane"}
        assertEquals(true,nMotion.sample(nested.nodes,.5f)[pane].visible)
    }

    @Test fun genuinelyEmptyPrefabCanStillGateItsOwnPreplacedObject(){
        val (model,track)=scene(part="01a",fault="nilExposure")
        val wall=model.nodes.indexOfFirst {it.name=="Wall"}
        assertEquals(false,track.sample(model.nodes,.5f)[wall].visible)
        assertEquals(true,track.sample(model.nodes,3f)[wall].visible)
    }

    @Test fun trimmed01aNeverProjectsItsUnusedHeadOrTailIntoAnAdjacentSibling(){
        for(fault in listOf("clippedLead","clippedTail")){
            val (model,track)=scene(part="01a",fault=fault)
            val wall=model.nodes.indexOfFirst {it.name=="Wall"}
            val t=if(fault=="clippedLead").25f else 7f
            assertEquals(fault,true,track.sample(model.nodes,t)[wall].visible)
            assertFalse(fault,model.nodes.any {it.name=="BOnly"})
            assertEquals(fault,if(fault=="clippedLead")4f else 8f,track.duration,0f)
        }
    }

    @Test fun originalEditFillsOnlyWholeUncoveredShotsOfTheSameRig(){
        val take=RecastTake("a","takes","A","rig","actor","rig")
        val start=DirectorClip("start",0f,2f,0f,1f,0f,0f,null,"")
        val lane=listOf(start to take)
        val target=start.copy(start=2f,length=1f,offset=1.5f,speed=1f)
        val lens=start.copy(start=4f,offset=.5f,speed=2f)
        val motion=start.copy(start=4f,offset=.25f,speed=1.5f)
        fun complete(clip:DirectorClip=motion,actor:RecastTake=take,shot:DirectorClip=target)=
            completeStoryLane(lane,listOf(clip to actor),listOf(shot to lens))
        val parts=complete()
        assertEquals(2,parts.size)
        assertSame(start,parts.first().first)
        val added=parts.last().first
        assertEquals(2f,added.start,0f)
        assertEquals(1f,added.length,0f)
        assertEquals(1f,added.offset,0f)
        assertEquals(.75f,added.speed,0f)
        assertEquals(lane,complete(motion.copy(length=.9f)))
        assertEquals(lane,complete(actor=take.copy(driver="other")))
        assertEquals(lane,complete(shot=target.copy(start=1.99f)))
    }

    private fun lensStory(name:String,length:Float,size:Int=1):DirectorAsset {
        val cues=List(size){i->DirectorClip("$name/$i",0f,length,0f,1f,0f,0f,null,"$name/$i")}
        return DirectorAsset(name,listOf(DirectorTrack("lens","镜头",cues,emptyList())),"$name.playable")
    }

    @Test fun malformedIncompleteOrAbsentAlternateLensesKeepTheWholeBaseline(){
        val base=lensStory("baseline",17f)
        val other=lensStory("verified-alternate",9f,2)
        for(require in listOf(false,true))for(fault in listOf("missing","partial","malformed")){
            val visited=mutableListOf<DirectorAsset>()
            val taken=readStoryPlayback<String,String>(base,other,null,require,"no camera",{cut->
                visited+=cut
                if(cut===base)mapOf(base.cameraClips.single() to "native-basis") else when(fault){
                    "missing"->emptyMap()
                    "partial"->mapOf(other.cameraClips.first() to "partial")
                    else->error("invalid sample")
                }
            },{_->error("must not open any set after the alternate lens fails")})
            assertSame(base,taken.cut)
            assertEquals(listOf(base,other).reversed(),visited)
            assertEquals(mapOf(base.cameraClips.single() to "native-basis"),taken.cameras)
            assertNull(taken.backdrop);assertEquals(StorySetIssue.ALTERNATE_CAMERA,taken.issue)
        }
    }

    @Test fun completeAlternateMountsOnlyItsOwnSetAndThatStageIsAtomic(){
        val base=lensStory("baseline",17f)
        val alternate=lensStory("authored",9f)
        for(failure in listOf(false,true)){
            val observed=mutableListOf<DirectorAsset>()
            val result=readStoryPlayback(base,alternate,null,true,"no lens",{cut->
                observed+=cut;mapOf(cut.cameraClips.single() to cut.name)
            },{cut->
                assertSame(alternate,cut)
                if(failure)error("unreadable material") else "verified stage"
            })
            assertSame(if(failure)base else alternate,result.cut)
            assertEquals(if(failure)listOf(alternate,base) else listOf(alternate),observed)
            assertEquals(if(failure)null else "verified stage",result.backdrop)
            assertEquals(if(failure)StorySetIssue.UNREADABLE_SCENERY else null,result.issue)
        }
    }

    @Test fun freeCameraSourceAndFatalChecksNeverBecomeADegradedAlias(){
        val free=lensStory("free",17f,0)
        val alternative=lensStory("free-authored",9f,0)
        val run=readStoryPlayback<String,String>(free,alternative,null,false,"no lens",{emptyMap()},{"set"})
        assertSame(alternative,run.cut);assertTrue(run.cameras.isEmpty());assertEquals("set",run.backdrop)
        for(problem in listOf(CancellationException(),java.io.InterruptedIOException(),SecurityException())){
            try{
                readStoryPlayback<String,String>(free,alternative,null,false,"no lens",{throw problem},{"set"})
                fail("fatal error must propagate")
            }catch(actual:Exception){assertSame(problem,actual)}
        }
    }

    @Test fun mountedAndHiddenStorySceneryShareTheSamePerformerDuration(){
        val (model,scenery)=scene(part="01a")
        val longer=StageMember(RigPlayback(model,model,scenery))
        val performer=StageMember(RigPlayback(model,model,object:SampledAnimation {
            override val duration=7.5f
            override fun sample(nodes:List<RigNode>,seconds:Float)=emptyList<LocalPose>()
        }))
        assertTrue(scenery.duration>7.5f)
        assertEquals(7.5f,workbenchDuration(listOf(longer,performer)),0f)
        assertEquals(7.5f,workbenchDuration(listOf(performer)),0f)
        assertTrue(longer.sync) // backdrop still samples the playhead for drawing
    }

    @Test fun optionalSceneDoesNotEatCancellationOrPermissionChanges(){
        assertThrows(CancellationException::class.java){optionalStorySet {throw CancellationException()}}
        assertThrows(SecurityException::class.java){optionalStorySet {throw SecurityException()}}
        assertThrows(InterruptedException::class.java){optionalStorySet {throw InterruptedException()}}
        assertThrows(java.io.InterruptedIOException::class.java){optionalStorySet {throw java.io.InterruptedIOException()}}
    }
}