package io.github.kivotos.studio

import kotlin.math.*

private data class StreamKey(val time: Float, val a: Float, val b: Float, val c: Float, val value: Float)
private data class Binding(val node: Int, val attribute: Int, val column: Int, val order: Int)

interface SampledAnimation {
    val animatedNodes:Set<Int> get()=emptySet()
    val duration: Float
    fun mouthTile(seconds:Float):Int?=null
    fun sample(nodes: List<RigNode>, seconds: Float): List<LocalPose>
}
class RigClip(val name: String, length:(()->Float)?=null, val open: (NativeActor)->SampledAnimation) {
    val duration by lazy { length?.invoke() }
    private val nativeTiming=length as? NativeClipTiming
    internal fun cameraOnlyFor(driver:NativeActor)=nativeTiming?.cameraOnlyFor(driver)==true
}
class RigAnimation(actor: NativeActor, clip: RigClip): SampledAnimation by clip.open(actor)

class UnityAnimation: SampledAnimation {
    companion object {
        // Unity AnimationClip genericBindings identify serialized properties by their CRC32.
        private fun property(name:String)=java.util.zip.CRC32().apply {update(name.toByteArray())}.value.toInt()
        private val isActive=property("m_IsActive")
        private val enabled=property("m_Enabled")

        internal fun cameraOnlyFor(actor:NativeActor,generic:List<Map<String,Any>>,cameraPaths:Set<Int>):Boolean {
            // A class74 can have both a camera and an actor (or just face/visibility).
            // Look across plausible Animator roots before calling a native take camera-only.
            return cameraPaths.isNotEmpty() && generic.none { row->
                val type=row.i("typeID")
                val path=row.i("path")
                val attr=row.i("attribute")
                when(type) {
                    4 -> attr in 1..4 && path !in cameraPaths && actor.pathMaps.any {path in it}
                    1 -> attr==isActive && actor.pathMaps.any {path in it}
                    23,137 -> {
                        val rendererCurve=attr==enabled || row.i("customType")==22 && row.isNumericCurve()
                        actor.pathMaps.any { paths->
                            val node=paths[path]?.let(actor.nodes::get)
                            node!=null && (rendererCurve || type==137 && attr in node.shapeIds)
                        }
                    }
                    else -> false
                }
            }
        }
    }
    override val duration: Float
    private val start: Float
    private val streams: Array<MutableList<StreamKey>>
    private val constants: FloatArray
    private val dense: FloatArray
    private val denseCount: Int
    private val denseRate: Float
    private val denseStart: Float
    private val bindings: List<Binding>
    private val shapeBindings=mutableMapOf<Int,MutableList<Pair<Int,Int>>>()
    private val activeColumns=mutableMapOf<Int,Int>()
    private val rendererColumns=mutableMapOf<Int,Int>()
    internal val ordinaryCafe:Boolean
    internal val ordinaryCameraOnly:Boolean
    internal val mouthEvents:List<Pair<Float,Int?>>
    override val animatedNodes:Set<Int> get()=bindings.mapTo(mutableSetOf()){it.node}
    internal fun keysPosition(index:Int?)=bindings.any {it.node==index && it.attribute==1}
    internal var localColors:NativeColorCurves?=null
        private set
    private val scalars=mutableMapOf<Triple<Int,Int,Int>,Int>()
    internal val cafeScalars:Set<Triple<Int,Int,Int>> get()=scalars.keys

    // The ordinary weapon gate needs only material eligibility at this time,
    // not another copy of the donor pose or its skinned world matrices.
    internal fun suppliesWeaponMesh(nodes:List<RigNode>,renderer:Int,soleInfluence:Int?,seconds:Float):Boolean {
        if(renderer !in nodes.indices || !seconds.isFinite() || !duration.isFinite() || duration<0f)return true
        val t=seconds.coerceIn(0f,duration)+start
        if(activeColumns.isEmpty() && rendererColumns.isEmpty()){
            if(!nodes[renderer].visible || !nodes[renderer].rendererEnabled)return false
        }else{
            var i=renderer
            while(i in nodes.indices){
                val n=nodes[i]
                val enabled=rendererColumns[i]?.let {value(it,t)>.5f}
                val active=activeColumns[i]?.let {value(it,t)>.5f}
                    ?: (n.activeSelf && (n.name !in alternateExFaces || enabled==true))
                if(!active || (i==renderer && !(enabled ?: n.rendererEnabled)))return false
                if(n.parent !in 0 until i)break
                i=n.parent
            }
        }
        var i=soleInfluence ?: return true
        while(i in nodes.indices){
            val n=nodes[i]
            val scale=bindings.lastOrNull {it.node==i && it.attribute==3}?.column
            if(if(scale!=null)(0..2).all {value(scale+it,t)==0f} else n.scale.all {it==0f})return false
            if(n.parent !in 0 until i)break
            i=n.parent
        }
        return true
    }

    internal fun changesVisibility(nodes:Set<Int>)=nodes.any {it in activeColumns || it in rendererColumns}
    internal val hasPoseChannels get()=bindings.isNotEmpty() || shapeBindings.isNotEmpty() ||
        activeColumns.isNotEmpty() || rendererColumns.isNotEmpty()
    constructor(actor: NativeActor, clip: UnityObject, pathMap:Map<Int,Int>?=null) {
        val t = clip.fields()
        // Standalone Café takes from the ordinary picker, not a compound CafeTrack or skill.
        val raw=(t["m_Name"] as? String).orEmpty()
        val take=if(raw.startsWith(actor.key+"_",true))raw.drop(actor.key.length+1) else raw
        ordinaryCafe=take.equals("Cafe_Walk",true) || take.equals("Cafe_Idle",true) || take.equals("Cafe_Reaction",true)
        val muscle = t["m_MuscleClip"].fields()
        start = muscle.f("m_StartTime")
        duration = muscle.f("m_StopTime") - start
        val events=t["m_Events"]?.rows().orEmpty()
        mouthEvents=events.mapNotNull {event->
            val tile=when(event["functionName"]){
                "SetMouthTile"->event.i("intParameter")
                "SetHorizontallyFlippedMouthTile"-> -abs(event.i("intParameter"))
                "SetMouthTileToDefault"->null
                else->return@mapNotNull null
            }
            event.f("time") to tile
        }.sortedBy {it.first}
        val data = muscle["m_Clip"].fields()["data"].fields()
        val stream = data["m_StreamedClip"].fields()
        val values = stream["data"] as IntArray
        streams = Array(stream.i("curveCount") + ((stream["discreteCurveCount"] as? Number)?.toInt() ?: 0)) { mutableListOf() }
        var at = 0
        fun number() = Float.fromBits(values[at++])
        while (at < values.size) {
            val time = number()
            repeat(values[at++]) {
                val curve = values[at++]
                streams[curve] += StreamKey(time,number(),number(),number(),number())
            }
        }
        val d = data["m_DenseClip"].fields()
        dense = d["m_SampleArray"] as FloatArray
        denseCount = d.i("m_CurveCount")
        denseRate = d.f("m_SampleRate")
        denseStart = d.f("m_BeginTime")
        constants = data["m_ConstantClip"].fields()["data"] as FloatArray
        val generic = t["m_ClipBindingConstant"].fields()["genericBindings"].rows()
        val cameraPaths=if(pathMap==null)cameraCurvePaths(generic) else emptySet()
        ordinaryCameraOnly=events.isEmpty() && cameraOnlyFor(actor,generic,cameraPaths)
        val channels=generic.map {row->
            val type=row.i("typeID")
            val path=row.i("path")
            val order=(row["customType"] as? Number)?.toInt() ?: 0
            Channel(path,type,row.i("attribute"),order,
                (type==23 || type==137) && order==22 && row.isNumericCurve(),path in cameraPaths)
        }
        bindings=bind(actor,channels,pathMap)
        val kind=cleanClip(take)
        ordinaryChannels=channels.takeIf {pathMap==null && clip.classId==74 && kind.isNotBlank() &&
            !kind.startsWith("ex") && !kind.startsWith("jp_") && "cutin" !in kind && "_exs" !in kind}
        ordinarySourceNodes=actor.nodes.takeIf {ordinaryChannels!=null}
        ordinaryTimeline=ordinaryChannels?.let {Any()}
        ordinarySourceKey=actor.key
        ordinaryOrigin=actor.origin
    }

    // Keep only the parsed channel descriptors, not the source UnityObject and its archive.
    private data class Channel(val path:Int,val type:Int,val attr:Int,val order:Int,val color:Boolean,val camera:Boolean){
        val property get()=if(type==4)attr else 0
    }
    private var actorTransform=false
    internal val usableOrdinaryChannels get()=actorTransform || shapeBindings.isNotEmpty() ||
        activeColumns.isNotEmpty() || rendererColumns.isNotEmpty() || mouthEvents.isNotEmpty() ||
        localColors?.hasChannels==true

    private fun bind(actor:NativeActor,channels:List<Channel>,pathMap:Map<Int,Int>?):List<Binding> {
        // Prefer actual actor curves; a skin/visibility-only take has no Transform
        // hits, so a tie must still be resolved against its renderer paths.
        val map=pathMap ?: actor.pathMaps.maxWith(compareBy<Map<Int,Int>>(
            {paths->channels.count {it.property in 1..4 && !it.camera && it.path in paths}},
            {paths->channels.count {row->
                val node=paths[row.path] ?: return@count false
                when(row.type){
                    1->row.attr==isActive
                    23,137->row.attr==enabled || row.color || row.type==137 && row.attr in actor.nodes[node].shapeIds
                    else->false
                }
            }},
            {paths->channels.count {it.type==4 && it.path in paths}}
        ))
        var column=0
        val result=mutableListOf<Binding>()
        for(row in channels){
            val node=map[row.path]
            if(node!=null){
                if(row.property in 1..4){
                    result+=Binding(node,row.property,column,row.order)
                    if(!row.camera)actorTransform=true
                }
                if(row.type!=4)scalars[Triple(node,row.type,row.attr)]=column
                if(row.color){
                    val set=localColors ?: NativeColorCurves().also {localColors=it}
                    set.add(node,row.type,row.attr,column)
                }
                when(row.type){
                    1->if(row.attr==isActive)activeColumns[node]=column
                    23,137->if(row.attr==enabled)rendererColumns[node]=column
                }
                if(row.type==137){
                    val shape=actor.nodes[node].shapeIds.indexOf(row.attr)
                    if(shape>=0)shapeBindings.getOrPut(node){mutableListOf()}.add(shape to column)
                }
            }
            column+=when(row.property){1,3,4->3;2->4;else->1}
        }
        require(column==streams.size+denseCount+constants.size){"动作曲线列数不匹配"}
        return result
    }

    private constructor(actor:NativeActor,from:UnityAnimation){
        duration=from.duration
        start=from.start
        streams=from.streams
        constants=from.constants
        dense=from.dense
        denseCount=from.denseCount
        denseRate=from.denseRate
        denseStart=from.denseStart
        mouthEvents=from.mouthEvents
        ordinaryCafe=from.ordinaryCafe
        ordinaryCameraOnly=from.ordinaryCameraOnly
        ordinaryChannels=requireNotNull(from.ordinaryChannels)
        ordinaryTimeline=from.ordinaryTimeline
        ordinarySourceNodes=actor.nodes
        ordinarySourceKey=actor.key
        ordinaryOrigin=actor.origin
        bindings=bind(actor,ordinaryChannels,null)
        markOrdinaryActorTake()
    }
    fun scalar(node:Int,type:Int,attribute:Int,t:Float):Float? = scalars[Triple(node,type,attribute)]?.let { value(it,t+start) }
    override fun mouthTile(seconds:Float)=mouthEvents.lastOrNull {it.first<=seconds+1e-6f}?.second
    internal fun nativeColorSample(column:Int,t:Float)=value(column,t+start)
    private fun value(column: Int, time: Float): Float {
        if (column < streams.size) {
            val keys = streams[column]
            var lo = 0
            var hi = keys.size
            while (lo < hi) {
                val middle = (lo + hi) ushr 1
                if (keys[middle].time <= time) lo = middle + 1 else hi = middle
            }
            val k = keys[(lo - 1).coerceAtLeast(0)]
            if (k.a == 0f && k.b == 0f && k.c == 0f) return k.value
            val dt = time - k.time
            return ((k.a * dt + k.b) * dt + k.c) * dt + k.value
        }
        val c = column - streams.size
        if (c >= denseCount) return constants[c - denseCount]
        val last = dense.size / denseCount - 1
        val frame = ((time - denseStart) * denseRate).coerceIn(0f,last.toFloat())
        val i = frame.toInt()
        val a = dense[i * denseCount + c]
        return a + (dense[minOf(i + 1,last) * denseCount + c] - a) * (frame - i)
    }

    override fun sample(nodes: List<RigNode>, seconds: Float) = sampleOver(nodes,seconds,null)

    // Story ActivationTracks can bring an inactive prefab to life. Record
    // only keyed switches here, not flattened actor/renderer visibility.
    internal fun sampleStorySwitches(seconds:Float,first:Int,into:StorySwitches) {
        val time=seconds.coerceIn(0f,duration)+start
        for((index,column) in activeColumns)into.active[first+index]=value(column,time)>.5f
        for((index,column) in rendererColumns)into.enabled[first+index]=value(column,time)>.5f
    }

    // A second director lane may contain only a face, prop or visibility curve.
    // Sampling into a fresh bind pose would erase every other track's motion.
    internal fun sampleOver(nodes:List<RigNode>,seconds:Float,under:List<LocalPose>?):List<LocalPose> {
        val pose = under?.map { LocalPose(it.position,it.rotation,it.scale,it.morphWeights,it.visible) }
            ?: nodes.map { LocalPose(it.position,it.rotation,it.scale,it.morphWeights) }
        val time = seconds.coerceIn(0f,duration) + start
        if(activeColumns.isNotEmpty() || rendererColumns.isNotEmpty()){
            val active=BooleanArray(nodes.size)
            val affected=BooleanArray(nodes.size)
            for((i,node) in nodes.withIndex()){
                val renderer=rendererColumns[i]?.let {value(it,time)>.5f}
                val own=activeColumns[i]?.let {value(it,time)>.5f}
                    ?: (node.activeSelf && (node.name !in alternateExFaces || renderer==true))
                active[i]=own && (node.parent<0 || active[node.parent])
                affected[i]=i in activeColumns || node.parent>=0 && affected[node.parent]
                if(under==null || affected[i] || renderer!=null)
                    pose[i].visible=active[i] && (renderer ?: node.rendererEnabled)
            }
        }
        for((node,channels) in shapeBindings){
            val weights=pose[node].morphWeights?.copyOf() ?: continue
            for((shape,column) in channels)weights[shape]=value(column,time)/100f
            pose[node].morphWeights=weights
        }
        for (b in bindings) {
            val p = pose[b.node]
            val v = FloatArray(if (b.attribute == 2) 4 else 3) { value(b.column + it,time) }
            when (b.attribute) {
                1 -> p.position = v
                2 -> p.rotation = if(v.sumOf {(it*it).toDouble()}<1e-8)nodes[b.node].rotation else qnorm(v)
                3 -> p.scale = v
                4 -> p.rotation = eulerRotation(v,listOf("xyz","xzy","yzx","yxz","zxy","zyx")[b.order])
            }
        }
        return pose
    }
    private val ordinarySourceNodes:List<RigNode>?
    private val ordinaryChannels:List<Channel>?
    private val ordinarySourceKey:String
    private val ordinaryOrigin:String
    // Share only an opaque timeline identity across a verified same-take mesh rebind.
    // A new selection (even the same clip name) receives a new token.
    private val ordinaryTimeline:Any?
    private var ordinaryActorTake=false
    internal fun sameOrdinaryTimeline(other:UnityAnimation)=ordinaryActorTake && other.ordinaryActorTake &&
        ordinaryTimeline!=null && ordinaryTimeline===other.ordinaryTimeline

    internal fun markOrdinaryActorTake(){ordinaryActorTake=ordinaryChannels!=null}
    internal fun hasOrdinaryActorTake(driver:NativeActor)=ordinaryActorTake && ordinarySourceNodes===driver.nodes

    // Re-resolve serialized paths on the new mesh rig, including changed node order.
    // Do not look up a replacement by display name or mutate the outgoing playback.
    internal fun onDriver(driver:NativeActor,first:UnityAnimation?=null):UnityAnimation {
        val sameChain=first?.ordinaryActorTake==true && ordinarySourceNodes===first.ordinarySourceNodes
        if(!ordinaryActorTake && !sameChain)return this
        if(ordinarySourceNodes===driver.nodes && ordinaryActorTake)return this
        require(driver.key==ordinarySourceKey && driver.origin==ordinaryOrigin){"动作与角色来源不一致"}
        return UnityAnimation(driver,this)
    }
}

/** Only for the ordinary picker. A held pose can be valid without any movement. */
internal fun SampledAnimation.requireUsableOrdinaryTake(){
    when(this){
        is UnityAnimation -> {
            require(!ordinaryCameraOnly){"EX 镜头片段，请在 EX 演出中播放"}
            require(duration.isFinite() && duration>=0f && usableOrdinaryChannels){"当前角色没有可用的动作轨道"}
        }
        is ClipChain -> if(!joint)(if(enabled)clips else clips.take(1)).forEach {it.requireUsableOrdinaryTake()}
    }
}

internal fun SampledAnimation.markOrdinaryTakes(){
    when(this){
        is UnityAnimation -> markOrdinaryActorTake()
        is ClipChain -> if(!joint)clips.forEach {(it as? UnityAnimation)?.markOrdinaryActorTake()}
    }
}

private fun SampledAnimation.forDriver(driver:NativeActor):SampledAnimation {
    if(this is UnityAnimation)return onDriver(driver).also {if(it!==this)it.requireUsableOrdinaryTake()}
    if(this !is ClipChain || joint)return this
    val first=clips.firstOrNull() as? UnityAnimation
    val rebound=clips.map {if(it is UnityAnimation)it.onDriver(driver,first) else it}
    if(clips.indices.all {clips[it]===rebound[it]})return this
    // An unavailable, disabled End must not invalidate a playable Start.
    return copy(clips=rebound).also {it.requireUsableOrdinaryTake()}
}

private fun SampledAnimation.ordinaryFor(driver:NativeActor):Boolean=when(this){
    is UnityAnimation -> hasOrdinaryActorTake(driver)
    is ClipChain -> !joint && (if(enabled)clips else clips.take(1)).all {
        it is UnityAnimation && it.hasOrdinaryActorTake(driver)
    }
    else -> false
}

class LocalPose(var position: FloatArray, var rotation: FloatArray, var scale: FloatArray,var morphWeights:FloatArray?=null,
                var visible:Boolean?=null)
internal val identityRotation = floatArrayOf(0f,0f,0f,1f)
internal fun eulerRotation(degrees:FloatArray,order:String="zxy"):FloatArray {
    var q=identityRotation
    for(axis in order){
        val i="xyz".indexOf(axis)
        val angle=degrees[i]*PI/360
        val turn=FloatArray(4)
        turn[i]=sin(angle).toFloat()
        turn[3]=cos(angle).toFloat()
        q=qmul(turn,q)
    }
    return q
}
internal fun qinv(q: FloatArray) = floatArrayOf(-q[0],-q[1],-q[2],q[3])
internal fun qnorm(q: FloatArray): FloatArray {
    val magnitude = sqrt(q[0]*q[0]+q[1]*q[1]+q[2]*q[2]+q[3]*q[3])
    return if (magnitude < 1e-7f) identityRotation else FloatArray(4) { q[it]/magnitude }
}
internal fun qmul(a: FloatArray,b: FloatArray) = floatArrayOf(
    a[3]*b[0]+a[0]*b[3]+a[1]*b[2]-a[2]*b[1],
    a[3]*b[1]-a[0]*b[2]+a[1]*b[3]+a[2]*b[0],
    a[3]*b[2]+a[0]*b[1]-a[1]*b[0]+a[2]*b[3],
    a[3]*b[3]-a[0]*b[0]-a[1]*b[1]-a[2]*b[2])
private fun worldRot(nodes: List<RigNode>, rotation: (Int)->FloatArray): Array<FloatArray> {
    val result = Array(nodes.size) { identityRotation }
    for ((i,n) in nodes.withIndex()) result[i] = qnorm(qmul(result.getOrNull(n.parent) ?: identityRotation,rotation(i)))
    return result
}

enum class BoneGroup(val label:String) { HEAD("头"),FACE("脸"),LEFT_ARM("左臂"),RIGHT_ARM("右臂"),TORSO("躯干"),LEGS("腿"),WEAPON("武器"),SECONDARY("次动作") }
enum class BoneSource { A,B,REST }
data class JointEdit(val source:String?=null,val muted:Boolean=false,val angles:List<Float> = listOf(0f,0f,0f))
data class RigEdits(val mix:Map<BoneGroup,BoneSource> = emptyMap(),val mirror:Boolean=false,val expressions:Boolean=true,
                    val lockedRoot:Boolean=false,val offset:List<Float> = listOf(0f,0f,0f),val overrides:Map<String,JointEdit> = emptyMap(),
                    val spring:SpringSettings=SpringSettings(),val armSpread:Float=0f,val gripIK:Boolean=true,val antiClip:Boolean=true,
                    val hidden:Set<String> = emptySet(),val secondary:String="",val skeleton:Boolean=false,
                    val exCamera:Boolean=true,val exEffects:Boolean=true,val eyeSource:String="演员 A",val mouthSource:String="自动",val faceDonor:ExFace?=null,
                    val showBandBag:Boolean=false) {
    // Texture-only changes are applied directly to the original Unity performer.
    // Skeleton and mesh edits need the Kotlin pose even when actor and driver match.
    internal val needsUnityPose get()=mirror || !expressions || mix.values.any {it!=BoneSource.B} ||
        offset.any {it!=0f} || armSpread!=0f || hidden.isNotEmpty() ||
        overrides.values.any {it.muted || it.source!=null || it.angles.any {angle->angle!=0f}}
}
private val boneDelimiters=Regex("[\\s_:-]+")
private val boneSide=Regex("""(eye|eyeblow|eyebrow|skirt|hair|ribbon|wing|hand|foot|sleeve|coat|tail)([lr])(?=\d|_|$)""")
private val boneNumber=Regex("""([lr])(\d+)""")
private val twist=Regex("""^(?:bone|bip001(?:_b)?)_([lr])_(forearm|upperarm|thigh)_twist$""")
private val secondaryCloth=Regex("""^(?:bone|boen)_calfpoint_[fb]$|(?:^|_)(?:[lr]?sleeves?|handsleeve|sodetake|sode|yukata)(?=_|\d|$)""")
private val tail=Regex("""^(?:(?:bone|bip001)_(?:hip_|cat_?|dog_?)?tail|tail_bone)(?:_?(?:\d+|[lr]|end|nub))*$""")
private val faceJoint=Regex("""(?:^|_)(?:eye|eyes|eyelid|eyelash|eyebrow|eyeball|cheek|mouth|brow)(?:_|\d|$)""")
internal fun canonical(name:String)=name.trim().lowercase().replace(boneSide,"$1_$2").replace(boneNumber,"$1_$2")
    .split(boneDelimiters).filter {it.isNotEmpty()}.joinToString("_"){when(it){
        "eyeblow"->"eyebrow";"left"->"l";"right"->"r";"tw"->"twist";else->it
    }}.replace(twist,"bip001_$1_$2_twist")
internal fun mirrorBone(source:String)=source.split('_').joinToString("_"){when(it){
    "l"->"r";"r"->"l";"fl"->"fr";"fr"->"fl";"bl"->"br";"br"->"bl";else->it
}}

private fun ordinaryBodyAnchor(key:String)=key=="bip001" || key=="bone_root"

private fun ordinaryParentChain(nodes:List<RigNode>,leaf:Int,mirror:Boolean):List<String>? {
    // Follow the authored parent indices, not a suffix search or the clip's animated-node list.
    // The enclosing model name varies across students and is not part of the shared bone chain.
    val chain=mutableListOf<String>()
    var child=leaf
    while(true){
        val node=nodes[child]
        val parent=node.parent
        if(parent==-1)return chain.takeIf {node.path==node.name}
        if(parent !in 0 until child || '/' in node.name)return null
        val bone=nodes[parent]
        if(node.path!=bone.path+"/"+node.name)return null
        val key=canonical(bone.name)
        if(bone.parent!=-1 || ordinaryBodyAnchor(key)){
            if(key.isEmpty())return null
            chain+=if(mirror)mirrorBone(key) else key
        }
        child=parent
    }
}

private fun ordinaryBranchPairs(actor:NativeActor,driver:NativeActor,ids:List<String>,mirror:Boolean):Map<Int,Int> {
    val collisions=driver.nodes.indices.groupBy {canonical(driver.nodes[it].name)}
        .filterValues {it.size>1}
    if(collisions.isEmpty())return emptyMap()
    val targets=ids.indices.groupBy {if(mirror)mirrorBone(ids[it]) else ids[it]}
    return buildMap {
        for((key,sources) in collisions){
            val receiving=targets[key] ?: continue
            val sourcePaths=sources.map {ordinaryParentChain(driver.nodes,it,false)}
            val targetPaths=receiving.map {ordinaryParentChain(actor.nodes,it,mirror)}
            if(sourcePaths.any {it==null} || targetPaths.any {it==null})continue
            for((offset,path) in targetPaths.withIndex()){
                if(path==null || path.none(::ordinaryBodyAnchor) || targetPaths.count {it==path}!=1)continue
                val source=sourcePaths.withIndex().singleOrNull {it.value==path}?.index ?: continue
                put(receiving[offset],sources[source])
            }
        }
    }
}
internal fun rigBoneGroup(key:String):BoneGroup = when {
    "weapon" in key -> BoneGroup.WEAPON
    faceJoint.containsMatchIn(key) -> BoneGroup.FACE
    key in listOf("bip001_head","bip001_neck","haloroot") -> BoneGroup.HEAD
    key=="bip001" || key=="bone_root" || "pelvis" in key || "spine" in key -> BoneGroup.TORSO
    secondaryCloth.containsMatchIn(key) || tail.matches(key) -> BoneGroup.SECONDARY
    listOf("thigh","calf","foot","toe","knee","_hip").any { it in key } -> BoneGroup.LEGS
    listOf("clavicle","upperarm","forearm","hand","finger","wrist","deltoid","elbow").any { it in key } && "l" in key.split('_') -> BoneGroup.LEFT_ARM
    listOf("clavicle","upperarm","forearm","hand","finger","wrist","deltoid","elbow").any { it in key } && "r" in key.split('_') -> BoneGroup.RIGHT_ARM
    else -> BoneGroup.SECONDARY
}

private class MouthRoutes(private val actor:NativeActor,private val driver:NativeActor) {
    private val name=Regex("""^mouth_(\d{3})""",RegexOption.IGNORE_CASE)
    private fun ids(rig:NativeActor)=rig.nodes.indices.mapNotNull { i->
        val node=rig.nodes[i]
        if(node.morphWeights==null)return@mapNotNull null
        val id=node.path.split('/').asReversed().firstNotNullOfOrNull {name.find(it)?.groupValues?.get(1)?.toInt()}
        id?.let {i to it}
    }.toMap()
    private val sourceIds=ids(driver)
    private val targetIds=ids(actor)
    val targets=targetIds.keys
    private val routes=targets.associateWith {mutableListOf<Int>()}
    private val unmatched=mutableListOf<Int>()
    private val hidden:Float
    init {
        var count=0
        var high=0
        for((source,id) in sourceIds){
            for(v in driver.nodes[source].morphWeights!!){count++;if(v>.5f)high++}
            val nearest=targetIds.values.filter {it==id || id/100 in 2..7 && it/100==id/100}.minByOrNull {abs(it-id)}
            if(nearest==null)unmatched+=source
            else for((dest,key) in targetIds)if(key==nearest)routes.getValue(dest)+=source
        }
        hidden=if(2*high>=count)1f else 0f
    }
    fun restore(poses:List<LocalPose>){
        for(i in targets)poses[i].morphWeights=actor.nodes[i].morphWeights
    }
    fun apply(source:List<LocalPose>,poses:List<LocalPose>){
        if(targets.isEmpty() || sourceIds.isEmpty())return
        fun weights(i:Int)=source[i].morphWeights ?: driver.nodes[i].morphWeights!!
        fun active(i:Int)=weights(i).any {abs(it-hidden)>1e-5f}
        val mappedActive=routes.values.any {it.any(::active)}
        restore(poses)
        if(!mappedActive && unmatched.any(::active))return
        for((i,from) in routes){
            if(from.isEmpty() && !mappedActive)continue
            poses[i].morphWeights=FloatArray(actor.nodes[i].morphWeights!!.size){j->
                var value=hidden
                for(k in from){
                    val candidate=weights(k).getOrElse(j){hidden}
                    if(abs(candidate-hidden)>abs(value-hidden))value=candidate
                }
                value
            }
        }
    }
}

/** Keep plain names for unique bones. A duplicate needs its full branch and, for
 * identically named siblings, its ordinal on that path. Never serialize a UI label. */
internal class JointKeys(private val nodes:List<RigNode>){
    val keys:List<String>
    private val indices:Map<String,Int>
    init {
        val counts=nodes.groupingBy {it.name}.eachCount()
        val seen=mutableMapOf<String,Int>()
        keys=nodes.map {node->
            if(counts[node.name]==1)node.name else {
                val n=seen.getOrDefault(node.path,0)
                seen[node.path]=n+1
                "\u0000"+n+":"+node.path
            }
        }
        indices=keys.withIndex().associate {it.value to it.index}
    }
    fun index(key:String)=indices[key]
    val labels:List<String> by lazy {
        nodes.mapIndexed {i,node->
            if(keys[i]==node.name)node.name
            else "#"+(i+1)+" · "+node.path.split('/').takeLast(3).joinToString("/")
        }
    }
}

class RigPlayback(val actor: NativeActor, val driver: NativeActor, animation: SampledAnimation, val edits:RigEdits=RigEdits()) {
    val animation=animation.forDriver(driver)
    internal val motionFace get()=animation.websiteShot?.motionFace ?: driver.motionFace ?: driver.face
    private val mouths by lazy { MouthRoutes(actor,driver) }
    private val bindA = worldRot(actor.nodes) { actor.nodes[it].rotation }
    private val bindB = worldRot(driver.nodes) { driver.nodes[it].rotation }
    private val names = (if(animation is UnityLivePose)animation.bodyNodes else driver.nodes.indices)
        .associateBy { canonical(driver.nodes[it].name) }
    private val ids=actor.nodes.map { canonical(it.name) }
    private val groups=ids.map(::rigBoneGroup)
    private val sameModel=actor===driver || actor.key==driver.key && actor.origin==driver.origin
    internal val ordinaryBorrow=!sameModel && this.animation.ordinaryFor(driver)
    private val ordinaryBranches=if(ordinaryBorrow)
        ordinaryBranchPairs(actor,driver,ids,edits.mirror) else emptyMap()
    internal val targetKeys by lazy {JointKeys(actor.nodes)}
    internal val sourceKeys by lazy {if(driver.nodes===actor.nodes)targetKeys else JointKeys(driver.nodes)}
    private val manual=if(edits.overrides.isEmpty())null else targetKeys.keys.map {key->
        val change=edits.overrides[key] ?: return@map null
        // A choice on a previous B must not accidentally select an unrelated namesake.
        if(change.source!=null && sourceKeys.index(change.source)==null)change.copy(source=null) else change
    }
    internal fun jointEdit(i:Int)=manual?.get(i)
    internal val pairs = ids.mapIndexed { i,key ->
        val explicit=jointEdit(i)?.source
        // Manual choices refer to the selected source, not its mirrored sibling.
        if(explicit!=null)return@mapIndexed sourceKeys.index(explicit)
        if(actor===driver && !edits.mirror)return@mapIndexed i
        // Matching accessory names can describe different chains, such as Aru's and Airi's bangs.
        if(!sameModel && groups[i]==BoneGroup.SECONDARY)return@mapIndexed null
        val name=if(edits.mirror)mirrorBone(key) else key
        ordinaryBranches[i] ?: names[name]
    }
    internal fun mappedBone(index:Int)=pairs[index]?.let {driver.nodes[it].name}
    // Airi's shoulder bag shares her body mesh. The case shares a mesh with food.
    internal val bandBagOption=actor.key=="ch0251" && sameModel && this.animation.ordinaryFor(driver)
    private val keyboard=if(actor.key=="ch0251")actor.nodes.indexOfFirst {it.name=="bone_root_piano"} else -1
    private val bagRoots=if(actor.key=="ch0251")
        actor.nodes.indices.filter {i->
            val name=actor.nodes[i].name
            (name=="bone_bag_string_01" || name=="bone_pianobag") && jointEdit(i)==null
        }
    else emptyList()
    private fun applyBags(pose:List<LocalPose>):List<LocalPose>{
        if(!sameModel || bandBagOption && !edits.showBandBag || (animation as? ClipChain)?.joint==true || keyboard>=0 && abs(pose[keyboard].scale[0])>.05f){
            for(i in bagRoots)pose[i].scale=floatArrayOf(.001f,.001f,.001f)
        }
        return pose
    }
    internal val jointVehicle=if(!sameModel && driver.key=="ch0156" && (this.animation as? ClipChain)?.joint==true)
        driver.meshes.indices.singleOrNull {driver.nodes[driver.meshes[it].node].name=="CH0156_Tank"}
    else null
    private val localVehicleRoot by lazy {
        if(jointVehicle!=null)NativeVehicleRoot.bindSeat(Math.nextUp(this.animation.duration),actor,driver,pairs,edits)
        else this.animation.localDirector?.let {cut->NativeVehicleRoot.bind(cut.timeline.name,cut.duration,actor,driver,pairs,edits)}
    }
    private val secondary by lazy {
        val supporting=actor.clips[edits.secondary] ?: actor.matchingClip("Normal_Idle")?.let(actor.clips::get)
        supporting?.open?.invoke(actor)
    }
    private var equipmentOnlyPlayback=false
    internal fun asEquipmentOnly()=apply {equipmentOnlyPlayback=true}
    private val ordinaryBodyUnits by lazy {
        if(ordinaryBorrow || (this.animation as? UnityAnimation)?.ordinaryCafe==true)
            OrdinaryBodyUnits.bind(actor,driver,pairs,edits,ordinaryVehicleCafeRoot,groups)
        else null
    }
    private val haloHead=actor.detachedHalo?.takeIf {this.animation.ordinaryFor(driver)}?.let {
        ids.indices.singleOrNull {i->ids[i]=="bip001_head"}
    }
    private val constraints by lazy { RigConstraints(actor,driver) }
    internal val ordinaryVehicleCafeRoot by lazy {
        OrdinaryVehicleCafeRoot.bind(actor,driver,this.animation,pairs,edits)
    }
    private val originalWebsiteCut=animation is EffectShot && actor.origin.startsWith("网站日服/") && actor.origin==driver.origin && actor.key==driver.key
    private val nativeStyle=(actor===driver || originalWebsiteCut) && edits.copy(skeleton=false,spring=SpringSettings(),hidden=emptySet(),gripIK=true,antiClip=true,
        exCamera=true,exEffects=true,eyeSource="演员 A",mouthSource="自动",faceDonor=null,showBandBag=false)==RigEdits()
    private val localAtsukoEyeBranches by lazy {
        val cut=this.animation.localDirector?.takeIf {it.timeline.bodyPreview==null && it.sourceActor===driver}
        cut?.let {LocalAtsukoEyeBranches.bind(it.timeline.name,it.duration,actor,driver,pairs,edits)}
    }
    private val localRecastBodyVisibility by lazy {
        this.animation.localDirector?.let {LocalRecastBodyVisibility.bind(it,actor,driver)}
    }
    internal fun mouthTile(time:Float,lighting:FxLighting?=null):Int?=when{
        !edits.expressions || edits.mix[BoneGroup.FACE]==BoneSource.REST->null
        lighting!=null->lighting.mouthTile(time)
        edits.mix[BoneGroup.FACE]==BoneSource.A->secondary?.let {it.mouthTile(if(it.duration>0f)time%it.duration else 0f)}
        else->animation.mouthTile(time)
    }
    fun pose(time: Float,driverGrip:Boolean=false): List<LocalPose> {
        if(nativeStyle)return finishPose(animation.sample(actor.nodes,time),time)
        val source = animation.sample(driver.nodes,time)
        val hiddenBody=localRecastBodyVisibility?.hiddenBody(time,source)
        val eyeBranches=localAtsukoEyeBranches?.corrected(time,source).orEmpty()
        val aPose=secondary?.let { it.sample(actor.nodes,if(it.duration>0f)time%it.duration else 0f) }
        val world = worldRot(driver.nodes) { source[it].rotation }
        val output = Array(actor.nodes.size) { identityRotation }
        val poses=actor.nodes.mapIndexed { i, node ->
            val parent = output.getOrNull(node.parent) ?: identityRotation
            val j = pairs[i]
            val edit=jointEdit(i)
            val g=groups[i]
            val mode=if(edit?.muted==true || (!edits.expressions && g==BoneGroup.FACE)) BoneSource.REST
                else if(edit?.source!=null) BoneSource.B else edits.mix[g] ?: BoneSource.B
            val authored=aPose?.get(i)
            val base=if(mode==BoneSource.REST) null else authored
            var q=base?.rotation ?: node.rotation
            var position=base?.position ?: node.position
            var scale=base?.scale ?: node.scale
            if(mode==BoneSource.B && j!=null && g==BoneGroup.FACE){
                val ref=driver.nodes[j]
                val sample=source[j]
                // A masked donor eye uses zero keys to hide its own layer. Keep the receiving eye in place.
                val masked=sample.position.sumOf {(it*it).toDouble()}<1e-10 && ref.position.sumOf {(it*it).toDouble()}>1e-6
                var move=if(masked)Point3(0f,0f,0f) else Point3(sample.position[0]-ref.position[0],
                    sample.position[1]-ref.position[1],sample.position[2]-ref.position[2])
                var turn=if(sample.rotation.sumOf {(it*it).toDouble()}<1e-8 || sample.scale.any {abs(it)<1e-8f})
                    identityRotation else qmul(sample.rotation,qinv(ref.rotation))
                if(edits.mirror){
                    val from=bindB.getOrNull(ref.parent) ?: identityRotation
                    val to=qinv(bindA.getOrNull(node.parent) ?: identityRotation)
                    val p=rotate(from,move)
                    move=rotate(to,Point3(-p.x,p.y,p.z))
                    val r=qmul(qmul(from,turn),qinv(from))
                    turn=qmul(qmul(to,floatArrayOf(r[0],-r[1],-r[2],r[3])),qinv(to))
                }
                position=floatArrayOf(node.position[0]+move.x,node.position[1]+move.y,node.position[2]+move.z)
                q=if(i in eyeBranches)node.rotation else qnorm(qmul(turn,node.rotation))
                scale=FloatArray(3){axis->
                    if(abs(ref.scale[axis])<1e-8f || actor!==driver && !originalWebsiteCut && abs(sample.scale[axis])<.001f)node.scale[axis]
                    else node.scale[axis]*sample.scale[axis]/ref.scale[axis]
                }
            }else if(mode==BoneSource.B && j!=null) {
                var delta=qmul(world[j],qinv(bindB[j]))
                if(edits.mirror)delta=floatArrayOf(delta[0],-delta[1],-delta[2],delta[3])
                q=qnorm(qmul(qinv(parent),qmul(delta,bindA[i])))
                val ref=driver.nodes[j]
                if(actor===driver || g==BoneGroup.WEAPON || ids[i] in listOf("bip001","bone_root")) {
                    position=FloatArray(3){ node.position[it]+(source[j].position[it]-ref.position[it])*(if(edits.mirror && it==0) -1 else 1) }
                }
                scale=FloatArray(3){ if(abs(ref.scale[it])<1e-8f)node.scale[it] else node.scale[it]*source[j].scale[it]/ref.scale[it] }
            }
            if(node.parent<0)position=FloatArray(3){position[it]+edits.offset[it]}
            if(edit!=null && mode!=BoneSource.REST) for(axis in 0..2) if(edit.angles[axis]!=0f) {
                val angle=edit.angles[axis]*PI/360
                val turn=FloatArray(4);turn[axis]=sin(angle).toFloat();turn[3]=cos(angle).toFloat();q=qmul(q,turn)
            }
            output[i]=qmul(parent,q)
            val weights=when(mode){
                BoneSource.REST->node.morphWeights
                BoneSource.A->authored?.morphWeights
                BoneSource.B->j?.let {source[it].morphWeights}
            }
            LocalPose(position,q,scale,weights ?: node.morphWeights,
                if(i==hiddenBody)false else if(sameModel && j!=null && mode==BoneSource.B)source[j].visible else base?.visible)
        }
        when{
            !edits.expressions || edits.mix[BoneGroup.FACE]==BoneSource.REST -> mouths.restore(poses)
            edits.mix[BoneGroup.FACE]==BoneSource.A -> for(i in mouths.targets)poses[i].morphWeights=aPose?.get(i)?.morphWeights ?: actor.nodes[i].morphWeights
            else -> mouths.apply(source,poses)
        }
        if(!driverGrip && !equipmentOnlyPlayback)ordinaryBodyUnits?.transfer(aPose,source,poses)
        if(actor!==driver || edits.armSpread>0f)constraints.apply(this,poses,source,driverGrip,localVehicleRoot,time){secondary?.sample(actor.nodes,0f)}
        return finishPose(poses,time)
    }
    private fun finishPose(poses:List<LocalPose>,time:Float):List<LocalPose>{
        if(haloHead!=null && !equipmentOnlyPlayback){
            val halo=actor.detachedHalo!!
            val clip=when(val active=animation){
                is ClipChain -> active.ordinarySegment(time)
                is UnityAnimation -> active
                else -> null
            }
            val mode=edits.mix[groups[halo]] ?: BoneSource.B
            val keyed=if(mode==BoneSource.B && pairs[halo]!=null)clip?.keysPosition(pairs[halo])
                      else (secondary as? UnityAnimation)?.keysPosition(halo)
            if(mode!=BoneSource.REST && jointEdit(halo)==null && keyed!=true)
                followDetachedHalo(actor.nodes,poses,haloHead,halo)
        }
        return applyBags(poses)
    }
}
