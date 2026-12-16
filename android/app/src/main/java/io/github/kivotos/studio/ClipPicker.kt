package io.github.kivotos.studio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Freeze list ownership; an old composition cannot post a click to the next slot/rig. */
internal class ClipPickerTarget(private val slot:ActorSlot,private val driver:NativeActor,
                               private val external:Map<String,RigClip>) {
    fun click(current:ActorSlot,enabled:Boolean,submit:()->Unit) {
        if(enabled && current===slot && current.driver===driver && current.externalClips===external)submit()
    }
}

internal val wikiBattle=Regex("""exs(?:_?\d+)?""",RegexOption.IGNORE_CASE)

private val categories=listOf("全部","咖啡厅","互动","胜利","EX 技能","战斗","载具","其他")
private val stripPrefix=Regex("""^(?:(?:\d{2}|tank|sm\d+)_)+""")
private val vehicles=Regex("""(?:^|_)(tank|sm\d+|vehicle|ride|bike|carrier)_""")
private val interactions=Regex("interact|nonweapon|public|formation|pickup")
private val combat=Regex("normal|attack|vital|reload|move|stand|kneel|tactical|idle|cover|callsign")
internal fun clipCaption(name:String,driver:String)=if(name.startsWith(driver+"_",true))name.drop(driver.length+1) else name
private fun category(clip:String,driver:String):String {
    val raw=cleanClip(clip).removePrefix(cleanClip(driver)+"_")
    val name=stripPrefix.replaceFirst(raw,"")
    return when {
        "victory" in name -> "胜利"
        "cafe" in name -> "咖啡厅"
        name.startsWith("ex") || "cutin" in name || name.startsWith("jp_") || "_exs" in name -> "EX 技能"
        vehicles.containsMatchIn(raw) -> "载具"
        interactions.containsMatchIn(name) -> "互动"
        combat.containsMatchIn(name) -> "战斗"
        else -> "其他"
    }
}

@Composable
internal fun ClipPicker(studio:ResourceModel,open:Boolean,expand:()->Unit,height:Dp,ex:()->Unit,opened:()->Unit,launchUnity:()->Unit){
    val slot=studio.currentSlot
    val driver=slot.driver ?: return
    val external=slot.externalClips
    val clips=remember(driver,external){driver.clips+external}
    val actions=remember(clips,driver){clips.keys.associateWith {category(it,driver.key)}}
    val jp=remember(driver,studio.active){studio.web.students.find {studio.web.findLocalKey(it).equals(driver.key,true)}}
    val cuts=remember(jp){exEntries(jp,"cutins").associateBy {it.getString("source").lowercase()}}
    val battles=remember(jp){exEntries(jp,"battles")}
    var search by rememberSaveable(driver.key){mutableStateOf("")}
    var filter by rememberSaveable(driver.key){mutableStateOf("全部")}
    val pending=studio.pendingClip
    val target=ClipPickerTarget(slot,driver,external)
    fun pick(submit:()->Unit)=target.click(studio.currentSlot,studio.canPickClip,submit)
    val matches=remember(actions,filter,search){
        actions.keys.filter {name->(filter=="全部" || actions[name]==filter) && name.contains(search.trim(),true)}
    }
    val picker=rememberLauncherForActivityResult(LocalDocumentPicker()){uri->
        if(uri!=null)pick{studio.importClips(uri,opened)}
    }
    val c=MaterialTheme.colorScheme
    val state=rememberLazyListState()
    LaunchedEffect(filter,search,driver.key){state.scrollToItem(0)}
    Column(Modifier.fillMaxWidth().height(if(open)height else 40.dp)){
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().height(if(open)34.dp else 39.dp).padding(horizontal=10.dp),
            verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f).fillMaxHeight().clickable(onClick=expand),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Glyph(Mark.CLIP,c.primary)
                Label("动作片段",style=MaterialTheme.typography.titleSmall,maxLines=1)
                Text(clips.size.toString(),style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Glyph(if(open)Mark.DOWN else Mark.UP,size=13.dp)
            }
            if(pending!=null && open){
                CircularProgressIndicator(Modifier.size(14.dp),strokeWidth=2.dp)
                TextButton({studio.cancelClip(pending)},contentPadding=PaddingValues(horizontal=4.dp)){Label("取消加载",maxLines=1)}
            }
            ToolButton(Mark.PLUS,"导入 GLB 动作",{picker.launch(arrayOf("*/*"))},enabled=!studio.busy,size=28.dp)
        }
        if(!open)return@Column
        Column(Modifier.fillMaxWidth().padding(horizontal=11.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            StudioSearch(search,{search=it},"搜索动作名…")
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                for(key in categories)FilterPill(key,filter==key){filter=key}
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f),state=state){
                if(filter=="EX 技能" && jp!=null)item {
                    Chip("EX技能动画",ex,enabled=!studio.busy,modifier=Modifier.fillMaxWidth())
                }
                if(matches.isEmpty())item {Label("没有可用片段",Modifier.padding(vertical=10.dp),style=MaterialTheme.typography.labelSmall)}
                items(matches,key={it}){name->
                    val next=remember(clips,name,slot.jointClips){
                        val joint=slot.jointClips
                        if(joint?.first==name && name !in external)listOfNotNull(joint.second.takeIf {it in clips && it!=name})
                        else followingClips(name,clips.keys,driver.key)
                    }
                    val selected=slot.clipName.substringBefore(" → ").equals(name,true)
                    val chain=studio.chainStartEnd
                    val clip=clips.getValue(name)
                    val info by key(driver,clip){
                        produceState<Pair<Float?,Boolean>?>(null,chain,next){
                            value=withContext(Dispatchers.Default){
                                val length=clip.duration?.let {first->
                                    if(chain)next.fold(first){time,part->time+(clips[part]?.duration ?: 0f)} else first
                                }
                                length to (name !in external && clip.cameraOnlyFor(driver))
                            }
                        }
                    }
                    // Keep the row and any related EX controls in place. A camera
                    // track cannot replace the currently moving body or open an error.
                    val cameraOnly=isKnownLocalArisCameraPick(driver.key,driver.origin,name,name in external) || info?.second==true
                    // A tap before the first asynchronous probe must not cancel
                    // an already loading action in favour of a camera-only row.
                    val checking=!cameraOnly && name !in external && info==null
                    val span=if(selected)slot.playback?.animation?.duration else info?.first
                    val caption=clipCaption(name,driver.key)
                    val desc=(listOf(name)+next).joinToString(" → ")
                    Row(Modifier.fillMaxWidth().heightIn(min=26.dp).clip(MaterialTheme.shapes.small)
                        .background(if(selected)c.primaryContainer else Color.Transparent).semantics{contentDescription=desc}
                        .clickable(enabled=studio.canPickClip && !cameraOnly && !checking){
                            if(name in external || info?.second==false)pick{studio.selectClip(name,opened)}
                        }
                        .padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        val tint=if(cameraOnly)c.onSurface.copy(alpha=.48f) else if(selected)c.onPrimaryContainer else c.onSurfaceVariant
                        Box(Modifier.size(5.dp).border(1.dp,tint,CircleShape).background(if(selected)tint else Color.Transparent,CircleShape))
                        Text(caption,Modifier.weight(1f),style=MaterialTheme.typography.labelSmall,color=tint,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(name in external)Label("GLB",style=MaterialTheme.typography.labelSmall)
                        if(next.isNotEmpty())Glyph(Mark.CHAIN,tint,13.dp)
                        if(cameraOnly)Label("仅镜头",style=MaterialTheme.typography.labelSmall,maxLines=1)
                        else if(checking)Text("…",color=tint,fontSize=10.sp)
                        else if(span!=null)Text("%.2f s".format(java.util.Locale.ROOT,span),color=tint,fontSize=10.sp,fontFamily=FontFamily.Monospace)
                    }
                    val cut=cuts[name.lowercase()]
                    if(name !in external && jp!=null && cut!=null){
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                            val route=exPlayback(true,false,BuildConfig.HAS_UNITY_PLAYER,true)
                            Chip(if(route.playable)"技能特写（优先 Unity）" else route.label,
                                {pick{studio.websiteCut(jp,cut,null,opened,launchUnity=launchUnity,fromPicker=true)}},
                                enabled=studio.canPickClip && route.playable)
                            for(battle in battles)if(battle.getString("source") !in external){
                                val label=LocalLabels.current.text(ExPlayback.STAGE_BATTLE.label)+" · "+battle.getString("source").substringAfterLast('_')
                                Chip(label,{pick{studio.websiteCut(jp,null,battle,opened,fromPicker=true)}},enabled=studio.canPickClip)
                            }
                        }
                    }
                }
            }
        }
    }
}
