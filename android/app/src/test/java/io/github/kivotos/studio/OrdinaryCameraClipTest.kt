package io.github.kivotos.studio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class OrdinaryCameraClipTest {
    private fun crc(s:String)=CRC32().apply { update(s.toByteArray(Charsets.UTF_8)) }.value.toInt()
    private val fov=3138646591L.toInt()
    private val face=0x12345678
    private val arm="Bip001/Bip001 L Forearm"
    private val mouth="Bip001/Mouth_003"
    private val actor=run {
        val scale=floatArrayOf(1f,1f,1f)
        fun node(name:String,parent:Int,path:String,faceId:Int?=null)=RigNode(name,parent,path,
            FloatArray(3),identityRotation,scale,true,
            morphWeights=faceId?.let {floatArrayOf(0f)},shapeIds=faceId?.let {intArrayOf(it)} ?: IntArray(0))
        NativeActor("aris_original",listOf(node("Root",-1,"Root"),node("Bip001",0,"Root/Bip001"),
            node("Bip001 L Forearm",1,"Root/$arm"),node("Mouth_003",1,"Root/$mouth",face)),emptyList(),emptyMap())
    }

    private fun row(type:Int,path:String,attr:Int,custom:Int=0)=mapOf(
        "typeID" to type,"path" to crc(path),"attribute" to attr,"customType" to custom,
        "isPPtrCurve" to false,"isIntCurve" to false)

    private val camera=listOf(row(4,"Camera001",2),row(20,"Camera001",fov))
    private fun clip(vararg rows:Map<String,Any>,name:String="Aris_Original_Exs_Cam",
                     events:List<Map<String,Any>> = emptyList(), pathMap:Map<Int,Int>?=null):UnityAnimation =
        UnityAnimation(actor,source(rows,name,events),pathMap)

    private fun source(rows:Array<out Map<String,Any>>,name:String,events:List<Map<String,Any>>,
                       decoded:()->Unit={}):UnityObject {
        val header=ByteBuffer.allocate(96).apply {
            position(8);putInt(22);position(24);putLong(capacity().toLong())
            position(48);order(ByteOrder.LITTLE_ENDIAN)
            put(0);putInt(13);put(1);repeat(4){putInt(0)}
            rewind();order(ByteOrder.BIG_ENDIAN)
        }
        val asset=UnityAsset("cab-ordinary-camera-role-fixture",header)
        val constants=rows.flatMap { r->
            if(r.i("typeID")!=4)listOf(1f) else when(r.i("attribute")){
                2->listOf(0f,0f,0f,1f);1,3,4->listOf(0f,0f,0f);else->listOf(0f)
            }
        }.toFloatArray()
        val data=mapOf("m_StreamedClip" to mapOf("curveCount" to 0,"data" to IntArray(0)),
            "m_DenseClip" to mapOf("m_SampleArray" to FloatArray(0),"m_CurveCount" to 0,"m_SampleRate" to 1f,"m_BeginTime" to 0f),
            "m_ConstantClip" to mapOf("data" to constants))
        val label=name.toByteArray()
        val raw=ByteBuffer.allocate(label.size+4).apply {putInt(label.size);put(label);rewind()}
        return UnityObject(asset,1,74,raw){
            decoded()
            mapOf("m_Name" to name,"m_ClipBindingConstant" to mapOf("genericBindings" to rows.toList()),"m_Events" to events,
                "m_MuscleClip" to mapOf("m_StartTime" to 0f,"m_StopTime" to 4f,"m_Clip" to mapOf("data" to data)))
        }
    }

    @Test fun nativePoseFollowsUnkeyedHaloAndHonorsBagPreference(){
        val head=actor.nodes[2].copy(name="Bip001 Head",path="Root/Bip001/Bip001 Head",position=floatArrayOf(0f,1f,0f))
        val halo=head.copy(name="HaloRoot",path="Root/HaloRoot",parent=0,position=floatArrayOf(0f,2f,0f))
        val bag=halo.copy(name="bone_bag_string_01",path="Root/bone_bag_string_01")
        val rig=NativeActor("ch0251",actor.nodes.take(2)+listOf(head,halo,bag),emptyList(),emptyMap())
        rig.detachedHalo=3
        fun play(keyed:Boolean,bagVisible:Boolean):List<LocalPose>{
            val rows=mutableListOf(row(4,"Bip001/Bip001 Head",1))
            if(keyed)rows.add(row(4,"HaloRoot",1))
            val take=UnityAnimation(rig,source(rows.toTypedArray(),"CH0251_Cafe_Reaction",emptyList()))
            take.markOrdinaryTakes()
            return RigPlayback(rig,rig,take,RigEdits(showBandBag=bagVisible)).pose(0f)
        }
        val follow=play(false,false)
        assertEquals(1f,follow[3].position[1],1e-5f)
        assertEquals(.001f,follow[4].scale[0],1e-5f)
        val authored=play(true,true)
        assertEquals(0f,authored[3].position[1],1e-5f)
        assertEquals(1f,authored[4].scale[0],1e-5f)
    }

    @Test fun ordinaryPickerUsesTheSameEvidenceAsPlaybackWithOneLengthRead() {
        fun check(expected:Boolean,extra:List<Map<String,Any>>,events:List<Map<String,Any>> = emptyList()){
            var reads=0
            val obj=source((camera+extra).toTypedArray(),"Any_Take",events){reads++}
            val item=unityClipIndex(listOf(obj)).getValue("Any_Take")
            assertEquals(0,reads)
            assertEquals(4f,requireNotNull(item.duration),0f)
            assertEquals(expected,item.cameraOnlyFor(actor))
            assertEquals(1,reads)
            assertEquals(expected,(item.open(actor) as UnityAnimation).ordinaryCameraOnly)
        }
        check(true,emptyList())
        check(false,listOf(row(4,arm,2)))
        check(false,listOf(row(137,mouth,face)))
        check(false,listOf(row(1,mouth,crc("m_IsActive"))))
        check(false,emptyList(),listOf(mapOf("functionName" to "AnAuthorEvent")))
        val added=RigClip("Aris_Original_Exs_Cam",{4f}){error("must not open an imported clip")}
        assertFalse(added.cameraOnlyFor(actor))
    }

    @Test fun incompleteCameraHintsDoNotBreakThePickerOrDisableUnprovenRows() {
        val missingPath = row(4,arm,2) - "path"
        val missingAttribute = row(137,mouth,face) - "attribute"
        for(extra in listOf(missingPath,missingAttribute)){
            val obj=source((camera+extra).toTypedArray(),"Partial",emptyList())
            val item=unityClipIndex(listOf(obj)).getValue("Partial")
            assertEquals(4f,requireNotNull(item.duration),0f)
            assertFalse(item.cameraOnlyFor(actor))
        }
    }

    @Test fun cameraOnlyNotStandaloneRegardlessOfTheNameAndFourSecondDuration() {
        val visible=clip(*camera.toTypedArray(),name="Not_Called_A_Camera")
        assertEquals(4f,visible.duration,0f)
        assertTrue(visible.animatedNodes.isEmpty())
        assertTrue(visible.ordinaryCameraOnly)
        assertTrue(clip(row(20,"",fov),row(4,"",2)).ordinaryCameraOnly)
        assertTrue(clip(row(4,"Camera001",2)).ordinaryCameraOnly)
    }

    @Test fun mixedCameraAndBodyRemainsUsableEvenWithCameraSuffixOrRootMotion() {
        val mixed=clip(*camera.toTypedArray(),row(4,arm,2),name="Fuuka_Original_Exs_Cam")
        assertFalse(mixed.ordinaryCameraOnly)
        assertEquals(setOf(2),mixed.animatedNodes)
        assertFalse(clip(*camera.toTypedArray(),row(4,"",2)).ordinaryCameraOnly)
    }

    @Test fun eventsAndMouthOnlyAreNotRejected() {
        val event=mapOf("functionName" to "SetMouthTile","time" to 1f,"intParameter" to 3)
        val mouth=clip(*camera.toTypedArray(),events=listOf(event))
        assertFalse(mouth.ordinaryCameraOnly)
        assertEquals(3,mouth.mouthTile(1.2f))
        assertFalse(clip(*camera.toTypedArray(),events=listOf(mapOf("functionName" to "AnAuthorEvent"))).ordinaryCameraOnly)
    }

    @Test fun renderVisibilityMouthShapesAndMaterialKeepAnOrdinaryVariant() {
        assertFalse(clip(*camera.toTypedArray(),row(1,mouth,crc("m_IsActive"))).ordinaryCameraOnly)
        assertFalse(clip(*camera.toTypedArray(),row(137,mouth,crc("m_Enabled"))).ordinaryCameraOnly)
        assertFalse(clip(*camera.toTypedArray(),row(137,mouth,face)).ordinaryCameraOnly)
        assertFalse(clip(*camera.toTypedArray(),row(23,mouth,(4 shl 28) or (crc("_Color") and 0x0fffffff),22)).ordinaryCameraOnly)
    }

    @Test fun staticAndOtherUnmatchedClipsAreNotGuessedToBeCameraBySuffix() {
        assertFalse(clip().ordinaryCameraOnly)
        assertFalse(clip(row(4,"otherRoot/otherObject",2)).ordinaryCameraOnly)
        assertFalse(clip(row(4,arm,2)).ordinaryCameraOnly)
    }

    @Test fun noMappedActorChannelsCannotReplaceAPreviousPose() {
        val unknown=mapOf("functionName" to "AnAuthorEvent")
        for(bad in listOf(clip(),clip(row(4,"otherRoot/otherObject",2)),
            clip(*camera.toTypedArray(),events=listOf(unknown)),clip(events=listOf(unknown)),
            clip(row(137,mouth,face+1)),clip(row(23,mouth,1234,22)))){
            assertThrows(IllegalArgumentException::class.java){bad.requireUsableOrdinaryTake()}
        }
    }

    @Test fun supportedConstantFaceVisibilityTintAndMouthEventsRemainPlayable() {
        val mouthCue=mapOf("functionName" to "SetMouthTile","time" to 1f,"intParameter" to 3)
        for(good in listOf(clip(row(4,arm,2)),clip(row(137,mouth,face)),
            clip(row(1,mouth,crc("m_IsActive"))),clip(row(137,mouth,crc("m_Enabled"))),
            clip(row(23,mouth,(4 shl 28) or (crc("_Color") and 0x0fffffff),22)),
            clip(events=listOf(mouthCue)),clip(*camera.toTypedArray(),row(4,arm,2)))){
            good.requireUsableOrdinaryTake()
        }
    }

    @Test fun onlyEnabledOrdinarySegmentsNeedActorChannels() {
        val parts=listOf(clip(row(4,arm,2)),clip(row(4,"bad",2)))
        ClipChain(parts,enabled=false).requireUsableOrdinaryTake()
        ClipChain(parts,joint=true,enabled=true).requireUsableOrdinaryTake()
        assertThrows(IllegalArgumentException::class.java){ClipChain(parts,enabled=true).requireUsableOrdinaryTake()}
    }

    @Test fun explicitDirectorOrCameraMapIsNotAnOrdinaryPickerTake() {
        val forced=clip(*camera.toTypedArray(),pathMap=mapOf(crc("Camera001") to 0))
        assertFalse(forced.ordinaryCameraOnly)
        assertEquals(setOf(0),forced.animatedNodes)
    }
}
