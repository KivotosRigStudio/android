package io.github.kivotos.studio

import android.content.Context
import android.opengl.Matrix
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

interface ShotCamera { fun camera(seconds:Float,aspect:Float):FloatArray? }
internal val SampledAnimation.websiteShot:WebsiteShot?
    get()=(if(this is BattleSequence<*>)cut else this) as? WebsiteShot
internal val RigPlayback.shotCamera:ShotCamera?
    get()=if(edits.exCamera)animation as? ShotCamera else null
internal interface EffectShot { val bloom:BloomSpec?; fun cameraUniforms():Map<String,FloatArray>;fun lighting(seconds:Float):FxLighting?;fun layers(seconds:Float):List<NativeFx>}

internal class BattleSequence<T>(val cut:T,private val battle:SampledAnimation,val entrance:Pair<String,List<NativeFx>>?=null):SampledAnimation,ShotCamera,EffectShot where T:SampledAnimation,T:ShotCamera {
    private val effects=cut as? EffectShot
    override val bloom get()=effects?.bloom
    override fun cameraUniforms()=effects?.cameraUniforms().orEmpty()
    override fun lighting(seconds:Float)=if(seconds<cut.duration)effects?.lighting(seconds) else null
    override fun layers(seconds:Float)=if(seconds<cut.duration)effects?.layers(seconds).orEmpty() else emptyList()
    override val duration=cut.duration+battle.duration
    override fun mouthTile(seconds:Float)=if(seconds<cut.duration)cut.mouthTile(seconds) else battle.mouthTile(seconds-cut.duration)
    override fun sample(nodes:List<RigNode>,seconds:Float)=if(seconds<cut.duration)cut.sample(nodes,seconds) else battle.sample(nodes,seconds-cut.duration)
    override fun camera(seconds:Float,aspect:Float)=if(seconds<cut.duration)cut.camera(seconds,aspect) else null
}
internal class WebsiteShot(val motion:SampledAnimation,private val shot:JSONObject,bytes:ByteArray,private val cuts:JSONObject?,private val effects:List<NativeFx> = emptyList(),private val lights:FxLighting?=null,override val bloom:BloomSpec?=null) :
    SampledAnimation by motion,ShotCamera,EffectShot {
    val id=shot.getString("id")
    val hasEffects=effects.isNotEmpty() || lights!=null
    var cast:ExPerformers?=null
    var motionFace:ExFace?=null
    private val optics=mutableMapOf<String,FloatArray>()
    internal var switches:ExVisibility?=null
    override fun cameraUniforms()=optics
    override fun lighting(seconds:Float)=lights
    override fun layers(seconds:Float)=effects
    private val stride=shot.optInt("stride",8)
    private val fps=shot.getDouble("fps").toFloat()
    private val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    init { require(data.limit()==((shot.getDouble("duration")*fps).roundToInt()+1)*stride) { "网站镜头样本数量不符" } }
    override fun camera(seconds:Float,aspect:Float):FloatArray {
        val last=data.limit()/stride-1
        val frame=(seconds*fps).coerceIn(0f,last.toFloat())
        val a=frame.toInt();val b=minOf(last,a+1)
        val phase=frame-a
        val cut=if(phase>0f) cuts?.optJSONObject(a.toString()) else null
        fun sample(name:String,offset:Int,width:Int):FloatArray {
            var left=FloatArray(width){data[a*stride+offset+it]}
            var right=FloatArray(width){data[b*stride+offset+it]}
            var u=phase
            val rule=cut?.opt(name)
            if(rule!=null) {
                val side=if(rule is JSONObject)rule.getString("side") else rule.toString()
                val base=if(side=="left")left else right
                left=base;right=base;var l=0f;var r=32f
                if(rule is JSONObject) {
                    val keys=rule.getJSONArray("keys")
                    for(i in 0 until keys.length()){
                        val k=keys.getJSONArray(i);val tick=k.getDouble(0).toFloat()
                        val v=FloatArray(width){k.getDouble(it+1).toFloat()}
                        if(tick>phase*32){right=v;r=tick;break}
                        left=v;l=tick
                    }
                    if(side=="right" && left===base)left=right
                    if(side=="left" && right===base)right=left
                }
                u=if(r==l)0f else ((phase*32-l)/(r-l)).coerceIn(0f,1f)
            }
            if(width==4){
                var dot=left.indices.sumOf {(left[it]*right[it]).toDouble()}.coerceIn(-1.0,1.0)
                if(dot<0){right=FloatArray(4){-right[it]};dot= -dot}
                val angle=acos(dot)
                if(angle>1e-5)return FloatArray(4){((left[it]*sin((1-u)*angle)+right[it]*sin(u*angle))/sin(angle)).toFloat()}
            }
            return FloatArray(width){left[it]+(right[it]-left[it])*u}
        }
        val pos=sample("position",0,3);val rot=qnorm(sample("rotation",3,4))
        val matrix=localMatrix(LocalPose(pos,rot,floatArrayOf(1f,1f,1f)))
        val view=FloatArray(16);check(Matrix.invertM(view,0,matrix,0))
        optics["hlslcc_mtx4x4unity_MatrixV"]=view.copyOf()
        optics["hlslcc_mtx4x4unity_MatrixInvV"]=matrix
        optics["_WorldSpaceCameraPos"]=floatArrayOf(pos[0],pos[1],pos[2],1f)
        Matrix.scaleM(view,0,-1f,1f,1f)
        val projection=FloatArray(16)
        val near=if(stride==10)sample("near",8,1)[0] else shot.getDouble("near").toFloat()
        val far=if(stride==10)sample("far",9,1)[0] else shot.getDouble("far").toFloat()
        Matrix.perspectiveM(projection,0,sample("fov",7,1)[0],aspect,near,far)
        optics["hlslcc_mtx4x4glstate_matrix_projection"]=projection
        optics["_ProjectionParams"]=floatArrayOf(1f,near,far,1/far)
        val ratio=far/near
        optics["_ZBufferParams"]=floatArrayOf(1-ratio,ratio,(1-ratio)/far,1/near)
        return matrixProduct(projection,view)
    }
}

/** Localized selector metadata + read-only on-device game bundles only. */
class StudioWeb(private val context:Context, private val device:GameFiles?=null,
                private val active:()->GameCatalog?={null}) {
    internal val catalog get()=requireNotNull(active()){"请先授权 Shizuku 并读取本机游戏资源"}
    internal val files get()=requireNotNull(device){"请先授权 Shizuku"}
    private val keys by lazy { context.assets.open("local-keys.json").bufferedReader().use {JSONObject(it.readText())} }
    private val studioIds by lazy {students.associate {it.getString("studio") to it.getString("id")}}
    internal fun actorKey(row:JSONObject):String {
        val id=row.getString("id")
        if(id.startsWith("device:"))return active()?.let {deviceRoster(it).resolve(row)}.orEmpty()
        return keys.getJSONObject("actors").optString(studioIds[id] ?: id)
    }
    fun findLocalKey(row:JSONObject):String? {
        val local=active() ?: return null
        return actorKey(row).takeIf {it.isNotEmpty() && local.hasModel(it)}
    }
    fun localKey(row:JSONObject):String {
        val local=catalog
        val key=actorKey(row)
        val name=row.getString("id")
        val availability=local.modelStatus(key)
        require(availability==LocalModelStatus.READY){
            listOf(local.region.label,name,availability.hint,key).filter(String::isNotBlank).joinToString(" · ")
        }
        return key
    }
    internal fun cafeKey(id:String)=keys.getJSONObject("cafe").getString(id)
    fun loadLocalActor(key:String,motionOnly:Boolean=false,skeletonOnly:Boolean=false):NativeActor =
        files.loadActor(catalog,key.lowercase(),motionOnly,skeletonOnly)
    val students:List<JSONObject> by lazy {
        val rows=context.assets.open("jpEx.json").bufferedReader().use {JSONArray(it.readText())}
        List(rows.length()){rows.getJSONObject(it)}
    }
    private fun rows(name:String):List<JSONObject> {
        val a=context.assets.open(name).bufferedReader().use {JSONArray(it.readText())}
        return List(a.length()){a.getJSONObject(it)}
    }
    val cafeCatalog by lazy {
        val items=context.assets.open("cafe-r98-7213edc.json").bufferedReader().use {JSONObject(it.readText()).getJSONArray("items")}
        List(items.length(),items::getJSONObject)
    }
    val wiki by lazy {rows("wiki-models.json")}
    val propCatalog by lazy {rows("propModels.json")}
    val story by lazy {rows("story-models.json")}
    internal val builtInCatalog by lazy { (wiki+story).distinctBy {it.getString("id")} }
    private val builtInKeys by lazy {builtInCatalog.mapTo(mutableSetOf(),::actorKey)}
    private val deviceIndex=DeviceRosterIndex()
    private val deviceNames by lazy {context.characterLabels()}
    internal fun deviceRoster(current:GameCatalog)=deviceIndex.select(current){
        DeviceRoster.create(current.region,current.locallyReadyModels,builtInKeys,builtInCatalog,deviceNames)
    }
    val wikiCatalog:List<JSONObject> get()=active()?.let {deviceRoster(it).all} ?: builtInCatalog
    val variants by lazy {context.assets.open("variant-names.json").bufferedReader().use {JSONObject(it.readText())}}
    val schools by lazy {context.assets.open("schoolNames.json").bufferedReader().use {JSONObject(it.readText())}}
    val combinations by lazy {rows("jointCombos.json")}
    // Ask the same actor table for the shelf hint and for the actual model.
    private fun jointActorRow(name:String)=wiki.find {
        it.getString("id")==name || it.getString("file")=="$name.glb"
    }
    internal fun jointActorKey(file:String):String {
        val name=android.net.Uri.decode(file).removeSuffix(".glb")
        return jointActorRow(name)?.let(::actorKey).orEmpty()
    }
    fun wikiActor(file:String,motionOnly:Boolean):NativeActor {
        val name=android.net.Uri.decode(file).removeSuffix(".glb")
        val row=requireNotNull(jointActorRow(name)){"${catalog.region.label} · 缺少角色 $name"}
        return loadLocalActor(localKey(row),motionOnly)
    }
    fun storyActor(row:JSONObject,motionOnly:Boolean)=loadLocalActor(localKey(row),motionOnly)
    fun catalogActor(row:JSONObject)=loadLocalActor(localKey(row))
    // This is a device catalog identifier. It is never looked up online.
    fun actor(row:JSONObject,animationsOnly:Boolean):NativeActor =
        loadLocalActor(localKey(row),animationsOnly)
}
