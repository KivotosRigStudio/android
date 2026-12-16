package io.github.kivotos.studio

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

/** JNI entry points for the Unity player in this process. Only the selected cut's bundles are exposed. */
object UnityBundleBridge {
    internal class Session(
        val key: String,
        val timeline: String,
        val bundles: Map<String, GameBundle>,
        val read: (GameBundle) -> ByteArray,
        val status: (String) -> Unit,
        val close: () -> Unit = {},
        val replacement:RigPlayback? = null,
        val bindings:String="",
        val timelinePath:String="",
        faceActor:ExFace?=null,
        faceMotion:ExFace?=null,
        val edits:RigEdits=RigEdits(),
        val region:String="",
        val weapon:Equipment=Equipment(),
        val halo:Equipment=Equipment(),
        val live:UnityLiveRecast?=null,
        val primaryTrackProof:String="",
        val originalSticker:OriginalStickerProof?=null,
        val originalCutOwners:UnityCutOwners?=null,
        val controlTimeline:SelectedControlTimeline?=null,
    ) {
        init {
            require(if(live==null)primaryTrackProof.isEmpty() else live.playback===replacement)
            require(originalCutOwners==null || originalCutOwners.actor in bundles && originalCutOwners.timeline in bundles)
            if(controlTimeline!=null && controlTimeline.delivery.isNotEmpty()){
                require(originalCutOwners!=null && originalCutOwners.timeline in controlTimeline.delivery.keys &&
                    controlTimeline.delivery.keys.all {it in bundles})
            }
        }
        val playbackGate=UnityPlaybackGate()
        val sticker=UnityStickerGate(playbackGate,live!=null ||
            (replacement==null && originalSticker?.actor==key && originalSticker.cut==timeline))
        val faceActor=replacement?.actor?.face ?: faceActor
        val faceMotion=faceMotion ?: replacement?.motionFace
        val eyeSource=when(edits.eyeSource){
            "动作 B"->if(replacement!=null)this.faceMotion else null
            "动作 C"->edits.faceDonor
            else->null
        }
        val mouthSource=when(edits.mouthSource){
            "动作 C"->edits.faceDonor?.mouth
            "动作 B"->null
            else->this.faceActor?.mouth?.takeIf {it.material=="np0269_eyemouth"}
        }
        val roles=if(replacement==null)emptyList() else replacement.animation.localDirector?.performers.orEmpty().map {
            RigPlayback(replacement.actor,replacement.driver,it,replacement.edits)
        }
        val keepWeaponB=weapon.source=="B" && !weapon.adjusted
        val attachments=roles.ifEmpty {listOfNotNull(replacement)}.map {playback->
            val host=StageMember(playback)
            listOf("weapon" to weapon,"halo" to halo).mapNotNull { (kind,item)->
                if(item.source=="隐藏" || !item.adjusted && (item.source=="A" || kind=="weapon"))return@mapNotNull null
                requireNotNull(mountedEquipment(host,kind,item)){
                    "$region · $key · $timeline · ${item.donor?.key ?: item.source} 缺少${if(kind=="halo")"光环" else "武器"}"
                }
            }
        }
        @Volatile var haloPreviewNotice:String?=null
        val liveHalos by lazy {
            live?.playback?.let {p->p.driver.personalHaloProof(live=true) to p.actor.personalHaloProof(live=true)}
        }
        val morphCounts=replacement?.actor?.nodes?.map {it.morphWeights?.size ?: 0}?.toIntArray() ?: IntArray(0)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var session: Session? = null
    internal val active get() = session != null
    internal val playbackGate get() = session?.playbackGate
    internal var onStatus: ((String) -> Unit)? = null
    internal var onReady: ((Float) -> Unit)? = null

    internal fun open(value: Session) {
        check(session == null) { "请先退出当前 Unity 演出" }
        require(value.bundles.isNotEmpty()) { "当前服缺少演出资源包" }
        session = value
    }

    /** No C11 JNI/AAR v1 consumer has claimed the exact bytes and graph. No legacy fallback. */
    internal fun rejectNestedWithoutConsumerV1(request:UnityNestedWireV1):Nothing =
        request.rejectWithoutNativeConsumer()

    private fun current() = checkNotNull(session) { "请从工作室重新选择 EX Cut-in" }

    @JvmStatic fun bundleNames(): Array<String> = current().bundles.keys.toTypedArray()
    @JvmStatic fun characterKey(): String = current().key
    @JvmStatic fun timelineName(): String = current().timeline

    @JvmStatic fun bindingData():String = current().bindings
    @JvmStatic fun timelinePath():String = current().timelinePath
    @JvmStatic fun originalCutOwners():Array<String> = current().originalCutOwners?.let {arrayOf(it.actor,it.timeline)} ?: emptyArray()
    @JvmStatic fun replacementKey():String = current().replacement?.actor?.key.orEmpty()
    @JvmStatic fun bonePaths():Array<String> = requireNotNull(current().replacement).actor.nodes
        .map { it.path.substringAfter('/',"") }.toTypedArray()

    @JvmStatic fun hiddenPaths(actor:Boolean):Array<String> {
        val session=current()
        val playback=requireNotNull(session.replacement)
        val rig=if(actor)playback.actor else playback.driver
        // The new bridge supplies positive renderer ownership separately.
        // An older Unity AAR must not silently activate the legacy blanket.
        check(session.live==null){"Unity 播放器版本不支持本机原演出换人"}
        val props=rig.propGroups["weapon"].orEmpty().map {rig.meshes[it].node}.toSet()
        val hidden=if(actor)buildSet {
            val borrowed=!rig.key.equals(playback.driver.key,true) || rig.origin!=playback.driver.origin
            for(mesh in rig.meshes){
                val node=rig.nodes[mesh.node]
                if(node.name in session.edits.hidden || borrowed && mesh.isBorrowedFaceOverlay(node))add(mesh.node)
            }
            if(session.weapon.source!="A" || session.weapon.adjusted)addAll(props)
            if(session.halo.source!="A" || session.halo.adjusted)
                addAll(equipmentMeshes(rig,"halo").map {rig.meshes[it].node})
        } else rig.nodes.indices.filterNot {session.keepWeaponB && it in props}
        return hidden.map {rig.nodes[it].path.substringAfter('/',"")}.toTypedArray()
    }

    @JvmStatic fun faceSettings():String {
        val s=current()
        val settings=JSONObject().put("material",s.faceActor?.material.orEmpty())
            .put("mouth",s.edits.mouthSource)
            .put("sync",s.edits.expressions && s.edits.mix[BoneGroup.FACE]!=BoneSource.REST)
        if(s.edits.eyeSource=="动作 C" || s.edits.eyeSource=="动作 B" && s.replacement!=null){
            val actor=requireNotNull(s.faceActor){"演员 A 缺少面部材质"}
            val donor=requireNotNull(s.eyeSource){"${s.edits.eyeSource} 缺少面部材质"}
            val target=requireNotNull(actor.eyes){"${actor.actor} · 演员 A 缺少眼睛贴图"}
            val source=requireNotNull(donor.eyes){"${donor.actor} · ${s.edits.eyeSource} 缺少眼睛贴图"}
            settings.put("ownWidth",target.width).put("ownHeight",target.height)
                .put("eyeWidth",source.width).put("eyeHeight",source.height).put("lift",donor.grayPadding)
            if(actor.iris!=null && donor.iris!=null && (actor.split || donor.split)){
                settings.put("ownIris",JSONArray(actor.iris.asList())).put("eyeIris",JSONArray(donor.iris.asList()))
                    .put("separate",!actor.split && donor.split)
            }
        }
        if(s.edits.mouthSource=="动作 C" || s.mouthSource!=null){
            val atlas=requireNotNull(s.mouthSource){"动作 C 缺少嘴型图集"}
            val texture=requireNotNull(atlas.texture){"${atlas.material} · 缺少本机嘴型图集"}
            settings.put("mouthWidth",texture.width).put("mouthHeight",texture.height)
                .put("columns",atlas.columns).put("rows",atlas.rows)
                .put("mouthST",JSONArray(atlas.bind.asList())).put("mouthMaterial",atlas.material)
        }
        return settings.toString()
    }

    @JvmStatic fun eyeSides():ByteArray=requireNotNull(current().faceActor?.eyeSides){"演员 A 缺少双眼 UV 数据"}
    @JvmStatic fun facePixels(index:Int):ByteArray {
        val s=current()
        val image=requireNotNull(when(index){
            0->s.faceActor?.eyes
            1->s.eyeSource?.eyes
            else->s.mouthSource?.texture
        }){"缺少本机面部贴图"}
        val size=image.validatedFaceByteCount()
        if(image.format==4)return image.pixels.copyOf(size)
        if(image.format==RigTexture.ENCODED){
            val options=BitmapFactory.Options().apply {inPremultiplied=false}
            val bitmap=requireNotNull(BitmapFactory.decodeByteArray(image.pixels,0,image.pixels.size,options)){"无法解码 GLB 面部贴图"}
            try {
                require(bitmap.width==image.width && bitmap.height==image.height && bitmap.rowBytes>=bitmap.width*4){"GLB 面部贴图尺寸不匹配"}
                val pixels=ByteBuffer.allocate(bitmap.byteCount)
                bitmap.copyPixelsToBuffer(pixels)
                val out=ByteArray(size)
                val stride=bitmap.width*4
                for(y in 0 until bitmap.height){
                    val start=y*bitmap.rowBytes
                    pixels.array().copyInto(out,(bitmap.height-y-1)*stride,start,start+stride)
                }
                return out
            } finally {bitmap.recycle()}
        }
        require(image.astcBlock>0){"不支持的面部贴图格式 ${image.format}"}
        val bytes=ByteBuffer.allocateDirect(image.pixels.size).put(image.pixels).apply {rewind()}
        val pixels=ByteBuffer.allocateDirect(size)
        check(AstcDecoder.decode(bytes,image.width,image.height,image.astcBlock,pixels)){"面部贴图解码失败"}
        return ByteArray(size).also {pixels.get(it)}
    }

    @JvmStatic fun replacementMorphCounts():IntArray=current().morphCounts
    @JvmStatic fun replacementRoles():Array<String> = current().roles.map {
        it.animation.localDirector!!.timeline.actorClips.first().animation!!.name
    }.toTypedArray()
    @JvmStatic fun keepDriverProps()=current().keepWeaponB
    @JvmStatic fun equipmentData():String {
        val items=JSONArray()
        for(member in current().attachments.firstOrNull().orEmpty()){
            val rig=member.playback.actor
            val anchor=requireNotNull(member.anchor)
            val p=member.place
            items.put(JSONObject().put("key",rig.key).put("target",anchor.node).put("source",anchor.source ?: -1)
                .put("paths",JSONArray(rig.nodes.map {it.path.substringAfter('/',"")}))
                .put("shown",JSONArray(member.only.orEmpty().map {rig.meshes[it].node}))
                .put("offset",JSONArray(listOf(p.x,p.y,p.z,p.pitch,p.yaw,p.roll,
                    (if(p.flipX)-1f else 1f)*(p.scaleX ?: p.scale),p.scaleY ?: p.scale,p.scaleZ ?: p.scale))))
        }
        return JSONObject().put("items",items).toString()
    }
    @JvmStatic fun equipmentPose(seconds:Float,role:Int,index:Int):FloatArray {
        val playback=current().attachments[role][index].playback
        return packPose(playback.pose(seconds),IntArray(0))
    }
    @JvmStatic fun unityLiveReplacement():Boolean=current().live!=null
    @JvmStatic fun sourcePrimaryTrackProof():String=current().primaryTrackProof
    @JvmStatic fun hasNestedPerformer():Boolean=current().controlTimeline!=null
    @JvmStatic fun sourceBonePaths():Array<String> = requireNotNull(current().live).sourcePaths.copyOf()
    @JvmStatic fun sourceRequiredBones():IntArray=requireNotNull(current().live).required.copyOf()
    @JvmStatic fun sourceModelRootName():String=requireNotNull(current().live).playback.driver.nodes.first().name
    @JvmStatic fun replacementModelRootName():String=requireNotNull(current().live).playback.actor.nodes.first().name
    @JvmStatic fun replacementSourceMountPath(role:Int):String {
        require(role==0 && current().live!=null)
        return "" // No override; Unity must prove the actual original Animator binding.
    }
    @JvmStatic fun sourceActorRendererPaths(role:Int):Array<String> {
        require(role==0)
        return requireNotNull(current().live).driverRenderers.copyOf()
    }
    @JvmStatic fun replacementRendererPaths(role:Int):Array<String> {
        require(role==0)
        return requireNotNull(current().live).actorRenderers.copyOf()
    }
    private fun personalHalos(role:Int):Pair<PersonalHaloProof,PersonalHaloProof> {
        require(role==0)
        return requireNotNull(current().liveHalos)
    }
    private fun legacyPersonalHalos(role:Int)=personalHalos(role).also {(source,receiver)->
        requireLegacyPersonalHalos(source,receiver)
    }
    @JvmStatic fun sourceHaloRendererPaths(role:Int):Array<String> = legacyPersonalHalos(role).first.rendererPaths()
    @JvmStatic fun replacementHaloRendererPaths(role:Int):Array<String> = legacyPersonalHalos(role).second.rendererPaths()
    @JvmStatic fun liveHaloEvidence(role:Int):String=liveHaloEvidenceFor(role,v2=false)
    @JvmStatic fun liveHaloEvidenceV2(role:Int):String=liveHaloEvidenceFor(role,v2=true)
    private fun liveHaloEvidenceFor(role:Int,v2:Boolean):String {
        val session=current()
        val live=requireNotNull(session.live)
        val (b,a)=if(v2)personalHalos(role) else legacyPersonalHalos(role)
        // These arrays share the exact order of the validated body renderer paths.
        return JSONObject().put("source",JSONObject(b.wire(v2))).put("receiver",JSONObject(a.wire(v2)))
            .put("sourceRegions",JSONArray(live.driverRegions))
            .put("receiverRegions",JSONArray(live.actorRegions))
            .put("syncExpressions",session.edits.expressions && session.edits.mix[BoneGroup.FACE]!=BoneSource.REST)
            .put("receiverOffset",if(a.state==HaloState.VerifiedPresent && !a.direct)live.playback.actor.haloOffset()?.json() else null)
            .toString()
    }
    // Owned by this active session only. Native writes before ready; unexpected later status or
    // callback reordering must not restore the export button or erase the qualification.
    internal val currentHaloPreviewNotice get()=session?.haloPreviewNotice
    internal val stickerGate get()=session?.sticker
    @JvmStatic fun actorStickerSession():Int=stickerGate?.token ?: 0
    @JvmStatic fun originalActorStickerProof():String=originalActorStickerProofFor(v2=false)
    @JvmStatic fun originalActorStickerProofV2():String=originalActorStickerProofFor(v2=true)
    private fun originalActorStickerProofFor(v2:Boolean):String {
        val s=session ?: return ""
        if(s.sticker.token==0 || s.replacement!=null)return ""
        val proof=s.originalSticker ?: return ""
        // Old preview may continue, but never qualify a sticker with an unrepresentable leaf identity.
        if(!v2 && !proof.halo.legacyCompatible)return ""
        return optionalLampInfo {proof.json(v2)}.orEmpty()
    }
    @JvmStatic fun markActorStickerAvailable(token:Int){stickerGate?.confirm(token)}

    @JvmStatic fun markHaloPreviewOnly(notice:String) {
        val s=current()
        check(s.live!=null && notice.startsWith("仅身体预览 · ") && notice.length<=128)
        s.sticker.revoke()
        s.haloPreviewNotice=notice
    }
    @JvmStatic fun replacementPoseFromUnity(seconds:Float,role:Int,source:FloatArray):FloatArray {
        require(role==0)
        val session=current()
        val live=requireNotNull(session.live)
        return live.pose.withSample(seconds,source,live.required) {
            packPose(live.playback.pose(seconds,driverGrip=true),session.morphCounts)
        }
    }
    @JvmStatic fun replacementPose(seconds:Float,role:Int):FloatArray {
        val s=current()
        check(s.live==null){"Unity 播放器版本不支持本机原演出换人"}
        val playback=s.roles.getOrNull(role) ?: requireNotNull(s.replacement)
        if(s.roles.isNotEmpty() && !playback.animation.localDirector!!.onStage(seconds,seconds==s.replacement?.animation?.duration))
            return FloatArray(0)
        val pose=playback.pose(seconds,s.weapon.source=="B" && "weapon" in playback.driver.propGroups)
        return packPose(pose,s.morphCounts)
    }
    private fun packPose(pose:List<LocalPose>,counts:IntArray):FloatArray {
        var weight=pose.size*10
        val out=FloatArray(weight+counts.sum())
        pose.forEachIndexed {i,node->
            node.position.copyInto(out,i*10)
            node.rotation.copyInto(out,i*10+3)
            node.scale.copyInto(out,i*10+7)
            val count=counts.getOrNull(i) ?: 0
            if(count>0){
                val values=node.morphWeights ?: current().replacement!!.actor.nodes[i].morphWeights!!
                for(j in 0 until count)out[weight++]=(values.getOrNull(j) ?: 0f)*100f
            }
        }
        return out
    }

    @JvmStatic fun readBundle(name: String): ByteArray {
        val selected = current()
        val bundle = requireNotNull(selected.bundles[name]) { "演出目录中没有此资源 · $name" }
        val bytes=selected.read(bundle)
        if(name==selected.originalCutOwners?.timeline || selected.controlTimeline?.delivery?.containsKey(name)==true){
            selected.controlTimeline?.verifyDelivery(name,bytes){session===selected}
        }
        return bytes
    }

    @JvmStatic fun report(message: String) {
        val selected = session ?: return
        val failure="Unity 演出加载失败 · "
        val text=if(message.startsWith(failure))failure+listOf(selected.region,selected.key,selected.timeline,
            message.removePrefix(failure)).filter {it.isNotBlank()}.joinToString(" · ") else message
        // Latch on the reporting thread. A queued completion must not publish before
        // the Activity's main-thread cancellation reaches a paused/finishing encoder.
        val failed=message.startsWith("Unity 演出加载失败")
        if(failed && !selected.playbackGate.reject(text))return
        main.post {
            if (session === selected && (failed || selected.playbackGate.failure==null)) {
                selected.status(text)
                onStatus?.invoke(text)
            }
        }
    }

    internal var onPosition: ((Int) -> Unit)? = null
    @JvmStatic fun position(milliseconds:Int) {
        val selected=session ?: return
        main.post { if(selected.playbackGate.accepts(playbackGate))onPosition?.invoke(milliseconds) }
    }

    @JvmStatic fun ready(duration:Float) {
        val selected = session ?: return
        if(duration.isFinite() && duration>0f)selected.live?.pose?.bindTimelineDuration(duration)
        selected.sticker.ready(duration)
        main.post { if (selected.playbackGate.accepts(playbackGate)) onReady?.invoke(duration) }
    }

    @Volatile internal var onFrame:((Int,IntArray?,String?)->Unit)?=null
    @JvmStatic fun captured(id:Int,pixels:IntArray) {onFrame?.invoke(id,pixels,null)}
    @JvmStatic fun captureFailed(id:Int,error:String) {onFrame?.invoke(id,null,error)}

    @JvmStatic fun finished() {
        val previous = session
        previous?.sticker?.revoke()
        session = null
        if (previous != null) kotlin.concurrent.thread { previous.close() }
    }
}

internal fun RigTexture.validatedFaceByteCount():Int {
    require(width>0 && height>0){"无效面部贴图尺寸 · ${width}×$height"}
    val size=Math.multiplyExact(Math.multiplyExact(width,height),4)
    val required=when {
        format==4->size.toLong()
        astcBlock>0->((width+astcBlock-1L)/astcBlock)*((height+astcBlock-1L)/astcBlock)*16
        else->1L
    }
    require(pixels.size>=required){"面部贴图数据不完整 · ${width}×$height"}
    return size
}
