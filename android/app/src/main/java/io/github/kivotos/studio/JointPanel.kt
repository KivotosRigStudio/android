package io.github.kivotos.studio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

@Composable
internal fun JointPanel(studio:ResourceModel,replace:(Int)->Unit,
                        victories:()->Unit,resources:()->Unit,played:()->Unit) {
    val labels=LocalLabels.current
    val c=MaterialTheme.colorScheme
    val live=studio.currentJoint
    var selected by rememberSaveable {mutableStateOf(live.orEmpty())}
    var pendingSeat by rememberSaveable {mutableStateOf("")}
    var pendingCombo by rememberSaveable {mutableStateOf("")}
    var asked by rememberSaveable {mutableStateOf(false)}
    val open=rememberLauncherForActivityResult(LocalDocumentsPicker()){uris->
        val member=pendingSeat.ifEmpty {null};val selection=pendingCombo.ifEmpty {null}
        pendingSeat="";pendingCombo=""
        if(uris.isNotEmpty()){
            asked=true
            studio.jointOverrides(uris,member,selection){id->selected=id;played()}
        }
    }
    fun pick(member:String=""){
        pendingSeat=member;pendingCombo=selected
        open.launch(arrayOf("*/*"))
    }
    val sets=remember(studio.web){studio.web.combinations.partition {it.optBoolean("native")}}
    LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        item{
            Chip("多人结算",victories,modifier=Modifier.fillMaxWidth(),enabled=!studio.busy)
            StudioDisclosure("本地联合动作"){
                Label("可以按成员指定文件，或按成员名批量导入。",style=MaterialTheme.typography.bodySmall)
                if(studio.active!=null && studio.connected){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Switch(studio.jointDocumentsOnly,{studio.jointDocumentsOnly=it},enabled=!studio.busy)
                        Label("仅用本地 GLB",Modifier.padding(start=6.dp),style=MaterialTheme.typography.bodySmall)
                    }
                } else Chip("连接本机游戏资源",resources,enabled=!studio.busy)
                Label(if(studio.useJointDocumentsOnly)"请选择每名成员的完整 GLB"
                    else "可用本地动作替换当前服成员的片段",style=MaterialTheme.typography.labelSmall)
                TextButton({pick()},enabled=!studio.busy){Label("本地联合 GLB / .joint.br")}
                if(studio.jointFiles.isNotEmpty()){
                    Label(studio.jointFiles.keys.joinToString(" · "),style=MaterialTheme.typography.labelSmall)
                    TextButton({studio.clearJointFile()},enabled=!studio.busy){Label("清除文件选择")}
                }
            }
            if(studio.busy)Row(verticalAlignment=Alignment.CenterVertically){
                LinearProgressIndicator(Modifier.weight(1f))
                TextButton(studio::cancelLoad){Label("取消加载")}
            }
            if(asked)Label(studio.message,style=MaterialTheme.typography.bodySmall)
        }
        for((title,rows) in listOf("模型内置组合" to sets.first,"官方联合胜利" to sets.second)){
            item{StudioHeading(title,Mark.FRONT)}
            items(rows,key={it.getString("id")}){combo->
                val id=combo.getString("id")
                val members=combo.getJSONArray("members")
                val count=members.length()
                val expanded=id==selected
                val active=id==live
                Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                    .border(1.dp,if(active)c.primary else c.outlineVariant,MaterialTheme.shapes.medium)){
                    Row(Modifier.fillMaxWidth().heightIn(min=41.dp).clickable(enabled=!studio.busy){
                        selected=id;asked=true
                        studio.joint(combo){played()}
                    }.padding(horizontal=10.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        Label(combo.getJSONObject("title").getString(labels.language),Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                        Label(count.toString(),style=MaterialTheme.typography.labelSmall)
                        Glyph(if(expanded)Mark.DOWN else Mark.NEXT,c.primary,13.dp)
                    }
                    if(expanded)for(i in 0 until count){
                        val model=members.getJSONObject(i).getString("model")
                        val key=jointSlug(model)
                        val file=studio.jointFileLabels[key]
                        val selectedCatalog=studio.active
                        val localOnly=studio.useJointDocumentsOnly
                        val index=remember(model,selectedCatalog,localOnly){
                            selectedCatalog.jointSeatIndex(model,localOnly,studio.web::jointActorKey)
                        }
                        val actor=if(active)studio.slots.getOrNull(i)?.actor else null
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=3.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text("${i+1} · "+(if(actor==null)model.removeSuffix(".glb") else labels.actorName(actor)),
                                    style=MaterialTheme.typography.labelMedium)
                                if(index!=null && index.status!=LocalModelStatus.READY && selectedCatalog!=null){
                                    Text(listOf(labels.text(selectedCatalog.region.label),index.key,labels.text(index.status.hint))
                                        .filter(String::isNotEmpty).joinToString(" · "),color=c.error,
                                        style=MaterialTheme.typography.labelSmall)
                                }
                                if(file!=null)Text(file,style=MaterialTheme.typography.labelSmall,maxLines=2)
                            }
                            if(active)TextButton({replace(i)},enabled=!studio.busy){Label("重新选择")}
                        }
                        Row(Modifier.padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                            TextButton({pick(key)},enabled=!studio.busy){
                                Label(if(file==null)"指定本地文件" else "替换文件")
                            }
                            if(file!=null)TextButton({studio.clearJointFile(key)},enabled=!studio.busy){Label("移除文件选择")}
                        }
                    }
                }
            }
        }
    }
}
