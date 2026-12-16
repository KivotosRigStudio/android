package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Synthetic serialized graph with the pinned topology, not copied game data.
 * These tests run against the real production PPtr/parser, not a mock lookup. */
class LocalDirectorPrimaryTest {
    private class Graph(names:Set<String>){
        private val holders=names.associateWith {name->archive(name,names.filter {it!=name})}
        private val cabs=holders.mapValues {(_,value)->value.assets.single()}
        val library=UnityLibrary(holders.values)
        fun ref(owner:String,p:PrimaryRef):Map<String,Any>{
            val asset=cabs.getValue(owner)
            val id=if(owner==p.cab)0 else asset.externals.indexOf(p.cab).also{require(it>=0)}+1
            return mapOf("m_FileID" to id,"m_PathID" to p.id)
        }
        fun add(p:PrimaryRef,name:String,vararg fields:Pair<String,Any>):UnityObject{
            val asset=cabs.getValue(p.cab)
            val raw=name.toByteArray()
            val data=ByteBuffer.allocate(4+raw.size).order(ByteOrder.LITTLE_ENDIAN)
                .apply {putInt(raw.size);put(raw);rewind()}
            val values=mapOf("m_Name" to name,*fields)
            return UnityObject(asset,p.id,p.type,data){values}.also {asset.objects[p.id]=it}
        }
        companion object{
            private fun archive(name:String,external:List<String>):UnityArchive {
                val header=ByteBuffer.allocate(72).apply {
                    put("UnityFS\u0000".toByteArray()).putInt(7).put(0).put(0)
                    putLong(capacity().toLong()).putInt(24).putInt(24).putInt(0)
                }
                val data=ByteBuffer.allocate(4096).apply {
                    position(8);putInt(22)
                    position(24);putLong(capacity().toLong())
                    position(48);order(ByteOrder.LITTLE_ENDIAN)
                    put(0).putInt(13).put(1).putInt(0).putInt(0).putInt(0).putInt(external.size)
                    for(path in external)put(ByteArray(21)).put(path.toByteArray()).put(0)
                    rewind();order(ByteOrder.BIG_ENDIAN)
                }
                return UnityArchive(name,header.array()).apply {assets+=UnityAsset(name,data)}
            }
        }
    }
    private enum class Drift { NONE,DECOY_CAB,DUPLICATE,OVERRIDE_DIRECT,EMPTY_CAMERA,WRONG_EXPOSURE,
        BAD_DEFAULT_MOUNT,TARGET_OUTSIDE,SHIFT,ADDED_UNVERIFIED_OVERRIDE,SECOND_DIRECTOR,TOP_ACTOR }
    private fun native(key:String,origin:String="CHINA/73")=NativeActor(key,emptyList(),emptyList(),emptyMap(),origin)
    private fun cut(name:String,end:Float,tracks:List<DirectorTrack>)=DirectorAsset(name,tracks,"/fixture")
    private fun track(name:String,kind:String,vararg clips:DirectorClip)=DirectorTrack(name,kind,clips.toList(),emptyList())
    private fun clip(name:String,end:Float,anim:UnityObject?,at:Float=0f,fx:UnityObject?=null,slot:UnityObject?=null)=
        DirectorClip(name,at,end,0f,1f,0f,0f,anim,"/fixture",control=fx,controlAsset=slot)

    @Test fun stageRecordingsLeaveTheBodyOnItsChildTimeline(){
        val cab="cab-stage"
        val graph=Graph(setOf(cab))
        val camera=track("View","镜头",clip("Camera",2f,graph.add(PrimaryRef(cab,1,74),"Camera")))
        val control=track("Control","特效",clip("Motion",2f,null,fx=graph.add(PrimaryRef(cab,2,1),"Child")))
        val animation=track("Body","角色",clip("Motion",2f,graph.add(PrimaryRef(cab,3,74),"Body")))
        fun candidate(vararg lanes:DirectorTrack)=cut("Example_EX1_Cutin",2f,lanes.toList()).mayUseNestedBody()
        assertTrue(candidate(camera,control))
        assertTrue(candidate(camera,control,animation.copy(recordingCab=cab)))
        assertFalse(candidate(camera,control,animation))
        assertFalse(candidate(camera,animation.copy(recordingCab=cab)))
        assertFalse(candidate(control))
    }

    private data class Fixture(val g:Graph,val cut:DirectorAsset,val source:NativeActor,val spec:PrimaryReceipt)
    private fun fixture(key:String,drift:Drift=Drift.NONE):Fixture{
        val m=key=="ch0069"
        val name=if(m)"CH0069_Exs_Cutin" else "CH0082_EX1_Cutin"
        val end=if(m)5.633333206f else 9.866666794f
        val camera=PrimaryRef("cab-synthetic",110,74)
        val bare=Graph(setOf(camera.cab))
        val bareClip=bare.add(camera,"Camera")
        val base=track("Camera","镜头",clip("Camera",end,bareClip))
        val source=native(key)
        val r=requireNotNull(verifiedPrimaryReceipt(cut(name,end,listOf(base)),source))
        val all=listOf(r.bodyLane)+r.overrides
        val cabs=(listOf(r.slot,r.prefab,r.director,r.playable,r.animator,r.body,r.mesh,camera)+
            all.flatMap { lane->listOf(lane.track)+lane.parts.map{it.clip}}).map {it.cab}.toSet()+"cab-decoy"
        val g=Graph(cabs)
        fun pp(k:PrimaryRef,id:Long,type:Int)=PrimaryRef(k.cab,id,type)
        fun c(k:PrimaryRef,p:PrimaryRef)=mapOf("component" to g.ref(k.cab,p))
        val cam=g.add(camera,"Camera")
        val wrapper=pp(r.prefab,200,4)
        val extraDirector=pp(r.prefab,202,320)
        val bodyTransform=pp(r.prefab,201,4)
        val animatorLookalike=PrimaryRef("cab-decoy",r.animator.id,95)
        val companion=pp(r.prefab,205,95)
        val companionActor=pp(r.prefab,207,1)
        val companionLane=pp(r.playable,208,114)
        val foreignOverride=pp(r.playable,218,114)
        val components=listOf(c(r.prefab,wrapper),c(r.prefab,r.director))+
            if(drift==Drift.SECOND_DIRECTOR)listOf(c(r.prefab,extraDirector)) else emptyList()
        val prefab=g.add(r.prefab,"Exact verified native prefab","m_Component" to components)
        g.add(extraDirector,"","m_Enabled" to 1)
        g.add(bodyTransform,"Transform","m_Father" to g.ref(wrapper.cab,if(drift==Drift.TARGET_OUTSIDE)pp(wrapper,0,4) else wrapper),
            "m_GameObject" to g.ref(bodyTransform.cab,r.body),"m_Children" to emptyList<Any>())
        g.add(wrapper,"Transform","m_GameObject" to g.ref(wrapper.cab,r.prefab),"m_Children" to listOf(g.ref(wrapper.cab,bodyTransform)))
        g.add(r.body,"Original role","m_Component" to listOf(c(r.body,bodyTransform),c(r.body,r.animator)))
        g.add(r.animator,"","m_GameObject" to g.ref(r.animator.cab,r.body))
        g.add(animatorLookalike,"","m_GameObject" to g.ref(animatorLookalike.cab,r.body))
        g.add(companionActor,"Companion","m_Component" to listOf(c(companionActor,companion)))
        g.add(companion,"","m_GameObject" to g.ref(companion.cab,companionActor))
        fun binding(track:PrimaryRef,actor:PrimaryRef)=mapOf("key" to g.ref(r.director.cab,track),"value" to g.ref(r.director.cab,actor))
        val links=buildList{
            add(binding(r.bodyLane.track,if(drift==Drift.DECOY_CAB)animatorLookalike else r.animator))
            add(binding(companionLane,companion))
            if(drift==Drift.DUPLICATE)add(binding(r.bodyLane.track,r.animator))
            if(drift==Drift.OVERRIDE_DIRECT)add(binding(r.overrides.single().track,r.animator))
        }
        g.add(r.director,"","m_GameObject" to g.ref(r.director.cab,r.prefab),
            "m_PlayableAsset" to g.ref(r.director.cab,r.playable),"m_Enabled" to 1,"m_SceneBindings" to links)
        g.add(r.playable,"Bound Timeline","m_Tracks" to listOf(g.ref(r.playable.cab,r.bodyLane.track),g.ref(r.playable.cab,companionLane)))
        fun segments(lane:PrimaryLane,index:Int){
            val entries=lane.parts.mapIndexed {i,part->
                g.add(part.clip,"not a matching display name")
                val asset=pp(lane.track,300L+index*20+i,114)
                g.add(asset,"","m_Clip" to g.ref(asset.cab,part.clip))
                mapOf("m_Asset" to g.ref(lane.track.cab,asset),"m_DisplayName" to "Motion",
                    "m_Start" to (part.at+if(drift==Drift.SHIFT && index==0 && i==0).04f else 0f),
                    "m_Duration" to part.length,"m_ClipIn" to 0f,"m_TimeScale" to 1f,
                    "m_EaseInDuration" to 0f,"m_EaseOutDuration" to 0f)
            }
            val children=if(index==0)buildList {
                addAll(r.overrides.map {g.ref(lane.track.cab,it.track)})
                if(drift==Drift.ADDED_UNVERIFIED_OVERRIDE)add(g.ref(lane.track.cab,foreignOverride))
            }else emptyList()
            g.add(lane.track,"Localized Arbitrary Label",
                "m_Clips" to entries,"m_InfiniteClip" to g.ref(lane.track.cab,pp(lane.track,0,74)),
                "m_Children" to children)
        }
        all.forEachIndexed {i,lane->segments(lane,i)}
        // Same character-like label and even the same motion asset are permitted
        // for another actor; the actual binding still cannot change the primary.
        segments(PrimaryLane(companionLane,r.bodyLane.parts),6)
        if(drift==Drift.ADDED_UNVERIFIED_OVERRIDE)segments(PrimaryLane(foreignOverride,r.bodyLane.parts),7)
        val mount=if(drift==Drift.BAD_DEFAULT_MOUNT)r.prefab else pp(r.prefab,0,1)
        val slot=g.add(r.slot,"Control","prefabGameObject" to g.ref(r.slot.cab,r.prefab),"active" to 1,
            "updateDirector" to 1,"sourceGameObject" to mapOf(
                "exposedName" to if(drift==Drift.WRONG_EXPOSURE)777 else r.exposed.toInt(),
                "defaultValue" to if(mount.id==0L)mapOf<String,Any>("m_FileID" to 0,"m_PathID" to 0L) else g.ref(r.slot.cab,mount)))
        val root=listOfNotNull(
            track("Director Spawn","特效",clip("Control",end,null,fx=prefab,slot=slot)),
            if(drift==Drift.EMPTY_CAMERA)null else track("Camera","镜头",clip("Camera",end,cam)),
            if(drift==Drift.TOP_ACTOR)track("Real top role","角色",clip("Body",end,cam)) else null)
        return Fixture(g,cut(name,end,root),source,r)
    }

    @Test fun selectsOnlyTheExactAuthorAnimatorWithItsOwnMaterialOverrideAndSenaFiveSlices(){
        for(key in listOf("ch0069","ch0082")){
            val f=fixture(key)
            val proof=requireNotNull(f.g.library.resolvePrimaryBinding(f.cut,f.source))
            assertEquals(f.spec.animator.cab,proof.target.asset.name)
            assertTrue(f.spec.body.matches(proof.target))
            assertEquals(1,proof.parents.size)
            assertTrue(f.spec.prefab.matches(proof.parents.single()))
            assertEquals(2,proof.tracks.size)
            assertEquals(if(key=="ch0069")1 else 5,proof.tracks.first().clips.size)
            assertEquals(f.cut.duration,proof.control.length,0f)
            for((i,take) in proof.tracks.first().clips.withIndex()){
                assertTrue(f.spec.bodyLane.parts[i].clip.matches(take.animation))
                assertEquals(take.start,take.start+take.local(take.start),0f)
            }
            assertTrue(f.spec.overrides.single().parts.single().clip.matches(proof.tracks.last().clips.single().animation))
        }
    }

    @Test fun wrongCabDuplicateOverridesAndWrongHierarchyCannotChooseAnotherActor(){
        for(drift in listOf(Drift.DECOY_CAB,Drift.DUPLICATE,Drift.OVERRIDE_DIRECT,Drift.TARGET_OUTSIDE,
            Drift.ADDED_UNVERIFIED_OVERRIDE,Drift.SECOND_DIRECTOR,Drift.SHIFT)){
            val f=fixture("ch0069",drift)
            assertThrows(drift.name,IllegalStateException::class.java){f.g.library.resolvePrimaryBinding(f.cut,f.source)}
        }
    }

    @Test fun wrongNamedExposureOrNonzeroDefaultCannotDropTheMount(){
        for(drift in listOf(Drift.WRONG_EXPOSURE,Drift.BAD_DEFAULT_MOUNT)){
            val f=fixture("ch0082",drift)
            assertThrows(IllegalArgumentException::class.java){f.g.library.resolvePrimaryBinding(f.cut,f.source)}
        }
    }

    @Test fun aNamedExposureCanUseDefaultOnlyAfterReadingTheExactCompleteTable(){
        val key=1234
        val explicit=mapOf<String,Any>("m_FileID" to 0,"m_PathID" to 4321L)
        val a=mapOf<String,Any>("first" to key,"second" to explicit)
        fun table(vararg rows:Map<String,Any>)=mapOf("m_References" to rows.toList())
        assertNull(primaryVerifiedExposure(table(),key))
        assertEquals(explicit,primaryVerifiedExposure(table(a),key))
        assertThrows(IllegalArgumentException::class.java){primaryVerifiedExposure(null,key)}
        assertThrows(IllegalArgumentException::class.java){primaryVerifiedExposure(table(a,a),key)}
        assertThrows(IllegalArgumentException::class.java){primaryVerifiedExposure(table(mapOf("first" to key)),key)}
    }

    @Test fun sourceOriginIsTransferredWithoutDoubleRotationOrChangingReceiverScale(){
        val source=floatArrayOf(0f,2f,0f,0f,-3f,0f,0f,0f,0f,0f,4f,0f,11f,-6f,8f,1f)
        val root=LocalPose(floatArrayOf(2f,3f,4f),identityRotation,floatArrayOf(4f,5f,6f))
        assertArrayEquals(floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,9f,-9f,4f,1f),
            primaryBorrowedOrigin(source,root),0f)
    }

    @Test fun ordinaryTopBodyAmbiguityAndNoCameraStayOnOldRoute(){
        val f=fixture("ch0069",Drift.TOP_ACTOR)
        assertFalse(primaryOwnsActorLanes(f.cut,f.cut.tracks.filter {it.kind=="角色"},true))
        assertTrue(primaryOwnsActorLanes(f.cut,emptyList(),true))
        assertFalse(primaryOwnsActorLanes(f.cut,emptyList(),false))
        val no=fixture("ch0069",Drift.EMPTY_CAMERA)
        assertNull(no.g.library.resolvePrimaryBinding(no.cut,no.source))
        assertNull(f.g.library.resolvePrimaryBinding(f.cut,native("ch0069","JAPAN/73")))
        assertNull(f.g.library.resolvePrimaryBinding(f.cut,native("ch0069","CHINA/74")))
        assertNull(f.g.library.resolvePrimaryBinding(f.cut.copy(name="Reizyo_Original_EX1_CutIn"),f.source))
    }
}
