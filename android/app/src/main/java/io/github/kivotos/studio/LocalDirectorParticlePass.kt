package io.github.kivotos.studio

import android.opengl.GLES30.*
import kotlin.math.*

private val unitModel=floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
private class BillboardBasis(val vp:FloatArray,val center:FloatArray,val axes:FloatArray)
private class ParticleCommand(val emitter:LocalParticleEmitter,val basis:BillboardBasis,val image:LocalParticleImage)

private fun LocalParticleEmitter.basis(space:LocalParticleSpace,image:LocalParticleImage):BillboardBasis? {
    val vp=space.vp
    val world=matrixProduct(space.mount,transform)
    if(vp.any {!it.isFinite()} || world.any {!it.isFinite()})return null
    fun length(v:FloatArray)=sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2])
    val axes=FloatArray(9)
    for(i in 2 downTo 0){
        val column=FloatArray(3){world[i*4+it]}
        val size=when(scaleMode){0->length(column);1->localScale[i];else->1f}
        if(!size.isFinite() || size<=1e-8f)return null
        val axis=when{
            alignLocal->column
            i==2->FloatArray(3){vp[it*4+3]}.also {v->
                if(length(v)<1e-8f)for(j in 0..2)v[j]= -vp[j*4+2]
            }
            else->FloatArray(3){vp[it*4+i]}.also {v->
                // Cropped projection matrices may add a multiple of W to a
                // viewport axis. Strip that component before normalizing.
                val forward=FloatArray(3){axes[it+6]}
                val inv=1f/length(forward)
                val dot=(0..2).sumOf {(v[it]*forward[it]).toDouble()}.toFloat()*inv*inv
                for(j in 0..2)v[j]-=forward[j]*dot
            }
        }
        val n=length(axis)
        if(!n.isFinite() || n<=1e-8f)return null
        for(j in 0..2)axes[3*i+j]=axis[j]*size/n
    }
    val center=world.copyOfRange(12,15)
    val flight=image.flight
    if(flight!=null){
        val velocity=flight.advance(world,center,image.elapsed)
        if(flight.stretch!=0f){
            fun component(i:Int)=axes[i]*velocity[0]+axes[i+1]*velocity[1]+axes[i+2]*velocity[2]
            val angle=atan2(-component(0),component(3))
            val c=cos(angle);val s=sin(angle)
            for(i in 0..2){
                val right=axes[i];val up=axes[i+3]
                axes[i]=right*c+up*s
                axes[i+3]=(-right*s+up*c)*flight.stretch
                center[i]-=axes[i+3]*image.sizeY*.5f
            }
        }
    }
    return BillboardBasis(vp,center,axes)
}

private fun StageMember.effectBone(index:Int,pose:StagePose):FloatArray? {
    val rig=playback
    val node=if(index==0 && rig.actor.nodes.firstOrNull()?.parent==-1)0
        else rig.pairs.indices.singleOrNull {rig.pairs[it]==index} ?: return null
    var i=node
    val local=pose.local(this)
    while(i>=0){
        val n=rig.actor.nodes[i]
        if(n.name in rig.edits.hidden || !(local[i].visible ?: n.activeSelf))return null
        i=n.parent
    }
    return pose.world(this)[node]
}

private fun collectParticles(
    actors:List<StageMember>,seconds:Float,director:StageMember?,cinematic:FloatArray?,view:FloatArray,pose:StagePose
):List<ParticleCommand> {
    val commands=mutableListOf<ParticleCommand>()
    var remaining=384
    for(host in actors){
        if(host.only!=null || !host.playback.edits.exEffects || !host.visibleInPerformance(seconds))continue
        val t=if(host.sync)seconds else 0f
        val cafe=if(cinematic==null)host.cafeParticlesAt(t) else null
        val shot=host.playback.animation.localDirector
        if(cafe==null && (shot==null || t<0f || t>=shot.duration || !t.isFinite() || shot.localControls.emitters.isEmpty()))continue
        val emitters=cafe?.emitters ?: requireNotNull(shot).localControls.emitters
        val active=cafe?.activeAt(t,host.playback.edits.hidden)
        val main=host===director && cinematic!=null && host.sync && host.playback.edits.exCamera
        val camera=if(main)requireNotNull(shot).cameraEntryAt(t) ?: continue else null
        val spaces=mutableMapOf<Pair<LocalParticleAnchor,Float>,LocalParticleSpace?>()
        fun space(anchor:LocalParticleAnchor,birth:Float):LocalParticleSpace? {
            val key=anchor to birth
            if(key in spaces)return spaces[key]
            val result=when(anchor){
                is LocalParticleAnchor.Camera->camera?.value?.cameraMount(anchor.objectKey,camera.key.local(t),16f/9,t,requireNotNull(shot).lampPlans[camera.value])
                else->{
                    val placement=if(main)unitModel else pose.model(host)
                    val vp=if(main)requireNotNull(cinematic) else view
                    if(active!=null){
                        val node=(anchor as? LocalParticleAnchor.Actor)?.node ?: return null
                        if(active.getOrNull(node)!=true)return null
                        // World-space bursts detach from the moving prop at the instant of emission.
                        val source=if(birth==t)pose else StagePose(birth)
                        LocalParticleSpace(vp,matrixProduct(placement,source.world(host)[node]))
                    }else if(anchor is LocalParticleAnchor.Actor){
                        if(requireNotNull(shot).performers.isNotEmpty() && shot.performers.count {it.onStage(t)}!=1)return null
                        host.effectBone(anchor.node,pose)?.let {LocalParticleSpace(vp,matrixProduct(placement,it))}
                    }else LocalParticleSpace(vp,placement)
                }
            }
            spaces[key]=result
            return result
        }
        for(emitter in emitters){
            if(remaining<=0)break
            if(!emitter.control.activeAt(t) || camera!=null && !camera.value.acceptsParticle(emitter.layer))continue
            optionalLampInfo {
                emitter.images(t){image->
                    if(image.count<=remaining){
                        val mount=space(emitter.anchor,if(image.flight==null)t else image.birth) ?: return@images
                        val basis=emitter.basis(mount,image) ?: return@images
                        commands+=ParticleCommand(emitter,basis,image)
                        remaining-=image.count
                    }
                }
            }
        }
    }
    return commands.sortedBy {it.emitter.order}
}

internal class LocalDirectorParticlePass:AutoCloseable {
    private var program=0
    private var compiled=false
    private val vao=IntArray(1)
    private val samplers=mutableMapOf<Int,Int>()
    private val unavailable=java.util.WeakHashMap<RigTexture,Boolean>()
    override fun close() {
        if(program!=0)glDeleteProgram(program)
        if(vao[0]!=0)glDeleteVertexArrays(1,vao,0)
        if(samplers.isNotEmpty())glDeleteSamplers(samplers.size,samplers.values.toIntArray(),0)
        samplers.clear();unavailable.clear();vao[0]=0;program=0;compiled=false
    }

    private fun sampler(mat:LocalParticleMaterial):Int {
        fun wrap(mode:Int)=when(mode){1->GL_CLAMP_TO_EDGE;2->GL_MIRRORED_REPEAT;else->GL_REPEAT}
        val key=mat.wrapU*16+mat.wrapV*4+mat.filter
        return samplers.getOrPut(key){
            val name=IntArray(1)
            glGenSamplers(1,name,0)
            if(name[0]!=0){
                val filter=if(mat.filter==0)GL_NEAREST else GL_LINEAR
                glSamplerParameteri(name[0],GL_TEXTURE_MIN_FILTER,filter)
                glSamplerParameteri(name[0],GL_TEXTURE_MAG_FILTER,filter)
                glSamplerParameteri(name[0],GL_TEXTURE_WRAP_S,wrap(mat.wrapU))
                glSamplerParameteri(name[0],GL_TEXTURE_WRAP_T,wrap(mat.wrapV))
            }
            name[0]
        }
    }

    fun draw(actors:List<StageMember>,seconds:Float,director:StageMember?,cinematic:FloatArray?,view:FloatArray,
             pose:StagePose,stageProgram:Int,opaqueStage:Boolean,texture:(RigTexture,Boolean)->Int) {
        val commands=collectParticles(actors,seconds,director,cinematic,view,pose)
        if(commands.isEmpty())return
        if(!compiled){
            compiled=true
            program=localDirectorProgram(particleVertex,particleFragment)
            if(program!=0)glGenVertexArrays(1,vao,0)
        }
        if(program==0 || vao[0]==0)return
        glUseProgram(program);glBindVertexArray(vao[0])
        glDepthMask(false);glDisable(GL_CULL_FACE);glEnable(GL_BLEND);glBlendEquation(GL_FUNC_ADD)
        glActiveTexture(GL_TEXTURE0)
        fun loc(name:String)=glGetUniformLocation(program,name)
        fun factor(id:Int)=when(id){0->GL_ZERO;1->GL_ONE;5->GL_SRC_ALPHA;10->GL_ONE_MINUS_SRC_ALPHA;else->error("粒子混合方式未支持")}
        try {
            glUniform1i(loc("diffuse"),0)
            for(cmd in commands){
                val e=cmd.emitter
                val m=e.material
                if(m.image in unavailable)continue
                val sampler=sampler(m)
                if(sampler==0)continue
                val tex=optionalLampInfo {texture(m.image,m.srgb)}
                if(tex==null || tex==0){unavailable[m.image]=true;continue}
                glBindTexture(GL_TEXTURE_2D,tex);glBindSampler(0,sampler)
                if(m.depthTest==0)glDisable(GL_DEPTH_TEST) else {
                    glEnable(GL_DEPTH_TEST)
                    glDepthFunc(when(m.depthTest){2->GL_LESS;8->GL_ALWAYS;else->GL_LEQUAL})
                }
                // RGB follows the authored pass. A display target retains its
                // opaque alpha. A transparency export stores coverage suitable
                // for OffscreenStage's one and only unpremultiply operation.
                val stageAlpha=if(opaqueStage)GL_ZERO else GL_ONE
                val stageBack=if(opaqueStage)GL_ONE else GL_ONE_MINUS_SRC_ALPHA
                val natural=!opaqueStage && m.sourceAlpha==1 && m.destinationAlpha==10
                glBlendFuncSeparate(factor(m.source),factor(m.destination),
                    if(natural)factor(m.sourceAlpha) else stageAlpha,if(natural)factor(m.destinationAlpha) else stageBack)
                val b=cmd.basis
                val image=cmd.image
                glUniformMatrix4fv(loc("vp"),1,false,b.vp,0)
                glUniformMatrix3fv(loc("axes"),1,false,b.axes,0)
                glUniform3fv(loc("center"),1,b.center,0);glUniform3fv(loc("pivot"),1,e.pivot,0)
                glUniform4f(loc("sizeSpin"),image.sizeX,image.sizeY,cos(image.rotation),sin(image.rotation))
                glUniform4fv(loc("tile"),1,image.tile,0);glUniform4fv(loc("uvTransform"),1,m.uv,0)
                glUniform4fv(loc("particleColor"),1,image.rgba,0);glUniform4fv(loc("materialColor"),1,m.color,0)
                glUniform4f(loc("settings"),m.cutoff,if(m.premultiply)1f else 0f,m.gain,if(m.redMask)1f else 0f)
                glDrawArraysInstanced(GL_TRIANGLE_STRIP,0,4,image.count)
            }
        }finally{
            glBindSampler(0,0);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,0)
            glBindVertexArray(0);glUseProgram(stageProgram)
            glEnable(GL_DEPTH_TEST);glDepthFunc(GL_LEQUAL);glDepthMask(true)
            glEnable(GL_BLEND);glBlendEquation(GL_FUNC_ADD)
            glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA)
        }
    }

    private companion object {
        const val particleVertex="""#version 300 es
precision highp float;
uniform mat4 vp;
uniform mat3 axes;
uniform vec3 center,pivot;
uniform vec4 sizeSpin,tile,uvTransform;
out vec2 uv;
void main(){
    vec2 corner=vec2(float(gl_VertexID&1),float((gl_VertexID>>1)&1));
    vec2 p=(corner-0.5+pivot.xy)*sizeSpin.xy;
    vec2 d=vec2(p.x*sizeSpin.z-p.y*sizeSpin.w,p.x*sizeSpin.w+p.y*sizeSpin.z);
    gl_Position=vp*vec4(center+axes*vec3(d,pivot.z),1.0);
    uv=(corner*tile.xy+tile.zw)*uvTransform.xy+uvTransform.zw;
}"""
        const val particleFragment="""#version 300 es
precision highp float;
in vec2 uv;
uniform sampler2D diffuse;
uniform vec4 particleColor,materialColor;
uniform vec4 settings;
out vec4 outputColor;
vec3 linearize(vec3 v){
    return mix(v/12.92,pow((v+0.055)/1.055,vec3(2.4)),step(vec3(0.04045),v));
}
vec3 encode(vec3 v){
    return mix(12.92*v,1.055*pow(max(v,vec3(0.0)),vec3(1.0/2.4))-0.055,step(vec3(0.0031308),v));
}
void main(){
    vec4 base=texture(diffuse,uv);
    if(settings.w>0.5)base=vec4(1.0,1.0,1.0,base.r);
    float a=clamp(base.a*particleColor.a*materialColor.a*settings.z,0.0,1.0);
    if(a<=0.0 || a<settings.x)discard;
    vec3 rgb=encode(base.rgb*linearize(particleColor.rgb)*linearize(materialColor.rgb)*settings.z);
    outputColor=vec4(settings.y>0.5?rgb*a:rgb,a);
}"""
    }
}
