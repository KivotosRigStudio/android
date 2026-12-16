package io.github.kivotos.studio

import android.opengl.GLES30
import android.opengl.GLES31.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

data class SpringSettings(val enabled:Boolean=true,val gpu:Boolean=true,val stiffness:Float=.55f,val damping:Float=.55f,
                          val gravity:Float=1.8f,val wind:Float=0f,val direction:Float=0f)

private data class Strand(val node:Int,val tip:Int,val collider:Int,val radius:Float,val skirt:Boolean)
internal class SpringMotion(private val p:RigPlayback,private val gpu:ClothCompute?,private val interactive:Boolean=false) {
    private val nodes=p.actor.nodes
    private val rest=RigWorld(nodes,nodes.map {LocalPose(it.position,it.rotation,it.scale)})
    private val keys=nodes.map {canonical(it.name)}
    private val strands=buildList {
        val head=keys.indexOf("bip001_head");val hips=keys.indexOf("bip001_pelvis")
        val authored=if(p.actor===p.driver)p.animation.animatedNodes else emptySet()
        for(i in nodes.indices){
            val key=keys[i]
            val cloth=listOf("skirt","dress","coat","sleeve","apron").any {it in key}
            if(!cloth && listOf("hair","ponytail","earring","ribbon","tail_","wing").none {it in key})continue
            if(i in authored)continue
            val edit=p.jointEdit(i)
            if(edit!=null && (edit.muted || edit.source!=null || edit.angles.any {it!=0f}))continue
            val child=nodes.indices.firstOrNull {nodes[it].parent==i && (rest.positions[it]-rest.positions[i]).length()>1e-5f} ?: continue
            val collider=if(cloth)hips else head
            val radius=if(collider<0)0f else min(if(cloth).15f else .17f,(rest.positions[child]-rest.positions[collider]).length()*.92f)
            add(Strand(i,child,collider,radius,cloth))
        }
    }
    private val bangs=Regex("""hair.*_f(?:_|\d|$)|bang|front""").let {pattern->
        strands.indices.filter {i->val s=strands[i];!s.skirt && s.collider>=0 && pattern.containsMatchIn(keys[s.node])}
    }
    private val neighbours=IntArray(strands.size){i->
        val s=strands[i]
        if(!s.skirt)-1 else strands.indices.filter {j->j!=i && strands[j].skirt && nodes[s.node].parent==nodes[strands[j].node].parent}
            .minByOrNull {j->(rest.positions[s.tip]-rest.positions[strands[j].tip]).length()} ?: -1
    }
    // Rotating a strand only changes its descendants. Bones are parent-first.
    private val subtreeEnd=IntArray(nodes.size){it+1}.apply {
        for(i in nodes.indices.reversed()){
            val parent=nodes[i].parent
            if(parent>=0)this[parent]=maxOf(this[parent],this[i])
        }
    }
    private val input=FloatArray(strands.size*24)
    private var previous=Array(strands.size){Point3(0f,0f,0f)}
    private var current=previous.copyOf()
    private var tick= -1
    private var authoredTick= -1
    private var first:RigWorld?=null
    private var second:RigWorld?=null
    private fun poseAt(frame:Int)=RigWorld(nodes,p.pose((frame/30f).coerceAtMost(p.animation.duration)))
    fun pose(time:Float,local:List<LocalPose> = p.pose(time)):List<LocalPose>{
        if(strands.isEmpty() || !p.edits.spring.enabled || p.animation is ShotCamera)return local
        val end=(time.coerceIn(0f,p.animation.duration)*120f+0.0001f).toInt()
        // Only interactive previews can reseed from an authored 30 Hz frame.
        // Exports always replay every 120 Hz step, including after a reverse seek.
        val rewind=tick<0 || end<tick
        val jump=interactive && end-(if(rewind)0 else tick)>24
        if(rewind || jump){
            authoredTick=if(jump)(end-12)/4 else 0
            first=poseAt(authoredTick);second=poseAt(authoredTick+1)
            for((i,s) in strands.withIndex()){current[i]=first!!.positions[s.tip];previous[i]=current[i]}
            tick=authoredTick*4
        }
        val settings=p.edits.spring
        val angle=settings.direction*(PI/180)
        while(tick<end){
            tick++
            val frame=tick/4
            if(frame!=authoredTick){first=second;second=poseAt(frame+1);authoredTick=frame}
            val mix=(tick%4)*.25f
            fun point(i:Int)=first!!.positions[i]*(1f-mix)+second!!.positions[i]*mix
            fun put(at:Int,v:Point3,w:Float){input[at]=v.x;input[at+1]=v.y;input[at+2]=v.z;input[at+3]=w}
            for((i,s) in strands.withIndex()){
                val base=i*24;val a=point(s.node);val goal=point(s.tip)
                put(base,a,(goal-a).length());put(base+4,goal,0f)
                put(base+8,current[i],0f);put(base+12,previous[i],0f)
                put(base+16,if(s.collider>=0)point(s.collider) else a,if(p.edits.antiClip)s.radius else 0f)
                val j=neighbours[i]
                put(base+20,if(j>=0)current[j]+goal-point(strands[j].tip) else goal,if(j>=0).08f else 0f)
            }
            val wind=settings.wind*(.7+.3*sin(tick/120.0*3.0)).toFloat()
            val force=Point3(wind*sin(angle).toFloat(),-settings.gravity*.2f,wind*cos(angle).toFloat())*(1f/14400f)
            val k=.012f+.16f*settings.stiffness
            val damping=1f-settings.damping
            val old=previous;previous=current;current=old
            // A seek should not block on a dozen GPU readbacks. Same solver on CPU.
            val result=if(settings.gpu && !jump)gpu?.step(input,k,damping,force) else null
            for(i in strands.indices){
                val base=i*24
                fun read(at:Int)=Point3(input[base+at],input[base+at+1],input[base+at+2])
                if(result!=null){current[i]=Point3(result[4*i],result[4*i+1],result[4*i+2]);continue}
                val root=read(0);val goal=read(4);val pos=read(8)
                var next=pos+(pos-read(12))*damping+(goal-pos)*k+force+(read(20)-pos)*input[base+23]
                val center=read(16);val delta=next-center;val dist=delta.length()
                if(dist>1e-6f && dist<input[base+19])next=center+delta*(input[base+19]/dist)
                val dir=next-root
                current[i]=if(dir.length()>1e-6f)root+dir.unit()*input[base+3] else goal
            }
            // Use the same inward/outward limits as the Web solver for both CPU and GPU tips.
            for(i in bangs){
                val s=strands[i]
                val root=point(s.node)
                val axis=(point(s.tip)-root).unit()
                val dir=(current[i]-root).unit()
                val radial=(root-point(s.collider)).copy(y=0f)
                val limit=(if((dir-axis).dot(radial)<0f)7f else 19f)*(PI.toFloat()/180f)
                val dot=axis.dot(dir)
                if(dot<cos(limit)){
                    val tangent=(dir-axis*dot).unit()
                    current[i]=root+(axis*cos(limit)+tangent*sin(limit))*input[i*24+3]
                }
            }
        }
        if(end==0)return local
        val world=RigWorld(nodes,local)
        for((i,s) in strands.withIndex())world.aim(s.node,s.tip,current[i],subtreeEnd[s.node])
        return local
    }
}

internal class ClothCompute private constructor(private val program:Int){
    private val buffers=IntArray(2).also { glGenBuffers(2,it,0) }
    private var capacity=0
    private var data=ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asFloatBuffer()
    fun step(input:FloatArray,k:Float,damping:Float,force:Point3):FloatArray {
        val n=input.size/24
        if(n>capacity){
            capacity=n
            data=ByteBuffer.allocateDirect(input.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,buffers[0]);glBufferData(GL_SHADER_STORAGE_BUFFER,input.size*4,null,GL_STREAM_DRAW)
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,buffers[1]);glBufferData(GL_SHADER_STORAGE_BUFFER,n*16,null,GL_STREAM_READ)
        }
        data.clear();data.put(input);data.flip()
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,buffers[0]);glBufferSubData(GL_SHADER_STORAGE_BUFFER,0,input.size*4,data)
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,buffers[0]);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,buffers[1])
        glUseProgram(program)
        glUniform1i(glGetUniformLocation(program,"count"),n);glUniform2f(glGetUniformLocation(program,"response"),k,damping)
        glUniform3f(glGetUniformLocation(program,"force"),force.x,force.y,force.z)
        glDispatchCompute((n+31)/32,1,1);glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT)
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,buffers[1])
        val mapped=glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,n*16,GL_MAP_READ_BIT) as ByteBuffer
        return try {FloatArray(n*4).also {mapped.order(ByteOrder.nativeOrder()).asFloatBuffer().get(it)}} finally {glUnmapBuffer(GL_SHADER_STORAGE_BUFFER)}
    }
    companion object {
        fun create():ClothCompute? {
            val ver=IntArray(1);glGetIntegerv(GLES30.GL_MAJOR_VERSION,ver,0)
            if(ver[0]<3)return null
            glGetIntegerv(GLES30.GL_MINOR_VERSION,ver,0)
            if(ver[0]<1)return null
            val id=glCreateShader(GL_COMPUTE_SHADER)
            glShaderSource(id,"""#version 310 es
layout(local_size_x=32) in;
layout(std430,binding=0) readonly buffer Inputs { vec4 v[]; };
layout(std430,binding=1) writeonly buffer Tips { vec4 tip[]; };
uniform int count; uniform vec2 response; uniform vec3 force;
void main() {
 int i=int(gl_GlobalInvocationID.x); if(i>=count)return;
 int a=i*6; vec3 root=v[a].xyz, goal=v[a+1].xyz, p=v[a+2].xyz;
 vec3 next=p+(p-v[a+3].xyz)*response.y+(goal-p)*response.x+force+(v[a+5].xyz-p)*v[a+5].w;
 vec3 delta=next-v[a+4].xyz;float dist=length(delta);
 if(dist>0.000001 && dist<v[a+4].w)next=v[a+4].xyz+delta*(v[a+4].w/dist);
 vec3 dir=next-root;tip[i]=vec4(length(dir)>0.000001?root+normalize(dir)*v[a].w:goal,1.);
}""")
            glCompileShader(id);val ok=IntArray(1);glGetShaderiv(id,GL_COMPILE_STATUS,ok,0)
            check(ok[0]!=0){glGetShaderInfoLog(id)}
            val program=glCreateProgram();glAttachShader(program,id);glLinkProgram(program);glDeleteShader(id)
            glGetProgramiv(program,GL_LINK_STATUS,ok,0);check(ok[0]!=0){glGetProgramInfoLog(program)}
            return ClothCompute(program)
        }
    }
}
