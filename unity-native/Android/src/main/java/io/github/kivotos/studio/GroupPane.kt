package io.github.kivotos.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

@Composable internal fun AdjustRow(label:String,value:Float,range:ClosedFloatingPointRange<Float>,
    defaultValue:Float?=null,finish:(()->Unit)?=null,change:(Float)->Unit){
    val digits=if(range.endInclusive>=35f)"%.1f" else "%.2f"
    val reading=(if(range.start<0f && value>0f)"+" else "")+digits.format(value)
    StudioSliderRow(label,reading,value,change,range,defaultValue,finish)
}

@Composable internal fun Placement(s:PhoneStudio,inTeam:Boolean=false){
    var expanded by remember {mutableStateOf(false)}
    val r=s.role
    val c=MaterialTheme.colorScheme
    InsetGroup(verticalPadding=2.dp,spacing=0.dp){
        Row(Modifier.fillMaxWidth().heightIn(min=46.dp).clickable {expanded=!expanded},
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Glyph(Mark.MOVE,c.primary,18.dp)
            Label("调整站位",style=studioType.titleSmall,maxLines=1)
            Text("${s.seat+1} · "+s.actorName(r.body),Modifier.weight(1f),color=c.onSurfaceVariant,
                style=studioType.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            Glyph(if(expanded)Mark.UP else Mark.DOWN)
        }
        if(expanded){
            HorizontalDivider(thickness=.5.dp,color=c.outlineVariant)
            AdjustRow("X",r.x,-4f..4f,0f,s::finishEdit){s.place(r.copy(x=it),continuous=true)}
            AdjustRow("Y",r.y,-2f..2f,0f,s::finishEdit){s.place(r.copy(y=it),continuous=true)}
            AdjustRow("Z",r.z,-4f..4f,0f,s::finishEdit){s.place(r.copy(z=it),continuous=true)}
            AdjustRow("旋转",r.yaw,-180f..180f,0f,s::finishEdit){s.place(r.copy(yaw=it),continuous=true)}
            AdjustRow("缩放",r.scale,.2f..2.5f,1f,s::finishEdit){s.place(r.copy(scale=it),continuous=true)}
            StudioSwitchRow("镜像",r.flip){s.place(r.copy(flip=it))}
            HorizontalDivider(thickness=.5.dp,color=c.outlineVariant)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton({s.place(r.copy(x=0f,y=0f,z=0f,yaw=0f,scale=1f,flip=false))},enabled=!s.loading){Label("重置站位")}
                if(s.editable && !inTeam)TextButton({s.team(add=true)},enabled=!s.loading){Label("增加演员")}
                if(s.editable && s.cast.size>1)TextButton({s.team(drop=true)},enabled=!s.loading,
                    colors=ButtonDefaults.textButtonColors(contentColor=c.error)){Label("移出同台")}
            }
        }
    }
}

@Composable internal fun JointPane(s:PhoneStudio,lib:MobileIndex){
    var search by remember {mutableStateOf("")}
    val list=rememberLazyListState()
    LaunchedEffect(s.group){if(s.editable)list.scrollToItem(0)}
    Column(Modifier.padding(vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        ChipRow{
            val height=Modifier.height(42.dp)
            Chip("自由同台",{s.team()},s.groupKind=="team",enabled=!s.loading,modifier=height)
            Chip("增加演员",{s.team(add=true)},enabled=!s.loading,modifier=height)
            ImportModels(s,true)
        }
        LazyColumn(Modifier.weight(1f),state=list,contentPadding=PaddingValues(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            if(s.editable)item("placement"){Placement(s,inTeam=true)}
            item("search"){StudioSearch(search,{search=it},"搜索同台组合")}
            items(lib.joint.filter {it.optString("names").contains(search,true)}){preset->
                val roles=preset.items("roles")
                val key=preset.getString("key")
                StudioItem(preset.title(s.language),(if(key.toIntOrNull()!=null)"联合胜利" else "同台")+" · ${roles.size} 人",
                    s.group?.optString("key")==key,{s.openGroup(JSONObject(preset.toString()).put("kind","joint"))})
            }
            if(lib.joint.isEmpty())item {Label("本机缺少同台组合所需的角色或动作")}
        }
    }
}

private val furnitureTypes=mapOf("Table" to "桌子","Chair" to "座椅","Music" to "乐器","Bed" to "床",
    "Closet" to "柜子","HomeAppliance" to "电器","WallDecoration" to "墙饰","Prop" to "其他")

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun MountPane(s:PhoneStudio,item:JSONObject,clip:Int,weapon:Boolean,action:BringIntoViewRequester,preview:()->Unit){
    val id=item.getInt("root")
    val parts=remember(item){item.getJSONArray("meshes").let {a->List(a.length()){a.getString(it)}}}
    var selected by remember(item){mutableStateOf(parts)}
    val anchors=mapOf("右手" to "Bip001 R Hand","左手" to "Bip001 L Hand","背部" to "Bip001 Spine1","原位" to "","骨骼" to "*")
    var anchor by remember(item){mutableStateOf(if(weapon)"右手" else "原位")}
    var search by remember(item){mutableStateOf("")}
    var bone by remember(item){mutableStateOf("")}
    val target=if(anchor=="骨骼")bone else anchors.getValue(anchor)
    val current=s.mountTarget
    val labels=LocalLabels.current
    InsetGroup(spacing=4.dp){
        if(current==null){
            Row(Modifier.bringIntoViewRequester(action),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Chip("选择出镜角色",{
                    if(s.propOnly)s.exitPerformance()
                    s.browse("角色")
                },enabled=!s.loading)
                if(clip!=0)Chip("原始互动",preview,enabled=!s.loading)
            }
            return@InsetGroup
        }
        Button({s.mount(current.copy(prop=id,mount=target,meshes=selected))},
            Modifier.fillMaxWidth().heightIn(min=42.dp).bringIntoViewRequester(action),shape=studioShapes.medium,
            enabled=selected.isNotEmpty() && (anchor!="骨骼" || bone.isNotEmpty()) && !s.loading){
            Text(labels.text("挂载到")+" · "+s.actorName(current.body),style=studioType.titleSmall,
                maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        for(part in parts)StudioSwitchRow(part,part in selected){
            selected=if(it)selected+part else selected-part
        }
        ChoiceLine(anchors.keys.toList(),anchor){anchor=it}
        if(anchor=="骨骼"){
            StudioSearch(search,{search=it},"搜索骨骼")
            ChoiceLine(s.mountBones.filter {it.contains(search,true)},bone){bone=it}
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
            if(clip!=0)Chip("原始互动",preview,enabled=!s.loading)
            if(clip!=0)Chip("载入动作与道具",{
                val r=current.copy(source=id,clip=clip,next=0,prop=0,mount="",meshes=emptyList(),
                    weapon=if(weapon)id else current.weapon,hideWeapon=!weapon && current.hideWeapon)
                s.mount(r,withMotion=true)
            },enabled=!s.loading)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun FurniturePane(s:PhoneStudio,lib:MobileIndex){
    val cafe=s.panel=="咖啡厅"
    var search by remember {mutableStateOf("")}
    var props by remember {mutableStateOf(!cafe)}
    var weapons by remember {mutableStateOf(false)}
    var multi by remember {mutableStateOf(false)}
    var category by remember {mutableStateOf("全部")}
    var selected by remember {mutableIntStateOf(-1)}
    val mountAction=remember {BringIntoViewRequester()}
    LaunchedEffect(selected,s.propOnly){
        if(props && selected!=-1)mountAction.bringIntoView()
    }
    val catalog=remember(props,weapons,lib){
        if(cafe)lib.cafe.filter {lib.interactions(it).isNotEmpty()}
        else if(!props)lib.cafe else if(!weapons)lib.props else lib.actors.mapNotNull {(id,person)->
            val parts=JSONObject(person.optString("rig","{}")).items("parts")
                .filter {it.optString("part")=="weapon"}.map {it.getString("path").substringAfterLast('/')}.distinct()
            if(parts.isEmpty())null else JSONObject().put("root",id).put("names",person.getJSONArray("names"))
                .put("clip",lib.actions[id]?.firstOrNull()?:0).put("meshes",JSONArray(parts))
                .put("tags",JSONArray(parts)).put("categories",JSONArray())
        }
    }
    val names=remember(catalog){ listOf("全部")+if(props)catalog.flatMap {item->
        val a=item.getJSONArray("categories")
        List(a.length()){a.getString(it)}
    }.distinct() else furnitureTypes.values.toList() }
    val visible=remember(catalog,search,category,multi){
        catalog.filter { o->
            (!multi || lib.interactions(o).any {it.items("roles").size>1}) &&
            (category=="全部" || if(props)o.optString("categories").contains(category)
                                    else furnitureTypes[o.optString("category")]==category) &&
            (search.isBlank() || (o.optString("names")+o.optString("tags")+o.optString("id")+o.optString("meshes")).contains(search,true)
                || o.items("variants").any {v->v.items("roles").any {r->s.actorName(r.getInt("actor")).contains(search,true)}})
        }
    }
    Column(Modifier.padding(vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(!cafe)ChipRow{
            Chip("家具单品 · "+lib.cafe.size,{props=false;weapons=false;category="全部";selected=-1},!props)
            Chip("道具 · "+lib.props.size,{props=true;weapons=false;category="全部";selected=-1},props && !weapons)
            Chip("武器",{props=true;weapons=true;category="全部";selected=-1},props && weapons)
        }
        if(!cafe)s.mountTarget?.takeIf {it.prop!=0}?.let {actor->
            val label=LocalLabels.current
            val item=lib.props.firstOrNull {it.getInt("root")==actor.prop}
            val kind=if(actor.meshes.any {it.contains("weapon",true)})label.text("武器")
                else item?.optJSONArray("tags")?.optString(0).orEmpty()
            Box(Modifier.padding(horizontal=12.dp)){
                InsetGroup(verticalPadding=0.dp){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(listOf(label.text("已挂载"),s.actorName(actor.prop),kind).filter {it.isNotBlank()}.joinToString(" · "),
                            Modifier.weight(1f),style=studioType.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                        TextButton(s::unmount,enabled=!s.loading){Label("卸下")}
                    }
                }
            }
        }
        if(cafe)Box(Modifier.padding(horizontal=12.dp)){
            InsetGroup(verticalPadding=2.dp){StudioSwitchRow("只看多人家具",multi){multi=it;selected=-1}}
        }
        Row(Modifier.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            Box(Modifier.weight(1f)){StudioSearch(search,{search=it},if(props)"搜索道具" else "搜索家具或角色")}
            if(!cafe)ImportModels(s,true)
        }
        if(names.size>1)ChoiceLine(names,category,12.dp){category=it}
        LazyColumn(contentPadding=PaddingValues(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            items(visible){item->
                val id=item.getInt("root")
                if(props){
                    val clip=item.optInt("clip").takeIf {it in lib.clips}?:0
                    fun preview(only:Boolean){
                        if(only)selected=id
                        val person=JSONObject().put("actor",id).put("clip",clip)
                        val show=JSONObject(item.toString()).put("kind","prop").put("only",only)
                            .put("roles",JSONArray().put(person))
                        s.openGroup(show)
                    }
                    StudioItem(item.title(s.language),item.getJSONArray("tags").join(" · ").replace("\"",""),selected==id,{
                        selected=if(selected==id)-1 else id
                    }){
                        Chip("预览",{preview(true)},enabled=!s.loading)
                    }
                    if(selected==id){
                        key(item){MountPane(s,item,clip,weapons,mountAction){preview(false)}}
                    }
                } else {
                    val variants=if(cafe)lib.interactions(item).filter {!multi || it.items("roles").size>1} else emptyList()
                    fun show(v:JSONObject?){
                        val g=JSONObject().put("kind",if(v==null)"object" else "cafe").put("root",id)
                            .put("names",item.getJSONArray("names")).put("timeline",item.getInt("timeline"))
                        if(v!=null)g.put("roles",v.getJSONArray("roles")).put("group",v.getString("group"))
                            .put("duration",v.getDouble("duration"))
                        s.openGroup(g)
                    }
                    val first=variants.firstOrNull()
                    val sub=first?.items("roles")?.joinToString(" · "){s.actorName(it.getInt("actor"))}?:"家具单品"
                    StudioItem(item.title(s.language),sub,selected==id,{
                        selected=if(id==selected)-1 else id
                        if(!cafe) show(null)
                        else if(variants.size==1)show(first)
                    }){
                        if(variants.size>1)Chip("互动 · "+variants.size,{
                            selected=if(selected==id)-1 else id
                        })
                    }
                    if(id==selected && variants.size>1)for(v in variants){
                        val list=v.items("roles")
                        StudioItem(list.joinToString(" / "){s.actorName(it.getInt("actor"))},
                            v.getString("group").substringBefore('_')+" · %.1f s".format(v.value("duration")),false,{show(v)})
                    }
                }
            }
            if(visible.isEmpty())item {Label("本机没有匹配的资源")}
        }
    }
}
