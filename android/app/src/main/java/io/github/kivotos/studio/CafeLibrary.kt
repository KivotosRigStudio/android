package io.github.kivotos.studio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.json.JSONObject

private data class CafeCheck<T>(val result:T?=null,val failed:Boolean=false)

// Keep lookup tied to a scan, never to a specific student, role, search string or playback.
// Return a fresh pending/empty value immediately on region changes. Do not publish stale results.
@Composable
private fun <T:Any> checkedCafeIndex(source:GameCatalog?,needed:Boolean,retry:Int,
                                     read:(GameCatalog,Boolean)->T):CafeCheck<T>{
    var state by remember(source,retry){mutableStateOf(CafeCheck<T>())}
    LaunchedEffect(source,needed,retry){
        if(source==null || !needed || state.result!=null || state.failed)return@LaunchedEffect
        state=try {
            CafeCheck(kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){read(source,retry!=0)})
        } catch(cancel:kotlinx.coroutines.CancellationException){
            throw cancel
        } catch(_:Exception){
            // An unreadable/unsupported index is not evidence that every item is absent.
            CafeCheck(failed=true)
        }
    }
    return state
}

@Composable
private fun CafeStudentPicker(title:String,selected:String,expanded:Boolean,toggle:()->Unit,
                              actors:List<JSONObject>,keys:Map<String,String?>,hints:Map<String,String>,
                              current:NativeActor?=null,imported:List<NativeActor> = emptyList(),
                              chooseImported:(NativeActor)->Unit={},choose:(String)->Unit){
    val labels=LocalLabels.current
    Label(title,style=MaterialTheme.typography.labelMedium)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Chip(selected,toggle,selected=expanded,modifier=Modifier.weight(1f))
        ToolButton(if(expanded)Mark.UP else Mark.DOWN,title,toggle)
    }
    if(!expanded)return
    var search by rememberSaveable {mutableStateOf("")}
    StudioSearch(search,{search=it},"搜索角色或衣装")
    val matches=remember(search,keys,actors){
        val query=search.trim()
        actors.filter {
            it.getString("search").contains(query,true) || keys[it.getString("id")]?.contains(query,true)==true ||
                it.optJSONObject("names")?.toString()?.contains(query,true)==true ||
                (query=="小绿" && it.getString("id")=="Midori")
        }
    }
    val local=imported.filter {it!==current && it.key.contains(search.trim(),true)}
    key(search){
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=155.dp)){
            current?.let {a->item {TextButton({choose("")}){Label(labels.text("当前演员")+" · "+labels.actorName(a))}}}
            if(local.isNotEmpty())item {Label("已导入的本机模型",style=MaterialTheme.typography.labelSmall)}
            items(local.size){i->
                val actor=local[i]
                TextButton({chooseImported(actor)}){Label("$cafeImported · ${actor.key}",style=MaterialTheme.typography.labelMedium)}
            }
            items(matches.size){i->
                val item=matches[i]
                val id=item.getString("id")
                TextButton({choose(id)}){
                    val detail=if(id in keys && keys[id]==null)labels.text(hints[id] ?: "目录中未找到") else keys[id] ?: id
                    Label(item.getJSONObject("names").getString(labels.language)+" · "+detail,
                        style=MaterialTheme.typography.labelMedium)
                }
            }
            if(matches.isEmpty() && local.isEmpty() && current==null)item {Label("没有匹配的模型")}
        }
    }
}

private data class CafeFurnitureOption(val title:String,val group:CafeGroup)

@Composable
private fun CafeFurnitureChoice(options:Map<String,CafeFurnitureOption>,selected:String,choose:(String)->Unit){
    var open by remember {mutableStateOf(false)}
    val grouped=remember(options){options.entries.groupBy {it.value.group}}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Label("家具",style=MaterialTheme.typography.labelMedium)
        Chip(options[selected]?.title ?: "选择家具",{open=true},selected=open,modifier=Modifier.weight(1f))
        ToolButton(if(open)Mark.UP else Mark.DOWN,"选择家具",{open=!open},active=open)
    }
    if(open)Dialog(onDismissRequest={open=false}){
        Glass(Modifier.fillMaxWidth()){
            LazyColumn(Modifier.heightIn(max=420.dp).padding(8.dp)){
                item("cafe:choose") {
                    DropdownMenuItem(text={Label("选择家具")},onClick={open=false;choose("")})
                }
                for(group in CafeGroup.entries){
                    val rows=grouped[group].orEmpty()
                    if(rows.isEmpty())continue
                    item("group:${group.name}"){Label(group.title,Modifier.padding(start=12.dp,top=6.dp),
                        style=MaterialTheme.typography.labelSmall)}
                    items(rows.size,key={rows[it].key}){i->
                        val (id,option)=rows[i]
                        DropdownMenuItem(text={Label(option.title,maxLines=2)},onClick={open=false;choose(id)},
                            trailingIcon={if(id==selected)Label("✓")})
                    }
                }
            }
        }
    }
}

@Composable
internal fun CafeLibrary(studio:ResourceModel,played:(String)->Unit){
    val labels=LocalLabels.current
    val language=labels.language
    val slot=studio.currentSlot
    val library=studio.web
    val catalog=library.cafeCatalog
    val currentCatalog=studio.active
    val source=currentCatalog?.let {labels.text("本机${it.region.label}")} ?: labels.text("本机资源")
    val actors=library.wikiCatalog
    val roster=remember(actors){actors.associateBy {it.getString("id")}}
    val defaults=remember(library){library.students.associate {it.getString("id") to it.optString("studio")}}
    val custom=studio.cafePacks
    val saved=slot.cafe?.selection
    var studentPick by rememberSaveable(slot){mutableStateOf("")}
    // Reuse only actual actor models already present in this local workspace, not motion B.
    val imported=studio.slots.mapNotNull {it.actor?.takeIf {a->a.origin==cafeImported && a.meshes.isNotEmpty()}}.distinct()
    var leadGlb by remember(slot){mutableStateOf<NativeActor?>(null)}
    val student=if(leadGlb!=null)null else cafeLeadId(studentPick,slot.actor,roster.keys)
    var choice by rememberSaveable(slot){mutableStateOf(saved?.choice.orEmpty())}
    var variant by rememberSaveable(slot){mutableIntStateOf(saved?.variant ?: 0)}
    var inheritSeats by rememberSaveable(slot){mutableStateOf(true)}
    var seatEdits by rememberSaveable(slot){mutableStateOf(hashMapOf<String,String>())}
    var seatGlbs by remember(slot){mutableStateOf<Map<String,NativeActor>>(emptyMap())}
    fun resetSeats(){inheritSeats=false;seatEdits=hashMapOf();seatGlbs=emptyMap()}
    var multiOnly by rememberSaveable {mutableStateOf(false)}
    var search by rememberSaveable {mutableStateOf("")}
    var selector by rememberSaveable(slot){mutableStateOf("")}
    // Cache only the bundled index; each actual cast, clip and mesh still comes from the chosen device.
    val parties=remember(catalog){
        catalog.associate {entry->
            val windows=entry.cafeWindows()
            entry.getString("id") to windows.map {windows.party(it)}
        }
    }
    val groupIds=remember(parties){parties.filterValues {rows->rows.any {it.isNotEmpty()}}.keys}
    val party=parties[choice]?.getOrNull(variant).orEmpty()
    fun invalidate(){
        if(studio.busy && studio.canSelect)studio.cancelLoad()
        selector=""
    }
    fun select(id:String){
        invalidate()
        choice=id
        variant=if(multiOnly)parties[id]?.indexOfFirst {it.isNotEmpty()}?.coerceAtLeast(0) ?: 0 else 0
        resetSeats()
    }
    fun toggle(key:String){selector=if(selector==key)"" else key}
    fun name(id:String)=roster[id]?.getJSONObject("names")?.optString(language) ?: id
    val preset=cafePresets.find {it.title==choice}
    val entry=catalog.find {it.getString("id")==choice}
    val motions=entry?.getJSONArray("motions")
    val active=motions?.optJSONObject(variant)
    val takeLabels=remember(choice,motions,parties){
        List(motions?.length() ?: 0){i->
            val item=requireNotNull(motions).getJSONObject(i)
            CafeTakeLabel(1+parties[choice]?.getOrNull(i).orEmpty().size,item.getString("clip"),item.getDouble("start"))
        }.cafeTakeLabels()
    }
    val pack=choice.removePrefix("pack:").toIntOrNull()?.takeIf {choice.startsWith("pack:")}?.let {custom.getOrNull(it)}
    val row=student?.let(roster::get)
    val studentLabel=leadGlb?.let {"$cafeImported · "+it.key}
        ?: if(student!=null)row?.getJSONObject("names")?.getString(language) else slot.actor?.let {labels.actorName(it)}
    val hasSelection=preset!=null || pack!=null || (active!=null && entry?.has("model")==true)
    var actorRetry by remember(currentCatalog){mutableIntStateOf(0)}
    var furnitureRetry by remember(currentCatalog){mutableIntStateOf(0)}
    val actorState=checkedCafeIndex(currentCatalog,selector.isNotEmpty() || hasSelection && (pack==null || student!=null),
        actorRetry,library::cafeRoster)
    val localKeys=actorState.result?.models.orEmpty()
    val modelHints=actorState.result?.modelHints.orEmpty()
    val mounted=slot.cafe.takeIf {inheritSeats}.liveCafeSeats(choice,variant,studio.slots,currentCatalog,actorState.result)
    val chosen=mounted.applyEdits(party.keys,seatEdits)
    val localSeats=seatGlbs.filterKeys {it in party}
    val partners=CafeSeatState(chosen.ids-localSeats.keys,chosen.actors+localSeats)
    val selected=CafeSelectionCheck(student,(leadGlb ?: slot.actor)?.origin,active?.getString("role")?.substringBefore('_'),
        preset?.donor,party.keys.associateWith {partners.ids[it]},custom=pack!=null)
    val furnitureState=checkedCafeIndex(currentCatalog,entry!=null,furnitureRetry,library::cafePrefabs)
    val notices=buildList {
        if(hasSelection){
            cafeCapacityIssue(slot,studio.slots,party.size)?.let {add(it)}
            val absent=leadGlb?.let {it !in imported}==true || localSeats.values.any {it !in imported}
            if(absent)add(CafeNotice("该本机模型已离场，请重新选择"))
            if(student!=null && row==null)add(CafeNotice("当前服缺少所选学生",student))
            addAll(selected.check(currentCatalog,actorState.result,actorState.failed))
        }
        if(entry!=null && currentCatalog!=null){
            val index=furnitureState.result
            if(index==null)add(if(furnitureState.failed)cafeIndexWarning else CafeNotice("正在核对当前服家具"))
            else index.issues[choice]?.let {add(it)}
        }
    }.distinct()
    val ready=studentLabel!=null && hasSelection && notices.none {it.blocked}
    val picker=rememberLauncherForActivityResult(LocalDocumentsPicker()){files:List<Uri>->
        if(files.isNotEmpty())studio.importCafePack(files){index->multiOnly=false;search="";choice="pack:$index";variant=0;resetSeats();selector=""}
    }
    val choices=remember(search,language,custom.size,multiOnly,choice,groupIds,furnitureState.result){
        val filter=search.trim()
        buildMap {
            if(!multiOnly){
                for(p in cafePresets)if(p.title==choice || labels.text(p.title).contains(filter,true) || p.source.contains(filter,true))
                    put(p.title,CafeFurnitureOption(labels.text(p.title)+" · "+p.donor,
                        if(p.title=="麻将桌")CafeGroup.Table else CafeGroup.Music))
                custom.forEachIndexed {i,f->if(choice=="pack:$i" || f.prop.label.contains(filter,true))
                    put("pack:$i",CafeFurnitureOption(f.prop.label,CafeGroup.Imported))}
            }
            for(item in catalog){
                val id=item.getString("id")
                if(multiOnly && id !in groupIds)continue
                val names=item.getJSONObject("names")
                if(id!=choice && !id.contains(filter) && !names.toString().contains(filter,true) &&
                    !library.cafeKey(id).contains(filter,true))continue
                val suffix=when {
                    !item.has("model")->" · "+labels.text("缺少家具模型")
                    item.getJSONArray("motions").length()==0->" · "+labels.text("缺少学生动作")
                    id in groupIds->" · "+labels.text("多人互动")
                    else->""
                }
                val missing=furnitureState.result?.issues?.get(id)?.takeIf {it.blocked}
                val label=names.getString(language)+" · "+id+suffix+if(missing!=null)" · "+labels.text(missing.label) else ""
                put(id,CafeFurnitureOption(label,cafeGroup(id)))
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        StudioHeading("咖啡厅",Mark.FRONT)
        CafeStudentPicker("选择学生",studentLabel ?: "选择学生",selector=="lead",{toggle("lead")},actors,localKeys,modelHints,
            current=slot.actor,imported=imported,chooseImported={a->invalidate();studentPick="";leadGlb=a}){
            invalidate();leadGlb=null;studentPick=it
        }
        Label("搜索家具",style=MaterialTheme.typography.labelMedium)
        StudioSearch(search,{search=it},"搜索家具")
        val withMotion=remember(catalog){catalog.count {it.has("model") && it.getJSONArray("motions").length()>0}}
        Label("$source · $withMotion / ${catalog.size}",style=MaterialTheme.typography.labelSmall)
        StudioSwitchRow("${labels.text("只看多人互动")} · ${groupIds.size}",multiOnly){on->
            multiOnly=on
            if(on && party.isEmpty())select(if(choice in groupIds)choice else "")
        }
        CafeFurnitureChoice(choices,choice,::select)
        if(preset!=null)Label("$source · ${localKeys[preset.donor] ?: preset.donor} · ${preset.clip}",style=MaterialTheme.typography.labelSmall)
        if(pack!=null)Label(labels.text("自定义家具包")+" · "+pack.clip,style=MaterialTheme.typography.labelSmall)
        if(entry!=null){
            if(!entry.has("model"))Label("缺少家具模型",style=MaterialTheme.typography.labelSmall)
            if(motions==null || active==null)Label("缺少学生动作",style=MaterialTheme.typography.labelSmall)
            else {
                if(motions.length()>1)MenuChoice("动作",(0 until motions.length()).toList(),variant,{picked->
                    invalidate();variant=picked;resetSeats()
                }){i->takeLabels[i]}
                val scope=if(active.has("furnitureClip"))labels.text("家具同步播放") else labels.text("静态家具")
                Label(scope+" · %.2f – %.2f s".format(active.getDouble("start"),
                    active.getDouble("start")+active.getDouble("duration")),style=MaterialTheme.typography.labelSmall)
                if(motions.length()==1)Label(active.getString("clip"),style=MaterialTheme.typography.labelSmall)
            }
        }
        if(party.isNotEmpty()){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Label("${labels.text("多人互动")} · ×${party.size+1}",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                TextButton({invalidate();resetSeats()},enabled=partners.ids.isNotEmpty() || partners.actors.isNotEmpty()){
                    Label("重置搭档")
                }
            }
            party.entries.forEachIndexed {i,(role,segments)->
                key(choice,variant,role){
                    val original=defaults[segments.first().student] ?: role
                    val title="${labels.text("搭档")} ${i+1} · "+labels.text("动作")+" · "+name(original)
                    val shown=partners.actors[role]?.let {a->
                        if(a.origin=="外部 GLB")labels.text("外部 GLB")+" · "+a.key else labels.actorName(a)
                    } ?: name(partners.ids[role] ?: original)
                    CafeStudentPicker(title,shown,selector==role,{toggle(role)},actors,localKeys,modelHints,
                        imported=imported,chooseImported={a->
                            invalidate();seatEdits=HashMap(seatEdits).apply {remove(role)};seatGlbs=seatGlbs+(role to a)
                        }){id->
                        invalidate()
                        seatGlbs=seatGlbs-role
                        seatEdits=HashMap(seatEdits).apply {put(role,if(id==original)"" else id)}
                    }
                }
            }
        }
        for(notice in notices){
            val detail=notice.detail.let {id->
                if(id in roster)name(id)
                else if(notice.label.endsWith("动作来源"))defaults[id]?.let(::name) ?: id
                else id
            }
            val hint=notice.hint.takeIf {it.isNotBlank()}?.let {labels.text(it)}.orEmpty()
            Text(listOf(labels.text(notice.label),detail,hint).filter(String::isNotBlank).joinToString(" · "),
                style=MaterialTheme.typography.labelSmall,
                color=when {
                    notice.label.startsWith("正在核对")->MaterialTheme.colorScheme.primary
                    notice.blocked->MaterialTheme.colorScheme.error
                    else->MaterialTheme.colorScheme.onSurfaceVariant
                })
        }
        if(cafeIndexWarning in notices)TextButton({
            if(actorState.failed)actorRetry++
            if(furnitureState.failed)furnitureRetry++
        }){Label("重新检查目录")}
        Button({studio.playCafe(row,preset,entry,variant,pack,language,partners.ids,partners.actors,leadActor=leadGlb){
            studentPick=""
            leadGlb=null
            inheritSeats=true
            seatEdits=hashMapOf()
            seatGlbs=emptyMap()
            played(when {
                active!=null->cafeCamera(active.getString("clip"))
                preset?.title=="麻将桌"->"咖啡桌"
                preset?.title=="架子鼓"->"架子鼓"
                else->"正面"
            })
        }},Modifier.fillMaxWidth(),enabled=ready && studio.canSelect,shape=MaterialTheme.shapes.small,contentPadding=PaddingValues(7.dp)){
            Label("播放互动",style=MaterialTheme.typography.labelMedium)
        }
        if(studio.busy)Row(verticalAlignment=Alignment.CenterVertically){
            LinearProgressIndicator(Modifier.weight(1f))
            TextButton(studio::cancelLoad){Label("取消加载")}
        }
        Label(studio.message,style=MaterialTheme.typography.labelSmall,maxLines=3)
        StudioHeading("导入家具包",Mark.LIBRARY)
        Chip("打开家具 GLB / ZIP / pack.json",{picker.launch(arrayOf("*/*"))},selected=true,enabled=studio.canSelect,modifier=Modifier.fillMaxWidth())
    }
}
