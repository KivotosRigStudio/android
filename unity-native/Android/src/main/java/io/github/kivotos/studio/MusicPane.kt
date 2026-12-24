package io.github.kivotos.studio

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

@Composable private fun Options(content:@Composable ColumnScope.(dismiss:()->Unit)->Unit){
    val c=MaterialTheme.colorScheme
    val desc=LocalLabels.current.text("更多")
    var expanded by remember {mutableStateOf(false)}
    Box {
        IconButton({expanded=true},Modifier.size(36.dp).semantics {contentDescription=desc}){
            Row(horizontalArrangement=Arrangement.spacedBy(3.dp)){
                repeat(3){Spacer(Modifier.size(3.dp).background(c.onSurfaceVariant,CircleShape))}
            }
        }
        DropdownMenu(expanded,{expanded=false},shape=studioShapes.medium,containerColor=c.surface){
            content{expanded=false}
        }
    }
}

@Composable private fun SheetButton(title:String,enabled:Boolean=true,destructive:Boolean=false,click:()->Unit){
    val c=MaterialTheme.colorScheme
    Button(click,Modifier.fillMaxWidth().height(46.dp),enabled=enabled,shape=studioShapes.medium,
        colors=ButtonDefaults.buttonColors(containerColor=if(destructive)c.error else c.primary,contentColor=c.onPrimary)){
        Label(title,style=studioType.titleSmall)
    }
}

@Composable private fun QueueSheet(m:PhoneMusic,dismiss:()->Unit) {
    val order=m.order?:return
    val c=MaterialTheme.colorScheme
    WorkSheet("待播队列 · ${order.following} 首",dismiss,fraction=.69f){
        Column(Modifier.padding(horizontal=12.dp)){
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
                items(order.following){offset->
                    val index=order.queueIndex+offset
                    val song=order.queue[index]
                    val title=m.catalog.resolve(song)
                    StudioItem(title.title,title.artist+" · "+musicTime(song.getDouble("duration").toFloat()),offset==0,{
                        if(offset==0)m.play(!m.playing) else m.jump(order.jump(index))
                    },portrait={
                        Box(Modifier.width(32.dp),contentAlignment=Alignment.Center){
                            if(offset==0)Icon(painterResource(if(m.playing)R.drawable.studio_play else R.drawable.studio_pause),
                                null,Modifier.size(16.dp),tint=c.primary)
                            else Text(offset.toString(),color=c.onSurfaceVariant,style=studioType.labelMedium)
                        }
                    }){
                        if(offset!=0)ToolButton(Mark.CLOSE,"移出队列",{m.replaceQueue(order.remove(index))},size=38.dp)
                    }
                }
            }
            TextButton({m.replaceQueue(order.clearNext())},Modifier.fillMaxWidth(),enabled=order.following>1){
                Label("清空后续队列")
            }
        }
    }
}

@Composable private fun TimerSheet(m:PhoneMusic,dismiss:()->Unit) {
    WorkSheet("定时关闭",dismiss){
        Box(Modifier.padding(horizontal=12.dp).padding(bottom=14.dp)){
            InsetGroup(verticalPadding=1.dp,spacing=0.dp){
                for(minutes in listOf(0,-1,15,30,60)){
                    if(minutes!=0)HorizontalDivider(Modifier.padding(start=12.dp),thickness=.5.dp)
                    Row(Modifier.fillMaxWidth().height(46.dp).clickable {m.service?.setSleep(minutes);dismiss()},
                        verticalAlignment=Alignment.CenterVertically){
                        Label(when(minutes){0->"关闭";-1->"播完当前曲";else->"$minutes 分钟"},Modifier.weight(1f))
                        if((m.service?.sleepMinutes?:0)==minutes)Icon(Icons.Default.Check,null,tint=MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable private fun PlaylistSheet(m:PhoneMusic,action:String,editing:MusicPlaylist?,song:JSONObject?,
    newWithSong:()->Unit,dismiss:()->Unit){
    val c=MaterialTheme.colorScheme
    val path=song?.trackPath()
    var name by remember(action,editing){mutableStateOf(editing?.name.orEmpty())}
    var checked by remember(path){mutableStateOf(m.playlists.filter {path in it.tracks}.map {it.id}.toSet())}
    fun save(lists:List<MusicPlaylist>){
        if(m.savePlaylists(lists))dismiss()
    }
    WorkSheet(action,dismiss){
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp).padding(bottom=14.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(action=="添加到歌单" && path!=null){
                Text(m.catalog.resolve(song).title,style=studioType.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(m.playlists.isNotEmpty())Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState())){
                    InsetGroup(verticalPadding=3.dp,spacing=0.dp){
                        for(list in m.playlists){
                            val marked=list.id in checked
                            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable {
                                checked=if(marked)checked-list.id else checked+list.id
                            },verticalAlignment=Alignment.CenterVertically){
                                Text(list.name,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                                if(marked)Icon(Icons.Default.Check,null,tint=c.primary)
                            }
                        }
                    }
                }
                TextButton(newWithSong,Modifier.fillMaxWidth()){Label("新建并加入")}
                if(m.playlists.isNotEmpty())SheetButton("完成"){
                    save(m.playlists.map {list->
                        val include=list.id in checked
                        if(include==(path in list.tracks))list
                        else list.edit(tracks=if(include)list.tracks+path else list.tracks-path)
                    })
                }
            }else if(action=="删除歌单" && editing!=null){
                Text(editing.name,style=studioType.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                Label("仅删除歌单，保留本机音乐文件。",style=studioType.bodyMedium)
                SheetButton("确认删除",destructive=true){save(m.playlists-editing)}
            }else {
                BasicTextField(name,{name=it},singleLine=true,cursorBrush=SolidColor(c.primary),
                    textStyle=studioType.bodyLarge.copy(color=c.onSurface),
                    modifier=Modifier.fillMaxWidth().background(c.surface,studioShapes.medium).padding(14.dp),
                    decorationBox={inner->Box{
                        if(name.isBlank())Text(LocalLabels.current.text("歌单名称"),color=c.onSurfaceVariant)
                        inner()
                    }})
                SheetButton(if(editing!=null)"保存" else "创建",enabled=name.isNotBlank()){
                    if(editing==null)save(listOf(MusicPlaylist(name=name.trim(),tracks=listOfNotNull(path)))+m.playlists)
                    else save(m.playlists.map {if(it.id==editing.id)it.edit(name=name) else it})
                }
            }
            if(m.error.isNotEmpty())Label(m.error,style=studioType.bodySmall,maxLines=2)
        }
    }
}

@Composable private fun PlaylistHeader(list:MusicPlaylist,enabled:Boolean,back:()->Unit,play:(MusicMode)->Unit){
    val c=MaterialTheme.colorScheme
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            IconButton(back,Modifier.size(36.dp)){Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft,LocalLabels.current.text("歌单"),tint=c.primary)}
            Text(list.name,Modifier.weight(1f),style=studioType.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Label("${list.tracks.size} 首",style=studioType.bodySmall)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for(shuffle in listOf(false,true)){
                Button({play(if(shuffle)MusicMode.SHUFFLE else MusicMode.LIST)},Modifier.weight(1f).height(43.dp),
                    shape=studioShapes.medium,enabled=enabled,contentPadding=PaddingValues(horizontal=4.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=if(shuffle)c.primaryContainer else c.primary,
                        contentColor=if(shuffle)c.primary else c.onPrimary)){
                    Label(if(shuffle)"随机播放" else "播放全部",style=studioType.titleSmall,maxLines=1)
                }
            }
        }
    }
}

@Composable internal fun MusicPane(s:PhoneStudio,lib:MobileIndex) {
    val m=s.music
    val c=MaterialTheme.colorScheme
    val labels=LocalLabels.current
    val focus=LocalFocusManager.current
    val portrait=LocalPortrait.current
    var search by rememberSaveable {mutableStateOf("")}
    var composer by rememberSaveable {mutableStateOf("全部")}
    var group by rememberSaveable {mutableStateOf("已下载")}
    var previous by rememberSaveable {mutableStateOf("已下载")}
    var opened by rememberSaveable {mutableStateOf("")}
    var sheet by remember(s.musicRequest){mutableStateOf("")}
    var editing by remember {mutableStateOf<MusicPlaylist?>(null)}
    var add by remember {mutableStateOf<JSONObject?>(null)}
    val lists=group=="歌单"
    val detail=m.playlists.firstOrNull {lists && it.id==opened}
    val mixing=group=="混音"
    val composers=group=="已下载" || group=="全部"
    val common=remember {listOf("Mitsukiyo","KARUT","Nor","EmoCosine")}
    val byPath=remember(lib){lib.music.associateBy {it.trackPath()}}
    val keys=remember(lib,m.catalog.language){lib.music.associateWith(m.catalog::searchKey)}
    val rows=remember(keys,search,group,composer,m.favorites,m.recent,detail){
        val query=m.catalog.normalize(search)
        val source=when(group){
            "已下载"->lib.music.filter {it.trackPath() in lib.downloaded}
            "收藏"->lib.music.filter {it.trackPath() in m.favorites}
            "最近"->m.recent.mapNotNull {byPath[it]}
            "歌单"->detail?.tracks.orEmpty().mapNotNull {byPath[it]}
            else->lib.music
        }
        source.filter {song->
            val artist=m.catalog.resolve(song).composer
            val accept=!composers || composer=="全部" || if(composer=="其他")artist !in common else composer==artist
            accept && (lists || keys.getValue(song).contains(query))
        }
    }
    val available=remember(rows){rows.filter {it.trackPath() in lib.downloaded}}
    val track=m.track
    val list=rememberLazyListState()
    fun chooseGroup(name:String){
        focus.clearFocus()
        if(!mixing)previous=group
        if(name=="歌单" && !mixing)opened=""
        if(group!=name)search=""
        group=name
    }
    fun start(song:JSONObject,mode:MusicMode=m.mode){
        focus.clearFocus()
        if(song.trackPath() in lib.downloaded){
            s.activity.requestMusicNotifications()
            if(portrait)s.drawer=2
        }
        m.select(song,available,mode)
    }
    fun dialog(action:String,target:MusicPlaylist?=null,song:JSONObject?=null){
        focus.clearFocus()
        editing=target
        add=song
        sheet=action
    }
    fun exportLists(){
        val name="playlists_"+lib.region.slug+"_"+System.currentTimeMillis()+".json"
        val snapshot=m.playlists
        s.activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO){
                    val bytes=JSONArray(snapshot.map {it.json()}).toString(2).toByteArray(Charsets.UTF_8)
                    s.activity.saveStudioDownload(name,"application/json"){it.write(bytes)}
                }
                m.error=""
                Toast.makeText(s.activity,labels.text("已保存到本机下载")+"\nKivotosStudio/"+name,Toast.LENGTH_LONG).show()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){m.error="歌单导出失败 · "+e.message}
        }
    }
    androidx.activity.compose.BackHandler(detail!=null && sheet.isEmpty()){opened=""}
    LaunchedEffect(group,search,composer,opened){list.scrollToItem(0)}
    val player:@Composable ()->Unit={
        if(track!=null)NowPlaying(m,track,mixing,{chooseGroup(if(mixing)previous else "混音")},{dialog("待播队列")},{dialog("定时关闭")})
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=12.dp)){
        val compact=maxHeight<320.dp
        Column(Modifier.fillMaxSize().padding(top=6.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            if(track!=null && !compact)player()
            LazyColumn(Modifier.weight(1f),state=list,contentPadding=PaddingValues(bottom=12.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(track!=null && compact)item("playing"){player()}
                item("choices"){ChoiceLine(listOf("已下载","收藏","歌单","最近","全部","混音"),group,select=::chooseGroup)}
                if(m.error.isNotBlank())item("error"){Label(m.error,style=studioType.bodySmall,maxLines=2)}
                if(mixing){
                    item("mix"){MusicMixer(s,lib)}
                    return@LazyColumn
                }
                if(lists && detail==null){
                    item("new"){
                        Row(Modifier.fillMaxWidth().clip(studioShapes.medium).background(c.surface),
                            verticalAlignment=Alignment.CenterVertically){
                            Row(Modifier.weight(1f).height(50.dp).clickable {dialog("新建歌单")}.padding(horizontal=14.dp),
                                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                                Glyph(Mark.PLUS,c.primary,18.dp)
                                Text(labels.text("新建歌单"),style=studioType.titleSmall,color=c.primary)
                            }
                            if(m.playlists.isNotEmpty())ToolButton(Mark.EXPORT,"导出歌单",::exportLists,size=42.dp)
                        }
                    }
                    items(m.playlists,key={it.id}){entry->
                        StudioItem(entry.name,"${entry.tracks.size} 首",false,{opened=entry.id},portrait={
                            Icon(painterResource(R.drawable.studio_mark),null,Modifier.padding(end=10.dp).size(39.dp),
                                tint=androidx.compose.ui.graphics.Color.Unspecified)
                        }){
                            Options{close->
                                DropdownMenuItem({Label("重命名")},{close();dialog("重命名",entry)})
                                DropdownMenuItem({Text(labels.text("删除歌单"),color=c.error)},{close();dialog("删除歌单",entry)})
                            }
                        }
                    }
                    return@LazyColumn
                }
                if(detail!=null){
                    item("detail"){PlaylistHeader(detail,available.isNotEmpty(),{opened=""}){mode->
                        start(if(mode==MusicMode.SHUFFLE)available.random() else available.first(),mode)
                    }}
                }else{
                    item("search"){StudioSearch(search,{search=it},"曲名、作曲家或 ID · "+rows.size)}
                    if(composers)item("composers"){ChoiceLine(listOf("全部")+common+"其他",composer){composer=it}}
                }
                if(rows.isEmpty())item("empty"){
                    Label(when{
                        detail!=null->"从曲目右侧的更多菜单添加到歌单"
                        lib.downloaded.isEmpty() && group=="已下载"->"未找到本机可直接读取的音乐文件"
                        else->"没有匹配的曲目"
                    },Modifier.padding(8.dp),style=studioType.bodyMedium)
                }
                items(rows,key={it.trackPath()}){song->
                    val path=song.trackPath()
                    val selected=song===track
                    val info=m.catalog.resolve(song)
                    val code=song.getString("name")
                    val downloaded=path in lib.downloaded
                    val time=musicTime(song.getDouble("duration").toFloat())
                    val duration=if(downloaded)time else labels.text("未下载")+" · "+time
                    Row(Modifier.fillMaxWidth().clip(studioShapes.medium)
                        .background(if(selected)c.primaryContainer else c.surface)
                        .clickable {start(song)}.heightIn(min=57.dp).padding(start=13.dp,end=4.dp,top=5.dp,bottom=5.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        if(selected)Icon(painterResource(if(m.playing)R.drawable.studio_play else R.drawable.studio_pause),
                            null,Modifier.padding(end=8.dp).size(14.dp),tint=c.primary)
                        Column(Modifier.weight(1f)){
                            Text(info.title,style=studioType.titleSmall,color=if(selected)c.primary else c.onSurface,
                                maxLines=1,overflow=TextOverflow.Ellipsis)
                            val line=if(info.title==code)info.artist else info.artist+" · "+code
                            Text(line+" · "+duration,style=studioType.bodySmall,color=c.onSurfaceVariant,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        TrackStar(m,song,true)
                        Options {close->
                            DropdownMenuItem({Label("下一首播放")},{
                                close()
                                val order=m.order
                                if(order==null)start(song)
                                else {
                                    m.replaceQueue(order.next(song))
                                    Toast.makeText(s.activity,labels.text("已添加到下一首播放"),Toast.LENGTH_SHORT).show()
                                }
                            },enabled=downloaded && !selected)
                            DropdownMenuItem({Label("添加到歌单")},{close();dialog("添加到歌单",song=song)})
                            if(detail!=null){
                                val at=detail.tracks.indexOf(path)
                                fun update(entry:MusicPlaylist){
                                    close()
                                    m.savePlaylists(m.playlists.map {if(it.id==entry.id)entry else it})
                                }
                                DropdownMenuItem({Label("上移")},{update(detail.move(path,-1))},enabled=at>0)
                                DropdownMenuItem({Label("下移")},{update(detail.move(path,1))},enabled=at<detail.tracks.lastIndex)
                                DropdownMenuItem({Text(labels.text("从歌单移除"),color=c.error)},
                                    {update(detail.edit(tracks=detail.tracks-path))})
                            }
                        }
                    }
                }
            }
        }
    }
    when(sheet){
        ""->Unit
        "待播队列"->QueueSheet(m){sheet=""}
        "定时关闭"->TimerSheet(m){sheet=""}
        else->PlaylistSheet(m,sheet,editing,add,{sheet="新建并加入"},{sheet=""})
    }
}
