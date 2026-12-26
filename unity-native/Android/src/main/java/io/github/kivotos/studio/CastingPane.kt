package io.github.kivotos.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

@Composable internal fun ChipRow(spacing:Dp=6.dp,inset:Dp=12.dp,content:@Composable RowScope.()->Unit){
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=inset),
        horizontalArrangement=Arrangement.spacedBy(spacing),content=content)
}

@Composable internal fun ChoiceLine(values:List<String>,selected:String,inset:Dp=0.dp,select:(String)->Unit) {
    ChipRow(4.dp,inset){
        for(v in values)Chip(v,{select(v)},v==selected)
    }
}

@Composable internal fun StudioItem(title:String,sub:String,selected:Boolean,choose:()->Unit,modifier:Modifier=Modifier,portrait:(@Composable ()->Unit)?=null,tail:(@Composable ()->Unit)?=null){
    val c=MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(studioShapes.medium).background(if(selected)c.primaryContainer else c.surface)
        .clickable(onClick=choose).heightIn(min=54.dp).padding(horizontal=8.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        portrait?.invoke()
        Column(Modifier.weight(1f)){
            Text(title,style=studioType.titleSmall,color=if(selected)c.onPrimaryContainer else c.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(sub.isNotBlank())Text(LocalLabels.current.text(sub),style=studioType.bodySmall,color=c.secondary,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        tail?.invoke()
    }
}

@Composable internal fun GamePortrait(s:PhoneStudio,id:Int,modifier:Modifier,cover:Boolean=false) {
    val lib=s.index
    val photo=lib?.actors?.get(id)?.optInt("portrait")?:0
    val c=MaterialTheme.colorScheme
    val frame=if(cover)modifier.background(c.surface) else modifier.clip(studioShapes.small).background(c.surfaceVariant)
    Box(frame,contentAlignment=Alignment.Center){
        val image=s.portraits[photo]
        if(image!=null){
            Image(image,null,Modifier.fillMaxSize(),contentScale=if(cover)ContentScale.Crop else ContentScale.Fit,filterQuality=FilterQuality.Medium)
        }else{
            Icon(Icons.Default.Person,null,Modifier.fillMaxSize(.56f),tint=c.outline.copy(alpha=.40f))
            if(photo!=0 && lib!=null && photo in lib.resources) {
                val width=with(LocalDensity.current){120.dp.roundToPx()}
                LaunchedEffect(lib,photo,s.graphics){
                    delay(55)
                    s.portrait(photo,width)
                }
            }
        }
    }
}

@Composable internal fun PairSlots(s:PhoneStudio){
    val c=MaterialTheme.colorScheme
    val r=s.role
    val labels=LocalLabels.current
    val focus=LocalFocusManager.current
    if(s.pickingPart){
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton({s.browse("换件")}){Icon(Icons.Default.KeyboardArrowLeft,labels.text("换件"))}
            Label(s.side,Modifier.weight(1f),style=studioType.titleSmall)
            if(s.side!="身体")Chip("重置",{
                s.editRole(when(s.side){
                    "头部"->r.copy(head=0)
                    "眼睛"->r.copy(eyeSource=0)
                    "口型"->r.copy(mouthSource=0)
                    "武器"->r.copy(weapon=0,hideWeapon=false)
                    else->r.copy(halo=0,hideHalo=false)
                })
                s.browse("换件")
                s.open()
            },enabled=!s.loading)
        }
        return
    }
    fun resetPair(){
        when {
            s.cut!=null->s.openCut(s.cut!!,true)
            s.stage!=null->s.openStage(s.stage!!,s.segment,true)
            s.group!=null && !s.editable->s.openGroup(s.group!!,true)
            else->{
                s.role=r.copy(source=r.body,clip=s.index?.actions?.get(r.body)?.firstOrNull()?:0,next=0)
                s.open(0f,s.playing)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).padding(top=8.dp,bottom=3.dp)
        .background(if(s.dark)c.surface else c.surfaceVariant,studioShapes.medium).padding(3.dp),verticalAlignment=Alignment.CenterVertically){
        for(model in listOf(true,false)){
            val id=if(model)r.body else r.source
            val active=(s.panel=="角色" && s.side=="身体")==model
            if(!model)Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){
                if(r.body==r.source)Text("×",color=c.secondary,style=studioType.titleMedium)
                else IconButton(::resetPair,Modifier.fillMaxSize().semantics {contentDescription=labels.text("还原配对")},enabled=!s.loading){
                    Box(Modifier.size(26.dp).background(c.surface,CircleShape),contentAlignment=Alignment.Center){
                        Icon(Icons.Default.Refresh,null,Modifier.size(17.dp).scale(-1f,1f),tint=if(s.loading)c.outline else c.primary)
                    }
                }
            }
            val tab=if(active)Modifier.shadow(2.dp,studioShapes.small).background(c.surfaceContainerHigh,studioShapes.small)
                else Modifier.clip(studioShapes.small)
            Row(Modifier.weight(1f).height(52.dp).then(tab)
                .clickable {focus.clearFocus();s.browse("角色",if(model)"身体" else "动作来源")}
                .padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(6.dp)){
                if(LocalPortrait.current)GamePortrait(s,id,Modifier.size(36.dp))
                Column(Modifier.weight(1f)){
                    val label=when {
                        !model->labels.text("动作 B")
                        s.hasSeats && !s.fixed && !s.propOnly && s.panel=="角色"->labels.text("模型 A · ${s.seat+1} 席")
                        else->labels.text("模型 A")
                    }
                    Text(label,color=if(active)c.primary else c.secondary,
                        style=studioType.labelSmall,fontWeight=FontWeight.SemiBold,maxLines=1)
                    Text(if(id==0)labels.text("选择角色") else s.actorName(id),style=studioType.titleSmall,
                        color=c.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable private fun Favorite(s:PhoneStudio,id:String){
    val star=id in s.favorites
    val view=LocalView.current
    IconButton({
        view.studioTick()
        s.favorites=if(star)s.favorites-id else s.favorites+id
        s.prefs.edit().putStringSet("favorites",s.favorites).apply()
    },Modifier.size(44.dp)){
        Icon(Icons.Default.Star,LocalLabels.current.text("收藏"),Modifier.size(24.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha=if(s.dark).72f else .80f),CircleShape).padding(4.dp),
            tint=if(star)Amber else MaterialTheme.colorScheme.outline)
    }
}

@Composable internal fun ActorPane(s:PhoneStudio,lib:MobileIndex,onPick:((Int)->Unit)?=null){
    var search by rememberSaveable {mutableStateOf("")}
    var filter by rememberSaveable {mutableStateOf("全部")}
    var school by rememberSaveable {mutableStateOf("全部")}
    var variant by rememberSaveable {mutableStateOf("全部")}
    var ability by rememberSaveable {mutableStateOf(when(s.side){"武器"->"有武器";"光环"->"有光环";else->"不限能力"})}
    val withEx=remember(lib){lib.ex.mapTo(hashSetOf()){it.getInt("root")}}
    var more by remember {mutableStateOf(false)}
    val matches=remember(lib,search,filter,school,variant,ability,s.favorites,s.recent) {
        val list=if(filter=="最近") s.recent.mapNotNull {lib.actors[it]} else lib.actors.values
        list.filter { a->
            (search.isBlank() || listOf(a.optString("names"),a.optString("alias"),a.getString("code"),a.optString("variant"),a.id().toString(),a.optString("student")).any {it.contains(search.trim(),true)}) &&
            (school=="全部" || school==a.optString("school")) && (variant=="全部" || variant==a.optString("variant")) &&
            when(ability){
                "有 EX"->a.id() in withEx
                "有动作"->!lib.actions[a.id()].isNullOrEmpty()
                "有武器"->a.optString("rig").contains("\"part\":\"weapon\"")
                "有光环"->a.optString("rig").contains("\"part\":\"halo\"")
                else->true
            } &&
            when(filter) {
                "收藏"->a.id().toString() in s.favorites
                "NPC"->a.optString("kind")=="npc"
                "特殊"->a.optString("kind")=="special"
                else->true
            }
        }
    }
    val head=s.role.head.takeIf {it!=0}?:s.role.body
    val selected=when(s.side){
        "头部"->head
        "武器"->s.role.weapon.takeIf {it!=0}?:s.role.body
        "光环"->s.role.halo.takeIf {it!=0}?:s.role.body
        "动作来源"->s.role.source
        "眼睛"->s.role.eyeSource.takeIf {it!=0}?:head
        "口型"->s.role.mouthSource.takeIf {it!=0}?:head
        else->s.role.body
    }
    val pin=s.pickingPart && onPick==null && search.isBlank()
    val priority=remember(pin,matches,s.cast,s.seat,selected){
        val first=linkedMapOf<Int,String>()
        if(pin){
            fun add(id:Int,label:String){
                if(id!=0 && matches.any {it.id()==id})first.putIfAbsent(id,label)
            }
            add(s.role.source,"动作来源")
            add(s.role.body,"模型 A")
            add(selected,"当前部件")
            s.cast.forEachIndexed {i,role->
                if(i!=s.seat){
                    add(role.body,"${i+1} 席")
                    add(role.source,"${i+1} 席 · 动作来源")
                }
            }
        }
        first
    }
    val rows=remember(matches,priority){
        if(priority.isEmpty())matches
        else priority.keys.map {lib.actors.getValue(it)}+matches.filterNot {it.id() in priority}
    }
    val c=MaterialTheme.colorScheme
    val catalog=remember {StudioWeb(s.activity)}
    val focus=LocalFocusManager.current
    val filtered=filter!="全部" || school!="全部" || variant!="全部" || ability!="不限能力"
    val portrait=LocalPortrait.current
    fun pick(id:Int) {
        focus.clearFocus()
        if(onPick!=null)onPick(id) else s.choose(id)
    }
    fun outfit(key:String)=key.split(" / ").joinToString(" / "){catalog.variants.optJSONObject(it)?.optString(s.language,it)?:it}
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().padding(top=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            StudioSearch(search,{search=it},"搜索名称或 ID",Modifier.weight(1f))
            Chip("筛选",{focus.clearFocus();more=true},filtered,modifier=Modifier.height(42.dp))
            Chip("随机",{rows.randomOrNull()?.let{pick(it.id())}},enabled=rows.isNotEmpty() && !s.loading,modifier=Modifier.height(42.dp))
        }
        if(priority.isNotEmpty())LazyRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            items(priority.keys.toList(),key={it}){id->
                val active=id==selected
                Row(Modifier.clip(CircleShape).background(if(active)c.primaryContainer else c.surface)
                    .clickable(enabled=!s.loading){pick(id)}.padding(start=5.dp,end=11.dp,top=5.dp,bottom=5.dp),
                    horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                    GamePortrait(s,id,Modifier.size(29.dp).clip(CircleShape),cover=true)
                    Text(LocalLabels.current.text(priority.getValue(id))+" · "+s.actorName(id),
                        style=studioType.labelMedium,color=if(active)c.primary else c.onSurface,maxLines=1)
                }
            }
        }
        if(rows.isEmpty())Label("没有匹配的角色",Modifier.padding(12.dp),style=studioType.bodyMedium)
        key(search,filter,school,variant,ability,if(pin)priority.keys.toList() else null){
            if(portrait){
                LazyVerticalGrid(GridCells.Fixed(3),Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(bottom=12.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    items(rows,key={it.id()}){a->
                        val id=a.id()
                        val picked=id==selected
                        val variantName=outfit(a.optString("variant","Default"))
                        val name=a.title(s.language).removeSuffix("（$variantName）").removeSuffix(" ($variantName)")
                        val ring=if(picked)Modifier.border(2.dp,c.primary,studioShapes.medium) else Modifier
                        Column(Modifier.fillMaxWidth().clip(studioShapes.medium).background(c.surface).then(ring)
                            .clickable(enabled=!s.loading){pick(id)},horizontalAlignment=Alignment.CenterHorizontally){
                            Box {
                                GamePortrait(s,id,Modifier.fillMaxWidth().aspectRatio(1.36f),cover=true)
                                Box(Modifier.align(Alignment.TopEnd)){Favorite(s,id.toString())}
                            }
                            Text(name,Modifier.padding(horizontal=5.dp).padding(top=5.dp),color=if(picked)c.primary else c.onSurface,
                                style=studioType.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(variantName,Modifier.padding(horizontal=5.dp).padding(bottom=6.dp),color=c.onSurfaceVariant,
                                style=studioType.bodySmall.copy(fontSize=11.sp),maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }else LazyColumn(Modifier.weight(1f)){
                items(rows,key={it.id()}){a->
                    StudioItem(a.title(s.language),a.getString("code")+" · "+lib.actions[a.id()].orEmpty().size,
                        selected==a.id(),{pick(a.id())},portrait={
                            GamePortrait(s,a.id(),Modifier.size(54.dp,44.dp))
                            Spacer(Modifier.width(7.dp))
                        }){Favorite(s,a.id().toString())}
                }
            }
        }
    }
    if(more)WorkSheet("筛选 · "+rows.size,{more=false}){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            ChoiceLine(listOf("全部","收藏","最近","NPC","特殊"),filter,12.dp){filter=it}
            ChoiceLine(listOf("不限能力","有 EX","有动作","有武器","有光环"),ability,12.dp){ability=it}
            for(k in listOf("school","variant")){
                val values=remember(lib,k){lib.actors.values.map {it.optString(k)}.filter {it.isNotEmpty()}.distinct().sorted()}
                val chosen=if(k=="school")school else variant
                LazyRow(Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    item {Chip(if(k=="school")"全部学院" else "全部服装",{if(k=="school")school="全部" else variant="全部"},chosen=="全部")}
                    items(values){key->
                        val name=if(k=="school")catalog.schools.optJSONObject(key)?.optString(s.language,key)?:key else outfit(key)
                        Chip(name,{if(k=="school")school=key else variant=key},key==chosen)
                    }
                }
            }
            if(onPick==null && s.prefs.contains("cast."+lib.region.slug) && s.side=="身体")
                TextButton({more=false;s.loadCast()},Modifier.padding(horizontal=12.dp),enabled=!s.loading){Label("打开组合")}
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton({filter="全部";ability="不限能力";school="全部";variant="全部";search=""}){Label("重置")}
                FilledTonalButton({more=false},Modifier.weight(1f),colors=ButtonDefaults.filledTonalButtonColors(
                    containerColor=c.primary,contentColor=c.onPrimary)){Label("完成 · "+rows.size)}
            }
        }
    }
}

private val actionNames=mapOf(
    "Idle" to "待机","Stand" to "站立","Move" to "移动","Walk" to "行走",
    "Run" to "跑步","Attack" to "攻击","Reload" to "换弹","Skill" to "技能",
    "Damage" to "受击","Stun" to "眩晕","Victory" to "胜利","VictoryInteraction" to "联合胜利",
    "Death" to "倒下","Defeat" to "失败","Retreat" to "撤退","Start" to "登场",
    "Formation" to "编队","Pickup" to "提起","Release" to "放下","Touch" to "触摸",
    "CafeIdle" to "咖啡厅待机","CafeWalk" to "咖啡厅行走","Cafe" to "咖啡厅","Furniture" to "家具互动",
    "Interaction" to "互动","Weapon" to "武器","Cutscene" to "剧情","Jump" to "跳跃",
    "Sleep" to "睡眠","Sit" to "坐下","Event" to "活动","End" to "结束",
    "Unclassified" to "特殊"
)

internal fun motionKind(clip:JSONObject):String {
    val name=clip.getString("name")
    return if(name.endsWith("_Stand",true))"站立" else actionNames[clip.getString("category")]?:"特殊"
}

private fun motionTitle(clip:JSONObject,type:String):String {
    val raw=clip.getString("name")
    val name=raw.removeSuffix("_Random")
    val action=when {
        name.endsWith("Formation_Idle")->"编队待机"
        name.endsWith("Formation_Pickup")->"编队提起"
        name.endsWith("Cafe_Reaction")->"咖啡厅触摸"
        name.endsWith("Tactical_Start")->"战术登场"
        name.endsWith("BattleReady")->"战斗准备"
        name.endsWith("_Callsign")->"呼号"
        name.endsWith("_Dying_Ing",true)->"濒死"
        name.endsWith("_Panic")->"惊慌"
        name.contains("_Cutin",true)->"EX 特写"
        type=="技能" && name.contains("_Ex",true)->"EX 技能"
        name.contains("_Public")->"普通技能"
        name.contains("FX_ANIM_")->"特效"
        else->type
    }
    val phase=when {
        name.contains("_End_") || name.endsWith("_End")->"结束"
        name.endsWith("_Start") && type!="登场"->"开始"
        name.endsWith("_Ing",true) && action!="濒死"->"持续"
        name.endsWith("_Delay")->"延迟"
        else->""
    }
    return buildString {
        append(action)
        if(type=="技能" || type=="剧情" || type=="互动"){
            val number=name.takeLastWhile {it.isDigit()}
            if(number.isNotEmpty())append(" ").append(number)
        }
        if(name.contains("_Kneel"))append(" · 跪姿")
        if(name.contains("_Stand") && action!="站立")append(" · 站姿")
        if(phase.isNotEmpty())append(" · ").append(phase)
        if(raw!=name)append(" · 随机")
    }
}

@Composable internal fun ActionPane(s:PhoneStudio,lib:MobileIndex) {
    val r=s.role
    val labels=LocalLabels.current
    var filter by rememberSaveable(r.source) {mutableStateOf("全部")}
    var search by rememberSaveable(r.source) {mutableStateOf("")}
    var next by rememberSaveable(r.source) {mutableStateOf(false)}
    var all by rememberSaveable(r.source) {mutableStateOf(r.source !in lib.actors)}
    val cross=(all || search.isNotBlank()) && !next
    val focus=LocalFocusManager.current
    val sources=remember(lib,cross,r.source) {
        if(cross)lib.actors.keys.filter {lib.actions[it]?.isNotEmpty()==true} else listOf(r.source)
    }
    val categories=remember(sources){
        val available=sources.flatMap {lib.actions[it].orEmpty()}.mapTo(hashSetOf()) {motionKind(lib.clips.getValue(it))}
        listOf("全部")+actionNames.values.filter {it in available}
    }
    val rows=remember(search,sources,filter,s.language) {
        val words=search.trim().split(' ').filter {it.isNotEmpty()}
        buildList {
            for(source in sources) {
                val actor=lib.actors[source]?:continue
                val keys=actor.optString("names")+" "+actor.optString("alias")+" "+actor.optString("code")+" "+source
                val query=words.filterNot {keys.contains(it,true)}
                for(id in lib.actions[source].orEmpty()){
                    val clip=lib.clips.getValue(id)
                    val type=motionKind(clip)
                    if(filter!="全部" && filter!=type)continue
                    val pair=source to id
                    if(query.all {q->clip.getString("name").contains(q,true) || lib.labels[pair]?.contains(q,true)==true ||
                        labels.text(type).contains(q,true) || clip.getString("category").contains(q,true) ||
                        labels.text(motionTitle(clip,type)).contains(q,true)})add(pair)
                }
            }
        }
    }
    fun play(source:Int,id:Int) {
        if(s.loading)return
        focus.clearFocus()
        val motion=if(next && source==r.source)r.copy(next=id)
            else r.copy(body=r.body.takeIf {it in lib.actors}?:source,source=source,clip=id,next=0)
        if(s.editable)s.role=motion else s.solo(motion)
        s.open(if(next)s.now else 0f,true)
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)){
        StudioSearch(search,{search=it},"搜索所有角色和动作",Modifier.padding(horizontal=12.dp))
        key(search,filter,all,r.source){LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            item {
                ChoiceLine(categories,filter,12.dp){filter=it}
            }
            item {
                ChipRow(5.dp){
                    Chip("当前来源",{next=false;all=false;filter="全部";search=""},!cross && !next,enabled=r.source in lib.actors)
                    Chip("全部角色",{next=false;all=true;filter="全部"},cross)
                    if(r.clip!=0)Chip("过渡到",{next=true;all=false;filter="全部"},next)
                    if(r.next!=0)Chip("取消过渡",{s.role=r.copy(next=0);s.open()})
                }
            }
            if(rows.isEmpty())item {Label("没有匹配的动作",Modifier.padding(horizontal=12.dp),style=studioType.bodySmall)}
            items(rows){(source,id)->
                val clip=lib.clips.getValue(id)
                val action=labels.text(motionTitle(clip,motionKind(clip)))
                val title=if(cross)action+" · "+s.actorName(source) else action
                val code=lib.labels[source to id]?:clip.getString("name")
                StudioItem(title,code+" · %.2f s".format(clip.optDouble("duration")),
                    r.source==source && id==(if(next)r.next else r.clip),{play(source,id)},Modifier.padding(horizontal=12.dp))
            }
        }}
    }
}

@Composable internal fun CutPane(s:PhoneStudio,lib:MobileIndex) {
    var filter by rememberSaveable {mutableStateOf("")}
    var count by rememberSaveable {mutableStateOf("全部")}
    val focus=LocalFocusManager.current
    val rows=remember(lib,filter,count,s.language){
        lib.ex.filter {e->
            val id=e.getInt("root")
            val n=e.getJSONArray("roles").length()
            (count=="全部" || (count=="单人")== (n==1)) &&
                (e.optString("name").contains(filter,true) || s.actorName(id).contains(filter,true) ||
                    lib.actors[id]?.optString("alias")?.contains(filter,true)==true)
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)){
        StudioSearch(filter,{filter=it},"搜索 EX",Modifier.padding(horizontal=12.dp))
        val current=s.cut
        key(filter,count){LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            item {ChoiceLine(listOf("全部","单人","多人"),count,12.dp){count=it}}
            if(current!=null)item {Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
                val source=current.getInt("root")
                val skills=lib.battles(current)
                ChipRow(5.dp){
                    Chip("原始阵容",{s.openCut(current)})
                    if(s.skill in skills){
                        Chip("EX 连播",{s.afterEx=!s.afterEx;s.open()},s.afterEx,enabled=!s.loading)
                        Chip("战斗动作",{s.solo(s.cast.first().copy(clip=s.skill));s.open(0f,true)},enabled=!s.loading)
                    }
                }
                if(skills.size>1)ChipRow(5.dp){
                    for(id in skills){
                        val label=lib.labels[source to id]?:lib.clips.getValue(id).getString("name")
                        Chip(label,{s.skill=id;if(s.afterEx)s.open()},id==s.skill,enabled=!s.loading)
                    }
                }
            }}
            if(rows.isEmpty())item {Label(if(lib.ex.isEmpty())"暂未匹配本机的演出适配数据" else "没有匹配的动作",Modifier.padding(horizontal=12.dp),style=studioType.bodySmall)}
            items(rows){ex->
                val id=ex.getInt("root")
                StudioItem(s.actorName(id),ex.getString("name")+" · "+ex.getJSONArray("roles").length()+" 人",s.cut===ex,{
                    focus.clearFocus()
                    s.openCut(ex,carry=s.role.takeIf {it.body in lib.actors && !s.fixed})
                },Modifier.padding(horizontal=12.dp),portrait={
                    GamePortrait(s,id,Modifier.size(52.dp,44.dp))
                    Spacer(Modifier.width(9.dp))
                })
            }
        }}
    }
}

@Composable internal fun EmptyCast(s:PhoneStudio) {
    Column(Modifier.fillMaxSize().padding(12.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
        Label(if(s.fixed)"固定演员 · 原始阵容" else "选择模型 A",style=studioType.titleSmall)
        TextButton({s.browse("角色")}){Label("选择角色")}
        if(s.index!=null && s.prefs.contains("cast."+s.region.slug))
            TextButton(s::loadCast,enabled=!s.loading){Label("打开组合")}
    }
}

@Composable private fun CastActions(s:PhoneStudio) {
    var menu by remember {mutableStateOf("")}
    val r=s.role
    val view=LocalView.current
    ChipRow{
        if(s.canUndo)Chip("撤销",{s.undo();view.studioConfirm()},enabled=!s.loading,icon=Mark.UNDO)
        for(reset in listOf(true,false)){
            val name=if(reset)"恢复原配" else "随机组合"
            fun current(){
                menu=""
                if(reset){
                    s.editRole(CastRole(r.source).at(r))
                    s.open()
                }else s.randomCast()
            }
            Box {
                Chip(LocalLabels.current.text(name)+if(s.hasSeats)"  ▾" else "",{if(s.hasSeats)menu=name else current()},enabled=!s.loading)
                DropdownMenu(menu==name,{menu=""}){
                    DropdownMenuItem(text={Label(name)},onClick={current()})
                    DropdownMenuItem(text={Label(if(reset)"恢复阵容" else "全员随机")},onClick={
                        menu=""
                        when {
                            !reset->s.randomSeats()
                            s.cut!=null->s.openCut(s.cut!!,true)
                            s.stage!=null->s.openStage(s.stage!!,s.segment,true)
                            s.group!=null->s.openGroup(s.group!!,true)
                        }
                    })
                }
            }
        }
        if(s.hasSeats){
            val locked=s.seat in s.lockedSeats
            Chip("锁定席位",{
                s.lockedSeats=if(locked)s.lockedSeats-s.seat else s.lockedSeats+s.seat
                view.studioTick()
            },locked)
            if(!locked && s.index?.actors?.containsKey(r.body)==true && s.cast.size>1)Box {
                Chip("交换席位",{menu="交换席位"})
                DropdownMenu(menu=="交换席位",{menu=""}){
                    s.cast.forEachIndexed {i,other->
                        if(s.seat!=i && i !in s.lockedSeats && s.index?.actors?.containsKey(other.body)==true)
                            DropdownMenuItem(text={Text("${i+1} · "+s.actorName(other.body))},onClick={menu="";s.swapSeat(i)})
                    }
                }
            }
        }
        Chip("镜头复位",{s.control("camera")})
    }
}

@Composable internal fun CastPane(s:PhoneStudio) {
    val r=s.role
    val view=LocalView.current
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val portrait=LocalPortrait.current
    val head=r.head.takeIf {it!=0}?:r.body
    val face=s.seatParts.getOrNull(s.seat)
    val rows=face?.optInt("mouthRows")?:0
    val cols=face?.optInt("mouthCols")?:0
    val parts=listOf("身体" to r.body,"头部" to head,"武器" to r.weapon,"光环" to r.halo,
        "眼睛" to (r.eyeSource.takeIf {it!=0}?:head),"口型" to (r.mouthSource.takeIf {it!=0}?:head))
    fun change(role:CastRole){if(!s.loading){s.editRole(role);s.open()}}
    Column(Modifier.fillMaxSize()){
        SwitchTabs(listOf("演员部件","高级调整"),if(s.advanced)"高级调整" else "演员部件"){s.advanced=it=="高级调整"}
        key(s.advanced,s.seat){
            val list=rememberLazyListState()
            if(portrait && s.advanced && WindowInsets.ime.getBottom(LocalDensity.current)>0){
                DisposableEffect(list){
                    val offset=list.firstVisibleItemScrollOffset
                    onDispose {list.requestScrollToItem(0,offset)}
                }
            }
            LazyColumn(Modifier.weight(1f),state=list,contentPadding=PaddingValues(vertical=10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(s.advanced){
                item {Box(Modifier.padding(horizontal=12.dp)){AdvancedRig(s)}}
                return@LazyColumn
            }
            item {CastActions(s)}
            for(pair in parts.chunked(if(portrait)2 else 1))item {
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for((name,source) in pair){
                        val id=source.takeIf {it!=0}?:r.body
                        val lock=name in s.locks
                        val hidden=name=="武器" && r.hideWeapon || name=="光环" && r.hideHalo
                        Row(Modifier.weight(1f).heightIn(min=62.dp).alpha(if(hidden).52f else 1f).clip(studioShapes.medium)
                            .background(c.surface),
                            verticalAlignment=Alignment.CenterVertically){
                            Row(Modifier.weight(1f).heightIn(min=62.dp).clickable(enabled=!s.loading){
                                s.browse("角色",name,true)
                            }.padding(start=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                                GamePortrait(s,id,Modifier.size(36.dp))
                                Column(Modifier.weight(1f)){
                                    Label(name,style=studioType.titleSmall,maxLines=1)
                                    Text(if(hidden)labels.text("已隐藏") else s.actorName(id),color=c.onSurfaceVariant,
                                        style=studioType.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                            }
                            IconButton({
                                s.locks=if(lock)s.locks-name else s.locks+name
                                view.studioTick()
                            },Modifier.size(44.dp)){
                                Icon(Icons.Default.Lock,labels.text(if(lock)"解锁" else "锁定")+" · "+labels.text(name),
                                    Modifier.size(28.dp).background(if(lock)c.primaryContainer else Color.Transparent,CircleShape)
                                        .padding(if(lock)6.dp else 7.dp),tint=if(lock)c.primary else c.onSurface.copy(alpha=.22f))
                            }
                        }
                    }
                }
            }
            item {ChipRow{
                Chip("隐藏武器",{change(r.copy(hideWeapon=!r.hideWeapon))},r.hideWeapon)
                Chip("动作武器",{change(r.copy(weapon=r.source,hideWeapon=false))},r.weapon==r.source)
                Chip("隐藏光环",{change(r.copy(hideHalo=!r.hideHalo))},r.hideHalo)
                Chip("动作来源",{s.browse("角色","动作来源")})
            }}
            if(r.prop!=0)item {Chip("卸下道具 · "+s.actorName(r.prop),s::unmount,enabled=!s.loading,modifier=Modifier.padding(horizontal=12.dp))}
            if(rows>0 && cols>0)item {
                var row by rememberSaveable(r.body,r.head,r.mouthSource,rows){mutableIntStateOf((r.mouth/100).coerceIn(0,rows-1))}
                Column(Modifier.padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                        Label("表情",Modifier.weight(1f),style=studioType.titleSmall)
                        Chip("自动",{change(r.copy(mouth=-1))},r.mouth<0)
                        Row(Modifier.background(c.surface,CircleShape),verticalAlignment=Alignment.CenterVertically){
                            IconButton({row=(row+rows-1)%rows},Modifier.size(40.dp).semantics {contentDescription=labels.text("上一组表情")}){
                                Box(Modifier.scale(-1f,1f)){Glyph(Mark.NEXT,c.primary,17.dp)}
                            }
                            Text("${row+1}/$rows",style=studioType.labelLarge,color=c.onSurface)
                            IconButton({row=(row+1)%rows},Modifier.size(40.dp).semantics {contentDescription=labels.text("下一组表情")}){
                                Glyph(Mark.NEXT,c.primary,17.dp)
                            }
                        }
                    }
                    repeat((cols+3)/4){y->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            repeat(minOf(4,cols-y*4)){x->
                                val tile=row*100+y*4+x
                                Chip(tile.toString(),{change(r.copy(mouth=tile))},r.mouth==tile,
                                    enabled=!s.loading,modifier=Modifier.weight(1f).height(48.dp))
                            }
                        }
                    }
                }
            }
            if(s.group!=null)item {Box(Modifier.padding(horizontal=12.dp)){Placement(s)}}
            item {ChipRow{
                if(s.imports.isEmpty())Chip("保存组合",s::saveCast,enabled=!s.loading)
                Chip("打开组合",s::loadCast,enabled=!s.loading)
            }}
            item("pieces"){
                val defaults=remember(s.seatParts,s.seat){s.defaultHiddenParts}
                val nodes=remember(s.seatParts,s.seat){s.parts}
                Box(Modifier.padding(horizontal=12.dp)){
                    InsetGroup(verticalPadding=3.dp,spacing=0.dp){
                        StudioSwitchRow("动态骨骼",s.dynamics){if(!s.loading){s.dynamics=it;s.open()}}
                        for(node in nodes)key(node){
                            HorizontalDivider(Modifier.padding(start=12.dp),thickness=.5.dp,color=c.outlineVariant)
                            val visible=if(node in defaults)node in r.shown else node !in r.hidden
                            StudioSwitchRow(node,visible){s.setPiece(node,it)}
                        }
                    }
                }
            }
        }}
    }
}

@Composable internal fun StagePane(s:PhoneStudio,lib:MobileIndex) {
    var query by remember {mutableStateOf("")}
    var onlyCast by remember {mutableStateOf(false)}
    Column(Modifier.padding(vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        StudioSearch(query,{query=it},"搜索三维演出",Modifier.padding(horizontal=12.dp))
        if(lib.scenes.isEmpty())Label("暂未匹配本机的演出适配数据",Modifier.padding(horizontal=12.dp),style=studioType.bodySmall)
        ChipRow{
            Chip("全部 · "+lib.scenes.size,{onlyCast=false},!onlyCast)
            Chip("可换人 · "+lib.scenes.count{it.items("roles").isNotEmpty()},{onlyCast=true},onlyCast)
        }
        s.stage?.let { active->
            val cuts=active.items("parts")
            if(cuts.isNotEmpty())ChipRow(5.dp){
                Chip("完整场次",{s.openStage(active)},s.segment<0)
                cuts.forEachIndexed {i,_ -> Chip("分段 ${i+1}",{s.openStage(active,i)},s.segment==i)}
            }
        }
        LazyColumn(contentPadding=PaddingValues(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            items(lib.scenes.filter { a->
                (!onlyCast || a.items("roles").isNotEmpty()) && (a.optString("names")+a.getString("name")+a.id()).contains(query,true)
            }){a->
                val n=a.items("roles").size
                val title=a.title(s.language).removePrefix("Timeline_").replace('_',' ')
                val extra=if(a.has("bindings"))" · 原始剪辑" else if(a.has("shots"))" · 独立分镜" else ""
                StudioItem(title,"%.1f s".format(a.getDouble("duration"))+" · "+(if(n==0)"固定演员 · 原始阵容" else "$n 人")+extra,
                    a===s.stage,{s.openStage(a)})
            }
        }
    }
}
