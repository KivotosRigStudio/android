package io.github.kivotos.studio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class ImportedRig(val rig:NativeActor,val name:String=rig.key,
    val clip:String=rig.clips.keys.firstOrNull().orEmpty(),val place:Placement=Placement(),
    val slot:Int=-1,val lock:Boolean=false) {
    private val motion=rig.clips[clip]?.open?.invoke(rig)
    private val stride=rig.nodes.sumOf {10+(it.morphWeights?.size?:0)}
    fun json()=JSONObject().put("name",name).put("duration",motion?.duration?:0f)
        .put("x",place.x).put("y",place.y).put("z",place.z).put("yaw",place.yaw)
        .put("slot",slot).put("locked",lock)
    fun pose(t:Float):FloatArray {
        val poses=motion?.sample(rig.nodes,t)
        val result=FloatArray(stride)
        var at=0
        fun add(v:FloatArray){ v.copyInto(result,at);at+=v.size }
        for((i,n) in rig.nodes.withIndex()){
            val pose=poses?.get(i)
            add(pose?.position?:n.position)
            add(pose?.rotation?:n.rotation)
            add(pose?.scale?:n.scale)
            n.morphWeights?.let {add(pose?.morphWeights?:it)}
        }
        return result
    }

    fun geometry():ByteArray {
        val bytes=ByteArrayOutputStream()
        val buffer=ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN)
        val floats=buffer.asFloatBuffer()
        val ints=buffer.asIntBuffer()
        fun number(n:Int){buffer.putInt(0,n);bytes.write(buffer.array(),0,4)}
        fun data(b:ByteArray){number(b.size);bytes.write(b)}
        fun values(a:FloatArray){
            number(a.size)
            for(pos in a.indices step floats.capacity()){
                val count=minOf(a.size-pos,floats.capacity())
                floats.clear()
                floats.put(a,pos,count)
                bytes.write(buffer.array(),0,count*4)
            }
        }
        fun indices(a:IntArray){
            number(a.size)
            for(pos in a.indices step ints.capacity()){
                val count=minOf(a.size-pos,ints.capacity())
                ints.clear()
                ints.put(a,pos,count)
                bytes.write(buffer.array(),0,count*4)
            }
        }
        number(rig.nodes.size)
        for(n in rig.nodes){
            data(n.name.toByteArray())
            number(n.parent);number(if(n.activeSelf)1 else 0);number(if(n.rendererEnabled)1 else 0)
            number(n.morphWeights?.size?:0)
            values(n.position);values(n.rotation);values(n.scale)
        }
        val textures=rig.meshes.mapNotNull {it.parts.single().texture}.distinct()
        number(textures.size)
        for(tex in textures)data(tex.pixels)
        number(rig.meshes.size)
        for(m in rig.meshes){
            val p=m.parts.single()
            number(m.node);number(m.skinRoot)
            values(m.positions);values(m.normals);values(m.uv);values(m.colors)
            indices(p.indices);indices(m.bones)
            if(m.bones.isNotEmpty()){
                values(m.weights);indices(m.indices)
                for(matrix in m.inverseBind)values(matrix)
            }
            number(m.morphs.size)
            for(morph in m.morphs){
                values(morph.position?:FloatArray(0))
                values(morph.normal?:FloatArray(0))
            }
            number(p.texture?.let {textures.indexOf(it)}?:-1)
            values(p.color);number(if(p.opaque)1 else 0);number(p.cutoff.toRawBits())
        }
        return bytes.toByteArray()
    }
}

private fun PhoneStudio.readImports(uris:List<Uri>,asMotion:Boolean):List<ImportedRig> {
    fun name(uri:Uri)=displayName(activity,uri)
    fun open(uri:Uri)=requireNotNull(activity.contentResolver.openInputStream(uri))
    val first=name(uris.first())
    if(!asMotion && (uris.size>1 && uris.none { name(it).endsWith(".joint.br",true) } || first.endsWith(".zip",true))){
        val pack=readFurniture(readCafeDocuments(uris,::name,::open))
        val prop=ImportedRig(pack.prop.rig,pack.prop.label,pack.prop.clip,if(pack.student==null)pack.place else Placement())
        val student=pack.student?:return listOf(prop)
        return listOf(prop,ImportedRig(student,student.key,pack.clip,pack.place,0,pack.locked))
    }
    val selection=if(uris.size==1)uris else jointDocuments(uris,::name).values.toList()
    var slot=0
    return selection.mapIndexed { i,uri->
        val file=name(uri)
        val reader=openGlbDocument(activity.cacheDir,joint=file.endsWith(".joint.br",true)){open(uri)}
        val source=asMotion || !reader.hasMeshes
        val actor=reader.read(file.substringBeforeLast('.'),source)
        val x=if(selection.size>1)((selection.size-1)*.5f-i)*.9f else 0f
        ImportedRig(actor,slot=if(source)slot++ else -1,place=Placement(x=x))
    }
}

private fun PhoneStudio.importFiles(uris:List<Uri>,asMotion:Boolean) {
    if(loading || uris.isEmpty())return
    val previous=if(editable)cast else listOf(role)
    loading=true
    status="正在读取本地模型"
    activity.lifecycleScope.launch {
        try {
            val models=runInterruptible(Dispatchers.IO){readImports(uris,asMotion)}
            val people=models.count {it.slot>=0}
            require(people<=previous.size && previous.take(people).none {it.body==0}){
                "动作文件需要先选择对应数量的演员 A"
            }
            val seats=previous.take(people).map {it.copy(source=it.body,clip=0,next=0,x=0f,z=0f,yaw=0f)}
            val preset=JSONObject().put("kind","local").put("name",models.first().name)
                .put("roles",JSONArray(seats.map {it.json().put("actor",it.body)}))
            loading=false
            openGroup(preset,models=models)
        } catch(e:CancellationException){throw e}
          catch(e:Exception){loading=false;status=e.message?:e.javaClass.simpleName}
    }
}

@Composable internal fun ImportModels(s:PhoneStudio,compact:Boolean=false) {
    var motion by remember {mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(LocalDocumentsPicker()){s.importFiles(it,motion)}
    fun choose(driver:Boolean){if(!s.loading){motion=driver;picker.launch(arrayOf("*/*"))}}
    if(compact)Chip("导入",{choose(false)},modifier=Modifier.height(42.dp))
    else Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Chip("导入 GLB / ZIP",{choose(false)})
            Chip("导入动作",{choose(true)},enabled=!s.loading && s.role.body!=0)
        }
        Label("本地模型、家具包、.joint.br",style=studioType.bodySmall)
        s.imports.forEachIndexed {i,m->
            if(m.rig.clips.isNotEmpty()){
                Label(m.name,style=studioType.titleSmall)
                ChoiceLine(m.rig.clips.keys.toList(),m.clip){name->
                    if(!s.loading){
                        s.imports=s.imports.toMutableList().also {it[i]=m.copy(clip=name)}
                        s.open(0f,true)
                    }
                }
            }
        }
    }
}
