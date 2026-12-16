package io.github.kivotos.studio

import android.opengl.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

private val bodyGroup=Regex("""body|(?:^|_)(face|hair|eyebrow|eyemouth|eyemounth|mouth|eye)\d*(?:_|$)|^faceCH|^(EN|CH)\d+(_(original|variation|\d+))?(_(mesh|outer|hand|wing|ring_mesh|eye\d+_mesh))?$""",RegexOption.IGNORE_CASE)
private val faceMaterial=Regex("""_(body|face|hair|eyebrow|eyemouth|eyemounth|mouth)(_|$)""",RegexOption.IGNORE_CASE)
private val accessory=Regex("bag|prop|instrument|tank|bike|icecream",RegexOption.IGNORE_CASE)
private val weaponBone=Regex("""bip001[ _]weapon(?:[ _][rl])?""",RegexOption.IGNORE_CASE)
private val arm=Regex("bip001_[lr]_(upperarm|forearm|hand)")
private val leg=Regex("bip001_[lr]_(thigh|calf|foot)")

// A shared skeleton alone does not identify a combined character mesh.
private fun spansHumanoid(model:NativeActor,mesh:RigMesh):Boolean {
    if(mesh.bones.isEmpty())return false
    val regions=IntArray(mesh.bones.size){i->
        val key=model.nodes[mesh.bones[i]].name.lowercase().replace(' ','_')
        when {key=="bip001_head"->1;arm.matches(key)->2;leg.matches(key)->4;else->0}
    }
    var used=0
    for(part in mesh.parts)for(v in part.indices)for(at in v*4 until v*4+4){
        if(mesh.weights[at]<=.05f)continue
        used=used or regions[mesh.indices[at]]
        if(used and (used-1)!=0)return true
    }
    return false
}

internal fun discoverPropGroups(model:NativeActor): Map<String,List<Int>> {
    val groups=linkedMapOf<String,MutableList<Int>>()
    fun RigMesh.groupName()=group.ifBlank {model.nodes[node].name}
    val combined=mutableSetOf<String>()
    for(mesh in model.meshes)if(mesh.groupName() !in combined && spansHumanoid(model,mesh))combined+=mesh.groupName()
    for((index,mesh) in model.meshes.withIndex()){
        val node=model.nodes[mesh.node]
        val name=mesh.groupName()
        val bare=name.replace(Regex("^OL_",RegexOption.IGNORE_CASE),"")
        if(name in combined)continue
        val namedWeapon=bare.contains("weapon",true) && !bare.contains("shield_weapon",true) && !bare.contains("weapon_can",true)
        val group=when{
            bare.startsWith("SM",true) && bare.getOrNull(2)?.isDigit()==true -> if(namedWeapon)"weapon" else name
            node.path.contains("halo",true) || bare.contains("halo",true) -> continue
            bodyGroup.containsMatchIn(bare) || mesh.parts.any {faceMaterial.containsMatchIn(it.material)} && !accessory.containsMatchIn(bare) -> continue
            namedWeapon || !accessory.containsMatchIn(bare) && mesh.bones.isNotEmpty() && mesh.indices.indices.any {i->
                mesh.weights[i]>.05f && weaponBone.matches(model.nodes[mesh.bones[mesh.indices[i]]].name)
            } -> "weapon"
            else -> name
        }
        groups.getOrPut(group){mutableListOf()}+=index
    }
    return groups
}

internal fun borrowedProp(model:NativeActor,group:String,requested:String):SceneProp {
    val indices=model.propGroups[group] ?: model.meshes.indices.filter {i->
        val mesh=model.meshes[i]
        mesh.group.removePrefix("OL_").equals(group,true) || model.nodes[mesh.node].path.split('/').any {it.equals(group,true)}
    }
    require(indices.isNotEmpty()){"${model.origin} · ${model.key} · $requested · 缺少网格 $group"}
    val rig=NativeActor(model.key,model.nodes,indices.map(model.meshes::get),model.clips,model.origin).also {it.localLayers=model.localLayers}
    val clip=requested.ifEmpty {
        (if(group=="weapon")model.clips.keys.firstOrNull {it.endsWith("Normal_Idle",true)} else null)
            ?: model.clips.keys.firstOrNull().orEmpty()
    }
    val prop=SceneProp(rig,model.key+" · "+group,clip)
    val rest=Array(model.nodes.size){FloatArray(0)}
    for((i,n) in model.nodes.withIndex()){
        val local=localMatrix(LocalPose(n.position,n.rotation,n.scale))
        rest[i]=if(n.parent<0)local else matrixProduct(rest[n.parent],local)
    }
    val pivot=FloatArray(16)
    val grip=if(group=="weapon")model.nodes.indexOfFirst {weaponBone.matches(it.name)} else -1
    if(grip>=0 && Matrix.invertM(pivot,0,rest[grip],0))prop.mountPivot=pivot
    else {
        val center=FloatArray(3)
        for(mesh in rig.meshes){
            val lo=FloatArray(3){Float.POSITIVE_INFINITY}
            val hi=FloatArray(3){Float.NEGATIVE_INFINITY}
            skinnedVertices(mesh,rest){x,y,z->
                lo[0]=minOf(lo[0],x);hi[0]=maxOf(hi[0],x)
                lo[1]=minOf(lo[1],y);hi[1]=maxOf(hi[1],y)
                lo[2]=minOf(lo[2],z);hi[2]=maxOf(hi[2],z)
            }
            if(lo[0].isFinite())for(i in center.indices)center[i]+=(lo[i]+hi[i])*.5f/rig.meshes.size
        }
        Matrix.setIdentityM(pivot,0);Matrix.translateM(pivot,0,-center[0],-center[1],-center[2])
        prop.mountPivot=pivot
    }
    return prop
}

private fun JSONArray.names()=List(length(),::getString)

@Composable
internal fun BuiltinPropLibrary(studio:ResourceModel,onBack:()->Unit,onMounted:(SceneProp)->Unit,onMotion:()->Unit) {
    val lang=LocalLabels.current
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable {mutableStateOf("全部")}
    val models=remember(studio.web){studio.web.wikiCatalog.associateBy {it.getString("id")}}
    val keys=remember(studio.active){models.mapValues {studio.web.findLocalKey(it.value)}}
    val rows=remember(query,category,lang.language,keys){
        val terms=query.lowercase().trim().split(Regex("""\s+""")).filter {it.isNotEmpty()}
        studio.web.propCatalog.filter {p->
            val id=p.getString("id")
            val words=listOf(id,keys[id],models[id]?.optString("search"),models[id]?.optJSONObject("names")?.toString(),
                p.getJSONArray("meshes").names().joinToString(" "),p.getJSONArray("tags").names().joinToString(" "){lang.text(it)}).joinToString(" ").lowercase()
            (category=="全部" || category in p.getJSONArray("categories").names()) && terms.all(words::contains)
        }
    }
    val c=MaterialTheme.colorScheme
    val atlas=rememberPortraits()
    val open=rememberLauncherForActivityResult(LocalDocumentsPicker()){files->
        if(files.isNotEmpty())studio.furniture(files)
    }
    val state=androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(query,category){state.scrollToItem(0)}
    LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        item{
            StudioDisclosure("导入家具包 / 借用道具"){
                Chip("打开家具 GLB / ZIP / pack.json",{open.launch(arrayOf("*/*"))},enabled=!studio.busy,modifier=Modifier.fillMaxWidth())
                TextButton(onBack){Label("从任意模型借用道具或武器")}
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                StudioHeading("道具与家具",Mark.CUBE)
                Spacer(Modifier.weight(1f))
                Text(rows.size.toString(),style=MaterialTheme.typography.labelSmall)
            }
            StudioSearch(query,{query=it},"搜索角色、道具或网格…")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical=7.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                for(tag in listOf("全部","乐器","家具","载具","道具"))FilterPill(tag,category==tag){category=tag}
            }
            if(studio.busy)Row(verticalAlignment=Alignment.CenterVertically){
                LinearProgressIndicator(Modifier.weight(1f))
                TextButton(studio::cancelLoad){Label("取消加载")}
            }
            Label(studio.message,style=MaterialTheme.typography.labelSmall,maxLines=3)
        }
        items(rows,key={it.getString("id")}){row->
            val id=row.getString("id")
            val meshes=row.getJSONArray("meshes").names()
            var mesh by rememberSaveable(id){mutableStateOf(meshes.first())}
            Column(Modifier.fillMaxWidth().border(1.dp,c.outlineVariant,MaterialTheme.shapes.medium).padding(8.dp),
                verticalArrangement=Arrangement.spacedBy(5.dp)){
                val modelName=models[id]?.getJSONObject("names")?.optString(lang.language,id) ?: id
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    Portrait(atlas,lang.characters.optJSONArray(keys[id].orEmpty())?.optInt(3,-1) ?: -1,34)
                    Column(Modifier.weight(1f)){
                        Label(modelName+(keys[id]?.let {" · $it"} ?: ""),style=MaterialTheme.typography.labelMedium,maxLines=1)
                        Label(row.getJSONArray("tags").names().joinToString(" · "){lang.text(it)},style=MaterialTheme.typography.labelSmall,maxLines=2)
                    }
                }
                if(studio.active!=null && keys[id]==null)Label("当前服缺少此资源 · 尚未完整下载",style=MaterialTheme.typography.labelSmall)
                if(meshes.size>1)MenuChoice("",meshes,mesh,{mesh=it}){it}
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    Chip("载入动作 B 与道具",{studio.libraryProp(row,mesh,true){onMotion()}},true,!studio.busy,Modifier.weight(2f))
                    Chip("仅挂载",{studio.libraryProp(row,mesh,false){it?.let(onMounted)}},false,!studio.busy,Modifier.weight(1f))
                }
            }
        }
    }
}
