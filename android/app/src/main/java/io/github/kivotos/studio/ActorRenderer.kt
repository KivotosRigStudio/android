package io.github.kivotos.studio

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.*
import java.util.concurrent.FutureTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

data class StageStyle(val shading:String="无光",val grid:Boolean=false,val shadow:Boolean=false,val background:String="工作室",val rgb:Int=0xffe8f4fc.toInt(),
                      val outline:Boolean=true,val outlineWidth:Float=25f,val outlineColor:Int=0xff23182e.toInt(),
                      val daylight:Boolean=false,val sunAngle:Float=35f,val shade:Float=.64f,val rim:Float=.55f,val exposure:Float=1.06f) {
    fun backgroundColor(dark:Boolean)=when(background) {
        "透明"->0
        "色键"->0xff00ff00.toInt()
        "纯色"->rgb
        else->if(dark)0xff0f1624.toInt() else 0xffeef4fc.toInt()
    }
}
data class RigCamera(val yaw: Float = 0f, val pitch: Float = 4f, val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f, val panZ:Float=0f,val style:StageStyle=StageStyle(),val follow:FollowMark?=null)
data class Placement(val x:Float=0f,val y:Float=0f,val z:Float=0f,val yaw:Float=0f,val scale:Float=1f,val pitch:Float=0f,val roll:Float=0f,val flipX:Boolean=false,
                     val scaleX:Float?=null,val scaleY:Float?=null,val scaleZ:Float?=null)
data class StageAnchor(val host:StageMember,val node:Int,val source:Int?=null,val pivot:FloatArray?=null)
data class StageMember(val playback:RigPlayback,val place:Placement=Placement(),val anchor:StageAnchor?=null,
                       val only:Set<Int>?=null,val exclude:Set<Int> = emptySet(),val sync:Boolean=true,val mirror:Boolean=false,val driverGrip:Boolean=false,
                       internal val authoredPropOf:RigPlayback?=null,
                       internal val detachedCafeWeapons:((Array<FloatArray>,List<LocalPose>,Float)->Set<Int>)?=null)
data class StageFrame(val playback: RigPlayback?, val seconds: Float, val camera: RigCamera, val background: Int = 0xffe8f4fc.toInt(),val members:List<StageMember> = emptyList(),val crop:ExportCrop?=null)

internal fun List<StageMember>.directorMember(active:RigPlayback?):StageMember? {
    val enabled=firstOrNull {it.only==null && it.playback.shotCamera!=null} ?: return null
    return firstOrNull {it.only==null && it.playback===active && it.playback.shotCamera!=null} ?: enabled
}

private fun buffer(f: FloatArray) = ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(f); rewind() }
internal fun matrixProduct(a: FloatArray,b: FloatArray) = FloatArray(16).also { Matrix.multiplyMM(it,0,a,0,b,0) }

internal fun localMatrix(p: LocalPose): FloatArray {
    val (x,y,z,w) = p.rotation
    val (sx,sy,sz) = p.scale
    return floatArrayOf(
        (1-2*(y*y+z*z))*sx,2*(x*y+w*z)*sx,2*(x*z-w*y)*sx,0f,
        2*(x*y-w*z)*sy,(1-2*(x*x+z*z))*sy,2*(y*z+w*x)*sy,0f,
        2*(x*z+w*y)*sz,2*(y*z-w*x)*sz,(1-2*(x*x+y*y))*sz,0f,
        p.position[0],p.position[1],p.position[2],1f)
}

internal fun placementMatrix(place:Placement):FloatArray {
        val model=FloatArray(16);Matrix.setIdentityM(model,0)
        Matrix.translateM(model,0,place.x,place.y,place.z)
        Matrix.rotateM(model,0,place.yaw,0f,1f,0f)
        Matrix.rotateM(model,0,place.pitch,1f,0f,0f)
        Matrix.rotateM(model,0,place.roll,0f,0f,1f)
        Matrix.scaleM(model,0,(if(place.flipX)-1f else 1f)*(place.scaleX ?: place.scale),place.scaleY ?: place.scale,place.scaleZ ?: place.scale)
        return model
    }

internal object AstcDecoder {
    init { System.loadLibrary("studio_astc") }
    external fun decode(source:ByteBuffer,width:Int,height:Int,block:Int,target:ByteBuffer):Boolean
}

class ActorRenderer(private val report: (String)->Unit = {}) : GLSurfaceView.Renderer {
    @Volatile var frame = StageFrame(null,0f,RigCamera())
    private var width = 1
    private var height = 1
    private var program = 0
    private var nativeAstc = false
    private val poseWorkers=Dispatchers.Default.asExecutor()
    private var paletteBuffer=0
    private var skinMode=0
    private var rigidMatrix=0
    private val palette=FloatArray(256*16)
    private val upload=buffer(palette)
    private val prepared = mutableMapOf<NativeActor,List<Draw>>()
    private val failedPreview=mutableSetOf<NativeActor>()
    private var interactive=false
    private val srgbTextures=mutableMapOf<RigTexture,Int>()
    private val textures = mutableMapOf<RigTexture,Int>()
    private data class Draw(val pos: Int,val uv: Int,val elements: Int,val offsets: List<Int>,val dynamic: FloatBuffer,val color:Int,
                            val gpu:Boolean,val joints:Int,var morph:FloatArray?=null,var wire:Int=0,var normals:Int=0,var tangent:Int=0,var tangentData:FloatBuffer?=null,var hull:RigMesh?=null,var eyeX:Int=0)

    private var compute:ClothCompute?=null
    private val springs=mutableMapOf<RigPlayback,SpringMotion>()
    private var bloom:ExBloom?=null
    private var localDepthPass:LocalDirectorDepthPass?=null
    private var localParticlePass:LocalDirectorParticlePass?=null
    private var fx:FxRenderer?=null
    private var transition:ExReturnTransition?=null
    private var snapshotScene:StageFrame?=null
    private var snapshotSize=0L
    private val localStage=LocalDirectorStage()
    private var castPlayback:RigPlayback?=null
    private val copies=mutableMapOf<SampledAnimation,RigPlayback>()
    private var activeFx:List<NativeFx> = emptyList()
    private var linesBuffer=0
    private var mirror:CafeMirror?=null
    private var error: String? = null
    override fun onSurfaceCreated(gl: GL10?,config: EGLConfig?) {
        nativeAstc = glGetString(GL_EXTENSIONS).orEmpty().split(' ').any { it=="GL_KHR_texture_compression_astc_ldr" || it=="GL_KHR_texture_compression_astc_hdr" }
        springs.clear();compute=ClothCompute.create()
        mirror=null
        bloom=null;fx=null;transition=null;snapshotScene=null;activeFx=emptyList();linesBuffer=0
        localDepthPass=null;localParticlePass=null
        srgbTextures.clear();textures.clear()
        prepared.clear();failedPreview.clear()
        fun shader(type: Int,source: String): Int {
            val id = glCreateShader(type)
            glShaderSource(id,source)
            glCompileShader(id)
            val status = IntArray(1)
            glGetShaderiv(id,GL_COMPILE_STATUS,status,0)
            check(status[0] != 0) { glGetShaderInfoLog(id) }
            return id
        }
        val vs = shader(GL_VERTEX_SHADER,"""#version 300 es
layout(location=0) in vec3 xyz;
layout(location=1) in vec2 tex;
layout(location=2) in vec4 rgba;
layout(location=3) in vec3 smoothNormal;
layout(location=9) in highp uvec4 jointIds;
layout(location=10) in vec4 weights;
layout(std140) uniform JointPalette { mat4 joints[256]; };
uniform int skinMode;
uniform mat4 rigidMatrix;
$eyeVertexInputs
uniform float outlineWidth;
out vec4 vertexColor;
uniform mat4 camera;
uniform int surfaceMode;
uniform vec4 mirrorRect;
out vec2 uv;
out vec3 surfacePosition;
out vec3 viewNormal;
uniform bool daylight;
void main(){
    vertexColor=rgba; uv=tex;
    mat4 skin=mat4(1.0);
    if(skinMode==1){
        skin=weights.x*joints[jointIds.x]+weights.y*joints[jointIds.y]
            +weights.z*joints[jointIds.z]+weights.w*joints[jointIds.w];
    }else if(skinMode==2)skin=rigidMatrix;
    surfacePosition=(skin*vec4(xyz,1.0)).xyz;
    gl_Position=camera*vec4(surfacePosition,1.0);
    if(surfaceMode!=0){
        vec2 p=vec2(gl_VertexID & 1,gl_VertexID >> 1)-0.5;
        if(surfaceMode==4){
            gl_Position=vec4(2.0*p,0.,1.);
            vec4 a=camera*vec4(2.0*p,-1.,1.);
            vec4 b=camera*gl_Position;
            surfacePosition=b.xyz*a.w-a.xyz*b.w;
            return;
        }
        if(surfaceMode==3){
            uv=16.0*p;
            gl_Position=camera*vec4(uv.x,-0.007,uv.y,1.0);
            return;
        }
        gl_Position=surfaceMode==1 ? vec4(2.0*p,0.0,1.0) : camera*vec4(0.0,p.y*0.78502,p.x*0.59656,1.0);
        if(surfaceMode==2)uv=((gl_Position.xy-mirrorRect.xy*gl_Position.w)/mirrorRect.zw+gl_Position.w)*0.5;
        return;
    }
    exEyeX=exBindX;
    vec3 normal=mat3(skin)*smoothNormal;
    if(daylight){
        vec3 right=normalize(vec3(camera[0].x,camera[1].x,camera[2].x));
        vec3 up=normalize(vec3(camera[0].y,camera[1].y,camera[2].y));
        vec3 forward=normalize(vec3(camera[0].w,camera[1].w,camera[2].w));
        viewNormal=vec3(dot(normal,right),dot(normal,up),-dot(normal,forward));
    }
    if(outlineWidth>0.0 && dot(normal,normal)>1e-10){
        float offset=outlineWidth*max(gl_Position.w,0.05);
        gl_Position+=camera*vec4(normalize(normal)*offset,0.0);
    }
}""")
        val fs = shader(GL_FRAGMENT_SHADER,"""#version 300 es
precision highp float;
in vec2 uv;
in vec4 vertexColor;
in vec3 surfacePosition;
uniform bool softLight;
uniform bool daylight;
uniform vec3 sunDirection;
uniform vec3 sunLevels;
in vec3 viewNormal;
uniform vec3 softDirection;
uniform vec3 softRgb;
uniform bool useNativeRoomLightTransform;
uniform mat4 nativeRoomLightTransform;
uniform highp int localPointCount;
uniform vec4 localPointPosition[4], localPointColor[4], localPointAxis[4];
uniform highp int surfaceMode;
uniform vec3 skyColors[3];
uniform vec4 mirrorClip;
uniform bool flatColor;
uniform bool opaque;
uniform bool vertexMask;
uniform sampler2D diffuse;
uniform sampler2D mouthAtlas;
uniform bool gltfFace;
$eyeFragment
uniform int facial;
uniform vec4 mouthST;
uniform bool textured;
uniform vec4 tint;
uniform float cutoff;
out vec4 color;
uniform float outlineWidth;
void main(){
if(surfaceMode==4){
    float h=normalize(surfacePosition).y;
    vec3 rgb=mix(skyColors[2],skyColors[1],smoothstep(-.33,.015,h));
    rgb=mix(rgb,skyColors[0],smoothstep(.015,.58,h));
    color=vec4(pow(rgb,vec3(1./2.2)),1.);
    return;
}
if(surfaceMode==1){
    vec2 tile=floor(gl_FragCoord.xy/16.0);
    color=vec4(vec3(mix(0.83,0.94,mod(tile.x+tile.y,2.0))),1.0);
    return;
}
if(surfaceMode==2){
    vec3 base=texture(diffuse,uv*gl_FragCoord.w).rgb;
    vec3 tintColor=vec3(154.0,173.0,196.0)/255.0;
    color=vec4(mix(2.0*base*tintColor,1.0-2.0*(1.0-base)*(1.0-tintColor),step(vec3(0.5),base)),1.0);
    return;
}
if(surfaceMode==3){
    vec2 p=uv*3.0;
    vec2 distanceToLine=abs(fract(p-0.5)-0.5)/max(fwidth(p),vec2(0.0001));
    float coverage=1.0-min(1.0,min(distanceToLine.x,distanceToLine.y));
    color=vec4(tint.rgb,tint.a*coverage*(1.0-smoothstep(1.0,8.0,length(uv))));
    return;
}
if(dot(mirrorClip,vec4(surfacePosition,1.0))<0.0)discard;
if(outlineWidth>0.0){color=tint;return;}
color=facial==1 || vertexMask ? tint : tint*vec4(vertexColor.rgb,facial==2?1.:vertexColor.a); if(textured || mouthST.x!=0.) {
    vec2 mouthUV=gltfFace?vec2(uv.x,1.-uv.y):uv;
    vec4 sampleColor=mouthST.x!=0.0 && all(lessThanEqual(mouthUV,vec2(0.25))) ? texture(mouthAtlas,mouthUV*mouthST.xy+mouthST.zw) :
        (textured ? exSampleEye(diffuse,uv) : vec4(1.));
    color*=flatColor?vec4(1.0,1.0,1.0,sampleColor.a):sampleColor;
}
if(opaque) color.a=flatColor?tint.a:1.0;
if(color.a<=cutoff) discard;
if(daylight && facial==0 && opaque && dot(viewNormal,viewNormal)>1e-8){
    vec3 n=normalize(viewNormal);
    if(n.z<0.0)n=-n;
    float light=dot(n,sunDirection);
    float edge=max(.025,fwidth(light));
    float lit=smoothstep(.08-edge,.08+edge,light);
    float rim=pow(1.0-clamp(n.z,0.,1.),3.)*smoothstep(-.25,.5,light);
    vec3 shade=mix(vec3(1.),vec3(.68,.73,.89),sunLevels.x);
    vec3 warm=mix(shade,vec3(1.02,1.,.975),lit);
    color.rgb=clamp(color.rgb*warm*sunLevels.z+vec3(.32,.28,.19)*rim*sunLevels.y,0.,1.);
}else if(softLight && facial==0) {
    vec3 lightingPosition=useNativeRoomLightTransform ?
        (nativeRoomLightTransform*vec4(surfacePosition,1.0)).xyz : surfacePosition;
    vec3 n=normalize(cross(dFdx(lightingPosition),dFdy(lightingPosition)));
    vec3 incident=abs(dot(n,normalize(softDirection)))*softRgb;
    for(int i=0;i<localPointCount;i++){
        vec3 d=localPointPosition[i].xyz-lightingPosition;
        float d2=max(dot(d,d),.0001);
        float r=d2*localPointPosition[i].w;
        float fade=max(0.,1.-r*r);
        vec3 l=d*inversesqrt(d2);
        if(localPointColor[i].a>0.0){
            float delta=dot(l,localPointAxis[i].xyz)-localPointAxis[i].w;
            fade*=clamp(delta*localPointColor[i].a,0.0,1.0);
        }
        incident+=localPointColor[i].rgb*abs(dot(n,l))*fade*fade/d2;
    }
    color.rgb*=vec3(0.78)+0.27*incident;
} }""")
        program = glCreateProgram()
        glAttachShader(program,vs); glAttachShader(program,fs); glLinkProgram(program)
        val linked = IntArray(1)
        glGetProgramiv(program,GL_LINK_STATUS,linked,0)
        check(linked[0] != 0) { glGetProgramInfoLog(program) }
        glDeleteShader(vs); glDeleteShader(fs)
        skinMode=glGetUniformLocation(program,"skinMode")
        rigidMatrix=glGetUniformLocation(program,"rigidMatrix")
        // 256 std140 matrices fit the ES 3.0 minimum 16 KiB uniform block.
        glUniformBlockBinding(program,glGetUniformBlockIndex(program,"JointPalette"),0)
        paletteBuffer=IntArray(1).also {glGenBuffers(1,it,0)}[0]
        glBindBuffer(GL_UNIFORM_BUFFER,paletteBuffer)
        glBufferData(GL_UNIFORM_BUFFER,palette.size*4,null,GL_STREAM_DRAW)
        glBindBufferBase(GL_UNIFORM_BUFFER,0,paletteBuffer)
        glEnable(GL_DEPTH_TEST)
        glDepthFunc(GL_LEQUAL)
        glEnable(GL_BLEND)
        glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA)
    }

    override fun onSurfaceChanged(gl: GL10?,w: Int,h: Int) {
        width = w.coerceAtLeast(1); height = h.coerceAtLeast(1)
        glViewport(0,0,width,height)
    }

    private fun texture(t: RigTexture,srgb:Boolean=false): Int = (if(srgb)srgbTextures else textures).getOrPut(t) {
        val id = IntArray(1)
        glGenTextures(1,id,0)
        try {
            uploadTexture(id[0],t,srgb)
            id[0]
        }catch(e:Throwable){
            glDeleteTextures(1,id,0)
            throw e
        }
    }

    private fun uploadTexture(id:Int,t:RigTexture,srgb:Boolean){
        check(id!=0) { "无法创建贴图" }
        glBindTexture(GL_TEXTURE_2D,id)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        val block = t.astcBlock
        if(t.format==RigTexture.ENCODED) {
            val opts=android.graphics.BitmapFactory.Options().apply { inPremultiplied=false }
            val bitmap=requireNotNull(android.graphics.BitmapFactory.decodeByteArray(t.pixels,0,t.pixels.size,opts))
            try {
                if(srgb){
                    val pixels=ByteBuffer.allocateDirect(bitmap.byteCount)
                    bitmap.copyPixelsToBuffer(pixels);pixels.rewind()
                    glPixelStorei(GL_UNPACK_ROW_LENGTH,bitmap.rowBytes/4)
                    try {glTexImage2D(GL_TEXTURE_2D,0,GL_SRGB8_ALPHA8,bitmap.width,bitmap.height,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels)}
                    finally {glPixelStorei(GL_UNPACK_ROW_LENGTH,0)}
                }else android.opengl.GLUtils.texImage2D(GL_TEXTURE_2D,0,bitmap,0)
            } finally { bitmap.recycle() }
            check(glGetError()==GL_NO_ERROR) { "设备无法上传 GLB 贴图" }
            return
        }
        val data = ByteBuffer.allocateDirect(t.pixels.size).put(t.pixels).apply { rewind() }
        if (block > 0) {
            val format = (if(srgb)0x93d0 else 0x93b0) + when(block) { 4->0; 5->2; 6->4; 8->7; 10->11; else->13 }
            val size = ((t.width+block-1)/block)*((t.height+block-1)/block)*16
            require(data.remaining()>=size)
            if(nativeAstc)glCompressedTexImage2D(GL_TEXTURE_2D,0,format,t.width,t.height,0,size,data)
            else {
                val rgba=ByteBuffer.allocateDirect(Math.multiplyExact(Math.multiplyExact(t.width,t.height),4))
                check(AstcDecoder.decode(data,t.width,t.height,block,rgba)) { "无法解码 ASTC 贴图" }
                glTexImage2D(GL_TEXTURE_2D,0,if(srgb)GL_SRGB8_ALPHA8 else GL_RGBA8,t.width,t.height,0,GL_RGBA,GL_UNSIGNED_BYTE,rgba)
            }
        } else if (t.format == 4) glTexImage2D(GL_TEXTURE_2D,0,if(srgb)GL_SRGB8_ALPHA8 else GL_RGBA8,t.width,t.height,0,GL_RGBA,GL_UNSIGNED_BYTE,data)
        else error("不支持的贴图格式 · ${t.format}")
        check(glGetError()==GL_NO_ERROR) { "设备无法采样此贴图 · ${t.format}" }
    }

    private fun mouthTexture(atlas:MouthAtlas,srgb:Boolean):Int {
        atlas.texture?.let {return texture(it,srgb)}
        val image=requireNotNull(atlas.image)
        return (fx ?: FxRenderer().also {fx=it}).bitmap(image.second,image.first)
    }

    private fun prepare(actor: NativeActor):List<Draw> = withPreparedBuffers(
        release={ids->glDeleteBuffers(ids.size,ids,0)}
    ){buffers->
        val draws=mutableListOf<Draw>()
        for (m in actor.meshes) {
            val ids=IntArray(4).also {buffers+=it}
            glGenBuffers(if(m.colors.isEmpty())3 else 4,ids,0)
            if(m.colors.isNotEmpty()){glBindBuffer(GL_ARRAY_BUFFER,ids[3]);glBufferData(GL_ARRAY_BUFFER,m.colors.size*4,buffer(m.colors),GL_STATIC_DRAW)}
            glBindBuffer(GL_ARRAY_BUFFER,ids[0])
            val gpu=actor.exMaterials==null && m.bones.size<=palette.size/16
            val positions=buffer(m.positions)
            glBufferData(GL_ARRAY_BUFFER,m.positions.size*4,if(gpu)positions else null,
                if(gpu && m.morphs.isEmpty())GL_STATIC_DRAW else GL_DYNAMIC_DRAW)
            var joints=0
            if(gpu && m.bones.isNotEmpty()){
                val skin=ByteBuffer.allocateDirect(m.indices.size*8).order(ByteOrder.nativeOrder())
                val indices=skin.asIntBuffer()
                for(i in m.indices.indices)indices.put(if(m.weights[i]==0f)0 else m.indices[i])
                skin.position(m.indices.size*4);skin.asFloatBuffer().put(m.weights);skin.rewind()
                joints=IntArray(1).also {buffers+=it;glGenBuffers(1,it,0)}[0]
                glBindBuffer(GL_ARRAY_BUFFER,joints)
                glBufferData(GL_ARRAY_BUFFER,skin.capacity(),skin,GL_STATIC_DRAW)
            }
            glBindBuffer(GL_ARRAY_BUFFER,ids[1])
            glBufferData(GL_ARRAY_BUFFER,m.uv.size*4,buffer(m.uv),GL_STATIC_DRAW)
            val count = m.parts.sumOf { it.indices.size }
            val data = ByteBuffer.allocateDirect(count*4).order(ByteOrder.nativeOrder()).asIntBuffer()
            val offsets = m.parts.map { part ->
                val offset = data.position()*4
                data.put(part.indices)
                part.texture?.let(::texture)
                offset
            }
            data.rewind()
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,ids[2])
            glBufferData(GL_ELEMENT_ARRAY_BUFFER,count*4,data,GL_STATIC_DRAW)
            draws += Draw(ids[0],ids[1],ids[2],offsets,positions,ids[3],gpu,joints)
        }
        check(glGetError()==GL_NO_ERROR) { "无法上传角色网格" }
        draws
    }

    override fun onDrawFrame(gl: GL10?) {
        interactive=true
        try { draw(frame,preview=true); error = null }
        catch (e: RuntimeException) {
            val msg = e.localizedMessage ?: "无法绘制角色"
            if (error != msg) { error = msg; report(msg) }
        } finally { interactive=false }
    }

    fun draw(scene: StageFrame,preview:Boolean=false) {
        val primary=if(scene.members.isEmpty())scene.playback else scene.members.directorMember(scene.playback)?.playback
        val sequence=primary?.shotCamera as? BattleSequence<*>
        val entrance=sequence?.entrance
        val elapsed=if(sequence==null)-1f else scene.seconds-sequence.cut.duration
        val transitionEnd=when{
            entrance!=null->50f/60
            sequence?.cut is DirectorMotion->.5f
            else->0f
        }
        if(sequence==null || primary?.edits?.exEffects!=true || elapsed<0f || elapsed>=transitionEnd){
            snapshotScene=null
            transition?.close();transition=null
            drawStage(scene,preview)
            return
        }
        val overlay=transition ?: ExReturnTransition().also {transition=it}
        if(elapsed<0.5f){
            val last=(ceil(sequence.cut.duration.toDouble()*60-1e-4)-1).coerceAtLeast(0.0).toFloat()/60
            val snapshot=scene.copy(seconds=last)
            val size=(width.toLong() shl 32) or height.toLong()
            if(snapshotScene!=snapshot || snapshotSize!=size){
                drawStage(snapshot)
                overlay.capture(width,height)
                snapshotScene=snapshot;snapshotSize=size
            }
        }
        drawStage(scene,preview)
        val (w,h)=cinematicSize(scene.crop)
        overlay.draw(elapsed,entrance,width,height,w,h)
    }

    private fun cinematicSize(crop:ExportCrop?):Pair<Int,Int> {
        val w=minOf(crop?.viewWidth ?: width,((crop?.viewHeight ?: height)*16f/9).roundToInt())
        val h=(w*9f/16).roundToInt().coerceAtLeast(1)
        if(crop==null)return w to h
        return (w*width/crop.width).roundToInt().coerceAtLeast(1) to
            (h*height/crop.height).roundToInt().coerceAtLeast(1)
    }

    private fun drawStage(scene:StageFrame,preview:Boolean=false) {
        glBindFramebuffer(GL_FRAMEBUFFER,0)
        glViewport(0,0,width,height)
        val bg = scene.background
        glClearColor((bg ushr 16 and 255)/255f,(bg ushr 8 and 255)/255f,(bg and 255)/255f,(bg ushr 24)/255f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        val actors=scene.members.ifEmpty { scene.playback?.let {listOf(StageMember(it))}.orEmpty() }
        val directorMember=actors.directorMember(scene.playback)
        val primary=directorMember?.playback
        val director=primary?.shotCamera
        val cinematic=director?.camera(scene.seconds,16f/9)
        val localLook=if(cinematic!=null)primary?.localDirectorLook(scene.seconds,scene.camera.style,bg) else null
        // The local stage owns actors/props; the active camera is optional.
        val backdropHost=directorMember.takeIf {canDrawLocalBackdrop(cinematic!=null,scene.camera.style,bg)}
        val members=localStage.members(actors,scene.seconds,backdropHost)
        // Sample independent rigs while this GL thread prepares materials and render targets.
        val live=members.mapTo(mutableSetOf()) {it.playback.actor}
        if(interactive)failedPreview.retainAll(live)
        val poses=mutableMapOf<Pair<RigPlayback,Float>,FutureTask<List<LocalPose>>>()
        for(member in members){
            if(member.driverGrip || member.only!=null || !member.visibleInPerformance(scene.seconds))continue
            val p=member.playback
            val t=if(member.sync)scene.seconds else 0f
            if(interactive && (members.size==1 || p.actor in failedPreview))continue
            poses.getOrPut(p to t){FutureTask {p.pose(t)}.also {poseWorkers.execute(it)}}
        }
        if(mirror!=null && members.none {it.mirror}){mirror?.close();mirror=null}
        for(actor in prepared.keys.toList()) if(actor !in live) {
            for(d in prepared.remove(actor).orEmpty())glDeleteBuffers(9,intArrayOf(d.pos,d.uv,d.elements,d.wire,d.color,d.normals,d.tangent,d.eyeX,d.joints),0)
        }
        val liveTextures=live.flatMap { a -> a.meshes.flatMap { m -> m.parts.flatMap { listOfNotNull(it.texture,it.mouth) } } }.toMutableSet()
        var particleStage=false
        if(scene.camera.style.shading!="线框")for(host in actors){
            if(host.only!=null || !host.playback.edits.exEffects)continue
            val t=if(host.sync)scene.seconds else 0f
            val cafe=if(cinematic==null)host.cafeParticlesAt(t) else null
            if(cafe!=null){
                particleStage=true
                for(emitter in cafe.emitters)liveTextures+=emitter.material.image
                continue
            }
            val cut=host.playback.animation.localDirector ?: continue
            if(t<0f || t>=cut.duration || cut.localControls.emitters.isEmpty())continue
            particleStage=true
            for(emitter in cut.localControls.emitters)liveTextures+=emitter.material.image
        }
        if(!particleStage){localParticlePass?.close();localParticlePass=null}
        for(member in members)for(face in listOfNotNull(member.playback.motionFace,member.playback.edits.faceDonor)){
            face.eyes?.let(liveTextures::add)
            face.mouth?.texture?.let(liveTextures::add)
        }
        for(t in srgbTextures.keys.toList())if(t !in liveTextures)glDeleteTextures(1,intArrayOf(srgbTextures.remove(t)!!),0)
        for(t in textures.keys.toList()) if(t !in liveTextures)glDeleteTextures(1,intArrayOf(textures.remove(t)!!),0)
        val c = scene.camera
        val crop=scene.crop
        glUseProgram(program)
        glEnableVertexAttribArray(0); glEnableVertexAttribArray(1)
        if(preview && bg==0 && cinematic==null) {
            glDisable(GL_DEPTH_TEST)
            drawSurface(1)
            glEnable(GL_DEPTH_TEST)
        }
        val effects=(director as? EffectShot)?.takeIf {primary?.edits?.exEffects==true && cinematic!=null}
        val lighting=effects?.lighting(scene.seconds)
        val post=effects?.bloom
        if(post==null){bloom?.close();bloom=null}
        val focus=localLook?.depth?.takeIf {post==null}
        if(focus==null){localDepthPass?.close();localDepthPass=null}
        var focusPass:LocalDirectorDepthPass?=null
        if(cinematic!=null){
            val (w,h)=cinematicSize(crop)
            val x=(width-w)/2;val y=(height-h)/2
            glViewport(x,y,w,h)
            localLook?.background?.let {rgb->
                // glClear ignores glViewport. Keep letterbox bars outside the
                // cinematic rectangle untouched, even for cropped exports.
                glEnable(GL_SCISSOR_TEST)
                glScissor(x,y,w,h)
                glClearColor(rgb[0],rgb[1],rgb[2],1f)
                glClear(GL_COLOR_BUFFER_BIT)
                glDisable(GL_SCISSOR_TEST)
            }
            if(focus!=null){
                val pass=localDepthPass ?: LocalDirectorDepthPass().also {localDepthPass=it}
                if(pass.begin(focus,x,y,w,h))focusPass=pass
            }
            if(post!=null){
                val effect=bloom ?: ExBloom(post).also {bloom=it}
                effect.begin(x,y,w,h)
                val stage=c.style.background=="工作室" && (bg==c.style.backgroundColor(false) || bg==c.style.backgroundColor(true))
                val rgb=if(stage)lighting?.background(scene.seconds) else null
                glClearColor(linearChannel(rgb?.get(0) ?: ((bg ushr 16 and 255)/255f)),
                    linearChannel(rgb?.get(1) ?: ((bg ushr 8 and 255)/255f)),linearChannel(rgb?.get(2) ?: ((bg and 255)/255f)),
                    if(rgb!=null)1f else (bg ushr 24)/255f)
                glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
            }
        }
        springs.keys.retainAll(members.map {it.playback}.toSet())
        val pose=StagePose(scene.seconds){p,t->
            // If the pool is still busy loading a previous selection, claim a queued
            // sample here. FutureTask guarantees there is only one sampler.
            val local=poses[p to t]?.awaitStagePose() ?: p.pose(t)
            if(p.edits.spring.enabled && p.animation !is ShotCamera)springs.getOrPut(p){SpringMotion(p,compute,interactive)}.pose(t,local) else local
        }
        val vp=if(cinematic!=null)pose.mountedView(directorMember,cinematic)
            else {
                val active=if(c.follow==null)null else actors.firstOrNull {it.playback===scene.playback && it.only==null}
                editorViewProjection(c.trackAt(pose,active,scene.seconds),width,height,crop)
            }
        if(c.style.background=="工作室" && (bg==c.style.backgroundColor(false) || bg==c.style.backgroundColor(true))){
            val set=members.firstOrNull {it.playback.animation is StoryEnvironment}
            if(set!=null){
                val inverse=FloatArray(16)
                if(Matrix.invertM(inverse,0,vp,0)){
                    glUniformMatrix4fv(glGetUniformLocation(program,"camera"),1,false,inverse,0)
                    glUniform3fv(glGetUniformLocation(program,"skyColors[0]"),3,
                        (set.playback.animation as StoryEnvironment).sky,0)
                    glDisable(GL_DEPTH_TEST)
                    drawSurface(4)
                    glEnable(GL_DEPTH_TEST)
                }
            }
        }
        val layers=effects?.layers(scene.seconds).orEmpty()
        if(layers!==activeFx && layers!=activeFx){
            fx?.release()
            activeFx=layers
            fx=if(layers.isEmpty())null else FxRenderer()
        }
        val original=primary!=null && (primary.actor===primary.driver || primary.actor.origin.isNotBlank() && primary.actor.origin==primary.driver.origin && primary.actor.key==primary.driver.key)
        val lightUniforms=lighting?.uniforms(scene.seconds).orEmpty()+effects?.cameraUniforms().orEmpty()
        var embeddedPrimary=false
        if(layers.isNotEmpty() || post!=null && members.any {it.playback.actor.exMaterials!=null}){
            val shader=fx ?: FxRenderer().also {fx=it}
            shader.beginFrame(bloom)
        }
        if(layers.isNotEmpty()){
            embeddedPrimary=fx?.draw(layers,scene.seconds,cinematic ?: vp,false,original,lightUniforms)==true
            glUseProgram(program)
        }
        val style=c.style
        if(style.grid && (bg ushr 24)!=0 && cinematic==null){
            // A follow target can evaluate GPU springs while deriving vp.
            glUseProgram(program)
            glUniformMatrix4fv(glGetUniformLocation(program,"camera"),1,false,vp,0)
            val ink=glGetUniformLocation(program,"tint")
            if(bg==0xff0f1624.toInt())glUniform4f(ink,86f/255,109f/255,137f/255,.35f)
            else glUniform4f(ink,145f/255,169f/255,194f/255,.35f)
            glDepthMask(false)
            drawSurface(3)
            glDepthMask(true)
        }
        if(style.shadow && cinematic==null){
            val flatten=floatArrayOf(1f,0f,0f,0f, 0.34f,0f,-0.25f,0f, 0f,0f,1f,0f, 0f,0.002f,0f,1f)
            // All projected triangles occupy one plane. Blend the silhouette once per pixel.
            glDepthRangef(0f,0f);glDepthFunc(GL_LESS)
            for(member in members)if(member.visibleInPerformance(scene.seconds))drawMember(member,pose.world(member),matrixProduct(matrixProduct(vp,flatten),pose.model(member)),style,pose.local(member),true,seconds=scene.seconds)
            glDepthRangef(0f,1f);glDepthFunc(GL_LEQUAL)
            glClear(GL_DEPTH_BUFFER_BIT)
        }
        val shot=if(effects==null)null else primary?.animation?.websiteShot
        val cast=if(!original)shot?.cast?.active(scene.seconds) else null
        if(castPlayback!==primary){copies.clear();castPlayback=primary}
        val visible=members.filter {it.visibleInPerformance(scene.seconds)}.flatMap {member->
            when {
                member.playback!==primary || member.only!=null -> listOf(member)
                embeddedPrimary -> emptyList()
                cast==null -> listOf(member)
                else -> cast.map {motion->
                    val play=copies.getOrPut(motion){RigPlayback(primary.actor,primary.driver,motion,primary.edits)}
                    member.copy(playback=play)
                }
            }
        }
        val backdropStyle=if(style.outline)style.copy(outline=false) else style
        for(member in visible){
            val world=pose.world(member)
            val mvp=matrixProduct(vp,pose.model(member))
            val passStyle=if(member.playback.animation is LocalBackdropTrack)backdropStyle else style
            val nativeLights=localLook?.forMember(member)
            drawMember(member,world,mvp,passStyle,pose.local(member),lights=lightUniforms,lighting=lighting,seconds=scene.seconds,
                localLights=nativeLights,nativeRoomLights=member.nativeRoomLightTransform(scene.seconds,backdropHost!=null,nativeLights!=null),
                switches=shot?.switches?.takeIf {it.matches(member.playback.actor)},
                borrowedCut=member.localBorrowedCut(scene.seconds) ||
                    (shot!=null && !original && member.playback.actor===primary?.actor),
                faceOwner=primary?.takeIf {member.only==null && (member.playback===it || member.playback in copies.values)})
            if(member.playback.edits.skeleton){
                val nodes=member.playback.actor.nodes
                val segments=FloatArray(nodes.count {it.parent>=0}*6)
                var at=0
                for((i,node) in nodes.withIndex())if(node.parent>=0){
                    for(j in listOf(node.parent,i))for(k in 12..14)segments[at++]=world[j][k]
                }
                glDisable(GL_DEPTH_TEST)
                drawLines(segments,mvp,floatArrayOf(0.17f,0.86f,1f,0.85f))
                glEnable(GL_DEPTH_TEST)
            }
        }
        if(cinematic==null)for(member in visible)if(member.mirror) {
            val anchor=member.playback.actor.nodes.indexOfFirst {it.name=="my_event078_mirror_Mesh"}
            if(anchor<0)continue
            val plane=matrixProduct(pose.model(member),pose.world(member)[anchor])
            Matrix.translateM(plane,0,-0.507f,0.5291f,0.004f)
            val surface=mirror ?: CafeMirror().also {mirror=it}
            surface.draw(plane,vp,width,height,program,{reflection,clip->
                for(other in visible)if(other!==member){
                    val model=pose.model(other)
                    val localClip=FloatArray(4){i->(0..3).sumOf {j->(clip[j]*model[4*i+j]).toDouble()}.toFloat()}
                    glUniform4fv(glGetUniformLocation(program,"mirrorClip"),1,localClip,0)
                    drawMember(other,pose.world(other),matrixProduct(reflection,model),style,pose.local(other),seconds=scene.seconds)
                }
            }){drawSurface(2)}
        }
        if(particleStage && effects==null){
            val particles=localParticlePass ?: LocalDirectorParticlePass().also {localParticlePass=it}
            particles.draw(actors,scene.seconds,directorMember,cinematic,vp,pose,program,(bg ushr 24)==255,::texture)
        }
        if(layers.isNotEmpty())fx?.draw(layers,scene.seconds,cinematic ?: vp,true,original,lightUniforms)
        focusPass?.finish(program)
        if(post!=null){
            val frame=lighting?.post?.sample(scene.seconds).orEmpty()
            val previous=if((frame["motion"]?.get("intensity") ?: 0f)>0) director?.camera(maxOf(0f,scene.seconds-1f/60f),16f/9) else null
            bloom?.finish(frame,lightUniforms["_ProjectionParams"],lightUniforms["hlslcc_mtx4x4glstate_matrix_projection"],cinematic ?: vp,previous,lighting?.post,scene.seconds)
        }
    }

    private fun drawSurface(mode:Int){
        val uniform=glGetUniformLocation(program,"surfaceMode")
        glUniform1i(uniform,mode)
        for(i in 0..3)glDisableVertexAttribArray(i)
        glDrawArrays(GL_TRIANGLE_STRIP,0,4)
        glEnableVertexAttribArray(0);glEnableVertexAttribArray(1)
        glUniform1i(uniform,0)
    }
    private fun drawLines(points:FloatArray,mvp:FloatArray,color:FloatArray){
        glUseProgram(program)
        if(linesBuffer==0) {val ids=IntArray(1);glGenBuffers(1,ids,0);linesBuffer=ids[0]}
        glUniformMatrix4fv(glGetUniformLocation(program,"camera"),1,false,mvp,0)
        glUniform1i(glGetUniformLocation(program,"textured"),0);glUniform1i(glGetUniformLocation(program,"softLight"),0)
        glUniform4f(glGetUniformLocation(program,"mouthST"),0f,0f,0f,0f)
        glUniform1f(glGetUniformLocation(program,"cutoff"),0f);glUniform4fv(glGetUniformLocation(program,"tint"),1,color,0)
        glBindBuffer(GL_ARRAY_BUFFER,linesBuffer)
        glBufferData(GL_ARRAY_BUFFER,points.size*4,buffer(points),GL_STREAM_DRAW)
        glVertexAttribPointer(0,3,GL_FLOAT,false,0,0)
        glUniform1i(glGetUniformLocation(program,"opaque"),0)
        glDisableVertexAttribArray(1);glDisableVertexAttribArray(2);glVertexAttrib4f(2,1f,1f,1f,1f)
        glDrawArrays(GL_LINES,0,points.size/3)
        glEnableVertexAttribArray(1)
    }
    private fun bindSkin(d:Draw,m:RigMesh,world:Array<FloatArray>) {
        if(d.joints==0){
            glUniform1i(skinMode,2)
            glUniformMatrix4fv(rigidMatrix,1,false,world[m.node],0)
            return
        }
        glUniform1i(skinMode,1)
        for(i in m.bones.indices)Matrix.multiplyMM(palette,i*16,world[m.bones[i]],0,m.inverseBind[i],0)
        val count=m.bones.size*16
        upload.clear();upload.put(palette,0,count);upload.flip()
        glBindBuffer(GL_UNIFORM_BUFFER,paletteBuffer)
        glBufferSubData(GL_UNIFORM_BUFFER,0,count*4,upload)
        glBindBuffer(GL_ARRAY_BUFFER,d.joints)
        glEnableVertexAttribArray(9);glVertexAttribIPointer(9,4,GL_UNSIGNED_INT,0,0)
        glEnableVertexAttribArray(10);glVertexAttribPointer(10,4,GL_FLOAT,false,0,m.indices.size*4)
    }

    private fun drawMember(member:StageMember,world:Array<FloatArray>,mvp:FloatArray,style:StageStyle,local:List<LocalPose>,shadow:Boolean=false,lights:Map<String,FloatArray> = emptyMap(),lighting:FxLighting?=null,seconds:Float=0f,switches:ExVisibility?=null,borrowedCut:Boolean=false,faceOwner:RigPlayback?=null,localLights:LocalDirectorLights?=null,nativeRoomLights:FloatArray?=null) {
        glUseProgram(program)
        val playback=member.playback
        val actor=playback.actor
        val motionFace=(faceOwner ?: playback).motionFace
        val mouthTile=playback.mouthTile(if(member.sync)seconds else 0f,if(faceOwner!=null)lighting else null)
        val wire=style.shading=="线框" && !shadow
        val sun=style.daylight && !shadow && !wire && actor.exMaterials==null
        val daylight=glGetUniformLocation(program,"daylight")
        if(sun){
            val angle=style.sunAngle*PI/180
            glUniform3f(glGetUniformLocation(program,"sunDirection"),sin(angle).toFloat()*.8f,.6f,cos(angle).toFloat()*.8f)
            glUniform3f(glGetUniformLocation(program,"sunLevels"),style.shade,style.rim,style.exposure)
        }
        val soft=!shadow && !sun && style.shading=="柔光"
        val roomLights=nativeRoomLights?.takeIf {soft && localLights!=null}
        glUniform1i(glGetUniformLocation(program,"useNativeRoomLightTransform"),if(roomLights==null)0 else 1)
        if(roomLights!=null)glUniformMatrix4fv(glGetUniformLocation(program,"nativeRoomLightTransform"),1,false,roomLights,0)
        glUniform1i(glGetUniformLocation(program,"softLight"),if(soft)1 else 0)
        if(soft){
            val dir=localLights?.sun?.direction
            glUniform3f(glGetUniformLocation(program,"softDirection"),dir?.x ?: -.35f,dir?.y ?: .8f,dir?.z ?: .56f)
            if(localLights==null)glUniform3f(glGetUniformLocation(program,"softRgb"),1f,1f,1f)
        }
        glUniform1i(glGetUniformLocation(program,"flatColor"),if(shadow)1 else 0)
        val draws=prepareStageActor(actor,interactive,failedPreview,report){
            prepared.getOrPut(actor){prepare(actor)}
        } ?: return
        glUniformMatrix4fv(glGetUniformLocation(program,"camera"),1,false,mvp,0)
        val detached=member.detachedCafeWeapons?.invoke(world,local,seconds).orEmpty()
        val order=if(lights.isEmpty())actor.meshes.indices.asIterable() else actor.exDrawOrder ?: actor.meshes.indices.asIterable()
        for(i in order){
            val m=actor.meshes[i]
            if (i in member.exclude || (member.only!=null && i !in member.only) || i in detached)continue
            val node=actor.nodes[m.node]
            val visible=switches?.visible(actor,m.node,seconds,shadow) ?: local[m.node].visible ?: (node.visible && node.rendererEnabled)
            if (!visible || node.name in playback.edits.hidden) continue
            if(borrowedCut && m.isBorrowedFaceOverlay(node))continue
            if(!shadow && style.shading=="柔光"){
                var count=0
                val layer=actor.localLayers[m.node]
                for(light in localLights?.points.orEmpty()){
                    if(!light.includes(layer))continue
                    val p=light.position;val c=light.linear
                    glUniform4f(glGetUniformLocation(program,"localPointPosition[$count]"),p.x,p.y,p.z,1f/max(.0001f,light.range*light.range))
                    val spot=light.spot
                    glUniform4f(glGetUniformLocation(program,"localPointColor[$count]"),c.x,c.y,c.z,spot?.inverseWidth ?: 0f)
                    if(spot!=null)glUniform4f(glGetUniformLocation(program,"localPointAxis[$count]"),
                        spot.axis.x,spot.axis.y,spot.axis.z,spot.outer)
                    if(++count==4)break
                }
                if(localLights!=null){
                    val c=localLights.sun?.takeIf {it.includes(layer)}?.linear
                    glUniform3f(glGetUniformLocation(program,"softRgb"),c?.x ?: 0f,c?.y ?: 0f,c?.z ?: 0f)
                }
                glUniform1i(glGetUniformLocation(program,"localPointCount"),count)
            }
            val d = draws[i]
            if(d.color!=0 && !wire && !shadow){
                glEnableVertexAttribArray(2);glBindBuffer(GL_ARRAY_BUFFER,d.color);glVertexAttribPointer(2,4,GL_FLOAT,false,0,0)
            }else {glDisableVertexAttribArray(2);glVertexAttrib4f(2,1f,1f,1f,1f)}
            val dest=d.dynamic
            val weights=local[m.node].morphWeights ?: node.morphWeights
            val morph=switches?.weights(node,weights,seconds) ?: weights
            if(d.gpu)bindSkin(d,m,world) else glUniform1i(skinMode,0)
            glBindBuffer(GL_ARRAY_BUFFER,d.pos)
            if(!d.gpu){
                dest.rewind()
                skinnedVertices(m,world,morph=morph) { x,y,z->dest.put(x).put(y).put(z) }
                dest.rewind()
                glBufferSubData(GL_ARRAY_BUFFER,0,m.positions.size*4,dest)
            }else if(m.morphs.isNotEmpty() && !morph.contentEquals(d.morph)){
                val xyz=m.positions.copyOf()
                if(morph!=null)for(j in 0 until minOf(morph.size,m.morphs.size)){
                    val weight=morph[j]
                    if(weight==0f)continue
                    val delta=m.morphs[j].position ?: continue
                    for(k in xyz.indices)xyz[k]+=delta[k]*weight
                }
                dest.clear();dest.put(xyz);dest.flip()
                glBufferSubData(GL_ARRAY_BUFFER,0,xyz.size*4,dest)
                d.morph=morph?.copyOf()
            }
            glVertexAttribPointer(0,3,GL_FLOAT,false,0,0)
            glBindBuffer(GL_ARRAY_BUFFER,d.uv); glVertexAttribPointer(1,2,GL_FLOAT,false,0,0)
            if(wire && d.wire==0) {
                val lines=ByteBuffer.allocateDirect(m.parts.sumOf {it.indices.size}*8).order(ByteOrder.nativeOrder()).asIntBuffer()
                for(part in m.parts)for(k in part.indices.indices step 3){
                    val a=part.indices[k];val b=part.indices[k+1];val c=part.indices[k+2]
                    lines.put(a).put(b).put(b).put(c).put(c).put(a)
                }
                val ids=IntArray(1);glGenBuffers(1,ids,0);d.wire=ids[0]
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,d.wire);lines.rewind()
                glBufferData(GL_ELEMENT_ARRAY_BUFFER,lines.remaining()*4,lines,GL_STATIC_DRAW)
            }
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,if(wire)d.wire else d.elements)
            val outline=style.outline && style.outlineWidth>0f && !wire && !shadow &&
                (lights.isEmpty() || m.parts.none {actor.exMaterials?.materials?.has(it.passKey)==true})
            val normals=(outline || sun) && m.parts.any {it.opaque} && !skipOutline.containsMatchIn(node.path)
            if(normals){
                // A Unity body renderer can contain both an opaque head and alpha-tested eyes.
                val hull=d.hull ?: smoothHull(m.copy(parts=m.parts.filter {it.opaque})).also {d.hull=it}
                if(d.normals==0){
                    d.normals=IntArray(1).also {glGenBuffers(1,it,0)}[0]
                    glBindBuffer(GL_ARRAY_BUFFER,d.normals)
                    if(d.gpu)glBufferData(GL_ARRAY_BUFFER,hull.normals.size*4,buffer(hull.normals),GL_STATIC_DRAW)
                }else glBindBuffer(GL_ARRAY_BUFFER,d.normals)
                if(!d.gpu){
                    dest.rewind()
                    skinnedVertices(hull,world,true){x,y,z->dest.put(x).put(y).put(z)}
                    dest.rewind()
                    glBufferData(GL_ARRAY_BUFFER,m.positions.size*4,dest,GL_STREAM_DRAW)
                }
                glEnableVertexAttribArray(3);glVertexAttribPointer(3,3,GL_FLOAT,false,0,0)
            }
            if(normals && outline){
                val color=style.outlineColor
                glUniform4f(glGetUniformLocation(program,"tint"),(color ushr 16 and 255)/255f,(color ushr 8 and 255)/255f,(color and 255)/255f,1f)
                val thickness=glGetUniformLocation(program,"outlineWidth")
                glUniform1f(thickness,style.outlineWidth*0.00002f/member.place.scale.coerceAtLeast(.001f))
                glEnable(GL_CULL_FACE);glCullFace(if(member.place.flipX)GL_BACK else GL_FRONT)
                for((j,part) in m.parts.withIndex())if(part.opaque)
                    glDrawElements(GL_TRIANGLES,part.indices.size,GL_UNSIGNED_INT,d.offsets[j])
                glDisable(GL_CULL_FACE);glUniform1f(thickness,0f)
            }
            for ((j,part) in m.parts.withIndex()) {
                val pack=actor.exMaterials
                val pass=pack?.materials?.optJSONObject(part.passKey)
                val face=actor.exFaces[part.passKey]?.let {
                    it.sample(playback.edits,motionFace,mouthTile,it.iris!=null || actor.face?.iris==null)
                }
                if(face?.remap==true){
                    // The side of an iris is fixed in the bind pose even when the head turns.
                    if(d.eyeX==0){
                        d.eyeX=IntArray(1).also {glGenBuffers(1,it,0)}[0]
                        glBindBuffer(GL_ARRAY_BUFFER,d.eyeX)
                        val x=FloatArray(m.positions.size/3){m.positions[it*3]}
                        glBufferData(GL_ARRAY_BUFFER,x.size*4,buffer(x),GL_STATIC_DRAW)
                    }
                    glBindBuffer(GL_ARRAY_BUFFER,d.eyeX)
                    glEnableVertexAttribArray(8);glVertexAttribPointer(8,1,GL_FLOAT,false,0,0)
                }
                if(pass!=null && !wire && !shadow && lights.isNotEmpty() && m.normals.isNotEmpty()){
                    if(d.normals==0)d.normals=IntArray(1).also {glGenBuffers(1,it,0)}[0]
                    val shader=fx ?: FxRenderer().also {fx=it}
                    val materialLights=lighting?.actorUniforms(part.material,actor.nodes[m.node].name,seconds,pass.getJSONObject("vectors")).orEmpty()
                    val basis=world[m.skinRoot].copyOf()
                    for(k in 0..3)basis[4*k]= -basis[4*k]
                    val inverse=FloatArray(16)
                    if(!Matrix.invertM(inverse,0,basis,0))continue
                    val reflect=floatArrayOf(-1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
                    val charVP=matrixProduct(mvp,reflect)
                    val uniforms=lights+materialLights+mapOf("exFragToWorld" to basis,"exFragToObject" to inverse,"hlslcc_mtx4x4unity_ObjectToWorld" to reflect,"hlslcc_mtx4x4unity_WorldToObject" to reflect)
                    val diffuse=part.texture?.let {texture(it,pass.optBoolean("mainSrgb"))} ?: 0
                    val eyes=face?.donor?.eyes?.let {texture(it,pass.optBoolean("mainSrgb"))} ?: 0
                    val mouth=face?.mouth?.let {mouthTexture(it,true)} ?: 0
                    shader.bind(pack,pass,seconds,charVP,uniforms,diffuse,face,eyes,mouth)
                    glBindBuffer(GL_ARRAY_BUFFER,d.pos);glEnableVertexAttribArray(0);glVertexAttribPointer(0,3,GL_FLOAT,false,0,0)
                    dest.rewind();skinnedVertices(m,world,true,morph=morph){x,y,z->dest.put(x).put(y).put(z)};dest.rewind()
                    glBindBuffer(GL_ARRAY_BUFFER,d.normals);glBufferData(GL_ARRAY_BUFFER,m.normals.size*4,dest,GL_STREAM_DRAW)
                    glEnableVertexAttribArray(1);glVertexAttribPointer(1,3,GL_FLOAT,false,0,0)
                    if(m.tangents.isNotEmpty()){
                        if(d.tangent==0){d.tangent=IntArray(1).also {glGenBuffers(1,it,0)}[0];d.tangentData=buffer(m.tangents)}
                        val data=requireNotNull(d.tangentData)
                        data.rewind();var k=3
                        skinnedVertices(m,world,true,true,morph){x,y,z->data.put(x).put(y).put(z).put(m.tangents[k]);k+=4}
                        data.rewind();glBindBuffer(GL_ARRAY_BUFFER,d.tangent);glBufferData(GL_ARRAY_BUFFER,m.tangents.size*4,data,GL_STREAM_DRAW)
                        glEnableVertexAttribArray(2);glVertexAttribPointer(2,4,GL_FLOAT,false,0,0)
                    }else{glDisableVertexAttribArray(2);glVertexAttrib4f(2,1f,0f,0f,1f)}
                    if(d.color!=0){glEnableVertexAttribArray(3);glBindBuffer(GL_ARRAY_BUFFER,d.color);glVertexAttribPointer(3,4,GL_FLOAT,false,0,0)}
                    else {glDisableVertexAttribArray(3);glVertexAttrib4f(3,1f,1f,1f,1f)}
                    glBindBuffer(GL_ARRAY_BUFFER,d.uv)
                    for(k in 4..6){glEnableVertexAttribArray(k);glVertexAttribPointer(k,2,GL_FLOAT,false,0,0)}
                    glDrawElements(GL_TRIANGLES,part.indices.size,GL_UNSIGNED_INT,d.offsets[j])
                    pass.optJSONObject("outline")?.let {outline->
                        shader.bind(pack,outline,seconds,charVP,uniforms,diffuse,face,eyes,mouth)
                        glDrawElements(GL_TRIANGLES,part.indices.size,GL_UNSIGNED_INT,d.offsets[j])
                    }
                    for(k in 3..6)glDisableVertexAttribArray(k)
                    glUseProgram(program);glActiveTexture(GL_TEXTURE0);glDisable(GL_CULL_FACE);glDepthMask(true);glDepthFunc(GL_LEQUAL)
                    glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA)
                    continue
                }
                glUniform1i(glGetUniformLocation(program,"facial"),when{
                    part.eyeTextureAlpha->2
                    face!=null || part.material.contains("eyebrow")->1
                    else->0
                })
                if(sun)glUniform1i(daylight,if(normals && !part.material.contains("halo",true))1 else 0)
                bindEyeSource(program,face)
                face?.donor?.eyes?.let {
                    glActiveTexture(GL_TEXTURE2)
                    glBindTexture(GL_TEXTURE_2D,texture(it))
                    glUniform1i(glGetUniformLocation(program,"exDonorEyes"),2)
                    glActiveTexture(GL_TEXTURE0)
                }
                if(!wire && face?.mouth!=null && face.transform!=null){
                    glActiveTexture(GL_TEXTURE1)
                    glBindTexture(GL_TEXTURE_2D,mouthTexture(face.mouth,false))
                    glActiveTexture(GL_TEXTURE0)
                    glUniform1i(glGetUniformLocation(program,"gltfFace"),if(part.topDown)1 else 0)
                    glUniform1i(glGetUniformLocation(program,"mouthAtlas"),1)
                    glUniform4fv(glGetUniformLocation(program,"mouthST"),1,face.transform,0)
                }else glUniform4f(glGetUniformLocation(program,"mouthST"),0f,0f,0f,0f)
                glUniform1i(glGetUniformLocation(program,"opaque"),if(part.opaque)1 else 0)
                glUniform1i(glGetUniformLocation(program,"vertexMask"),if(part.vertexMask)1 else 0)
                glUniform1i(glGetUniformLocation(program,"textured"),if (wire || part.texture == null) 0 else 1)
                glBindTexture(GL_TEXTURE_2D,part.texture?.let { textures.getValue(it) } ?: 0)
                glUniform4fv(glGetUniformLocation(program,"tint"),1,when {shadow->floatArrayOf(0f,0f,0f,0.16f);wire->floatArrayOf(0.25f,0.57f,0.73f,1f);else->member.localDirectorColor(m,part,seconds)},0)
                glUniform1f(glGetUniformLocation(program,"cutoff"),part.cutoff)
                if(wire)glDrawElements(GL_LINES,part.indices.size*2,GL_UNSIGNED_INT,d.offsets[j]*2)
                else {
                    if(part.transparent && !shadow)glDepthMask(false)
                    glDrawElements(GL_TRIANGLES,part.indices.size,GL_UNSIGNED_INT,d.offsets[j])
                    if(part.transparent && !shadow)glDepthMask(true)
                }
            }
            if(normals)glDisableVertexAttribArray(3)
            if(d.eyeX!=0)glDisableVertexAttribArray(8)
            if(d.joints!=0){glDisableVertexAttribArray(9);glDisableVertexAttribArray(10)}
        }
        if(sun)glUniform1i(daylight,0)
        glUniform1i(skinMode,0)
    }
}

private fun <T:Any> stageConfig(surface:Int,recording:Boolean=false,multisample:Boolean=true,choose:(IntArray)->T?):T {
    fun attributes(samples:Int)=intArrayOf(
        EGL14.EGL_SURFACE_TYPE,surface,EGL14.EGL_RENDERABLE_TYPE,0x40,
        EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_DEPTH_SIZE,24,
        if(recording)android.opengl.EGLExt.EGL_RECORDABLE_ANDROID else EGL14.EGL_ALPHA_SIZE,if(recording)1 else 8,
        EGL14.EGL_SAMPLES,samples,EGL14.EGL_NONE)
    if(multisample)choose(attributes(4))?.let {return it}
    return requireNotNull(choose(attributes(0))){"无法创建 ES 3 画布"}
}

internal fun stagePreviewConfig()=GLSurfaceView.EGLConfigChooser {egl,display->
    val config=arrayOfNulls<EGLConfig>(1)
    val count=IntArray(1)
    stageConfig(EGL14.EGL_WINDOW_BIT){attrs->
        if(egl.eglChooseConfig(display,attrs,config,1,count) && count[0]>0)config[0] else null
    }
}

internal fun stageExportConfig(display:android.opengl.EGLDisplay,recording:Boolean,multisample:Boolean=true):android.opengl.EGLConfig {
    val config=arrayOfNulls<android.opengl.EGLConfig>(1)
    val count=IntArray(1)
    return stageConfig(if(recording)EGL14.EGL_WINDOW_BIT else EGL14.EGL_PBUFFER_BIT,recording,multisample){attrs->
        if(EGL14.eglChooseConfig(display,attrs,0,config,0,1,count,0) && count[0]>0)config[0] else null
    }
}

class OffscreenStage(private val width: Int, private val height: Int) : AutoCloseable {
    private val renderer = ActorRenderer()
    private val pixels = ByteBuffer.allocateDirect(width*height*4).order(ByteOrder.nativeOrder())
    private val egl=ExportEgl(recording=false){display,config->
        EGL14.eglCreatePbufferSurface(display,config,intArrayOf(
            EGL14.EGL_WIDTH,width,EGL14.EGL_HEIGHT,height,EGL14.EGL_NONE),0)
    }
    init {
        try {
            renderer.onSurfaceCreated(null,null)
            renderer.onSurfaceChanged(null,width,height)
        } catch(failure:Throwable) {
            egl.close()
            throw failure
        }
    }
    private fun readRgba(frame:StageFrame):IntBuffer {
        renderer.draw(frame)
        pixels.rewind()
        glReadPixels(0,0,width,height,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
        check(glGetError()==GL_NO_ERROR) { "无法读取导出帧" }
        return pixels.asIntBuffer()
    }

    fun capture(frame:StageFrame):IntArray {
        val rgba=readRgba(frame)
        return IntArray(width*height).also{copyOffscreenArgb(rgba,width,height,it)}
    }

    /** Synchronous capture; the caller owns the target and can reuse it after encoding the frame. */
    internal fun captureInto(frame:StageFrame,target:IntArray) =
        copyOffscreenArgb(readRgba(frame),width,height,target)

    override fun close()=egl.close()
}

/** Converts the existing bottom-up packed RGBA readback to top-down straight ARGB. */
internal fun copyOffscreenArgb(data:IntBuffer,width:Int,height:Int,target:IntArray) {
    require(target.size.toLong()==width.toLong()*height && data.limit()>=target.size)
    for(i in target.indices){
        val p=data[(height-1-i/width)*width+i%width]
        val alpha=p ushr 24
        fun straight(value:Int)=if(alpha in 1..254)minOf(255,(value*255+alpha/2)/alpha) else value
        target[i]=(alpha shl 24) or (straight(p and 255) shl 16) or (straight(p ushr 8 and 255) shl 8) or straight(p ushr 16 and 255)
    }
}
