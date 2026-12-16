package io.github.kivotos.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal val recastSections=linkedMapOf(
    "剧情" to listOf("performances","takes","aliases"),
    "结算" to listOf("groups","joint"),
    "动作" to listOf("formation","idle","character","game","gesture","field","undercover","npc",
        "lobby","cafe","furniture","ride","ex","battle","model"),
    "同台" to listOf("takes","joint","formation","idle","character","game","gesture","field","undercover","npc","lobby","cafe"),
)
private val categoryTitles=mapOf(
    "performances" to "演出场次","takes" to "单人动作","aliases" to "模型内置剧情","groups" to "多人结算",
    "joint" to "单人结算","formation" to "编队提起","idle" to "编队待机","character" to "角色动作","game" to "小游戏",
    "gesture" to "猜拳","field" to "地图动作","undercover" to "潜入行动","npc" to "NPC 动作","lobby" to "大厅动作",
    "cafe" to "咖啡厅动作","furniture" to "家具互动","ride" to "载具协同","ex" to "EX 特写",
    "battle" to "技能施放","model" to "模型内置动作",
)

/** Survives closing the library and display rotation. No Bitmaps or game data. */
internal class RecastShelf {
    var section by mutableStateOf("剧情")
    var category by mutableStateOf("performances")
    var query by mutableStateOf("")
    var keep by mutableStateOf(false)
    var chain by mutableStateOf(false)
    var editing by mutableIntStateOf(-1)
    var background by mutableStateOf(true)
    var director by mutableStateOf(true)
    val lineup=mutableStateListOf<String>()
    fun select(tab:String,group:String=recastSections.getValue(tab).first()){
        if(section!=tab)editing=-1
        section=tab;category=group;query=""
    }
    fun move(at:Int,delta:Int) {
        editing=-1
        val next=at+delta
        if(at in lineup.indices && next in lineup.indices)lineup.add(next,lineup.removeAt(at))
    }
}

private val chainStart=Regex("_start(?:_|$)",RegexOption.IGNORE_CASE)
private fun StudioLabels.recastSeat(role:String):String=when {
    role=="main"->text("主角")
    role.startsWith("partner")->text("搭档")+" "+role.removePrefix("partner")
    role.startsWith("seat")->role.removePrefix("seat")
    else->roleName(role)
}

private data class RecastRow(
    val id:String,val title:String,val detail:String,val availableText:String="",
) {
    val search by lazy { normalizeRecast("$title $detail $id $availableText") }
}

private fun recastRows(studio:ResourceModel,index:RecastIndex,category:String,labels:StudioLabels):List<RecastRow> {
    val lang=labels.language
    val web=studio.web
    fun group(s:RecastShow):RecastRow {
        val actors=s.screenSeats().joinToString(" / "){
            if(s.story)labels.roleName(it.role) else labels.actorName(it.original.ifBlank {it.role})
        }
        val badge=when(s.badge){"supplemental"->"同章补配";"suggested","approximate"->"估算站位";else->""}
        return RecastRow(s.id,s.title(lang),listOf(actors,"${s.seconds} s",labels.text(badge)).filter {it.isNotEmpty()}.joinToString(" · "),s.name)
    }
    return when(category) {
        "performances"->index.shows.filter {it.story}.map(::group)
        "groups"->index.shows.filterNot {it.story}.map(::group)+web.combinations.map {c->
            val members=c.getJSONArray("members")
            val detail=(0 until members.length()).joinToString(" / "){members.getJSONObject(it).getString("model").removeSuffix(".glb")}
            RecastRow("combo/"+c.getString("id"),c.getJSONObject("title").optString(lang,c.getString("id")),detail)
        }
        "ride"->rideClips.map {RecastRow("combo/$it",it,labels.text("载具协同"))}
        "furniture"->web.cafeCatalog.flatMap {f->
            val rows=f.getJSONArray("motions")
            val windows=f.cafeWindows()
            val labelsByRow=List(rows.length()){i->
                val row=rows.getJSONObject(i)
                CafeTakeLabel(1+windows.party(windows[i]).size,row.getString("clip"),row.getDouble("start"))
            }.cafeTakeLabels()
            List(rows.length()){i->
                val motion=rows.getJSONObject(i)
                RecastRow("furniture/"+f.getString("id")+"/$i",f.getJSONObject("names").optString(lang),
                    labelsByRow[i],motion.optString("student"))
            }
        }
        "ex","battle"->web.students.flatMap {donor->
            exEntries(donor,if(category=="ex")"cutins" else "battles").mapIndexed {n,clip->
                RecastRow(category+"/"+donor.getString("id")+"/$n",labels.studentName(donor),
                    clip.getString("source"),donor.optString("dev"))
            }
        }
        else->index.byCategory[category].orEmpty().map {take->
            val key=take.actor.ifBlank {take.rig}
            RecastRow(take.id,if(take.category=="takes")labels.roleName(take.rig) else labels.roleName(key),take.name+
                if(take.seconds>0f)" · ${take.seconds} s" else "",take.rig+" "+take.source+" "+take.driver)
        }
    }
}

@Composable private fun RecastStrip(content:@Composable RowScope.()->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical=2.dp),
        horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically,content=content)
}

@Composable internal fun RecastPanel(
    studio:ResourceModel,open:(String)->Unit,played:()->Unit,seek:(Float)->Unit,
    view:(String)->Unit,seconds:()->Float,trim:()->ClosedFloatingPointRange<Float>,pickupPlay:()->Unit,launchUnity:()->Unit,
) {
    val shelf=studio.recastShelf
    val labels=LocalLabels.current
    val section=shelf.section;val category=shelf.category
    val lineup=section=="同台"
    val selected=studio.recastRequest
    val query=shelf.query
    val indexState by produceState<Result<RecastIndex>?>(null,studio) {
        value=withContext(Dispatchers.IO){runCatching {studio.recastIndex}}
    }
    val index=indexState?.getOrNull()
    if(index==null){
        if(indexState==null)LinearProgressIndicator(Modifier.fillMaxWidth()) else Label("换演目录暂不可用")
        return
    }
    val state by key(category,labels){produceState<Result<List<RecastRow>>?>(null,studio,category,labels) {
        value=null
        value=withContext(Dispatchers.Default){runCatching {recastRows(studio,index,category,labels)}}
    }}
    val entries=state?.getOrNull().orEmpty()
    val canChain=remember(index,section,category) {
        !lineup && (section=="动作" || category=="joint") &&
            index.byCategory[category].orEmpty().any {chainStart.containsMatchIn(it.name)}
    }
    val liveStory=remember(selected,index) {
        selected!=null && (!selected.chain || selected.id==RECAST_LINEUP || selected.id in index.byShow) &&
            index.wantsStorySet(selected.id,selected.lineup,null,true)
    }
    val liveCamera=studio.slots.any {it.recast!=null && it.playback?.animation is RecastCameraTrack}
    val results by key(category,query){produceState<List<RecastRow>>(emptyList(),entries,query) {
        val term=normalizeRecast(query)
        value=emptyList()
        value=if(term.isEmpty())entries else withContext(Dispatchers.Default) {entries.filter {term in it.search}}
    }}
    fun ready():Boolean {
        if(studio.active==null || !studio.connected){open("资源");return false}
        return studio.canSelect
    }
    fun play(id:String) {
        if(!ready())return
        val order=if(id==RECAST_LINEUP)shelf.lineup.toList() else emptyList()
        val prior=selected?.copy(includeBackground=studio.recastBackgroundRequested)
        val backdrop=index.wantsStorySet(id,order,prior,shelf.background)
        studio.playRecast(RecastRequest(id,shelf.keep,order,
            chain=canChain && shelf.chain,useCamera=category=="ex" || shelf.director,includeBackground=backdrop,language=labels.language),
            {shelf.background=true;played()},launchUnity)
    }
    fun choose(item:RecastRow) {
        if(!lineup){play(item.id);return}
        if(index.byId.containsKey(item.id)){
            if(shelf.editing in shelf.lineup.indices)shelf.lineup[shelf.editing]=item.id
            else if(shelf.lineup.size<4)shelf.lineup+=item.id
            shelf.editing=-1
        }
    }
    fun jump(n:Int,inspect:String?=null) {
        val slot=studio.slots[n]
        val motion=slot.playback?.animation
        val span=trim()
        val next=when(motion){
            is RecastTrack->motion.jumpWithin(seconds(),span.start,span.endInclusive)
            is CafeTrack->motion.jumpWithin(seconds(),span.start,span.endInclusive)
            else->seconds().coerceIn(span.start,span.endInclusive)
        }
        if(next==null){studio.status("裁剪范围内没有该角色的片段。");return}
        studio.changeSlot(n)
        seek(next)
        if(inspect!=null){studio.recastCamera(false);view(inspect)}
    }
    val list=rememberLazyListState()
    LaunchedEffect(section,category,query,selected){list.scrollToItem(0)}
    val c=MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal=9.dp,vertical=4.dp)) {
        RecastStrip {
            for(tab in recastSections.keys)Chip(tab,{if(tab!=section)shelf.select(tab)},section==tab)
        }
        // Keep the main navigation anchored, but allow all subcontrols to scroll
        // together on a short landscape phone and when the IME is visible.
        LazyColumn(Modifier.fillMaxWidth().weight(1f),state=list,verticalArrangement=Arrangement.spacedBy(4.dp)){
            item(key="categories"){
                RecastStrip {
                    for(k in recastSections.getValue(section))FilterPill(categoryTitles.getValue(k),category==k){
                        if(k!=category)shelf.select(section,k)
                    }
                }
            }
            item(key="filter") {
                StudioSearch(query,{shelf.query=it},"搜索场景、角色或动作…")
            }
            item(key="cast") {
                RecastStrip {
                    Chip("原阵容",{shelf.keep=false},!shelf.keep)
                    Chip("沿用选角",{shelf.keep=true},shelf.keep)
                    if(canChain)Chip("衔接后续动作",{shelf.chain=!shelf.chain},shelf.chain)
                    if(category in setOf("performances","takes","aliases")){
                        Chip("原始镜头",{shelf.director=true},shelf.director)
                        Chip("自由镜头",{shelf.director=false},!shelf.director)
                        if(!liveStory)Chip("背景",{shelf.background=!shelf.background},shelf.background)
                    }
                }
                if(category=="ex" || category=="battle"){
                    val route=exPlayback(category=="ex",category=="battle",BuildConfig.HAS_UNITY_PLAYER,true)
                    Label(route.menuLabel(catalog=true),style=MaterialTheme.typography.labelSmall)
                }
                if(shelf.keep)Label("优先保留相同角色，其余按画面顺序分配。单人动作使用当前角色。",style=MaterialTheme.typography.labelSmall)
            }
            val session=studio.currentSlot.pickup?.takeIf {studio.slots.size==1 && it.active}
            if(session!=null && !studio.busy && category=="formation"){
                item(key="pickup"){PickupControls(session,pickupPlay)}
            }
            if(lineup){
                item(key="selected-lineup"){
                    Label("选 1 至 4 个动作。同一镜头或同一组结算会自动匹配站位。",style=MaterialTheme.typography.labelSmall)
                    val selectedGroup=index.matchedGroup(shelf.lineup.mapNotNull(index.byId::get))
                    Text(selectedGroup?.title(labels.language) ?: labels.text("自由同台"),style=MaterialTheme.typography.titleSmall)
                }
                items(shelf.lineup.size){i->
                    val selectedId=shelf.lineup[i]
                    Column {
                        Text("${i+1} · "+index.byId.getValue(selectedId).name,style=MaterialTheme.typography.labelMedium)
                        RecastStrip {
                            Chip(if(shelf.editing==i)"取消替换" else "替换片段",{
                                shelf.editing=if(shelf.editing==i)-1 else i
                            },shelf.editing==i)
                            Chip("上移",{shelf.move(i,-1)},enabled=i>0)
                            Chip("下移",{shelf.move(i,1)},enabled=i<shelf.lineup.lastIndex)
                            Chip("移除片段",{shelf.editing=-1;shelf.lineup.removeAt(i)})
                        }
                    }
                }
                item(key="play-lineup"){
                    Chip("同台播放",{play(RECAST_LINEUP)},enabled=studio.canSelect && shelf.lineup.isNotEmpty(),
                        modifier=Modifier.fillMaxWidth())
                }
            }
            if(selected!=null && (!lineup || selected.id==RECAST_LINEUP)) {
                item(key="now"){
                    Label("当前演出",style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold)
                    val position=results.indexOfFirst {it.id==selected.id}
                    if(liveCamera && studio.slots.size==1 && selected.useCamera)
                        Label("原镜头可能对准未载入的另一位角色。",style=MaterialTheme.typography.labelSmall)
                    RecastStrip {
                        if(liveStory){
                            val shown=studio.recastBackdrop?.visible==true
                            Chip("背景",{studio.recastBackground(!shown)},shown,!studio.busy)
                        }
                        if(liveCamera){
                            Chip("演出镜头",{shelf.director=true;studio.recastCamera(true);view("正面")},
                                selected.useCamera,!studio.busy)
                        }
                        if(position>=0)Chip("上一个演出",{choose(results[position-1])},enabled=position>0 && studio.canSelect)
                        Chip("重新播放",{if(ready())studio.playRecast(selected.copy(keepCast=true,language=labels.language,includeBackground=studio.recastBackgroundRequested),played,launchUnity)},enabled=studio.canSelect)
                        if(position>=0)Chip("下一个演出",{choose(results[position+1])},enabled=position<results.lastIndex && studio.canSelect)
                    }
                }
                items(studio.slots.size){n->
                    val slot=studio.slots[n];val role=slot.recast
                    if(role!=null){
                        val t=slot.playback?.animation
                        val actor=labels.actorName(slot.actor)
                        val changed=role.originalKey.isNotEmpty() &&
                            (role.originalKey!=slot.actor?.key || slot.actor?.origin==cafeImported)
                        Text(labels.recastSeat(role.role)+" · "+actor,style=MaterialTheme.typography.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(changed)Text(labels.text("原角色")+" · "+labels.actorName(role.originalKey),
                            style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                        RecastStrip {
                            Chip("换角色",{studio.changeSlot(n);open("A")},n==studio.slotIndex,!studio.busy)
                            Chip("还原",{studio.restoreRecast(n)},enabled=!studio.busy && changed)
                            when(t){
                                is RecastTrack->Chip("跳到出场",{jump(n)},t.partAt(seconds())!=null,!studio.busy)
                                is CafeTrack->Chip("跳到出场",{jump(n)},t.activeAt(seconds()),!studio.busy)
                                else->Unit
                            }
                            if(studio.currentSlot.recast!=null && studio.slotIndex!=n)Chip("互换角色",{studio.exchangeRecast(studio.slotIndex,n)},enabled=!studio.busy)
                        }
                    }
                }
                item(key="view"){
                    RecastStrip {
                        if(studio.slots.any {it.playback?.animation is RecastCameraTrack})Chip("原始镜头",{
                            studio.recastCamera(true);view(if(studio.slots.size>1)"合照" else "正面")
                        },enabled=!studio.busy)
                        Chip("角色跟拍",{jump(studio.slotIndex,"角色跟拍")},enabled=!studio.busy)
                        Chip("自由镜头",{studio.recastCamera(false);view(if(studio.slots.size>1)"合照" else "正面")},enabled=!studio.busy)
                        Chip("全身检查",{jump(studio.slotIndex,"全身检查")},enabled=!studio.busy)
                        Chip("面部特写",{jump(studio.slotIndex,"面部")},enabled=!studio.busy)
                        Chip("返回演出",{
                            studio.recastCamera(true)
                            view(if(selected.id.startsWith("furniture/"))cafeCamera(studio.slots.first().clipName)
                                else if(studio.slots.size>1)"合照" else "正面")
                        },enabled=!studio.busy)
                    }
                }
            }
            item(key="count"){
                if(state==null || studio.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(studio.busy)RecastStrip {Chip("取消加载",studio::cancelLoad);Label(studio.message,style=MaterialTheme.typography.labelSmall)}
                when {
                    state?.isFailure==true->Label("目录加载失败，请重试。")
                    results.isEmpty() && state!=null->Label("没有匹配的演出")
                    else->Text("${results.size} / ${entries.size}  ·  "+labels.text("菜单时长仅供参考，以本机资源为准。"),
                        style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
                }
            }
            items(results,key={"row/"+it.id}){row->
                val chosen=selected?.id==row.id
                Column(Modifier.fillMaxWidth().background(if(chosen)c.primaryContainer else c.surfaceContainerLow,MaterialTheme.shapes.small)
                    .clickable(enabled=studio.canSelect && (!lineup || shelf.lineup.size<4 || shelf.editing in shelf.lineup.indices)){choose(row)}.padding(9.dp)){
                    Text(row.title,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(row.detail,style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis,color=c.onSurfaceVariant)
                }
            }
        }
    }
}
