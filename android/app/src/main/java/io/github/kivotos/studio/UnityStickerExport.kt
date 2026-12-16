package io.github.kivotos.studio

import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/** A candidate is not permission. Unity must verify this launch's actual primary and
 * personal halo before ready(). No intent, UI choice, older player or stale callback
 * can grant the capability. The player independently rechecks every sampled frame. */
internal class UnityStickerGate(private val playback:UnityPlaybackGate,candidate:Boolean) {
    private companion object { val sequence=AtomicInteger() }
    private enum class Phase { PROBING, VERIFIED, READY, REVOKED }
    private val serial=if(candidate)sequence.incrementAndGet().coerceAtLeast(0) else 0
    @Volatile private var phase=Phase.PROBING
    val token:Int get()=if(phase==Phase.REVOKED || playback.failure!=null)0 else serial

    @Synchronized fun confirm(value:Int) {
        if(value>0 && value==token && phase==Phase.PROBING)phase=Phase.VERIFIED
    }
    @Synchronized fun ready(seconds:Float) {
        phase=if((phase==Phase.VERIFIED || phase==Phase.READY) && token>0 &&
            seconds.isFinite() && seconds>0f && seconds*1_000_000.0<=Int.MAX_VALUE)Phase.READY else Phase.REVOKED
    }
    @Synchronized fun revoke(){phase=Phase.REVOKED}
    fun available(current:UnityPlaybackGate?)=phase==Phase.READY && playback.accepts(current)
}

/** Only serialized ownership evidence from the already loaded actor; never an allow-list. */
internal class OriginalStickerProof(val actor:String,val cut:String,val paths:Array<String>,
                                    val body:Array<String>,val halo:PersonalHaloProof,
                                    private val followPosition:FloatArray?=null,private val followRotation:FloatArray?=null) {
    fun wire(v2:Boolean)=buildMap<String,Any>{
        put("actor",actor);put("cut",cut);put("paths",paths.asList());put("body",body.asList());put("halo",halo.wire(v2))
        followPosition?.let {put("followPosition",it.toList())}
        followRotation?.let {put("followRotation",it.toList())}
        if(!v2)put("ring",halo.rendererPaths().asList())
    }
    fun json(v2:Boolean):String=JSONObject(wire(v2)).toString()
}

/** The existing “透明” clears the camera and still draws the authored scene.
 * Sticker is a distinct, opt-in PNG ZIP capture. Never downgrade a failed request. */
internal enum class UnityExportBackground(val label:String,val alpha:Boolean=false) {
    STAGE("舞台"), CLEAR("透明底（保留布景）",true), SOLID("纯色"), STICKER("仅角色（透明贴纸）",true);

    fun wire(matte:String):String?=when(this){
        STAGE->"stage"
        CLEAR->"clear"
        SOLID->matte.trim().takeIf {rgb.matches(it)}
        STICKER->"sticker"
    }

    companion object {
        const val unavailable="当前镜头无法单独导出角色，请改用原场景导出。"
        private val rgb=Regex("[0-9A-Fa-f]{6}")
        fun resolve(kind:OutputKind,index:Int,sticker:Boolean,verified:Boolean):UnityExportBackground? {
            if(sticker)return STICKER.takeIf {kind==OutputKind.PNG && verified}
            return when(index){
                0->STAGE
                1->if(kind==OutputKind.MP4)SOLID else CLEAR
                2->SOLID
                else->null
            }
        }
    }
}
